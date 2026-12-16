package com.example.lightrhythm.camera

import com.example.lightrhythm.restoration.AnalysisImage
import com.example.lightrhythm.restoration.BandPolicy
import com.example.lightrhythm.restoration.ColorBandCorrection
import com.example.lightrhythm.restoration.PreviewRestoration
import com.example.lightrhythm.restoration.RestorationMode
import com.example.lightrhythm.restoration.RestorationPlan
import com.example.lightrhythm.restoration.colorBands
import kotlin.math.roundToInt

internal data class VividPreview(val maps: PreviewRestoration, val region: CurtainRegion)

/** Additional lab-only path for strong, moving projector colour sequences. It cannot
 * drive exposure. Only the sensor rows are analysed, before screen rotation. */
internal class VividBandTracker {
    private var previous: FloatArray? = null
    private var region: CurtainRegion? = null
    private var changes = 0
    private var lastTime = 0L
    private var lastRevision = -1L
    private var lastWidth = 0
    private var lastHeight = 0

    fun reset() {
        previous = null
        region = null
        changes = 0
    }

    fun update(
        pixels: IntArray, width: Int, height: Int, timestampNs: Long, revision: Long,
    ): VividPreview? {
        fun miss(): VividPreview? { reset(); return null }
        if (minOf(width, height) < 48 || pixels.size != width * height) return miss()
        val panel = locate(pixels, width, height) ?: return miss()
        if (region?.isNear(panel) != true || revision != lastRevision ||
            width != lastWidth || height != lastHeight || timestampNs - lastTime !in 1..150_000_000L) reset()

        val image = AnalysisImage.create(pixels, width, height, PreviewRestoration.ANALYSIS_LIMIT, panel::weight)
        val surface = image.surface()
        val band = image.colorBands(surface, columns = false, collectFeatures = true, vivid = true) ?: return miss()
        val decision = BandPolicy.predict(band.features, false) ?: return miss()
        // A high network score on its own says little for such saturated inputs.
        if (decision.probability < .9f) return miss()
        val trace = band.trace(panel, image.width, image.height)
        changes = (changes shl 1) and 7
        previous?.let { old ->
            var square = 0f
            for (i in trace.indices) {
                val diff = trace[i] - old[i]
                square += diff * diff
            }
            if (square > 12f * 12f * trace.size) changes = changes or 1
        }
        previous = trace
        region = panel
        lastRevision = revision
        lastTime = timestampNs
        lastWidth = width
        lastHeight = height
        // One slide cut or a repeated static rainbow is insufficient. Permit a duplicated frame.
        if (changes.countOneBits() < 2) return null
        val plan = RestorationPlan(image, band.copy(luma = null), null, null,
            listOf(RestorationMode.COLOR_BANDS), image.colorWeight(surface))
        return VividPreview(PreviewRestoration.pack(plan, true, decision, vivid = true), panel)
    }

    private fun ColorBandCorrection.trace(panel: CurtainRegion, width: Int, height: Int): FloatArray {
        val center = panel.corners.sumOf { it.x.toDouble() }.toFloat() * .25f
        val x = (center * width).toInt().coerceIn(0, width - 1)
        val top = (panel.corners[0].y + panel.corners[1].y) * .5f
        val bottom = (panel.corners[2].y + panel.corners[3].y) * .5f
        return FloatArray(96) { i ->
            val position = .18f + .64f * (i / 2 + .5f) / 48f
            val y = ((top + (bottom - top) * position) * height).toInt().coerceIn(0, height - 1)
            (if (i % 2 == 0) blue else red)[y * width + x]
        }
    }

    // Blue and red portions of a rainbow can be dark in luma while a channel is near white.
    // Reject ordinary frames on this small grid before performing a second spatial analysis.
    private fun locate(pixels: IntArray, width: Int, height: Int): CurtainRegion? {
        val scale = 96f / maxOf(width, height)
        val w = (width * scale).roundToInt()
        val h = (height * scale).roundToInt()
        if (minOf(w, h) < 24) return null
        var vivid = 0
        val peaks = IntArray(w * h) { i ->
            val x = (2 * (i % w) + 1) * width / (2 * w)
            val y = (2 * (i / w) + 1) * height / (2 * h)
            val p = pixels[y * width + x]
            val r = p ushr 16 and 255
            val g = p ushr 8 and 255
            val b = p and 255
            val peak = maxOf(r, g, b)
            if (peak >= 180 && peak - minOf(r, g, b) > 90) vivid++
            peak
        }
        if (vivid < peaks.size / 20) return null
        return CurtainLocator.locate(w, h, peaks, threshold = 180)
    }
}
