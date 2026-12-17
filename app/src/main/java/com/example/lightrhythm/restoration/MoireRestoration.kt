package com.example.lightrhythm.restoration

import kotlin.math.abs

internal data class MoireCorrection(
    val blue: FloatArray, val red: FloatArray, val weight: FloatArray, val luma: FloatArray, val surface: FloatArray,
    val flatLuma: FloatArray,
)

/** Guided chroma reconstruction with luma correction limited to color-correlated waves. */
internal fun AnalysisImage.moire(
    surface: BooleanArray, requireEvidence: Boolean, likely: Boolean, bandColumns: Boolean?,
    rejectColorEdges: Boolean = false,
    checkShiftedSteps: Boolean = false,
    verifyBand: (() -> Boolean)? = null,
): MoireCorrection? {
    if (surface.count { it } < y.size / 9) return null
    val radius = (maxOf(width, height) / 14).coerceAtLeast(5)
    val guide = boxMean(y, radius)
    val lumaSquared = FloatArray(y.size) { y[it] * y[it] }
    val squares = boxMean(lumaSquared, radius)
    val variance = FloatArray(y.size) { (squares[it] - guide[it] * guide[it]).coerceAtLeast(0f) }
    fun filter(chroma: FloatArray, mean: FloatArray): FloatArray {
        val product = boxMean(FloatArray(y.size) { chroma[it] * y[it] }, radius)
        val a = FloatArray(y.size) { ((product[it] - guide[it] * mean[it]) / (variance[it] + 26f)).coerceIn(-1.5f, 1.5f) }
        val b = FloatArray(y.size) { mean[it] - a[it] * guide[it] }
        val ma = boxMean(a, radius)
        val mb = boxMean(b, radius)
        return FloatArray(y.size) { ma[it] * y[it] + mb[it] }
    }
    val blueMean = boxMean(blue, radius)
    val redMean = boxMean(red, radius)
    val blueLow = filter(blue, blueMean)
    val redLow = filter(red, redMean)
    val activity = boxMean(FloatArray(y.size) { i ->
        if (surface[i]) maxOf(abs(blue[i] - blueLow[i]), abs(red[i] - redLow[i])) else 0f
    }, maxOf(2, radius / 3))
    val active = activity.indices.count { surface[it] && activity[it] > 3.6f }
    if (requireEvidence && active < y.size / 24) return null
    val alternating = !requireEvidence ||
        hasAlternatingChroma(blueLow, redLow, surface, if (likely) 3 else 5, bandColumns, rejectColorEdges)
    // An external hint bypasses the band veto, but weak square waves can
    // still fall below the guided residual threshold. Keep the raw test in
    // both lab paths so adding evidence cannot suppress the same fringe.
    val disputed = alternating && verifyBand != null &&
        !hasAlternatingChroma(blueLow, redLow, surface, 5, bandColumns, true, contiguous = true)
    if (!alternating || disputed) {
        val shifted = checkShiftedSteps && bandColumns != null && hasShiftedSteps(surface, bandColumns)
        if (!shifted && (!alternating || verifyBand?.invoke() == true)) return null
    }
    if (active == 0 && activity.max() < 1.8f) return null
    val smallLuma = boxMean(y, 2)
    val edge = FloatArray(y.size) { abs(y[it] - smallLuma[it]) }
    for (i in y.indices) {
        // A moiré-contaminated guide can pull the false colors back into a smooth background.
        val flatMix = .90f * ramp(activity[i], 2.5f, 8f) *
            (1f - ramp(edge[i], 8f, 20f)) * (1f - ramp(variance[i], 420f, 1650f))
        blueLow[i] += (blueMean[i] - blueLow[i]) * flatMix
        redLow[i] += (redMean[i] - redLow[i]) * flatMix
    }
    val weight = FloatArray(y.size) { i ->
        ramp(activity[i], .8f, 3.5f) * (1f - .20f * ramp(variance[i], 240f, 1400f))
    }
    // Fill small apparent dark holes in the screen caused by the wave. Retain the outside mask
    // and blend back to the original at the silhouette and manually selected boundaries.
    val coverage = boxMean(FloatArray(y.size) { if (surface[it]) 1f else 0f }, 5)
    val mask = FloatArray(y.size) { allowed[it] * ramp(coverage[it], .40f, .82f) }
    val localRadius = maxOf(3, radius / 3)
    val localMean = boxMean(y, localRadius)
    val localSquare = boxMean(lumaSquared, localRadius)
    val flatLuma = FloatArray(y.size) {
        val localVariance = localSquare[it] - localMean[it] * localMean[it]
        (1f - ramp(localVariance, 90f, 420f)) * (1f - ramp(edge[it], 4f, 12f))
    }
    val luma = moireLuma(blueLow, redLow, surface, smallLuma, edge, flatLuma, radius)
    return MoireCorrection(blueLow, redLow, weight, luma, mask, flatLuma)
}

