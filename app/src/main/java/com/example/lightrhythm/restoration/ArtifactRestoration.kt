package com.example.lightrhythm.restoration

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class RestorationMode(val title: String) {
    AUTO("自动"), MOIRE("摩尔纹"), COLOR_BANDS("彩色横纹"), LUMA_BANDS("明暗频闪")
}

data class RestorationResult(val pixels: IntArray, val modes: List<RestorationMode>, val changedPixels: Int)

/** Shared still and camera implementation. Encoded Rec.601 luma is preserved by the chroma paths. */
object ArtifactRestoration {
    fun restore(
        pixels: IntArray,
        width: Int,
        height: Int,
        mode: RestorationMode = RestorationMode.AUTO,
        strength: Float = 1f,
        region: ((Float, Float) -> Float)? = null,
        allowLuma: Boolean = true,
        moireEvidence: Boolean = false,
        analysisLimit: Int = 384,
        lumaAcrossColumns: Boolean = true,
        parallelRows: Boolean = false,
        colorAcrossColumns: Boolean = false,
    ): RestorationResult? {
        require(width in 1..8192 && height in 1..8192 && pixels.size == width * height)
        require(analysisLimit in 128..640)
        if (min(width, height) < 48 || strength !in 0.01f..1f) return null
        val (image, color, luma, moire, modes, colorWeight) = analyzeRestoration(
            pixels, width, height, mode, region, allowLuma, moireEvidence, analysisLimit,
            lumaAcrossColumns, colorAcrossColumns,
        ) ?: return null
        val rendered = pixels.copyOf()
        val gridX = Array(width) { axisSample(it, width, image.width) }
        val gridY = Array(height) { axisSample(it, height, image.height) }

        val colorLuma = color?.luma?.takeIf { luma == null }
        val colorColumns = color?.columns == true

        fun renderRows(rows: IntRange): Int {
            var changes = 0
            for (y in rows) {
                val sy = gridY[y]
                val rowGain = luma?.takeUnless { it.columns }?.gains?.sample(sy) ?: 1f
                val rowColorLuma = if (colorColumns) 0f else colorLuma?.sample(sy) ?: 0f
                for (x in 0 until width) {
                    val index = y * width + x
                    val pixel = pixels[index]
                    if (pixel ushr 24 != 255) continue
                    val sx = gridX[x]
                    val regionWeight = region?.invoke((x + .5f) / width, (y + .5f) / height) ?: 1f
                    if (regionWeight < .001f) continue
                    val red = (pixel ushr 16 and 255).toFloat()
                    val green = (pixel ushr 8 and 255).toFloat()
                    val blue = (pixel and 255).toFloat()
                    val y0 = luma(red, green, blue)
                    val saturation = maxOf(red, green, blue) - minOf(red, green, blue)
                    val chromaWeight = when {
                        moire != null -> strength * moire.surface.sample(image.width, sx, sy) *
                            ramp(y0, image.surfaceThreshold - 60f, image.surfaceThreshold - 19f) *
                            (1f - ramp(saturation, 78f, 140f))
                        colorWeight != null -> strength * colorWeight.sample(image.width, sx, sy) *
                            ramp(y0, image.surfaceThreshold - 48f, image.surfaceThreshold - 12f) *
                            (1f - ramp(saturation, 72f, 134f))
                        else -> 0f
                    }
                    val blue0 = blue - y0
                    val red0 = red - y0
                    var db = color?.blue?.sample(image.width, sx, sy) ?: 0f
                    var dr = color?.red?.sample(image.width, sx, sy) ?: 0f
                    var fineLuma = 0f
                    if (moire != null && chromaWeight > .001f) {
                        val local = moire.weight.sample(image.width, sx, sy)
                        db += (moire.blue.sample(image.width, sx, sy) - blue0).coerceIn(-64f, 64f) * local
                        dr += (moire.red.sample(image.width, sx, sy) - red0).coerceIn(-64f, 64f) * local
                        val base = image.y.sample(image.width, sx, sy)
                        val detail = y0 - base
                        val edge = 1f - ramp(abs(detail), 7f, 22f)
                        val fineWave = detail.coerceIn(-7f, 7f) * .75f *
                            moire.flatLuma.sample(image.width, sx, sy)
                        fineLuma = (moire.luma.sample(image.width, sx, sy) - fineWave) * local * edge * chromaWeight
                    }
                    val gain = if (luma?.columns == true) luma.gains.sample(sx) else rowGain
                    val bandLuma = if (colorColumns) colorLuma?.sample(sx) ?: 0f else rowColorLuma
                    val dy = y0 * (gain - 1f) * strength * regionWeight + bandLuma * chromaWeight + fineLuma
                    if (maxOf(abs(dy), abs(db * chromaWeight), abs(dr * chromaWeight)) < .45f) continue
                    rendered[index] = encode(y0 + dy, blue0 + db * chromaWeight, red0 + dr * chromaWeight)
                    if (rendered[index] != pixel) changes++
                }
            }
            return changes
        }

        // Each task writes disjoint rows. The current frame is published only after every row completes.
        val workers = if (parallelRows && pixels.size >= 160_000) {
            Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        } else 1
        val changes = if (workers == 1) renderRows(0 until height) else {
            IntStream.range(0, workers).parallel().map { worker ->
                renderRows(worker * height / workers until (worker + 1) * height / workers)
            }.sum()
        }
        return if (changes == 0) null else RestorationResult(rendered, modes, changes)
    }

