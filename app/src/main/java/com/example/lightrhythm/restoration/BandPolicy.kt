package com.example.lightrhythm.restoration

import kotlin.math.exp
import kotlin.math.tanh

internal data class BandDecision(val probability: Float, val gain: Float, val columns: Boolean)

/** Tiny supervised candidate classifier + conditional gain regressor. A null result
 * means keep the existing correction, never blank or reuse a previous frame. */
internal object BandPolicy {
    const val MAX_GAIN = 1.18f

    private fun dense(x: FloatArray, weights: FloatArray, bias: FloatArray): FloatArray {
        return FloatArray(bias.size) { i ->
            var value = bias[i]
            val offset = i * x.size
            for (j in x.indices) value += weights[offset + j] * x[j]
            value
        }
    }

    private fun FloatArray.activate(): FloatArray {
        for (i in indices) this[i] = tanh(this[i])
        return this
    }

    fun predict(features: FloatArray?, columns: Boolean): BandDecision? {
        if (features == null || features.size != BandWeights.mean.size || features.any { !it.isFinite() }) return null
        val x = FloatArray(features.size) { i ->
            ((features[i] - BandWeights.mean[i]) / BandWeights.std[i]).coerceIn(-4f, 4f)
        }
        val first = dense(x, BandWeights.w1, BandWeights.b1).activate()
        val second = dense(first, BandWeights.w2, BandWeights.b2).activate()
        val logits = dense(second, BandWeights.w3, BandWeights.b3)
        if (logits.any { !it.isFinite() }) return null
        val probability = 1f / (1f + exp(-logits[0]))
        val extra = (MAX_GAIN - 1f) / (1f + exp(-logits[1]))
        // Around an undecided prediction (0.45–0.55) preserve the old correction.
        val gain = ramp(probability, .03f, .45f) + ramp(probability, .55f, .90f) * extra
        return BandDecision(probability, gain.coerceIn(0f, MAX_GAIN), columns)
    }
}

/** Worker-thread only. Smooth the scalar, never the spatial map or camera pixels.
 * Reset immediately at a mode/axis change, a scene discontinuity, or a missing frame. */
internal class BandGainHistory {
    private var previous: BandDecision? = null
    private var lastTime = 0L
    private var lastStream = -1L
    private var lastRevision = -1L

    fun update(current: BandDecision?, timestamp: Long, stream: Long, revision: Long): Float {
        val prior = previous
        val elapsed = timestamp - lastTime
        val value = if (current != null && prior != null && current.columns == prior.columns &&
            stream == lastStream && revision == lastRevision && elapsed in 1..120_000_000L &&
            kotlin.math.abs(current.gain - prior.gain) < .35f) {
            val carry = exp(-elapsed.toFloat() / 65_000_000f)
            current.copy(gain = current.gain + carry * (prior.gain - current.gain))
        } else current
        lastStream = stream
        lastRevision = revision
        lastTime = timestamp
        previous = value
        return value?.gain ?: 1f
    }
}
