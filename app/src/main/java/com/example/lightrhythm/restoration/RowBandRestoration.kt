package com.example.lightrhythm.restoration

import java.util.Arrays
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

internal data class ColorRowCorrection(val blue: FloatArray, val red: FloatArray)
internal data class LumaCorrection(val gains: FloatArray, val columns: Boolean, val score: Float)

private const val STRIPS = 5

/** Nonperiodic, dominant-surface row model inspired by Flicker Suppressor (Apache-2.0). */
internal fun AnalysisImage.colorBands(surface: BooleanArray): ColorRowCorrection? {
    if (surface.count { it } < y.size / 8) return null
    val minX = (0 until width).firstOrNull { x -> (0 until height).count { surface[it * width + x] } >= height / 8 }
        ?: return null
    val maxX = (minX until width).last { x -> (0 until height).count { surface[it * width + x] } >= height / 8 } + 1
    val profiles = Array(STRIPS) { Array(2) { FloatArray(height) { Float.NaN } } }
    val leftScratch = FloatArray(width)
    val rightScratch = FloatArray(width)
    for (row in 0 until height) for (strip in 0 until STRIPS) {
        val start = minX + (maxX - minX) * strip / STRIPS
        val end = minX + (maxX - minX) * (strip + 1) / STRIPS
        var count = 0
        for (x in start until end) {
            val i = row * width + x
            if (!surface[i] || maxOf(abs(blue[i]), abs(red[i]), abs(blue[i] - red[i])) > 69f) continue
            leftScratch[count] = blue[i]
            rightScratch[count++] = red[i]
        }
        if (count < maxOf(5, (end - start) / 5)) continue
        Arrays.sort(leftScratch, 0, count)
        Arrays.sort(rightScratch, 0, count)
        profiles[strip][0][row] = leftScratch[count / 2]
        profiles[strip][1][row] = rightScratch[count / 2]
    }
    val valid = BooleanArray(height) { row -> profiles.count { it[0][row].isFinite() } >= 3 }
    if (valid.count { it } < height / 3) return null
    val radius = maxOf(2, height / 75)
    val traces = profiles.map { sides -> sides.map { channel ->
        val weights = BooleanArray(height) { valid[it] && channel[it].isFinite() }
        if (weights.count { it } < height / 4) FloatArray(height) { Float.NaN }
        else residual(channel, weights, radius)
    } }
    val merged = Array(2) { channel ->
        FloatArray(height) { row ->
            val votes = traces.mapNotNull { it[channel][row].takeIf(Float::isFinite) }.sorted()
            if (votes.size >= 3) votes[votes.size / 2] else 0f
        }
    }
    var support = 0
    for (strip in traces) {
        if ((0..1).any { channel ->
                rms(merged[channel], valid) >= 2.4f &&
                    correlation(merged[channel], strip[channel], valid) > .72f
            }) support++
    }
    if (support < 3) return null
    val strongest = merged.maxBy { rms(it, valid) }
    if (strongest.max() < 2f || strongest.min() > -2f) return null
    return ColorRowCorrection(
        blue = FloatArray(height) { -merged[0][it].coerceIn(-43f, 43f) * .92f },
        red = FloatArray(height) { -merged[1][it].coerceIn(-37f, 37f) * .92f },
    )
}

internal fun AnalysisImage.lumaBands(acrossColumns: Boolean, requireTextureDiversity: Boolean): LumaCorrection? {
    var left = width
    var right = -1
    var top = height
    var bottom = -1
    for (i in allowed.indices) if (allowed[i] > .5f) {
        val x = i % width
        val y = i / width
        left = minOf(left, x)
        right = maxOf(right, x)
        top = minOf(top, y)
        bottom = maxOf(bottom, y)
    }
    if (right - left < 24 || bottom - top < 24) return null
    val rows = fitLuma(false, top..bottom, left..right, requireTextureDiversity)
    val columns = if (acrossColumns) fitLuma(true, left..right, top..bottom, requireTextureDiversity) else null
    return listOfNotNull(rows, columns).maxByOrNull { it.score }
}

