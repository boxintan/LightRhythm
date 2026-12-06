package com.example.lightrhythm.restoration

import kotlin.math.abs

internal data class MoireCorrection(
    val blue: FloatArray, val red: FloatArray, val weight: FloatArray, val luma: FloatArray,
)

/** Fast guided-filter math, applied only to chroma. See OpenCV ximgproc guidedFilter. */
internal fun AnalysisImage.moire(
    surface: BooleanArray, requireEvidence: Boolean, likely: Boolean, requireHorizontalWaves: Boolean,
): MoireCorrection? {
    if (surface.count { it } < y.size / 9) return null
    val radius = (maxOf(width, height) / 14).coerceAtLeast(5)
    val guide = boxMean(y, width, height, radius)
    val squares = boxMean(FloatArray(y.size) { y[it] * y[it] }, width, height, radius)
    val variance = FloatArray(y.size) { (squares[it] - guide[it] * guide[it]).coerceAtLeast(0f) }
    fun filter(chroma: FloatArray): FloatArray {
        val mean = boxMean(chroma, width, height, radius)
        val product = boxMean(FloatArray(y.size) { chroma[it] * y[it] }, width, height, radius)
        val a = FloatArray(y.size) { ((product[it] - guide[it] * mean[it]) / (variance[it] + 26f)).coerceIn(-1.5f, 1.5f) }
        val b = FloatArray(y.size) { mean[it] - a[it] * guide[it] }
        val ma = boxMean(a, width, height, radius)
        val mb = boxMean(b, width, height, radius)
        return FloatArray(y.size) { ma[it] * y[it] + mb[it] }
    }
    val blueLow = filter(blue)
    val redLow = filter(red)
    val activity = boxMean(FloatArray(y.size) { i ->
        if (surface[i]) maxOf(abs(blue[i] - blueLow[i]), abs(red[i] - redLow[i])) else 0f
    }, width, height, maxOf(2, radius / 3))
    val active = activity.indices.count { surface[it] && activity[it] > 3.6f }
    if (requireEvidence && (active < y.size / 24 ||
            !hasAlternatingChroma(blueLow, redLow, surface, if (likely) 3 else 5, requireHorizontalWaves))) return null
    if (active == 0 && activity.max() < 1.8f) return null
    val weight = FloatArray(y.size) { i ->
        .97f * ramp(activity[i], .9f, 4.3f) * (1f - .42f * ramp(variance[i], 250f, 1500f))
    }
    val localY = boxMean(y, width, height, (radius / 3).coerceAtLeast(3))
    val luma = FloatArray(y.size) {
        (localY[it] - y[it]).coerceIn(-9f, 9f) *
            .63f * (1f - ramp(variance[it], 180f, 700f))
    }
    return MoireCorrection(blueLow, redLow, weight, luma)
}

/** A clean colored edge can produce a filter residual. Require repeated sign changes on smooth content. */
private fun AnalysisImage.hasAlternatingChroma(
    blueLow: FloatArray, redLow: FloatArray, surface: BooleanArray, minChanges: Int,
    horizontalOnly: Boolean,
): Boolean {
    var votes = 0
    val step = maxOf(1, maxOf(width, height) / 160)
    val axes = if (horizontalOnly) listOf(false) else listOf(false, true)
    for (columns in axes) {
        val lines = if (columns) width else height
        val length = if (columns) height else width
        for (line in lines / 12 until lines step maxOf(1, lines / 12)) {
            var changes = 0
            var before = 0
            var stable = 0
            var pending = 0
            for (i in 0 until length step step) {
                val index = if (columns) i * width + line else line * width + i
                if (!surface[index]) {
                    before = 0
                    stable = 0
                    pending = 0
                    continue
                }
                val db = blue[index] - blueLow[index]
                val dr = red[index] - redLow[index]
                val difference = db - dr
                val sign = if (difference >= 4) 1 else if (difference <= -4) -1 else 0
                if (sign == 0) continue
                stable = if (sign == pending) stable + 1 else 1
                pending = sign
                if (stable == 2) {
                    if (before != 0 && sign != before) changes++
                    before = sign
                }
            }
            if (changes >= minChanges) votes++
        }
    }
    return votes >= 3
}
