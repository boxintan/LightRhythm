package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import kotlin.math.roundToInt

private fun validateColorPlane(plane: ColorPlane, width: Int, height: Int, components: Int = 1) {
    require(plane.pixelStride >= components && plane.rowStride > 0)
    require((width - 1L) * plane.pixelStride + components <= plane.rowStride.toLong())
    val end = plane.buffer.position().toLong() + (height - 1L) * plane.rowStride +
        (width - 1L) * plane.pixelStride + components
    require(end <= plane.buffer.limit().toLong()) { "Color plane does not contain its last active sample" }
}

internal fun validateRealtimeColor(frame: LumaFrame) {
    when (val color = frame.color) {
        is RgbColorPlane -> validateColorPlane(color.plane, frame.width, frame.height, 3)
        is ArgbColorPixels -> {
            require(color.offsetPixels >= 0 && color.rowStridePixels >= frame.width)
            require(color.offsetPixels.toLong() + (frame.height - 1L) * color.rowStridePixels + frame.width <= color.pixels.size)
        }
        is Yuv420ColorPlanes -> {
            validateColorPlane(color.u, (frame.width + 1) / 2, (frame.height + 1) / 2)
            validateColorPlane(color.v, (frame.width + 1) / 2, (frame.height + 1) / 2)
        }
        null -> Unit
    }
}

