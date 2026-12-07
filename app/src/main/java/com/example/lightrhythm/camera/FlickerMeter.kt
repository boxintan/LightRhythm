package com.example.lightrhythm.camera

import com.example.lightrhythm.model.FrameRegion
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class FlickerExposure(val timeNs: Long, val iso: Int, val frameNs: Long) {
    fun matches(actual: FlickerExposure): Boolean =
        abs(timeNs - actual.timeNs) <= maxOf(150_000L, timeNs * 3 / 100) &&
            abs(iso - actual.iso) <= maxOf(8, iso * 12 / 100) &&
            actual.frameNs <= frameNs + maxOf(2_000_000L, frameNs / 10)
}

internal class FlickerPlane(
    private val buffer: ByteBuffer,
    private val rowStride: Int,
    private val pixelStride: Int,
) {
    private val offset = buffer.position()

    fun covers(x: Int, y: Int): Boolean = rowStride > 0 && pixelStride > 0 && x >= 0 && y >= 0 &&
        offset + y.toLong() * rowStride + x.toLong() * pixelStride < buffer.limit()

    operator fun get(x: Int, y: Int): Int =
        buffer.get(offset + y * rowStride + x * pixelStride).toInt() and 255
}

internal class FlickerReading(
    val bands: Double,
    val brightness: Double,
    val highlights: Double,
    val colorBands: Double = 0.0,
    private val texture: DoubleArray = DoubleArray(0),
) {
    val hasBands: Boolean get() = bands >= .023 || colorBands >= .023
    val score: Double get() = hypot(bands, colorBands)

    fun improves(reference: FlickerReading): Boolean =
        brightness in reference.brightness * .80..reference.brightness * 1.25 &&
            highlights <= reference.highlights + .06 && sameTexture(reference) &&
            (reduces(bands, reference.bands) || reduces(colorBands, reference.colorBands)) &&
            bands <= reference.bands + maxOf(.009, reference.bands * .12) &&
            colorBands <= reference.colorBands + maxOf(.009, reference.colorBands * .12)

    fun consistentWith(reference: FlickerReading): Boolean =
        brightness in reference.brightness * .85..reference.brightness * 1.18 &&
            abs(bands - reference.bands) <= maxOf(.012, reference.bands * .35) &&
            abs(colorBands - reference.colorBands) <= maxOf(.012, reference.colorBands * .35) &&
            sameTexture(reference)

    private fun sameTexture(reference: FlickerReading): Boolean {
        if (texture.size != reference.texture.size) return false
        if (texture.isEmpty()) return true
        val distance = texture.indices.sumOf { abs(texture[it] - reference.texture[it]) } / texture.size
        return distance <= .075
    }

    private fun reduces(value: Double, reference: Double): Boolean =
        value <= reference * .75 && reference - value >= .008
}

/** Confirm recurring bands and avoid sweeping repeatedly during the same banding episode. */
internal class FlickerScanTrigger {
    private var bandSamples = 0
    private var quietSamples = 0
    private var attempted = false

    fun observe(hasBands: Boolean): Boolean {
        if (hasBands) {
            quietSamples = 0
            bandSamples = (bandSamples + 1).coerceAtMost(3)
        } else {
            bandSamples = (bandSamples - 1).coerceAtLeast(0)
            if (++quietSamples >= 6) reset()
        }
        return !attempted && bandSamples >= 3
    }

    fun markAttempted() {
        attempted = true
    }

    fun reset() {
        bandSamples = 0
        quietSamples = 0
        attempted = false
    }
}

/** Scores a fixed window in sensor coordinates using the uncorrected Y, U and V planes. */
internal object FlickerMeter {
    private const val ROWS = 96
    private const val STRIPS = 5
    private const val SAMPLES = 9
    private const val TEXTURE_BLOCKS = 8
    private const val MAX_EXPOSURE_NS = 20_000_000L
    private val shutterTimes = longArrayOf(
        2_083_333, 4_166_667, 5_000_000, 8_333_333, 10_000_000, 12_500_000, 16_666_667, 20_000_000,
    )

