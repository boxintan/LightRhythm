package com.example.lightrhythm.camera

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal class CurtainFrameInput(
    val id: Long,
    val timestampNanos: Long,
    val geometry: FrameGeometry,
    val region: CurtainRegion,
    /** Copies an unrotated, cropped sensor row into the supplied array. */
    val readRow: (Int, IntArray) -> Unit,
)

internal data class CurtainEvidence(
    val periodRows: Double,
    val amplitude: Double,
    val explainedFraction: Double,
    val supportingStrips: Int,
    val sceneChange: Double,
)

/** The return value is intensity, in 0..1. It is not a probability. */
internal fun interface CurtainStrengthPolicy {
    fun strength(evidence: CurtainEvidence): Float
}

internal class FallbackCurtainStrength(private val model: CurtainStrengthPolicy? = null) : CurtainStrengthPolicy {
    override fun strength(evidence: CurtainEvidence): Float {
        val suggestion = model?.let { runCatching { it.strength(evidence) }.getOrNull() }
        return suggestion?.takeIf { it in 0f..1f }
            ?: (.45 + .35 * evidence.explainedFraction).coerceIn(.45, .8).toFloat()
    }
}

internal data class CurtainCorrection(val frameId: Long, val rgbGains: FloatArray, val strength: Float)

internal data class CurtainAnalysis(val message: String, val correction: CurtainCorrection? = null)

internal interface CurtainBandingEngine {
    fun reset()
    fun analyze(frame: CurtainFrameInput, still: Boolean = false): CurtainAnalysis
}

/**
 * Reference adapter for team integration. It fits only chroma in the selected projection area.
 * A live correction also needs a moving phase in a stable scene. A still gets a fresh fit.
 * Use one engine instance per analysis thread.
 */
internal class ProjectionBandingEngine(
    private val strengthPolicy: CurtainStrengthPolicy = FallbackCurtainStrength(),
) : CurtainBandingEngine {
    private val history = ArrayDeque<PhaseSample>()
    private var previousSignature: DoubleArray? = null
    private var periodHint: Int? = null
    private var previousStrength: Float? = null

    override fun reset() {
        history.clear()
        previousSignature = null
        periodHint = null
        previousStrength = null
    }

    override fun analyze(frame: CurtainFrameInput, still: Boolean): CurtainAnalysis {
        val profiles = buildProfiles(frame)
        val change = if (still) 0.0 else sceneChange(profiles.signature)
        if (!still && change > .10) {
            reset()
            previousSignature = profiles.signature
            return CurtainAnalysis("画面移动，正在重新确认色带")
        }
        val candidate = findPeriod(profiles, if (still) null else periodHint)
        if (candidate == null) {
            if (!still) {
                history.clear()
                periodHint = null
                previousStrength = null
            }
            return CurtainAnalysis("幕布内暂无足够的彩色横带证据")
        }
        val verified = (0..1).map { channel ->
            verifyChannel(profiles.values[channel], candidate.period, profiles.rowStep)
        }
        val best = verified.filterNotNull().maxByOrNull { it.fit.score }
        if (best == null) {
            if (!still) {
                history.clear()
                periodHint = null
                previousStrength = null
            }
            return CurtainAnalysis("幕布各区域的色带位置不一致")
        }
        if (!still && !movingPhase(candidate.period, best.fit, verified.indexOf(best), frame.timestampNanos)) {
            return CurtainAnalysis("正在确认色带是否随取景变化")
        }
        val evidence = CurtainEvidence(candidate.period.toDouble(), best.fit.amplitude,
            best.fit.explained, best.support, change)
        val suggested = strengthPolicy.strength(evidence).coerceIn(0f, 1f)
        val strength = if (still) suggested else previousStrength?.let { .65f * it + .35f * suggested } ?: suggested
        if (!still) previousStrength = strength
        if (strength <= 0f || !strength.isFinite()) return CurtainAnalysis("当前修复强度为零")
        val gains = FloatArray(frame.geometry.height * 3) { 1f }
        for (row in 0 until frame.geometry.height) {
            val angle = 2 * PI * row / candidate.period
            for (channel in 0..1) {
                val fit = verified[channel]?.fit ?: continue
                val band = fit.cosine * cos(angle) + fit.sine * sin(angle)
                gains[row * 3 + channel * 2] = exp(-band).coerceIn(.75, 1.25).toFloat()
            }
        }
        return CurtainAnalysis("已修复幕布内的彩色横带", CurtainCorrection(frame.id, gains, strength))
    }

    private fun sceneChange(signature: DoubleArray): Double {
        val previous = previousSignature
        previousSignature = signature
        if (previous == null || previous.size != signature.size) return 0.0
        var difference = 0.0
        var count = 0
        for (i in signature.indices) {
            if (!previous[i].isFinite() || !signature[i].isFinite()) continue
            difference += abs(previous[i] - signature[i])
            count++
        }
        return if (count > 0) difference / count else 0.0
    }

    private fun movingPhase(period: Int, fit: ColorFit, channel: Int, timestamp: Long): Boolean {
        val last = history.lastOrNull()
        val hint = periodHint
        if (last != null && (last.channel != channel || timestamp <= last.timestamp ||
                timestamp - last.timestamp > 500_000_000L ||
                (hint != null && abs(hint - period) > .12 * hint))) {
            history.clear()
            previousStrength = null
        }
        periodHint = hint?.takeIf { history.isNotEmpty() }?.let { (.7 * it + .3 * period).toInt() } ?: period
        while (history.isNotEmpty() &&
            (history.size >= 14 || timestamp - history.first().timestamp > 950_000_000L)) history.removeFirst()
        val sample = PhaseSample(timestamp, channel, fit.cosine / fit.amplitude, fit.sine / fit.amplitude)
        history.addLast(sample)
        return history.size >= 3 && history.any { it.cosine * sample.cosine + it.sine * sample.sine < .96 }
    }
}