    private fun encode(y: Float, blue: Float, red: Float): Int {
        val value = y.coerceIn(0f, 255f)
        val green = -(0.299f * red + 0.114f * blue) / .587f
        val low = minOf(red, green, blue)
        val high = maxOf(red, green, blue)
        val scale = minOf(1f, if (low < 0) -value / low else 1f, if (high > 0) (255f - value) / high else 1f)
        return (255 shl 24) or ((value + red * scale).roundToInt() shl 16) or
            ((value + green * scale).roundToInt() shl 8) or (value + blue * scale).roundToInt()
    }
}

internal data class RestorationPlan(
    val image: AnalysisImage,
    val color: ColorBandCorrection?,
    val luma: LumaCorrection?,
    val moire: MoireCorrection?,
    val modes: List<RestorationMode>,
    val colorWeight: FloatArray?,
)

internal fun analyzeRestoration(
    pixels: IntArray, width: Int, height: Int, mode: RestorationMode,
    region: ((Float, Float) -> Float)?, allowLuma: Boolean, moireEvidence: Boolean,
    analysisLimit: Int, lumaAcrossColumns: Boolean, colorAcrossColumns: Boolean,
    collectBandFeatures: Boolean = false,
    recoverPreviewBands: Boolean = false,
): RestorationPlan? {
    val image = AnalysisImage.create(pixels, width, height, analysisLimit, region)
    val planes = mode == RestorationMode.AUTO
    val surface = if (image.hasChroma && mode != RestorationMode.LUMA_BANDS) image.surface() else null
    val bandColor = if (surface != null && (planes || mode == RestorationMode.COLOR_BANDS)) {
        if (recoverPreviewBands && colorAcrossColumns) image.previewBands(surface)
        else image.colorBands(surface, columns = false, collectFeatures = collectBandFeatures) ?:
            if (colorAcrossColumns) image.colorBands(surface, columns = true, collectFeatures = collectBandFeatures) else null
    } else null
    val luma = if ((planes || mode == RestorationMode.LUMA_BANDS) && allowLuma) {
        image.lumaBands(lumaAcrossColumns, requireTextureDiversity = planes)
    } else null
    var confirmedBand: ColorBandCorrection? = null
    val moire = if (surface != null && (mode == RestorationMode.MOIRE || (planes && luma == null))) {
        val verify = if (recoverPreviewBands && !moireEvidence && bandColor != null) {
            {
                confirmedBand = image.confirmPreviewBand(surface, bandColor)
                confirmedBand != null
            }
        } else null
        image.moire(surface, requireEvidence = mode != RestorationMode.MOIRE, likely = moireEvidence,
            bandColumns = bandColor?.columns, rejectColorEdges = recoverPreviewBands && !moireEvidence &&
                (bandColor?.decision?.probability ?: 0f) >= STRONG_BAND_CONFIDENCE,
            checkShiftedSteps = recoverPreviewBands,
            verifyBand = verify)
    } else null
    val color = (confirmedBand ?: bandColor).takeIf { moire == null }
    val modes = buildList {
        if (color != null) add(RestorationMode.COLOR_BANDS)
        if (luma != null) add(RestorationMode.LUMA_BANDS)
        if (moire != null) add(RestorationMode.MOIRE)
    }
    if (modes.isEmpty()) return null
    val colorWeight = if (color != null && surface != null) image.colorWeight(surface) else null
    return RestorationPlan(image, color, luma, moire, modes, colorWeight)
}