private fun AnalysisImage.moireLuma(
    blueLow: FloatArray, redLow: FloatArray, surface: BooleanArray, smallLuma: FloatArray,
    edge: FloatArray, flatLuma: FloatArray, radius: Int,
): FloatArray {
    val fitRadius = maxOf(5, radius / 2)
    val lumaBase = boxMean(smallLuma, fitRadius)
    val blueWave = FloatArray(y.size) { (blue[it] - blueLow[it]).coerceIn(-40f, 40f) }
    val redWave = FloatArray(y.size) { (red[it] - redLow[it]).coerceIn(-40f, 40f) }
    val lumaWave = FloatArray(y.size) { (smallLuma[it] - lumaBase[it]).coerceIn(-25f, 25f) }
    val support = FloatArray(y.size) { if (surface[it]) 1f - ramp(edge[it], 3f, 13f) else 0f }
    fun product(a: FloatArray, b: FloatArray): FloatArray =
        boxMean(FloatArray(y.size) { a[it] * b[it] * support[it] }, fitRadius)

    val bb = product(blueWave, blueWave)
    val rr = product(redWave, redWave)
    val br = product(blueWave, redWave)
    val by = product(blueWave, lumaWave)
    val ry = product(redWave, lumaWave)
    val yy = product(lumaWave, lumaWave)
    return FloatArray(y.size) { i ->
        val b = bb[i] + 12f
        val r = rr[i] + 12f
        val determinant = (b * r - br[i] * br[i]).coerceAtLeast(1f)
        val blueCoefficient = (r * by[i] - br[i] * ry[i]) / determinant
        val redCoefficient = (b * ry[i] - br[i] * by[i]) / determinant
        val explained = (blueCoefficient * by[i] + redCoefficient * ry[i]) / (yy[i] + 2f)
        val predicted = (blueCoefficient * blueWave[i] + redCoefficient * redWave[i]) * ramp(explained, .18f, .56f)
        val flat = .82f * flatLuma[i]
        -(predicted + (lumaWave[i] - predicted) * flat).coerceIn(-15f, 15f) * support[i]
    }
}