/** Sample RGB only at requested positions, avoiding a full-frame YUV->Bitmap conversion. */
internal fun realtimeColorReader(frame: LumaFrame): ((Int, Int) -> Int)? = when (val color = frame.color) {
    null -> null
    is ArgbColorPixels -> { x: Int, y: Int -> color.pixels[color.offsetPixels + y * color.rowStridePixels + x] }
    is RgbColorPlane -> {
        val p = color.plane
        val base = p.buffer.position()
        val reader: (Int, Int) -> Int = { x, y ->
            val i = base + y * p.rowStride + x * p.pixelStride
            (255 shl 24) or ((p.buffer.get(i).toInt() and 255) shl 16) or
                ((p.buffer.get(i + 1).toInt() and 255) shl 8) or (p.buffer.get(i + 2).toInt() and 255)
        }
        reader
    }
    is Yuv420ColorPlanes -> {
        val yBase = frame.buffer.position()
        val uBase = color.u.buffer.position()
        val vBase = color.v.buffer.position()
        val coefficients = when (color.matrix) {
            YuvColorMatrix.BT601 -> doubleArrayOf(1.402, .344136, .714136, 1.772)
            YuvColorMatrix.BT709 -> doubleArrayOf(1.5748, .187324, .468124, 1.8556)
            YuvColorMatrix.BT2020 -> doubleArrayOf(1.4746, .164553, .571353, 1.8814)
        }
        val yScale = if (color.range == YuvColorRange.LIMITED) 255.0 / 219 else 1.0
        val cScale = if (color.range == YuvColorRange.LIMITED) 255.0 / 224 else 1.0
        val yOffset = if (color.range == YuvColorRange.LIMITED) 16 else 0
        val reader: (Int, Int) -> Int = { x, y ->
            val yy = ((frame.buffer.get(yBase + y * frame.rowStride + x * frame.pixelStride).toInt() and 255) - yOffset) * yScale
            val u = ((color.u.buffer.get(uBase + (y / 2) * color.u.rowStride + (x / 2) * color.u.pixelStride).toInt() and 255) - 128) * cScale
            val v = ((color.v.buffer.get(vBase + (y / 2) * color.v.rowStride + (x / 2) * color.v.pixelStride).toInt() and 255) - 128) * cScale
            val r = (yy + coefficients[0] * v).roundToInt().coerceIn(0, 255)
            val g = (yy - coefficients[1] * u - coefficients[2] * v).roundToInt().coerceIn(0, 255)
            val b = (yy + coefficients[3] * u).roundToInt().coerceIn(0, 255)
            (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        reader
    }
}

/**
 * Extends the still-image broad-color rule to bounded sampling in either native axis.
 * It measures chroma, not a mandatory sinusoid. Strong chroma is retained: a neutral source
 * can acquire saturated bands. False scene-color claims are gated by the explicit source prior.
 */
internal fun analyzeRealtimeBroadColor(frame: LumaFrame, axis: FrameStripeAxis,
    readRgb: (Int, Int) -> Int): RealtimeColorBandEvidence? {
    val roi = frame.region
    val rows = axis == FrameStripeAxis.ROWS
    val along = if (rows) roi.height else roi.width
    val across = if (rows) roi.width else roi.height
    if (along < 128 || across < 64) return null
    val bins = 32
    val profiles = Array(2) { Array(4) { DoubleArray(bins) { Double.NaN } } }
    fun median(values: DoubleArray, size: Int): Double {
        java.util.Arrays.sort(values, 0, size)
        return (values[(size - 1) / 2] + values[size / 2]) / 2
    }
    for (strip in 0..3) {
        val left = (across * (.1 + strip * .2)).toInt()
        val right = (across * (.1 + (strip + 1) * .2)).toInt()
        val nx = minOf(16, right - left)
        for (bin in 0 until bins) {
            val top = along * bin / bins
            val bottom = along * (bin + 1) / bins
            val ny = minOf(4, bottom - top)
            val rg = DoubleArray(nx * ny)
            val bg = DoubleArray(nx * ny)
            var valid = 0
            for (j in 0 until ny) for (i in 0 until nx) {
                val a = top + ((j + .5) * (bottom - top) / ny).toInt()
                val b = left + ((i + .5) * (right - left) / nx).toInt()
                val pixel = readRgb(roi.left + if (rows) b else a, roi.top + if (rows) a else b)
                val r = (pixel ushr 16) and 255
                val g = (pixel ushr 8) and 255
                val blue = pixel and 255
                if (minOf(r, g, blue) < 24 || .299 * r + .587 * g + .114 * blue < 70) continue
                val total = (r + g + blue).toDouble()
                rg[valid] = 255 * (r - g) / total
                bg[valid] = 255 * (blue - g) / total
                valid++
            }
            if (valid >= 4 && valid >= nx * ny * .35) {
                profiles[0][strip][bin] = median(rg, valid)
                profiles[1][strip][bin] = median(bg, valid)
            }
        }
    }
    fun spread(values: DoubleArray): Double {
        val sorted = values.filter { it.isFinite() }.sorted()
        if (sorted.size < 12) return 0.0
        return sorted[((sorted.size - 1) * .9).toInt()] - sorted[((sorted.size - 1) * .1).toInt()]
    }
    return profiles.mapIndexedNotNull { channel, regions ->
        val consensus = DoubleArray(bins) { bin ->
            val values = regions.map { it[bin] }.filter { it.isFinite() }.sorted()
            if (values.size >= 3) (values[(values.size - 1) / 2] + values[values.size / 2]) / 2 else Double.NaN
        }
        val valid = consensus.count { it.isFinite() }
        if (valid < 16) return@mapIndexedNotNull null
        val smooth = DoubleArray(bins) { bin ->
            val values = (maxOf(0, bin - 1)..minOf(bins - 1, bin + 1)).map { consensus[it] }.filter { it.isFinite() }
            if (consensus[bin].isFinite() && values.size >= 2) values.average() else Double.NaN
        }
        val amplitude = spread(smooth)
        val support = regions.count { profile ->
            val pairs = (0 until bins).filter { smooth[it].isFinite() && profile[it].isFinite() }
            pairs.size >= 16 && spread(profile) >= 8 &&
                correlation(pairs.map { profile[it] }.toDoubleArray(), pairs.map { smooth[it] }.toDoubleArray()) >= .75
        }
        if (amplitude >= 12 && support >= 3) RealtimeColorBandEvidence(axis,
            if (channel == 0) "R-G" else "B-G", amplitude, support / 4.0, valid / bins.toDouble(),
            FloatArray(bins) { smooth[it].toFloat() }) else null
    }.maxByOrNull { it.chromaSpread }
}

/** Independent color history: a stationary broad band must not need luminance phase motion. */
internal class RealtimeColorBanding(private val config: RealtimeDetectionConfig) {
    private data class Geometry(val width: Int, val height: Int, val roi: FrameRegion,
        val stream: Long, val neutral: Boolean, val format: String)
    private var geometry: Geometry? = null
    private var lastTimestamp: Long? = null
    private val consecutive = IntArray(2)

    fun reset() {
        geometry = null
        lastTimestamp = null
        consecutive.fill(0)
    }

    fun analyze(frame: LumaFrame, resetTracking: Boolean): RealtimeColorResult {
        val reader = realtimeColorReader(frame)
        if (reader == null) {
            reset()
            return RealtimeColorResult()
        }
        val key = Geometry(frame.width, frame.height, frame.region, frame.streamId,
            frame.assumeNeutralBackground, when (val source = frame.color) {
                is Yuv420ColorPlanes -> "${source.matrix}/${source.range}"
                else -> "RGB"
            })
        val previous = lastTimestamp
        if (resetTracking || geometry != key || previous == null || frame.timestampNs - previous > config.maxFrameGapNs) {
            consecutive.fill(0)
        }
        geometry = key
        lastTimestamp = frame.timestampNs
        val axes = FrameStripeAxis.entries
        val bands = axes.mapIndexedNotNull { index, axis ->
            val measured = analyzeRealtimeBroadColor(frame, axis, reader)
            consecutive[index] = if (measured == null) 0 else minOf(consecutive[index] + 1, config.minColorHistoryFrames)
            measured
        }
        if (bands.isEmpty()) {
            val r = frame.region
            val enough = maxOf(r.width, r.height) >= 128 && minOf(r.width, r.height) >= 64
            return RealtimeColorResult(if (enough) RealtimeColorStatus.NO_CLEAR_COLOR_BANDING
                else RealtimeColorStatus.INSUFFICIENT_DATA, neutralBackgroundConfirmed = frame.assumeNeutralBackground)
        }
        val confirmed = frame.assumeNeutralBackground && bands.any { consecutive[it.axis.ordinal] >= config.minColorHistoryFrames }
        return RealtimeColorResult(if (confirmed) RealtimeColorStatus.SUSPECTED_BROAD_COLOR_BAND
            else RealtimeColorStatus.SPATIAL_COLOR_PATTERN, bands,
            bands.maxOf { consecutive[it.axis.ordinal] }, frame.assumeNeutralBackground)
    }
}
