package com.example.lightrhythm.restoration

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.tanh

internal data class BandDecision(val probability: Float, val gain: Float, val columns: Boolean)

/** Tiny supervised candidate classifier + conditional gain regressor. A null result
 * means keep the existing correction, never blank or reuse a previous frame. */
internal object BandPolicy {
    private const val MIN_REGRESSED_GAIN = .80f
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

    private fun logits(
        features: FloatArray?, mean: FloatArray, std: FloatArray,
        w1: FloatArray, b1: FloatArray, w2: FloatArray, b2: FloatArray, w3: FloatArray, b3: FloatArray,
    ): FloatArray? {
        if (features == null || features.size != mean.size || features.any { !it.isFinite() }) return null
        val x = FloatArray(features.size) { i ->
            ((features[i] - mean[i]) / std[i]).coerceIn(-4f, 4f)
        }
        val first = dense(x, w1, b1).activate()
        val second = dense(first, w2, b2).activate()
        return dense(second, w3, b3).takeIf { output -> output.all { it.isFinite() } }
    }

    // Only the moving saturated row tracker calls this head. Its score is checked
    // before recording motion so a rejected frame always breaks the evidence chain.
    fun predictVivid(features: FloatArray?): BandDecision? {
        val logits = with(VividBandWeights) { logits(features, mean, std, w1, b1, w2, b2, w3, b3) } ?: return null
        val probability = 1f / (1f + exp(-logits[0]))
        val extra = (MAX_GAIN - 1f) / (1f + exp(-logits[1]))
        val gain = ramp(probability, .03f, .45f) + ramp(probability, .55f, .90f) * extra
        return BandDecision(probability, gain.coerceIn(0f, MAX_GAIN), columns = false)
    }

    fun predict(features: FloatArray?, columns: Boolean): BandDecision? {
        val logits = with(BandWeights) { logits(features, mean, std, w1, b1, w2, b2, w3, b3) } ?: return null
        val probability = 1f / (1f + exp(-logits[0]))
        // A real band can overlap a tinted header. Confidence alone does not mean
        // we should boost it. Ease in either direction away from the baseline.
        val target = MIN_REGRESSED_GAIN + (MAX_GAIN - MIN_REGRESSED_GAIN) / (1f + exp(-logits[1]))
        val delta = target - 1f
        val adjustment = delta * ramp(abs(delta), .03f, .12f)
        val gain = ramp(probability, .03f, .45f) + ramp(probability, .55f, .90f) * adjustment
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
    private var lastExposureRevision = -1L

    fun update(
        current: BandDecision?, timestamp: Long, stream: Long, revision: Long, exposureRevision: Long,
    ): Float {
        val prior = previous
        val elapsed = timestamp - lastTime
        val value = if (current != null && prior != null && current.columns == prior.columns &&
            stream == lastStream && revision == lastRevision && exposureRevision == lastExposureRevision &&
            elapsed in 1..120_000_000L && abs(current.gain - prior.gain) < .35f) {
            val carry = exp(-elapsed.toFloat() / 65_000_000f)
            current.copy(gain = current.gain + carry * (prior.gain - current.gain))
        } else current
        lastStream = stream
        lastRevision = revision
        lastExposureRevision = exposureRevision
        lastTime = timestamp
        previous = value
        return value?.gain ?: 1f
    }
}
