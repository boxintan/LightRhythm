package com.example.lightrhythm.restoration

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * JVM replay of still frames in stored raster orientation. No camera exposure, temporal
 * behavior, region selection, GL interpolation or display quantization is simulated.
 * A null estimate means pass-through for this path. Real slide fills can contribute
 * to the chroma RMS too, so lower RMS alone cannot establish better color fidelity.
 */
fun main(args: Array<String>) {
    require(args.isNotEmpty()) { "Usage: ReplayPreviewKt image.jpg [image.png ...]" }
    val header = listOf("file", "old_mode", "new_mode", "probability", "gain", "model_axis", "mask_pixels",
        "rows_n", "rows_raw", "rows_old", "rows_new", "cols_n", "cols_raw", "cols_old", "cols_new")
    println(header.joinToString("\t"))
    for (path in args) {
        val name = File(path).name.replace(Regex("[\\t\\r\\n]"), " ")
        val input = try { ImageIO.read(File(path)) } catch (_: IOException) { null }
        if (input == null) {
            println((listOf(name, "read_error", "read_error") + List(header.size - 3) { "NA" }).joinToString("\t"))
            continue
        }
        println((listOf(name) + replay(input)).joinToString("\t"))
    }
}

private fun replay(input: BufferedImage): List<String> {
    val scale = minOf(1.0, 960.0 / maxOf(input.width, input.height))
    val w = (input.width * scale).roundToInt().coerceAtLeast(1)
    val h = (input.height * scale).roundToInt().coerceAtLeast(1)
    val frame = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val g = frame.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(input, 0, 0, w, h, null)
    } finally { g.dispose() }
    val pixels = frame.getRGB(0, 0, w, h, null, 0, w)
    val old = PreviewRestoration.estimate(pixels, w, h, null, false, false, useBandModel = false)
    val new = PreviewRestoration.estimate(pixels, w, h, null, false, false, useBandModel = true)
    val decision = new?.bandDecision
    fun mode(map: PreviewRestoration?) = map?.modes?.joinToString("+") { it.name }
        ?: if (minOf(w, h) < 48) "too_small" else "none"
    val image = AnalysisImage.create(pixels, w, h, PreviewRestoration.ANALYSIS_LIMIT, null)
    val mask = image.surface()
    for (i in mask.indices) {
        mask[i] = mask[i] && image.y[i] >= 140f && image.saturation(i) <= 88f
    }
    val raw = Chroma(image.blue, image.red)
    val versions = listOf(raw, image.corrected(old, mask) ?: raw, image.corrected(new, mask) ?: raw)
    return listOf(mode(old), mode(new), decision?.probability?.toString() ?: "NA",
        decision?.gain?.toString() ?: "NA", decision?.let { if (it.columns) "cols" else "rows" } ?: "NA",
        mask.count { it }.toString()) +
        image.metrics(mask, versions, columns = false) + image.metrics(mask, versions, columns = true)
}

internal data class Chroma(val blue: FloatArray, val red: FloatArray)

private fun green(b: Float, r: Float) = -(.299f * r + .114f * b) / .587f
internal fun AnalysisImage.saturation(i: Int): Float {
    val g = green(blue[i], red[i])
    return maxOf(blue[i], red[i], g) - minOf(blue[i], red[i], g)
}

// CurtainPreview.restorePixel at map texel centers, with region=1 and luma gain=1.
internal fun AnalysisImage.corrected(map: PreviewRestoration?, mask: BooleanArray): Chroma? {
    if (map == null) return null
    check(width == map.width && height == map.height)
    val out = Chroma(blue.copyOf(), red.copyOf())
    val c = map.colorMap
    val gain = map.bandDecision?.gain ?: 1f
    for (i in mask.indices) {
        if (!mask[i]) continue
        val k = 4 * i
        val sat = saturation(i)
        val weight = c[k + 2] * if (map.moire) {
            ramp(y[i], map.threshold - 60f, map.threshold - 19f) * (1f - ramp(sat, 78f, 140f))
        } else {
            val fade = if (map.vivid) ramp(sat, 150f, 230f) else ramp(sat, 72f, 134f)
            ramp(y[i], map.threshold - 48f, map.threshold - 12f) * (1f - fade)
        }
        var db = c[k] * gain * weight
        var dr = c[k + 1] * gain * weight
        var dy = c[k + 3] * weight * minOf(1f, gain)
        if (map.moire) {
            if (weight <= .001f) continue
            val detail = checkNotNull(map.detailMap)
            val local = detail[k + 2] * weight
            db = (c[k] - blue[i]).coerceIn(-64f, 64f) * local
            dr = (c[k + 1] - red[i]).coerceIn(-64f, 64f) * local
            dy = detail[k + 1] * local // At this resolution y equals the map's base luma.
        }
        if (maxOf(abs(db), abs(dr), abs(dy)) < .45f) continue
        val b = blue[i] + db
        val r = red[i] + dr
        val g = green(b, r)
        val luma = (y[i] + dy).coerceIn(0f, 255f)
        val low = minOf(b, r, g)
        val high = maxOf(b, r, g)
        val gamut = minOf(1f, if (low < 0f) -luma / low else 1f, if (high > 0f) (255f - luma) / high else 1f)
        out.blue[i] = b * gamut
        out.red[i] = r * gamut
    }
    return out
}

// Both axes are reported regardless of the model decision. Fit each channel against
// actual line coordinates so missing rows do not collapse gaps. Units are 8-bit
// Rec.601 sample levels: sqrt(mean(residual(B-Y)^2 + residual(R-Y)^2)).
internal fun AnalysisImage.metrics(mask: BooleanArray, versions: List<Chroma>, columns: Boolean): List<String> {
    val lines = if (columns) width else height
    val span = if (columns) height else width
    val samples = (0 until lines).associateWith { line ->
        (0 until span).map { if (columns) it * width + line else line * width + it }.filter { mask[it] }
    }.filterValues { it.size >= maxOf(8, span / 5) }
    val n = samples.size
    if (n < maxOf(12, lines / 4)) return listOf(n.toString()) + List(versions.size) { "NA" }
    val center = samples.keys.average()
    val xx = samples.keys.sumOf { (it - center) * (it - center) }
    fun variance(channel: FloatArray): Double {
        var sum = 0.0
        var squares = 0.0
        var cross = 0.0
        for ((line, indices) in samples) {
            val v = indices.map { channel[it] }.sorted()
            val median = (v[(v.size - 1) / 2] + v[v.size / 2]) * .5
            sum += median
            squares += median * median
            cross += (line - center) * median
        }
        return ((squares - sum * sum / n - cross * cross / xx) / n).coerceAtLeast(0.0)
    }
    return listOf(n.toString()) + versions.map {
        String.format(Locale.ROOT, "%.4f", sqrt(variance(it.blue) + variance(it.red)))
    }
}
