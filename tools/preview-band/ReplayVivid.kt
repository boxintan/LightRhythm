package com.example.lightrhythm.restoration

import com.example.lightrhythm.camera.VividBandTracker
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/** Replay one ordered clip. The frozen control repeats frame one with advancing timestamps.
 * Only accepted fallback frames have an ROI. Both RMS values use its original bright pixels,
 * including highly saturated bands. These are map-resolution estimates, not device timings. */
fun main(args: Array<String>) {
    require(args.isNotEmpty()) { "Usage: ReplayVividKt frame001.jpg frame002.jpg ..." }
    val live = VividBandTracker()
    val frozen = VividBandTracker()
    val first = readFrame(args.first())
    var falseTriggers = 0
    println("file\tprimary_mode\tvivid\tprobability\tgain\tmask_pixels\trows_n\trows_raw\trows_new\tfrozen_hit\tfrozen_total")
    args.forEachIndexed { index, path ->
        val frame = if (index == 0) first else readFrame(path)
        val time = (index + 1L) * 33_000_000L
        val still = first.fallback(frozen, time) != null
        if (still) falseTriggers++
        val result = frame.fallback(live, time)
        val name = File(path).name.replace(Regex("[\\t\\r\\n]"), " ")
        val mode = frame.primary?.modes?.joinToString("+") { it.name } ?: "none"
        val values = if (result == null) List(6) { "NA" } else {
            val maps = result.maps
            val image = AnalysisImage.create(frame.pixels, frame.width, frame.height,
                PreviewRestoration.ANALYSIS_LIMIT, result.region::weight)
            val mask = image.surface()
            for (i in mask.indices) mask[i] = mask[i] && image.allowed[i] >= .99f && image.y[i] >= 140f
            val raw = Chroma(image.blue, image.red)
            val corrected = checkNotNull(image.corrected(maps, mask))
            val decision = checkNotNull(maps.bandDecision)
            listOf(decision.probability, decision.gain, mask.count { it }) +
                image.metrics(mask, listOf(raw, corrected), columns = false)
        }
        println((listOf(name, mode, result != null) + values + listOf(still, falseTriggers)).joinToString("\t"))
    }
}

private class ReplayFrame(val pixels: IntArray, val width: Int, val height: Int) {
    val primary = PreviewRestoration.estimate(pixels, width, height, null, false, false, useBandModel = true)

    fun fallback(tracker: VividBandTracker, timestamp: Long) =
        if (primary == null) tracker.update(pixels, width, height, timestamp, 0L)
        else {
            tracker.reset()
            null
        }
}

private fun readFrame(path: String): ReplayFrame {
    val input = requireNotNull(ImageIO.read(File(path))) { "Cannot decode $path" }
    val scale = minOf(1.0, 640.0 / maxOf(input.width, input.height))
    val w = (input.width * scale).roundToInt().coerceAtLeast(1)
    val h = (input.height * scale).roundToInt().coerceAtLeast(1)
    val frame = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val g = frame.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(input, 0, 0, w, h, null)
    } finally { g.dispose() }
    return ReplayFrame(frame.getRGB(0, 0, w, h, null, 0, w), w, h)
}