internal fun luma(r: Float, g: Float, b: Float) = .299f * r + .587f * g + .114f * b
internal fun ramp(x: Float, low: Float, high: Float) = ((x - low) / (high - low)).coerceIn(0f, 1f)

private data class AxisSample(val low: Int, val high: Int, val fraction: Float)

private fun axisSample(index: Int, full: Int, reduced: Int): AxisSample {
    val value = ((index + .5f) * reduced / full - .5f).coerceIn(0f, reduced - 1f)
    val low = value.toInt()
    return AxisSample(low, min(reduced - 1, low + 1), value - low)
}

private fun FloatArray.sample(s: AxisSample) = this[s.low] + (this[s.high] - this[s.low]) * s.fraction

private fun FloatArray.sample(width: Int, x: AxisSample, y: AxisSample): Float {
    val upper = y.low * width
    val lower = y.high * width
    val top = this[upper + x.low] + (this[upper + x.high] - this[upper + x.low]) * x.fraction
    val bottom = this[lower + x.low] + (this[lower + x.high] - this[lower + x.low]) * x.fraction
    return top + (bottom - top) * y.fraction
}

internal class AnalysisImage private constructor(
    val width: Int, val height: Int,
    val y: FloatArray, val blue: FloatArray, val red: FloatArray,
    val allowed: FloatArray,
    val hasChroma: Boolean,
) {
    var surfaceThreshold = 90f
        private set
    private val horizontal = FloatArray(y.size)
    private val columnSums = FloatArray(width)

    /** Bright connected surfaces can terminate at the image edge when the screen is clipped. */
    fun surface(): BooleanArray {
        val histogram = IntArray(256)
        for (i in y.indices) if (allowed[i] > .5f) histogram[y[i].roundToInt().coerceIn(0, 255)]++
        val count = histogram.sum()
        val target = count * .72f
        var seen = 0
        val bright = histogram.indexOfFirst { seen += it; seen > target }.coerceAtLeast(0)
        surfaceThreshold = (bright - 62f).coerceIn(76f, 173f)
        val eligible = BooleanArray(y.size) { y[it] >= surfaceThreshold && allowed[it] > .5f }
        val queue = IntArray(y.size)
        var largest = IntArray(0)
        for (start in eligible.indices) {
            if (!eligible[start]) continue
            var length = 0
            var current = 0
            fun add(i: Int) {
                if (eligible[i]) {
                    eligible[i] = false
                    queue[length++] = i
                }
            }
            add(start)
            while (current < length) {
                val i = queue[current++]
                if (i % width > 0) add(i - 1)
                if (i % width < width - 1) add(i + 1)
                if (i >= width) add(i - width)
                if (i < y.size - width) add(i + width)
            }
            if (length > largest.size) largest = queue.copyOf(length)
        }
        val result = BooleanArray(y.size)
        if (largest.size >= max(64, count / 9)) largest.forEach { result[it] = true }
        return result
    }

    fun colorWeight(surface: BooleanArray): FloatArray {
        val mask = boxMean(FloatArray(y.size) { if (surface[it]) 1f else 0f }, 3)
        return FloatArray(y.size) { allowed[it] * ramp(mask[it], .52f, .88f) }
    }

    /** Separable moving box mean with clipped border windows. */
    fun boxMean(values: FloatArray, radius: Int): FloatArray {
        val columnCounts = IntArray(width) { x -> min(width - 1, x + radius) - max(0, x - radius) + 1 }
        val result = FloatArray(values.size)
        for (y in 0 until height) {
            val offset = y * width
            var sum = 0f
            for (x in 0 until min(width, radius)) sum += values[offset + x]
            for (x in 0 until width) {
                if (x + radius < width) sum += values[offset + x + radius]
                if (x > radius) sum -= values[offset + x - radius - 1]
                horizontal[offset + x] = sum / columnCounts[x]
            }
        }
        // Each column keeps the same accumulation order while the image is read one row at a time.
        columnSums.fill(0f)
        for (y in 0 until min(height, radius)) {
            val offset = y * width
            for (x in 0 until width) columnSums[x] += horizontal[offset + x]
        }
        for (y in 0 until height) {
            val offset = y * width
            val entering = if (y + radius < height) (y + radius) * width else -1
            val leaving = if (y > radius) (y - radius - 1) * width else -1
            val count = min(height - 1, y + radius) - max(0, y - radius) + 1
            for (x in 0 until width) {
                var sum = columnSums[x]
                if (entering >= 0) sum += horizontal[entering + x]
                if (leaving >= 0) sum -= horizontal[leaving + x]
                columnSums[x] = sum
                result[offset + x] = sum / count
            }
        }
        return result
    }

    companion object {
        fun create(pixels: IntArray, w: Int, h: Int, limit: Int, region: ((Float, Float) -> Float)?): AnalysisImage {
            val scale = min(1f, limit.toFloat() / max(w, h))
            val width = (w * scale).roundToInt().coerceAtLeast(1)
            val height = (h * scale).roundToInt().coerceAtLeast(1)
            val y = FloatArray(width * height)
            val blue = FloatArray(y.size)
            val red = FloatArray(y.size)
            val allowed = FloatArray(y.size) { 1f }
            val xBounds = IntArray(width + 1) { it * w / width }
            var hasChroma = false
            for (row in 0 until height) {
                val y0 = row * h / height
                val y1 = (row + 1) * h / height
                val centerY = (row + .5f) / height
                for (col in 0 until width) {
                    val x0 = xBounds[col]
                    val x1 = xBounds[col + 1]
                    var r = 0
                    var g = 0
                    var b = 0
                    var n = 0
                    for (sy in y0 until y1) {
                        val offset = sy * w
                        for (sx in x0 until x1) {
                            val p = pixels[offset + sx]
                            if (p ushr 24 != 255) continue
                            r += p ushr 16 and 255
                            g += p ushr 8 and 255
                            b += p and 255
                            n++
                        }
                    }
                    val i = row * width + col
                    if (n == 0) {
                        allowed[i] = 0f
                        continue
                    }
                    hasChroma = hasChroma || r != g || g != b
                    val value = luma(r.toFloat() / n, g.toFloat() / n, b.toFloat() / n)
                    y[i] = value
                    red[i] = r.toFloat() / n - value
                    blue[i] = b.toFloat() / n - value
                    if (region != null) allowed[i] = region((col + .5f) / width, centerY)
                }
            }
            return AnalysisImage(width, height, y, blue, red, allowed, hasChroma)
        }
    }
}