/** A clean colored edge can produce a filter residual. Require repeated sign changes on smooth content. */
private fun AnalysisImage.hasAlternatingChroma(
    blueLow: FloatArray, redLow: FloatArray, surface: BooleanArray, minChanges: Int,
    bandColumns: Boolean?,
    rejectColorEdges: Boolean,
    contiguous: Boolean = false,
): Boolean {
    var votes = 0
    val step = maxOf(1, maxOf(width, height) / 160)
    val axes = if (bandColumns == null) listOf(false, true) else listOf(bandColumns)
    for (columns in axes) {
        val lines = if (columns) width else height
        val length = if (columns) height else width
        for (line in lines / 12 until lines step maxOf(1, lines / 12)) {
            var changes = 0
            var before = 0
            var stable = 0
            var pending = 0
            var lastSignal = 0
            var lastChroma = 0f
            for (i in 0 until length step step) {
                val index = if (columns) i * width + line else line * width + i
                if (!surface[index]) {
                    if (contiguous) changes = 0
                    before = 0
                    stable = 0
                    pending = 0
                    continue
                }
                // Isolated slide boundaries generate a pair of opposite filter
                // residuals. Keep steep but continuous high-frequency waves.
                if (rejectColorEdges && i >= 2 * step && i + step < length &&
                    isChromaStep(index, if (columns) step * width else step, contiguous)) {
                    if (contiguous) changes = 0
                    before = 0
                    stable = 0
                    pending = 0
                }
                val db = blue[index] - blueLow[index]
                val dr = red[index] - redLow[index]
                val difference = db - dr
                val sign = if (difference >= 4) 1 else if (difference <= -4) -1 else 0
                if (sign == 0) continue
                // Do not join isolated colour residuals across flat table cells.
                if (rejectColorEdges && i - lastSignal > maxOf(5, length / 16)) {
                    if (contiguous) changes = 0
                    before = 0
                    stable = 0
                    pending = 0
                }
                lastSignal = i
                stable = if (sign == pending) stable + 1 else 1
                pending = sign
                if (stable == 2) {
                    val chroma = blue[index] - red[index]
                    if (before != 0 && sign != before) {
                        // A filter residual can oscillate over a nearly flat
                        // source. Confirm the reversal in the original B-R too.
                        if (contiguous && sign * (chroma - lastChroma) < 4f) changes = 0
                        else changes++
                    }
                    lastChroma = chroma
                    // A qualifying local run still counts if the line later
                    // crosses ink. Disjoint short runs cannot pool their votes.
                    if (changes >= minChanges) break
                    before = sign
                }
            }
            if (changes >= minChanges) votes++
        }
    }
    return votes >= 3
}

private fun AnalysisImage.isChromaStep(i: Int, stride: Int, contiguous: Boolean): Boolean {
    fun chroma(k: Int) = blue[k] - red[k]
    val jump = abs(chroma(i) - chroma(i - stride))
    // Only the second pass can break a fringe train at a subtler table edge.
    // A matched band still has to be confirmed before bypassing moire.
    val threshold = if (contiguous) 6f else 12f
    if (jump <= threshold) return false
    val left = abs(chroma(i - stride) - chroma(i - 2 * stride))
    val right = abs(chroma(i + stride) - chroma(i))
    return jump > 2f * maxOf(left, right)
}

/** A flat panel edge stays in place. Square fringes repeatedly reverse and
 * shift sideways across neighbouring scan lines, even on a small patch. */
private fun AnalysisImage.hasShiftedSteps(surface: BooleanArray, columns: Boolean): Boolean {
    val lines = if (columns) width else height
    val length = if (columns) height else width
    val stride = if (columns) width else 1
    val across = if (columns) 1 else width
    fun step(i: Int) = (blue[i] - red[i]) - (blue[i - stride] - red[i - stride])
    fun displaced(i: Int, delta: Float): Boolean {
        val neighbour = i - 2 * across
        if (abs(step(neighbour)) > .5f * abs(delta)) return false
        // Find a nearby transition of the same polarity, not a gap in the mask.
        for (offset in -3..3) {
            if (offset == 0) continue
            val j = neighbour + offset * stride
            if (surface[j] && surface[j - stride] && step(j) * delta >= .5f * delta * delta) return true
        }
        return false
    }
    var votes = 0
    for (line in 2 until lines step maxOf(1, lines / 12)) {
        var previous = 0f
        var last = 0
        var run = 0
        for (p in 4 until length - 3) {
            val i = line * across + p * stride
            if (!surface[i] || !surface[i - stride]) {
                run = 0
                continue
            }
            val delta = step(i)
            if (abs(delta) < 8f) continue
            val distance = p - last
            if (delta * previous >= 0f || distance !in 2..maxOf(4, length / 16)) run = 0
            previous = delta
            last = p
            if (!displaced(i, delta)) {
                run = 0
                continue
            }
            if (++run >= 6) {
                if (++votes >= 3) return true
                break
            }
        }
    }
    return false
}