private data class PhaseSample(val timestamp: Long, val channel: Int, val cosine: Double, val sine: Double)
private data class Profiles(val values: Array<Array<DoubleArray>>, val rowStep: Int, val signature: DoubleArray)
private data class PeriodCandidate(val period: Int, val score: Double)
private data class VerifiedColor(val fit: ColorFit, val support: Int)
private data class ColorFit(val cosine: Double, val sine: Double, val explained: Double) {
    val amplitude: Double get() = hypot(cosine, sine)
    val score: Double get() = amplitude * explained
    val reliable: Boolean get() = amplitude >= .026 && explained >= .32
}

private const val STRIPS = 4
private const val SIGNATURE_ROWS = 12

private fun buildProfiles(frame: CurtainFrameInput): Profiles {
    val width = frame.geometry.width
    val height = frame.geometry.height
    val rowStep = max(2, height / 300)
    val rows = (height + rowStep - 1) / rowStep
    val values = Array(2) { Array(STRIPS + 1) { DoubleArray(rows) { Double.NaN } } }
    val signature = DoubleArray(STRIPS * SIGNATURE_ROWS)
    val counts = IntArray(signature.size)
    val pixels = IntArray(width)
    val left = (frame.region.corners.minOf { it.x } * width).toInt().coerceIn(0, width - 1)
    val right = (frame.region.corners.maxOf { it.x } * width).toInt().coerceIn(left + 1, width)
    val stride = max(2, width / 100)
    val rg = DoubleArray(STRIPS)
    val bg = DoubleArray(STRIPS)
    val valid = IntArray(STRIPS)
    for (row in 0 until rows) {
        val y = row * rowStep
        frame.readRow(y, pixels)
        rg.fill(0.0)
        bg.fill(0.0)
        valid.fill(0)
        for (x in left until right step stride) {
            if (!frame.region.contains((x + .5f) / width, (y + .5f) / height)) continue
            val strip = (x - left) * STRIPS / (right - left)
            val color = pixels[x]
            val r = color ushr 16 and 255
            val g = color ushr 8 and 255
            val b = color and 255
            val cell = (y * SIGNATURE_ROWS / height) * STRIPS + strip
            signature[cell] += .2126 * LINEAR_SRGB[r] + .7152 * LINEAR_SRGB[g] + .0722 * LINEAR_SRGB[b]
            counts[cell]++
            if (minOf(r, g, b) < 90 || r + g + b < 420 || maxOf(r, g, b) >= 253) continue
            val green = LOG_LINEAR_SRGB[g]
            rg[strip] += LOG_LINEAR_SRGB[r] - green
            bg[strip] += LOG_LINEAR_SRGB[b] - green
            valid[strip]++
        }
        var allRed = 0.0
        var allBlue = 0.0
        var populated = 0
        for (strip in 0 until STRIPS) {
            if (valid[strip] < 3) continue
            val red = rg[strip] / valid[strip]
            val blue = bg[strip] / valid[strip]
            values[0][strip][row] = red
            values[1][strip][row] = blue
            allRed += red
            allBlue += blue
            populated++
        }
        if (populated >= 3) {
            values[0][STRIPS][row] = allRed / populated
            values[1][STRIPS][row] = allBlue / populated
        }
    }
    for (i in signature.indices) signature[i] = if (counts[i] == 0) Double.NaN else signature[i] / counts[i]
    return Profiles(values, rowStep, signature)
}