    fun candidates(
        reference: FlickerExposure,
        timeRange: LongRange,
        isoRange: IntRange,
        around: FlickerExposure? = null,
    ): List<FlickerExposure> {
        val signal = reference.timeNs.toDouble() * reference.iso
        val times = if (around == null) shutterTimes else {
            longArrayOf(around.timeNs * 94 / 100, around.timeNs * 106 / 100)
        }
        return times.asSequence()
            .filter {
                it in timeRange && it <= minOf(reference.frameNs, MAX_EXPOSURE_NS) &&
                    abs(it - reference.timeNs) >= 150_000
            }
            .mapNotNull { time ->
                val iso = (signal / time).roundToInt().coerceIn(isoRange)
                val ratio = time.toDouble() * iso / signal
                FlickerExposure(time, iso, reference.frameNs).takeIf { ratio in .75..1.30 }
            }.sortedBy { abs(it.timeNs - reference.timeNs) }.toList()
    }

    fun read(y: FlickerPlane, u: FlickerPlane, v: FlickerPlane, region: FrameRegion): FlickerReading? {
        if (region.width < STRIPS * SAMPLES || region.height < ROWS || region.left < 0 || region.top < 0) return null
        val right = region.right - 1
        val bottom = region.bottom - 1
        if (!y.covers(right, bottom) || !u.covers(right / 2, bottom / 2) || !v.covers(right / 2, bottom / 2)) return null

        val luma = Array(STRIPS) { DoubleArray(ROWS) }
        val cb = Array(STRIPS) { DoubleArray(ROWS) }
        val cr = Array(STRIPS) { DoubleArray(ROWS) }
        val texture = DoubleArray(STRIPS * TEXTURE_BLOCKS)
        val positions = IntArray(STRIPS * SAMPLES) {
            region.left + (2 * it + 1) * region.width / (2 * STRIPS * SAMPLES)
        }
        val samples = IntArray(SAMPLES)
        val sorted = IntArray(SAMPLES)
        var highlights = 0
        for (row in 0 until ROWS) {
            val py = region.top + (2 * row + 1) * region.height / (2 * ROWS)
            for (strip in 0 until STRIPS) {
                for (i in samples.indices) {
                    val value = y[positions[strip * SAMPLES + i], py]
                    samples[i] = value
                    sorted[i] = value
                    if (value >= 235) highlights++
                }
                sorted.sort()
                val whiteLevel = ((sorted[6] + sorted[7]) * .5 - 16).coerceAtLeast(1.0)
                luma[strip][row] = whiteLevel
                texture[row * TEXTURE_BLOCKS / ROWS * STRIPS + strip] +=
                    ((sorted[6] - sorted[2]) / whiteLevel) / (ROWS / TEXTURE_BLOCKS)

                // Estimate chroma on the brighter part of each strip to avoid fitting dark text and shadows.
                var sumU = 0
                var sumV = 0
                var count = 0
                val minimum = maxOf(48, sorted[6] - 22)
                for (i in samples.indices) {
                    if (samples[i] < minimum) continue
                    val px = positions[strip * SAMPLES + i] / 2
                    sumU += u[px, py / 2] - 128
                    sumV += v[px, py / 2] - 128
                    count++
                }
                if (count > 0) {
                    cb[strip][row] = sumU.toDouble() / count
                    cr[strip][row] = sumV.toDouble() / count
                }
            }
        }

        val brightness = luma.map { it.average() }.sorted()[STRIPS / 2]
        if (brightness < 12) return null
        luma.forEach { detrend(it, it.average().coerceAtLeast(12.0)) }
        cb.forEach { detrend(it, 112.0) }
        cr.forEach { detrend(it, 112.0) }
        return FlickerReading(
            sharedResidual(luma), brightness, highlights.toDouble() / (ROWS * STRIPS * SAMPLES),
            hypot(sharedResidual(cb), sharedResidual(cr)), texture,
        )
    }

    private fun sharedResidual(profiles: Array<DoubleArray>): Double {
        val values = DoubleArray(STRIPS)
        var meanSquare = 0.0
        for (row in 0 until ROWS) {
            for (strip in values.indices) values[strip] = profiles[strip][row]
            values.sort()
            val shared = values[STRIPS / 2]
            meanSquare += shared * shared / ROWS
        }
        return sqrt(meanSquare)
    }

    private fun detrend(profile: DoubleArray, scale: Double) {
        val center = (profile.size - 1) / 2.0
        val average = profile.average()
        val slope = profile.indices.sumOf { (it - center) * (profile[it] - average) } /
            profile.indices.sumOf { (it - center) * (it - center) }
        for (i in profile.indices) profile[i] = (profile[i] - average - slope * (i - center)) / scale
    }
}
