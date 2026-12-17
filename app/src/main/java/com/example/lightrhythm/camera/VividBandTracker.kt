package com.example.lightrhythm.camera

import com.example.lightrhythm.restoration.AnalysisImage
import com.example.lightrhythm.restoration.BandPolicy
import com.example.lightrhythm.restoration.ColorBandCorrection
import com.example.lightrhythm.restoration.PreviewRestoration
import com.example.lightrhythm.restoration.RestorationMode
import com.example.lightrhythm.restoration.RestorationPlan
import com.example.lightrhythm.restoration.colorBands
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class VividPreview(val maps: PreviewRestoration, val region: CurtainRegion)

/** Additional lab-only path for strong, moving projector colour sequences. It cannot
 * drive exposure. Only the sensor rows are analysed, before screen rotation. */
internal class VividBandTracker {
    private companion object {
        const val MOTION_ROWS = 48
    }

    private val history = ArrayDeque<FloatArray>(4)
    private var previousSides: FloatArray? = null
    private var confirmedDirection = 0f
    private var region: CurtainRegion? = null
    private var lastTime = 0L
    private var lastRevision = -1L
    private var lastExposureRevision = -1L
    private var lastWidth = 0
    private var lastHeight = 0

    fun reset() {
        history.clear()
        previousSides = null
        confirmedDirection = 0f
        region = null
    }

    fun update(
        pixels: IntArray, width: Int, height: Int, timestampNs: Long, revision: Long,
        exposureRevision: Long = 0L,
    ): VividPreview? {
        fun miss(): VividPreview? { reset(); return null }
        if (minOf(width, height) < 48 || pixels.size != width * height) return miss()
        val panel = locate(pixels, width, height) ?: return miss()
        if (region?.isNear(panel) != true || revision != lastRevision || exposureRevision != lastExposureRevision ||
            width != lastWidth || height != lastHeight || timestampNs - lastTime !in 1..150_000_000L) reset()

        val image = AnalysisImage.create(pixels, width, height, PreviewRestoration.ANALYSIS_LIMIT, panel::weight)
        val surface = image.surface()
        val band = image.colorBands(surface, columns = false, collectFeatures = true, vivid = true) ?: return miss()
        val decision = BandPolicy.predictVivid(band.features) ?: return miss()
        // A high network score on its own says little for such saturated inputs.
        if (decision.probability < .9f) return miss()
        val moving = band.trackMotion(panel, image)
        region = panel
        lastRevision = revision
        lastExposureRevision = exposureRevision
        lastTime = timestampNs
        lastWidth = width
        lastHeight = height
        if (!moving) return null
        val plan = RestorationPlan(image, band.copy(luma = null), null, null,
            listOf(RestorationMode.COLOR_BANDS), image.colorWeight(surface))
        return VividPreview(PreviewRestoration.pack(plan, true, decision, vivid = true), panel)
    }

    private fun recordMotion(trace: FloatArray): Boolean {
        if (history.size == 4) history.removeFirst()
        history.addLast(trace)
        val threshold = 12f * 12f * trace.size
        var changes = 0
        var energy = 0f
        var lastStart = -1
        var lastStep = 0f
        for (i in 1 until history.size) {
            val step = distanceSquared(history[i - 1], history[i])
            energy += step
            if (step <= threshold) continue
            // A -> B -> A can also look like a fast roll. Compare just the large
            // steps so a duplicated B does not hide a return to the same image.
            // Exact half-cycle motion is indistinguishable from this alternation.
            if (lastStart >= 0 && distanceSquared(history[lastStart], history[i]) < .003f * (lastStep + step)) {
                return false
            }
            lastStart = i - 1
            lastStep = step
            changes++
        }
        // Two large changes tolerate a duplicated frame. For small changes, only
        // sustained drift can exceed twice the sum of the three squared steps.
        if (changes >= 2) return true
        if (changes != 0 || history.size < 4) return false
        val displacement = distanceSquared(history.first(), trace)
        return displacement > threshold && displacement > 2f * energy
    }