private fun findPeriod(profiles: Profiles, hint: Int?): PeriodCandidate? {
    val signal = profiles.values[0][STRIPS]
    val span = signal.indexOfLast { it.isFinite() } - signal.indexOfFirst { it.isFinite() }
    val minimum = max(12, profiles.rowStep * 6)
    val maximum = min(650, span * profiles.rowStep / 2)
    if (maximum < minimum) return null
    fun search(low: Int, high: Int, step: Int): PeriodCandidate? {
        var strongest: PeriodCandidate? = null
        for (period in low..high step step) {
            val fit = profiles.values.mapNotNull { fitColor(it[STRIPS], period, profiles.rowStep) }
                .filter { it.reliable }.maxByOrNull { it.score } ?: continue
            if (fit.score > (strongest?.score ?: 0.0)) strongest = PeriodCandidate(period, fit.score)
        }
        return strongest
    }
    if (hint != null && hint in minimum..maximum) {
        val radius = max(2, hint / 10)
        val local = search(max(minimum, hint - radius), min(maximum, hint + radius), max(1, radius / 6))
        if (local != null) return local
    }
    val stride = max(1, (maximum - minimum) / 48)
    val coarse = search(minimum, maximum, stride) ?: return null
    return search(max(minimum, coarse.period - stride), min(maximum, coarse.period + stride), 1) ?: coarse
}

private fun verifyChannel(values: Array<DoubleArray>, period: Int, rowStep: Int): VerifiedColor? {
    val center = fitColor(values[STRIPS], period, rowStep)?.takeIf { it.reliable } ?: return null
    val support = (0 until STRIPS).count { index ->
        val fit = fitColor(values[index], period, rowStep) ?: return@count false
        fit.reliable && (center.cosine * fit.cosine + center.sine * fit.sine) >= .85 * center.amplitude * fit.amplitude
    }
    return if (support >= 3) VerifiedColor(center, support) else null
}

/** Fits sine/cosine after removing the mean and linear trend from all three columns. */
private fun fitColor(values: DoubleArray, period: Int, rowStep: Int): ColorFit? {
    val first = values.indexOfFirst { it.isFinite() }
    val last = values.indexOfLast { it.isFinite() }
    if (first < 0 || (last - first) * rowStep < period * 1.7) return null
    val middle = (first + last) / 2.0
    val angleStep = 2 * PI * rowStep / period
    val sinStep = sin(angleStep)
    val cosStep = cos(angleStep)
    var sine = sin(angleStep * first)
    var cosine = cos(angleStep * first)
    var n = 0.0
    var x = 0.0; var xx = 0.0
    var s = 0.0; var c = 0.0; var y = 0.0
    var xs = 0.0; var xc = 0.0; var xy = 0.0
    var ss = 0.0; var cc = 0.0; var sc = 0.0
    var ys = 0.0; var yc = 0.0; var yy = 0.0
    for (i in first..last) {
        val value = values[i]
        if (value.isFinite()) {
            val position = i - middle
            n++
            x += position; xx += position * position
            s += sine; c += cosine; y += value
            xs += position * sine; xc += position * cosine; xy += position * value
            ss += sine * sine; cc += cosine * cosine; sc += sine * cosine
            ys += value * sine; yc += value * cosine; yy += value * value
        }
        val next = sine * cosStep + cosine * sinStep
        cosine = cosine * cosStep - sine * sinStep
        sine = next
    }
    if (n < 20 || n < (last - first + 1) * .65) return null
    val trendVariance = xx - x * x / n
    if (trendVariance < 1e-8) return null
    val ds = xs - x * s / n
    val dc = xc - x * c / n
    val dy = xy - x * y / n
    val variance = yy - y * y / n - dy * dy / trendVariance
    if (variance < 1e-7) return null
    val gss = ss - s * s / n - ds * ds / trendVariance
    val gcc = cc - c * c / n - dc * dc / trendVariance
    val gsc = sc - s * c / n - ds * dc / trendVariance
    val rhsS = ys - y * s / n - dy * ds / trendVariance
    val rhsC = yc - y * c / n - dy * dc / trendVariance
    val determinant = gss * gcc - gsc * gsc
    if (determinant < 1e-8) return null
    val sineWeight = (rhsS * gcc - rhsC * gsc) / determinant
    val cosineWeight = (rhsC * gss - rhsS * gsc) / determinant
    val explained = ((sineWeight * rhsS + cosineWeight * rhsC) / variance).coerceIn(0.0, 1.0)
    return ColorFit(cosineWeight, sineWeight, explained)
}
