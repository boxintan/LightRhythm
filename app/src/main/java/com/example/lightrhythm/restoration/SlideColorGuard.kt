package com.example.lightrhythm.restoration

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Check the proposed correction against changes between the SAME background pixels
 * on adjacent scan lines. A coloured panel produces a step; a projected wave produces
 * many small, consistent changes. Pool before integrating to tolerate slanted slides.
 * Only run this on the selected preview map, after both axis and moire arbitration.
 */
internal class SlideColorEvidence(val inputs: FloatArray, val coverage: Float)

internal fun RestorationPlan.slideColorFeatures(): SlideColorEvidence? {
    val band = color ?: return null
    val decision = band.decision ?: return null
    val shape = band.features ?: return null
    val mask = colorWeight ?: return null
    if (decision.gain <= 0f) return null
    val lines = if (band.columns) image.width else image.height
    val across = if (band.columns) image.height else image.width
    val lineStride = if (band.columns) 1 else image.width
    val pixelStride = if (band.columns) image.width else 1
    val step = maxOf(1, across / 64)
    val valid = BooleanArray(lines)
    val blue = FloatArray(lines)
    val red = FloatArray(lines)
    val mapB = FloatArray(lines)
    val mapR = FloatArray(lines)
    var support = 0
    var edges = 0
    var samples = 0
    var path = 0f
    var b = 0f
    var r = 0f
    for (line in 1 until lines) {
        var count = 0
        var db = 0f
        var dr = 0f
        var mb = 0f
        var mr = 0f
        var i = line * lineStride
        val end = i + across * pixelStride
        while (i < end) {
            val prev = i - lineStride
            if (mask[i] > .5f && mask[prev] > .5f &&
                image.y[i] >= image.surfaceThreshold && image.y[prev] >= image.surfaceThreshold &&
                abs(image.y[i] - image.y[prev]) <= 10f) {
                val dx = image.blue[i] - image.blue[prev]
                val dy = image.red[i] - image.red[prev]
                samples++
                if (abs(dx) <= 9f && abs(dy) <= 9f) {
                    db += dx
                    dr += dy
                    mb -= band.blue[i]
                    mr -= band.red[i]
                    count++
                } else edges++
            }
            i += step * pixelStride
        }
        if (count < 5) continue
        db /= count
        dr /= count
        b += db
        r += dr
        path += sqrt(db * db + dr * dr)
        blue[line] = b
        red[line] = r
        mapB[line] = mb / count
        mapR[line] = mr / count
        valid[line] = true
        support++
    }
    // With a small or occluded screen the matched samples represent a biased
    // slice of the proposed map. Fade back to the original preview decision.
    if (support < maxOf(16, lines / 3)) return null
    val coverage = samples.toFloat() / ((lines - 1) * ((across + step - 1) / step))
    if (coverage <= .32f) return null
    // Remove the same lighting ramp as the correction map, not the panel transitions.
    val waveB = residual(blue, valid, 0)
    val waveR = residual(red, valid, 0)
    var dot = 0f
    var wavePower = 0f
    var mapPower = 0f
    for (i in valid.indices) {
        if (!valid[i]) continue
        dot += waveB[i] * mapB[i] + waveR[i] * mapR[i]
        wavePower += waveB[i] * waveB[i] + waveR[i] * waveR[i]
        mapPower += mapB[i] * mapB[i] + mapR[i] * mapR[i]
    }
    if (mapPower < 1f) return null
    return SlideColorEvidence(floatArrayOf(
        dot / mapPower, dot / sqrt(mapPower * wavePower + 1f),
        sqrt(wavePower / mapPower), sqrt(wavePower / support),
        sqrt(b * b + r * r) / maxOf(path, .01f), path / support,
        edges.toFloat() / samples, decision.probability, decision.gain,
        shape[BAND_JUMP_RATIO], shape[7], shape[8], shape[10], shape[11],
    ), coverage)
}

/** Attenuate only. Neither axis selection nor the A map may depend on this second pass. */
internal fun RestorationPlan.guardedBandDecision(): BandDecision? {
    val original = color?.decision ?: return null
    val evidence = slideColorFeatures() ?: return original
    val attenuation = 1f - slideColorMultiplier(evidence.inputs)
    val keep = 1f - ramp(evidence.coverage, .32f, .55f) * attenuation
    return if (keep == 1f) original else original.copy(gain = original.gain * keep)
}

internal fun slideColorMultiplier(features: FloatArray?): Float {
    val weights = SlideGuardWeights
    if (features == null || features.size != weights.mean.size || features.any { !it.isFinite() }) return 1f
    val x = FloatArray(features.size) { i ->
        ((features[i] - weights.mean[i]) / weights.std[i]).coerceIn(-5f, 5f)
    }
    var logit = weights.b2[0]
    for (unit in weights.b1.indices) {
        var sum = weights.b1[unit]
        for (i in x.indices) sum += x[i] * weights.w1[unit * x.size + i]
        logit += kotlin.math.tanh(sum) * weights.w2[unit]
    }
    if (!logit.isFinite()) return 1f
    return ramp(1f / (1f + kotlin.math.exp(-logit)), .06f, .92f)
}