    private fun distanceSquared(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) {
            val diff = a[i] - b[i]
            sum += diff * diff
        }
        return sum
    }

    private fun ColorBandCorrection.trackMotion(panel: CurtainRegion, image: AnalysisImage): Boolean {
        val width = image.width
        val height = image.height
        val left = (panel.corners[0].x + panel.corners[3].x) * .5f
        val right = (panel.corners[1].x + panel.corners[2].x) * .5f
        fun x(fraction: Float) = ((left + (right - left) * fraction) * width).toInt().coerceIn(0, width - 1)
        val x1 = x(.2f)
        val x2 = x(.5f)
        val x3 = x(.8f)
        val top = (panel.corners[0].y + panel.corners[1].y) * .5f
        val bottom = (panel.corners[2].y + panel.corners[3].y) * .5f
        val rows = MOTION_ROWS
        val trace = FloatArray(rows * 2)
        val sides = FloatArray(rows * 4)
        for (row in 0 until rows) {
            val position = .18f + .64f * (row + .5f) / rows
            val y = ((top + (bottom - top) * position) * height).toInt().coerceIn(0, height - 1)
            // Take the median across the panel so an animated inset cannot drive motion alone.
            val start = y * width + x1
            val middle = y * width + x2
            val end = y * width + x3
            fun median(plane: FloatArray): Float = plane[middle].coerceIn(
                minOf(plane[start], plane[end]), maxOf(plane[start], plane[end]))
            trace[2 * row] = median(blue)
            trace[2 * row + 1] = median(red)
            // The fitted map already shares a common waveform. Compare the unfitted
            // chroma from the same sensor row to retain independent animation evidence.
            sides[4 * row] = image.blue[start]
            sides[4 * row + 1] = image.red[start]
            sides[4 * row + 2] = image.blue[end]
            sides[4 * row + 3] = image.red[end]
        }
        val previous = previousSides
        previousSides = sides
        if (previous == null) return recordMotion(trace)
        val alignment = motionAlignment(previous, sides)
        val ambiguous = alignment != null && alignment * alignment < .12f
        // Near a half-turn the two spatial slopes almost cancel. Only an
        // established roll may cross one such step, never an opposing animation.
        val continuesRoll = ambiguous && alignment * confirmedDirection > 0f && reversesHue(previous, sides)
        if (opposingMotion(previous, sides) || (ambiguous && !continuesRoll)) history.clear()
        val moving = recordMotion(trace)
        // Consume the exception even on success. A new confident step must
        // establish direction again. A duplicate cannot supply that evidence.
        if (!moving || ambiguous) confirmedDirection = 0f
        else if (alignment != null) confirmedDirection = alignment
        return moving
    }

    // For a translating wave, temporal changes line up with the spatial slope
    // (either sign). A pulse at fixed phase changes amplitude instead. Use both
    // frames' slopes and a two-row offset on each side of the sampled row.
    private fun motionAlignment(old: FloatArray, current: FloatArray): Float? {
        val offset = 2 * 4 // Four chroma samples per row.
        var changeEnergy = 0f
        var slopeEnergy = 0f
        var dot = 0f
        for (i in offset until current.size - offset) {
            val change = current[i] - old[i]
            val slope = (old[i + offset] - old[i - offset]) + (current[i + offset] - current[i - offset])
            changeEnergy += change * change
            slopeEnergy += slope * slope
            dot += change * slope
        }
        if (changeEnergy <= 4f * 4f * (current.size - 2 * offset)) return null
        return dot / sqrt(changeEnergy * slopeEnergy).coerceAtLeast(1f)
    }

    // An in-place saturation pulse scales the chroma vectors without
    // reversing them. Require a broad reversal on BOTH sides of the panel.
    private fun reversesHue(old: FloatArray, current: FloatArray): Boolean {
        for (side in 0..2 step 2) {
            var reversed = 0
            for (i in side until current.size step 4) {
                val dot = old[i] * current[i] + old[i + 1] * current[i + 1]
                if (dot < -12f * 12f) reversed++
            }
            if (reversed < 3 * MOTION_ROWS / 4) return false
        }
        return true
    }

    private fun opposingMotion(old: FloatArray, current: FloatArray): Boolean {
        var opposed = 0
        for (i in current.indices step 4) {
            val lb = current[i] - old[i]
            val lr = current[i + 1] - old[i + 1]
            val rb = current[i + 2] - old[i + 2]
            val rr = current[i + 3] - old[i + 3]
            val left = lb * lb + lr * lr
            val right = rb * rb + rr * rr
            val dot = lb * rb + lr * rr
            // Both sides must move substantially, at least 120 degrees apart.
            if (minOf(left, right) > 12f * 12f && dot < 0f && 4f * dot * dot > left * right) opposed++
        }
        return opposed > MOTION_ROWS / 2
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
