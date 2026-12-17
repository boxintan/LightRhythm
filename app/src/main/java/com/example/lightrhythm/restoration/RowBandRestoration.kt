package com.example.lightrhythm.restoration

import java.util.Arrays
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

internal data class ColorBandCorrection(
    val blue: FloatArray, val red: FloatArray, val luma: FloatArray?, val columns: Boolean,
    val features: FloatArray? = null,
    val decision: BandDecision? = null,
)
internal data class LumaCorrection(val gains: FloatArray, val columns: Boolean, val score: Float)

private const val STRIPS = 5
private const val CHROMA_LIMIT = 69f
internal const val MIN_BAND_CONFIDENCE = .55f
private const val MIN_CHROMA_RMS = 2.4f
private const val MIN_SMOOTH_CONFIDENCE = .10f
internal const val STRONG_BAND_CONFIDENCE = .90f

// Keep only the short profiles until the axis is settled. A rejected axis must
// not allocate two full-size correction planes on the camera worker.
private class BandCandidate(
    val confidence: Float,
    val drift: Float = 0f,
    val smoothReversal: Boolean = false,
    val needsConfirmation: Boolean = false,
    val build: () -> ColorBandCorrection,
)

/** A slide header can pass the row filter before a perpendicular band is even tested.
 * Check the second axis before running the direction-sensitive moire test. */
internal fun AnalysisImage.previewBands(surface: BooleanArray): ColorBandCorrection? {
    val rows = bandCandidate(surface, columns = false, recover = true)
    val weakRows = rows != null && rows.confidence < MIN_BAND_CONFIDENCE
    val cols = if (rows == null || weakRows) bandCandidate(surface, columns = true, recover = true) else null
    if (cols != null && !cols.needsConfirmation &&
        (rows == null || cols.confidence >= STRONG_BAND_CONFIDENCE)) {
        // A hard fill boundary can dominate the column medians but yield
        // almost no gain. Keep the original unless matched pixels agree strongly.
        if (cols.confidence < MIN_SMOOTH_CONFIDENCE) {
            val matched = bandCandidate(surface, columns = true, recover = true, paired = true)
            if (matched != null && matched.smoothReversal &&
                matched.confidence >= STRONG_BAND_CONFIDENCE) return matched.build()
        }
        return cols.build()
    }
    // A header can score highly on medians but vanish on matched pairs.
    // Keep an active row map if the same evidence supports it on both axes.
    val alternate = bandCandidate(surface, columns = true, recover = true, paired = true)
    val activeRows = rows != null && rows.confidence >= .45f
    // A weak wave can lose to a section boundary on raw medians. Only revisit
    // inactive rows if the column signal reverses smoothly between matched pixels.
    if (!activeRows && alternate != null && alternate.smoothReversal &&
        alternate.confidence > maxOf(MIN_SMOOTH_CONFIDENCE, rows?.confidence ?: 0f)) return alternate.build()
    val minimum = if (rows != null && !activeRows) MIN_BAND_CONFIDENCE else STRONG_BAND_CONFIDENCE
    if (alternate != null && alternate.confidence >= minimum) {
        if (!activeRows || alternate.drift < .30f) return alternate.build()
        val matched = bandCandidate(surface, columns = false, recover = true, paired = true)
        // A smooth slide gradient can produce a row profile even when matching
        // adjacent pixels rejects it. Only a strong paired column can win here.
        if (matched == null || (rows.confidence < STRONG_BAND_CONFIDENCE &&
                matched.confidence < MIN_BAND_CONFIDENCE)) return alternate.build()
    }
    // The median profile can contain real panel boundaries. Only use its
    // edge-free trace if matched pixels independently show a smooth reversal.
    if (rows == null && cols?.needsConfirmation == true && alternate?.smoothReversal == true) return cols.build()
    if (weakRows) {
        val matched = bandCandidate(surface, columns = false, recover = true, paired = true)
        if (matched != null && matched.smoothReversal &&
            matched.confidence >= STRONG_BAND_CONFIDENCE) return matched.build()
    }
    return rows?.build?.invoke()
}