/** Shared multiplicative mode fitted in log irradiance and re-estimated for this frame. */
private fun AnalysisImage.fitLuma(
    columns: Boolean, alongBounds: IntRange, acrossBounds: IntRange, requireTextureDiversity: Boolean,
): LumaCorrection? {
    val length = alongBounds.count()
    val across = acrossBounds.count()
    if (length < 28 || across < 24) return null
    val valid = BooleanArray(length) { true }
    val means = FloatArray(STRIPS)
    val traces = Array(STRIPS) { strip ->
        val trace = FloatArray(length)
        val good = BooleanArray(length)
        val from = acrossBounds.first + strip * across / STRIPS
        val to = acrossBounds.first + (strip + 1) * across / STRIPS
        for (line in 0 until length) {
            var sum = 0.0
            var count = 0
            for (x in from until to) {
                val along = alongBounds.first + line
                val index = if (columns) x * width + along else along * width + x
                val value = y[index]
                if (allowed[index] < .5f || value < 24f || value > 248f) continue
                sum += value
                count++
            }
            if (count >= maxOf(4, (to - from) / 4)) {
                trace[line] = ln(sum / count).toFloat()
                good[line] = true
            }
        }
        if (good.count { it } < length * .86f) return null
        means[strip] = trace.indices.filter { good[it] }.map { trace[it] }.average().toFloat()
        residual(trace, good, 0)
    }
    // In automatic mode an identical row texture across the whole scene is ambiguous.
    if (requireTextureDiversity && means.max() - means.min() < .09f) return null
    val combined = FloatArray(length) { line -> traces.map { it[line] }.sorted()[STRIPS / 2] }
    if (rms(combined, valid) < .019f) return null
    val maxLag = minOf(110, length / 4)
    val candidates = FloatArray(maxLag + 2)
    for (lag in 3..maxLag + 1) {
        var cross = 0f
        var a = 0f
        var b = 0f
        for (i in lag until length) {
            cross += combined[i] * combined[i - lag]
            a += combined[i] * combined[i]
            b += combined[i - lag] * combined[i - lag]
        }
        candidates[lag] = cross / sqrt(a * b).coerceAtLeast(1e-6f)
    }
    val peaks = (6..maxLag).filter { p ->
        candidates[p] >= .72f && candidates[p] >= candidates[p - 1] &&
            candidates[p] > candidates[p + 1] && candidates[p / 2] < -.16f
    }
    val best = peaks.maxOfOrNull { candidates[it] } ?: return null
    val period = peaks.first { candidates[it] >= best - .08f }
    val curvature = candidates[period - 1] - 2 * candidates[period] + candidates[period + 1]
    val shift = if (abs(curvature) < 1e-5f) 0f else
        (.5f * (candidates[period - 1] - candidates[period + 1]) / curvature).coerceIn(-.5f, .5f)
    val per = period + shift
    val omega = 2 * PI / per
    val c = FloatArray(length) { cos(omega * it).toFloat() }
    val s = FloatArray(length) { sin(omega * it).toFloat() }
    val ac = c.indices.sumOf { (combined[it] * c[it]).toDouble() } * 2 / length
    val asn = s.indices.sumOf { (combined[it] * s[it]).toDouble() } * 2 / length
    val estimated = FloatArray(length) { (ac * c[it] + asn * s[it]).toFloat() }
    if (correlation(combined, estimated, valid) < .72f ||
        traces.count { correlation(it, estimated, valid) >= .65f } < 4) return null
    val amplitude = rms(estimated, valid)
    if (amplitude < .018f) return null
    val gains = FloatArray(if (columns) width else height) { 1f }
    for (line in 0 until length) {
        gains[alongBounds.first + line] = exp(-estimated[line] * .88f).coerceIn(.68f, 1.45f)
    }
    return LumaCorrection(gains, columns, amplitude * candidates[period])
}

/** Weighted affine background fit followed by local smoothing of valid residuals. */
private fun residual(values: FloatArray, weights: BooleanArray, radius: Int): FloatArray {
    var n = 0
    var sx = 0.0
    var sy = 0.0
    var sxx = 0.0
    var sxy = 0.0
    for (i in values.indices) {
        if (!weights[i]) continue
        val x = i.toDouble()
        val y = values[i].toDouble()
        n++
        sx += x
        sy += y
        sxx += x * x
        sxy += x * y
    }
    val slope = (n * sxy - sx * sy) / (n * sxx - sx * sx).coerceAtLeast(1.0)
    val intercept = (sy - slope * sx) / n
    val deviations = FloatArray(values.size) { (values[it] - (intercept + slope * it)).toFloat() }
    if (radius == 0) return FloatArray(values.size) { if (weights[it]) deviations[it] else 0f }
    return FloatArray(values.size) { center ->
        var sum = 0f
        var count = 0
        for (i in maxOf(0, center - radius)..minOf(values.lastIndex, center + radius)) {
            if (!weights[i]) continue
            sum += deviations[i]
            count++
        }
        if (count >= radius) sum / count else Float.NaN
    }
}

private fun rms(x: FloatArray, valid: BooleanArray): Float {
    var sum = 0f
    var count = 0
    for (i in x.indices) if (valid[i] && x[i].isFinite()) {
        sum += x[i] * x[i]
        count++
    }
    return sqrt(sum / count.coerceAtLeast(1))
}

private fun correlation(x: FloatArray, y: FloatArray, valid: BooleanArray): Float {
    var cross = 0f
    var xx = 0f
    var yy = 0f
    for (i in x.indices) if (valid[i] && x[i].isFinite() && y[i].isFinite()) {
        cross += x[i] * y[i]
        xx += x[i] * x[i]
        yy += y[i] * y[i]
    }
    return cross / sqrt(xx * yy).coerceAtLeast(1e-5f)
}
