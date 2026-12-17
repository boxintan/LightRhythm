package com.example.lightrhythm.restoration

import java.util.Arrays
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

internal const val BAND_JUMP_RATIO = 6 // Largest raw chroma step divided by RMS amplitude.
internal const val BAND_SHARP_FRACTION = 7 // Fraction of variation from abrupt steps.
internal const val BAND_ROUGHNESS = 8 // Variation-weighted step divided by RMS amplitude.

/**
 * Shape of the candidate across the sensor scan, sampled from the detector's existing
 * five strips. Use unsmoothed steps too: a coloured table header can look like a wave
 * after the detector's moving average. No frame pixels or orientation enter the network.
 */
internal fun bandFeatures(
    profiles: Array<Array<FloatArray>>, valid: BooleanArray, merged: Array<FloatArray>,
): FloatArray? {
    val n = valid.size
    val raw = Array(2) { FloatArray(n) }
    val scratch = FloatArray(profiles.size)
    var count = 0
    var bb = 0f
    var rr = 0f
    var br = 0f
    var by = 0f
    var ry = 0f
    var yy = 0f
    var peak = 0f
    for (i in valid.indices) {
        if (!valid[i]) continue
        count++
        for (c in 0..1) {
            var used = 0
            for (strip in profiles) {
                val x = strip[c][i]
                if (x.isFinite()) scratch[used++] = x
            }
            if (used < 3) return null
            Arrays.sort(scratch, 0, used)
            raw[c][i] = scratch[used / 2]
        }
        val b = merged[0][i]
        val r = merged[1][i]
        val y = merged[2][i]
        bb += b*b
        rr += r*r
        br += b*r
        by += b*y
        ry += r*y
        yy += y*y
        peak = max(peak, b*b + r*r)
    }
    if (count < 16 || bb + rr < 1f) return null
    val amplitude = sqrt((bb + rr) / count)
    var variation = 0f
    var roughness = 0f
    var jump = 0f
    var sharp = 0f
    var smooth = 0f
    var broad = 0f
    val lag = max(3, n / 20)
    for (i in 1 until n) {
        if (!valid[i] || !valid[i-1]) continue
        val db = raw[0][i] - raw[0][i-1]
        val dr = raw[1][i] - raw[1][i-1]
        val step = sqrt(db*db + dr*dr)
        variation += step
        roughness += step * step
        jump = max(jump, step)
        if (step > max(3f, .4f * amplitude)) sharp += step
        for (c in 0..1) {
            smooth += abs(merged[c][i] - merged[c][i-1])
            if (i >= lag && valid[i-lag]) broad += abs(merged[c][i] - merged[c][i-lag])
        }
    }
    if (variation < .01f || smooth < .01f) return null
    return floatArrayOf(
        amplitude, sqrt(peak) / amplitude, minOf(bb, rr) / (bb + rr),
        br / sqrt(bb*rr + 1f), max(abs(by), abs(ry)) / sqrt((bb + rr)*yy + 1f),
        sqrt(yy / (bb + rr)), jump / amplitude, sharp / variation,
        roughness / (amplitude * variation), smooth / amplitude,
        broad / (lag * smooth), smooth / variation,
    )
}