/** Recheck a disputed map only if the fringe train was fragmented. */
internal fun AnalysisImage.confirmPreviewBand(
    surface: BooleanArray, current: ColorBandCorrection,
): ColorBandCorrection? {
    val matched = bandCandidate(surface, current.columns, recover = true, paired = true) ?: return null
    val score = current.decision?.probability ?: return null
    if (score >= MIN_BAND_CONFIDENCE && matched.confidence >= MIN_BAND_CONFIDENCE) return current
    return if (matched.confidence >= STRONG_BAND_CONFIDENCE ||
        (matched.smoothReversal && matched.confidence > MIN_SMOOTH_CONFIDENCE)) matched.build() else null
}

internal fun AnalysisImage.colorBands(
    surface: BooleanArray, columns: Boolean, collectFeatures: Boolean = false, vivid: Boolean = false,
): ColorBandCorrection? = bandCandidate(surface, columns, collectFeatures, vivid)?.build?.invoke()

/** Nonperiodic, dominant-surface band model inspired by Flicker Suppressor (Apache-2.0). */
private fun AnalysisImage.bandCandidate(
    surface: BooleanArray, columns: Boolean, collectFeatures: Boolean = false, vivid: Boolean = false,
    recover: Boolean = false,
    paired: Boolean = false,
): BandCandidate? {
    if (surface.count { it } < y.size / 8) return null
    val alongCount = if (columns) width else height
    val acrossCount = if (columns) height else width
    val alongStride = if (columns) 1 else width
    val acrossStride = if (columns) width else 1
    val supported = IntArray(acrossCount)
    for (line in 0 until alongCount) for (across in 0 until acrossCount) {
        if (surface[line * alongStride + across * acrossStride]) supported[across]++
    }
    val minAcross = supported.indexOfFirst { it >= alongCount / 8 }
    if (minAcross < 0) return null
    val maxAcross = supported.indexOfLast { it >= alongCount / 8 } + 1
    val profiles = Array(STRIPS) { Array(3) { FloatArray(alongCount) { Float.NaN } } }
    val boundaries = IntArray(STRIPS + 1) { minAcross + (maxAcross - minAcross) * it / STRIPS }
    var drift = 0f
    if (paired) {
        drift = pairedDrift(surface, profiles, boundaries, alongStride, acrossStride)
        if (drift >= 1f) return null
    } else {
        val chromaLimit = if (vivid) 175f else CHROMA_LIMIT
        val blueScratch = FloatArray(acrossCount)
        val redScratch = FloatArray(acrossCount)
        val luminanceScratch = FloatArray(acrossCount)
        val acceptedPixels = IntArray(acrossCount)
        for (line in 0 until alongCount) for (strip in 0 until STRIPS) {
            val start = boundaries[strip]
            val end = boundaries[strip + 1]
            var count = 0
            for (across in start until end) {
                val i = line * alongStride + across * acrossStride
                if (!surface[i] || maxOf(abs(blue[i]), abs(red[i]), abs(blue[i] - red[i])) > chromaLimit) continue
                acceptedPixels[count] = i
                luminanceScratch[count++] = y[i]
            }
            if (count < maxOf(5, (end - start) / 5)) continue
            Arrays.sort(luminanceScratch, 0, count)
            // Favor the brighter background over text, table fill and dark foreground occluders.
            val floor = luminanceScratch[count * 3 / 5] - 6f
            profiles[strip][2][line] = luminanceScratch[count * 3 / 4]
            var brightCount = 0
            for (sample in 0 until count) {
                val i = acceptedPixels[sample]
                if (y[i] < floor) continue
                blueScratch[brightCount] = blue[i]
                redScratch[brightCount++] = red[i]
            }
            Arrays.sort(blueScratch, 0, brightCount)
            Arrays.sort(redScratch, 0, brightCount)
            profiles[strip][0][line] = blueScratch[brightCount / 2]
            profiles[strip][1][line] = redScratch[brightCount / 2]
        }
    }
    val valid = BooleanArray(alongCount) { line -> profiles.count { it[0][line].isFinite() } >= 3 }
    if (valid.count { it } < alongCount / 3) return null
    val radius = maxOf(2, alongCount / 75)
    val traces = profiles.map { sides -> sides.map { channel ->
        val weights = BooleanArray(alongCount) { valid[it] && channel[it].isFinite() }
        if (weights.count { it } < alongCount / 4) FloatArray(alongCount) { Float.NaN }
        else residual(channel, weights, radius)
    } }
    val votes = FloatArray(STRIPS)
    fun consensus(strips: List<FloatArray>, line: Int, required: Int, missing: Float): Float {
        var count = 0
        for (strip in strips) {
            val value = strip[line]
            if (value.isFinite()) votes[count++] = value
        }
        if (count < required) return missing
        Arrays.sort(votes, 0, count)
        return votes[count / 2]
    }
    val merged = Array(3) { channel ->
        val strips = traces.map { it[channel] }
        FloatArray(alongCount) { line -> consensus(strips, line, 3, 0f) }
    }
    val amplitudes = FloatArray(2) { rms(merged[it], valid) }
    val weak = maxOf(amplitudes[0], amplitudes[1]) < MIN_CHROMA_RMS
    if (weak && !recover) return null
    val minAmplitude = if (weak) 1.5f else MIN_CHROMA_RMS
    var support = 0
    for (strip in traces) {
        if ((0..1).any { channel ->
                amplitudes[channel] >= minAmplitude &&
                    correlation(merged[channel], strip[channel], valid) > .72f
            }) support++
    }
    // The alternate axis needs another strip of agreement before it can modify the preview.
    val requiredSupport = when {
        weak -> STRIPS
        columns || vivid -> 4
        else -> 3
    }
    if (support < requiredSupport) return null
    if (vivid && maxOf(amplitudes[0], amplitudes[1]) < 25f) return null
    val strongestChannel = if (amplitudes[0] >= amplitudes[1]) 0 else 1
    val strongest = merged[strongestChannel]
    if (strongest.max() < 2f || strongest.min() > -2f) return null
    var abrupt = false
    if (columns && !paired) {
        // Check the unsmoothed profile so a real column boundary cannot become a soft wave in the fit.
        val rawStrips = profiles.map { it[strongestChannel] }
        val raw = FloatArray(alongCount) { line -> consensus(rawStrips, line, 4, Float.NaN) }
        val abruptThreshold = maxOf(4f, .55f * amplitudes[strongestChannel])
        var variation = 0f
        var abruptVariation = 0f
        for (i in 1 until raw.size) {
            val step = abs(raw[i] - raw[i - 1])
            if (!step.isFinite()) continue
            variation += step
            if (step >= abruptThreshold) abruptVariation += step
        }
        if (variation <= 0f) return null
        abrupt = abruptVariation > .38f * variation
        if (abrupt && !recover) return null
    }
    val features = if (collectFeatures || recover) bandFeatures(profiles, valid, merged) else null
    val decision = if (recover) BandPolicy.predict(features, columns) else null
    val confidence = decision?.probability ?: 0f
    // A wide band cut off at one end can have a large net drift. Check for
    // an actual turning point before detrending, not just a curved residual.
    val highDrift = paired && drift >= .50f
    if (highDrift && confidence < STRONG_BAND_CONFIDENCE) return null
    if (highDrift || (weak && confidence < STRONG_BAND_CONFIDENCE)) {
        if (confidence <= MIN_SMOOTH_CONFIDENCE || features == null || features[BAND_JUMP_RATIO] >= .5f ||
            !sharedTurn(profiles, strongestChannel, amplitudes[strongestChannel])) return null
    }
    // A faint wave must be smooth even before filtering. A single table edge
    // bigger than the entire RMS excursion is not sufficient evidence.
    if (weak && (features == null || features[BAND_JUMP_RATIO] > 1f)) return null
    if (abrupt) {
        if (confidence < MIN_BAND_CONFIDENCE) return null
        val b = continuousTrace(profiles, 0, valid, radius)
        val r = continuousTrace(profiles, 1, valid, radius)
        if (maxOf(rms(b, valid), rms(r, valid)) < MIN_CHROMA_RMS) return null
        // Section colours are unreliable locally. Apply only the shared column
        // signal, without reintroducing strip deltas or inferring brightness.
        return BandCandidate(confidence, needsConfirmation = confidence < STRONG_BAND_CONFIDENCE) {
            fun plane(wave: FloatArray, limit: Float) = FloatArray(y.size) { i ->
                -wave[i % width].coerceIn(-limit, limit) * .92f
            }
            ColorBandCorrection(plane(b, 43f), plane(r, 37f), null, true, features, decision)
        }
    }
    // Most motion must cancel over the scan. Limit both the single biggest
    // transition and the typical step so a series of cell edges cannot win.
    // A partially visible wave can have unequal endpoints. For moderate
    // drift require agreement on a turn before detrending as well.
    val smoothReversal = paired && features != null && features[BAND_JUMP_RATIO] < .5f &&
        features[BAND_SHARP_FRACTION] == 0f && features[BAND_ROUGHNESS] < .15f &&
        (drift < .30f || (drift < .50f && confidence >= MIN_BAND_CONFIDENCE &&
            sharedTurn(profiles, strongestChannel, amplitudes[strongestChannel])))
    return BandCandidate(confidence, drift, smoothReversal) {
        val stripWidth = (maxAcross - minAcross).toFloat() / STRIPS
        val positions = FloatArray(acrossCount) { ((it + .5f - minAcross) / stripWidth - .5f).coerceIn(0f, STRIPS - 1f) }
        val leftNodes = IntArray(acrossCount) { positions[it].toInt() }
        val rightNodes = IntArray(acrossCount) { minOf(leftNodes[it] + 1, STRIPS - 1) }
        val fractions = FloatArray(acrossCount) { positions[it] - leftNodes[it] }
        fun correctionPlane(channel: Int, limit: Float): FloatArray {
            val common = merged[channel]
            val local = traces.map { it[channel] }
            val trusted = local.map { ramp(correlation(common, it, valid), .68f, .90f) }
            val values = FloatArray(width * height)
            val nodes = FloatArray(STRIPS)
            for (line in 0 until alongCount) {
                if (!valid[line]) continue
                val base = common[line]
                val localLimit = 1.2f + .72f * abs(base)
                for (strip in nodes.indices) {
                    val estimate = local[strip][line]
                    val delta = if (estimate.isFinite()) (estimate - base).coerceIn(-localLimit, localLimit) else 0f
                    nodes[strip] = -(base + .85f * trusted[strip] * delta).coerceIn(-limit, limit) * .92f
                }
                for (across in 0 until acrossCount) {
                    val left = nodes[leftNodes[across]]
                    val right = nodes[rightNodes[across]]
                    values[line * alongStride + across * acrossStride] = left + (right - left) * fractions[across]
                }
            }
            return values
        }
        // Confirm any brightness correction against the same color wave in several strips.
        val lumaCorrelation = correlation(strongest, merged[2], valid)
        val sign = if (lumaCorrelation > 0f) 1f else -1f
        val luma = if (!paired && abs(lumaCorrelation) > .58f && traces.count { strip ->
                sign * correlation(strip[strongestChannel], strip[2], valid) > .48f
            } >= 4) {
            val amount = (lumaCorrelation * rms(merged[2], valid) / rms(strongest, valid)).coerceIn(-.6f, .6f)
            FloatArray(alongCount) { -(strongest[it] * amount).coerceIn(-10f, 10f) * .82f }
        } else null
        ColorBandCorrection(correctionPlane(0, 43f), correctionPlane(1, 37f), luma, columns, features, decision)
    }
}

