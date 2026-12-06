package com.example.lightrhythm.restoration

import java.util.Arrays
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

internal data class ColorBandCorrection(val blue: FloatArray, val red: FloatArray, val luma: FloatArray?)
internal data class LumaCorrection(val gains: FloatArray, val columns: Boolean, val score: Float)

private const val STRIPS = 5

/** Nonperiodic, dominant-surface row model inspired by Flicker Suppressor (Apache-2.0). */
internal fun AnalysisImage.colorBands(surface: BooleanArray): ColorBandCorrection? {
    if (surface.count { it } < y.size / 8) return null
    val minX = (0 until width).firstOrNull { x -> (0 until height).count { surface[it * width + x] } >= height / 8 }
        ?: return null
    val maxX = (minX until width).last { x -> (0 until height).count { surface[it * width + x] } >= height / 8 } + 1
    val profiles = Array(STRIPS) { Array(3) { FloatArray(height) { Float.NaN } } }
    val leftScratch = FloatArray(width)
    val rightScratch = FloatArray(width)
    val luminanceScratch = FloatArray(width)
    for (row in 0 until height) for (strip in 0 until STRIPS) {
        val start = minX + (maxX - minX) * strip / STRIPS
        val end = minX + (maxX - minX) * (strip + 1) / STRIPS
        var count = 0
        for (x in start until end) {
            val i = row * width + x
            if (!surface[i] || maxOf(abs(blue[i]), abs(red[i]), abs(blue[i] - red[i])) > 69f) continue
            luminanceScratch[count++] = y[i]
        }
        if (count < maxOf(5, (end - start) / 5)) continue
        Arrays.sort(luminanceScratch, 0, count)
        // Favor the brighter background over text, table fill and dark foreground occluders.
        val floor = luminanceScratch[count * 3 / 5] - 6f
        profiles[strip][2][row] = luminanceScratch[count * 3 / 4]
        count = 0
        for (x in start until end) {
            val i = row * width + x
            if (!surface[i] || y[i] < floor ||
                maxOf(abs(blue[i]), abs(red[i]), abs(blue[i] - red[i])) > 69f) continue
            leftScratch[count] = blue[i]
            rightScratch[count++] = red[i]
        }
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
    val merged = Array(3) { channel ->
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
    val strongestChannel = if (rms(merged[0], valid) >= rms(merged[1], valid)) 0 else 1
    val strongest = merged[strongestChannel]
    if (strongest.max() < 2f || strongest.min() > -2f) return null
    val stripWidth = (maxX - minX).toFloat() / STRIPS
    val positions = FloatArray(width) { ((it + .5f - minX) / stripWidth - .5f).coerceIn(0f, STRIPS - 1f) }
    fun correctionPlane(channel: Int, limit: Float): FloatArray {
        val common = merged[channel]
        val local = traces.map { it[channel] }
        val trusted = local.map { ramp(correlation(common, it, valid), .68f, .90f) }
        val values = FloatArray(width * height)
        val nodes = FloatArray(STRIPS)
        for (row in 0 until height) {
            if (!valid[row]) continue
            val base = common[row]
            val localLimit = 1.2f + .72f * abs(base)
            for (strip in nodes.indices) {
                val estimate = local[strip][row]
                val delta = if (estimate.isFinite()) (estimate - base).coerceIn(-localLimit, localLimit) else 0f
                nodes[strip] = -(base + .85f * trusted[strip] * delta).coerceIn(-limit, limit) * .92f
            }
            for (x in 0 until width) {
                val position = positions[x]
                val left = floor(position).toInt()
                val next = minOf(left + 1, STRIPS - 1)
                values[row * width + x] = nodes[left] + (nodes[next] - nodes[left]) * (position - left)
            }
        }
        return values
    }
    // Confirm any brightness correction against the same color wave in several strips.
    val lumaCorrelation = correlation(strongest, merged[2], valid)
    val sign = if (lumaCorrelation > 0f) 1f else -1f
    val luma = if (abs(lumaCorrelation) > .58f && traces.count { strip ->
            sign * correlation(strip[strongestChannel], strip[2], valid) > .48f
        } >= 4) {
        val amount = (lumaCorrelation * rms(merged[2], valid) / rms(strongest, valid)).coerceIn(-.6f, .6f)
        FloatArray(height) { -(strongest[it] * amount).coerceIn(-10f, 10f) * .82f }
    } else null
    return ColorBandCorrection(correctionPlane(0, 43f), correctionPlane(1, 37f), luma)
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
    val estimated = fitHarmonic(combined, omega)
    for (harmonic in 2..3) {
        if (per / harmonic < 4) break
        val remainder = FloatArray(length) { combined[it] - estimated[it] }
        val component = fitHarmonic(remainder, omega * harmonic)
        if (rms(component, valid) < .008f || rms(component, valid) > rms(estimated, valid) * .6f) continue
        val supportingStrips = traces.count { trace ->
            val residual = FloatArray(length) { trace[it] - estimated[it] }
            correlation(residual, component, valid) > .48f
        }
        if (supportingStrips >= 4) for (i in estimated.indices) estimated[i] += component[i]
    }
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

/** Fit a complete sine/cosine pair even when the crop ends partway through a cycle. */
private fun fitHarmonic(signal: FloatArray, angularFrequency: Double): FloatArray {
    val cosine = FloatArray(signal.size) { cos(angularFrequency * it).toFloat() }
    val sine = FloatArray(signal.size) { sin(angularFrequency * it).toFloat() }
    var cc = 0.0
    var ss = 0.0
    var cs = 0.0
    var yc = 0.0
    var ys = 0.0
    for (i in signal.indices) {
        val c = cosine[i].toDouble()
        val s = sine[i].toDouble()
        cc += c * c
        ss += s * s
        cs += c * s
        yc += signal[i] * c
        ys += signal[i] * s
    }
    val determinant = (cc * ss - cs * cs).coerceAtLeast(1e-6)
    val a = (yc * ss - ys * cs) / determinant
    val b = (ys * cc - yc * cs) / determinant
    return FloatArray(signal.size) { (a * cosine[it] + b * sine[it]).toFloat() }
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