/** Adjacent medians can sample different cells of a table. Instead difference
 * pixels on the same scan line before pooling. Integrate each strip separately
 * so the usual cross-strip votes and trained policy can still veto the result. */
private fun AnalysisImage.pairedDrift(
    surface: BooleanArray, profiles: Array<Array<FloatArray>>, boundaries: IntArray,
    alongStride: Int, acrossStride: Int,
): Float {
    val size = profiles[0][0].size
    val blueStep = FloatArray(size)
    val redStep = FloatArray(size)
    val support = IntArray(size)
    for (strip in profiles.indices) {
        val start = boundaries[strip]
        val end = boundaries[strip + 1]
        val profile = profiles[strip]
        var b = 0f
        var r = 0f
        var light = 0f
        for (x in 1 until size) {
            var db = 0f
            var dr = 0f
            var dy = 0f
            var count = 0
            for (across in start until end) {
                val i = across * acrossStride + x * alongStride
                val prior = i - alongStride
                if (!surface[i] || !surface[prior]) continue
                val yStep = y[i] - y[prior]
                val bStep = blue[i] - blue[prior]
                val rStep = red[i] - red[prior]
                // Reject text edges and abrupt cell boundaries before accumulation.
                if (abs(yStep) > 10f || abs(bStep) > 9f || abs(rStep) > 9f) continue
                if (maxOf(abs(blue[i]), abs(red[i]), abs(blue[i] - red[i])) > CHROMA_LIMIT) continue
                db += bStep
                dr += rStep
                dy += yStep
                count++
            }
            if (count < maxOf(5, (end - start) / 4)) continue
            db /= count
            dr /= count
            b += db
            r += dr
            light += dy / count
            profile[0][x] = b
            profile[1][x] = r
            profile[2][x] = light
            blueStep[x] += db
            redStep[x] += dr
            support[x]++
        }
    }
    // Pool neighbouring steps to reduce quantization noise. A monotone tint
    // has little cancellation between net displacement and total path length.
    val span = maxOf(3, size / 25)
    var b = 0f
    var r = 0f
    var netB = 0f
    var netR = 0f
    var length = 0f
    for (i in 1 until size) {
        if (support[i] >= 3) {
            blueStep[i] /= support[i].toFloat()
            redStep[i] /= support[i].toFloat()
        } else {
            blueStep[i] = 0f
            redStep[i] = 0f
        }
        b += blueStep[i]
        r += redStep[i]
        if (i >= span) {
            b -= blueStep[i - span]
            r -= redStep[i - span]
        }
        netB += b
        netR += r
        length += sqrt(b * b + r * r)
    }
    return if (length > .75f * size) sqrt(netB * netB + netR * netR) / length else 1f
}

/** At least four strips must turn back in the same direction, beyond noise
 * and both endpoints. Ignore strip positions without enough surface samples. */
private fun sharedTurn(profiles: Array<Array<FloatArray>>, channel: Int, amplitude: Float): Boolean {
    val bins = 10
    val margin = maxOf(1.5f, .5f * amplitude)
    val votes = IntArray(bins)
    val means = FloatArray(bins)
    for (strip in profiles) {
        val raw = strip[channel]
        val start = raw.indexOfFirst { it.isFinite() }
        val length = raw.indexOfLast { it.isFinite() } + 1 - start
        if (start < 0 || length < bins * 3) continue
        for (bin in means.indices) {
            val first = start + length * bin / bins
            val end = start + length * (bin + 1) / bins
            var sum = 0f
            var n = 0
            for (i in first until end) if (raw[i].isFinite()) {
                sum += raw[i]
                n++
            }
            means[bin] = if (2 * n >= end - first) sum / n else Float.NaN
        }
        val upper = maxOf(means.first(), means.last()) + margin
        val lower = minOf(means.first(), means.last()) - margin
        for (bin in 1 until bins - 1) {
            if (means[bin] > upper) votes[bin]++
            if (means[bin] < lower) votes[bin]--
            if (abs(votes[bin]) >= 4) return true
        }
    }
    return false
}

/** Integrating the median in-strip difference avoids accumulating a slide's
 * abrupt fill changes. Missing samples carry no correction, including isolated
 * points with too little neighbourhood support for the smoothing window. */
private fun continuousTrace(
    profiles: Array<Array<FloatArray>>, channel: Int, valid: BooleanArray, radius: Int,
): FloatArray {
    val trace = FloatArray(valid.size)
    val votes = FloatArray(STRIPS)
    for (i in 1 until trace.size) {
        var count = 0
        for (strip in profiles) {
            val delta = strip[channel][i] - strip[channel][i - 1]
            if (abs(delta) <= 8f) votes[count++] = delta
        }
        Arrays.sort(votes, 0, count)
        trace[i] = trace[i - 1] + if (count >= 3) votes[count / 2] else 0f
    }
    val wave = residual(trace, valid, radius)
    for (i in wave.indices) if (!valid[i] || !wave[i].isFinite()) wave[i] = 0f
    return wave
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
internal fun residual(values: FloatArray, weights: BooleanArray, radius: Int): FloatArray {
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
