package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import java.util.ArrayDeque
import kotlin.math.*

/** Bounded, serial wide-band branch. The older dense-period branch is left intact.
 * Compare bright-background profiles 100–250 ms apart AFTER registering horizontal texture.
 * Thus stationary shading/text is cancelled before looking for low-frequency modulation.
 * A positive result is an interference cue, not proof of its physical cause or repair gains.
 */
internal class RealtimeRollingLuma(private val axis: FrameStripeAxis) {
    private data class Geometry(val width: Int, val height: Int, val region: FrameRegion, val stream: Long)
    private data class Sample(val time: Long, val profiles: Array<DoubleArray>, val texture: DoubleArray,
        val textureRms: Double)
    private data class Shift(val x: Double, val y: Double, val correlation: Double)
    private data class Fit(val a: Double, val b: Double, val explained: Double) {
        val amplitude get() = hypot(a, b)
        val phase get() = atan2(-b, a)
    }
    private data class Candidate(val cycles: Double, val fit: Fit, val strips: Int)
    private data class Phase(val time: Long, val value: Double)
    private val references = ArrayDeque<Sample>()
    private val phases = ArrayDeque<Phase>()
    private val bases = Array(39) { Basis(1.25 + it * .125) }
    private var geometry: Geometry? = null
    private var lastFrame: Long? = null
    private var nextScan = 0L
    private var lastCycles: Double? = null
    private var lastPhase: Double? = null
    private var unwrapped = 0.0
    private var last = RollingLumaEvidence()

    fun reset() {
        references.clear(); clearPhases(); geometry = null; lastFrame = null; nextScan = 0
        last = RollingLumaEvidence()
    }

    fun analyze(frame: LumaFrame): RollingLumaEvidence {
        val key = Geometry(frame.width, frame.height, frame.region, frame.streamId)
        if (geometry != key) { reset(); geometry = key }
        val previous = lastFrame
        if (previous != null && frame.timestampNs <= previous)
            return RollingLumaEvidence(RollingLumaStatus.STALE_FRAME)
        if (previous != null && frame.timestampNs - previous > 250_000_000) {
            references.clear(); clearPhases(); nextScan = 0
        }
        lastFrame = frame.timestampNs
        val along = if (axis == FrameStripeAxis.ROWS) frame.region.height else frame.region.width
        val across = if (axis == FrameStripeAxis.ROWS) frame.region.width else frame.region.height
        if (along < 256 || across < 128) return emit(frame, RollingLumaStatus.INSUFFICIENT_DATA)
        if (frame.timestampNs < nextScan) return last.copy(didScan = false)
        nextScan = maxOf(nextScan + SCAN_INTERVAL, frame.timestampNs + SCAN_INTERVAL / 2)
        val sample = sample(frame, along, across)
        val reference = references.filter { frame.timestampNs - it.time in 100_000_000..250_000_000 }
            .minByOrNull { abs(frame.timestampNs - it.time - 150_000_000) }
        references.addLast(sample)
        while (references.isNotEmpty() && frame.timestampNs - references.first.time > 300_000_000) references.removeFirst()
        if (reference == null) return emit(frame, RollingLumaStatus.WARMING_UP)
        // A featureless region cannot tell camera translation from independent strip motion.
        if (min(sample.textureRms, reference.textureRms) < .01) {
            clearPhases()
            return emit(frame, RollingLumaStatus.CONTENT_UNRESOLVED)
        }
        val shift = register(sample.texture, reference.texture)
        if (shift.correlation < .65 || abs(shift.x) >= 3 || abs(shift.y) >= 6) {
            clearPhases()
            if (shift.correlation < .50) references.clear()
            return emit(frame, RollingLumaStatus.CONTENT_UNRESOLVED, shift = shift)
        }
        val differences = Array(STRIPS) { strip ->
            val oldStrip = strip - shift.x / 8
            if (oldStrip !in 0.0..(STRIPS - 1.0)) null else DoubleArray(BINS) { y ->
                sample.profiles[strip][y] - interpolate(reference.profiles, oldStrip, y - shift.y)
            }.also(::detrend)
        }
        val candidate = consensus(differences)
        if (candidate == null || shift.correlation < .8) {
            clearPhases()
            return emit(frame, if (shift.correlation < .8) RollingLumaStatus.CONTENT_UNRESOLVED
                else RollingLumaStatus.NO_EVIDENCE, shift = shift)
        }
        val cycles = candidate.cycles
        val phase = candidate.fit.phase
        val oldCycles = lastCycles; val oldPhase = lastPhase
        if (oldCycles != null && (abs(cycles - oldCycles) > maxOf(.25, oldCycles * .15) ||
                (oldPhase != null && abs(wrap(phase - oldPhase)) > .6 * PI))) clearPhases()
        val preceding = lastPhase
        if (preceding != null) unwrapped += wrap(phase - preceding)
        lastPhase = phase; lastCycles = cycles
        // The difference phase refers to the interval midpoint, not a current-frame gain.
        val time = reference.time + (sample.time - reference.time) / 2
        phases.addLast(Phase(time, unwrapped))
        while (phases.size > 16 || time - phases.first.time > 1_000_000_000) phases.removeFirst()
        val steps = phases.zipWithNext { a, b -> (b.value - a.value) / (2 * PI) }
        val travel = (phases.maxOf { it.value } - phases.minOf { it.value }) / (2 * PI)
        val changing = steps.count { abs(it) >= .005 }
        val total = steps.sumOf { abs(it) }
        val directed = if (total > 1e-9) abs(steps.sum()) / total else 0.0
        val suspected = phases.size >= 4 && time - phases.first.time >= 150_000_000 &&
            changing >= 3 && travel >= .08 && directed >= .65
        return emit(frame, if (suspected) RollingLumaStatus.SUSPECTED_ROLLING_LUMA
            else RollingLumaStatus.SPATIAL_CANDIDATE, candidate, shift, travel)
    }

    private fun sample(frame: LumaFrame, along: Int, across: Int): Sample {
        val grid = Array(BINS) { DoubleArray(128) }
        val r = frame.region; val base = frame.buffer.position()
        for (y in 0 until BINS) for (x in 0 until 128) {
            val a = ((y + .5) * along / BINS).toInt(); val b = ((x + .5) * across / 128).toInt()
            val px = r.left + if (axis == FrameStripeAxis.ROWS) b else a
            val py = r.top + if (axis == FrameStripeAxis.ROWS) a else b
            grid[y][x] = (frame.buffer.get(base + py * frame.rowStride + px * frame.pixelStride).toInt() and 255).toDouble()
        }
        val profiles = Array(STRIPS) { strip -> DoubleArray(BINS) { y ->
            val values = grid[y].copyOfRange(strip * 16, (strip + 1) * 16).apply { sort() }
            // Bright-background estimate: dark glyphs do not become an illumination waveform.
            ln(maxOf(16.0, (values[13] + values[14]) / 2))
        } }
        val texture = DoubleArray(BINS * 64)
        for (y in 0 until BINS) {
            val ordered = grid[y].copyOf().apply { sort() }; val median = (ordered[63] + ordered[64]) / 2
            for (x in 0 until 64) texture[y * 64 + x] =
                ((grid[y][x * 2] + grid[y][x * 2 + 1]) / 2 - median) / maxOf(32.0, median)
        }
        return Sample(frame.timestampNs, profiles, texture, sqrt(texture.sumOf { it * it } / texture.size))
    }

    private fun register(current: DoubleArray, old: DoubleArray): Shift {
        val correlations = Array(13) { DoubleArray(7) }
        var best = -2.0; var bx = 0; var by = 0
        for (dy in -6..6) for (dx in -3..3) {
            var a = 0.0; var b = 0.0; var aa = 0.0; var bb = 0.0; var ab = 0.0; var count = 0
            for (y in 8 until 56) for (x in 8 until 56) {
                val av = current[y * 64 + x]; val bv = old[(y - dy) * 64 + x - dx]
                a += av; b += bv; aa += av * av; bb += bv * bv; ab += av * bv; count++
            }
            val variance = (aa - a * a / count) * (bb - b * b / count)
            val c = if (variance > 1e-12) (ab - a * b / count) / sqrt(variance) else 0.0
            correlations[dy + 6][dx + 3] = c
            if (c > best + 1e-12 || (abs(c - best) <= 1e-12 && dx * dx + dy * dy < bx * bx + by * by)) {
                best = c; bx = dx; by = dy
            }
        }
        fun fractional(a: Double, b: Double, c: Double): Double {
            val curvature = a - 2 * b + c
            return if (curvature < -1e-9) (.5 * (a - c) / curvature).coerceIn(-.5, .5) else 0.0
        }
        val fx = if (abs(bx) < 3) fractional(correlations[by + 6][bx + 2], best, correlations[by + 6][bx + 4]) else 0.0
        val fy = if (abs(by) < 6) fractional(correlations[by + 5][bx + 3], best, correlations[by + 7][bx + 3]) else 0.0
        return Shift(bx + fx, by + fy, best)
    }

    private fun consensus(signals: Array<DoubleArray?>): Candidate? {
        var best: Candidate? = null
        for (basis in bases) {
            val fits = signals.map { it?.let(basis::fit) }
            val eligible = fits.indices.filter { fits[it]?.let { f -> f.amplitude >= .004 && f.explained >= .65 } == true }
            for (anchor in eligible) {
                val phase = fits[anchor]!!.phase
                val members = eligible.filter { cos(fits[it]!!.phase - phase) >= .8 }
                if (members.size < 3 || members.last() - members.first() < 2) continue
                val a = members.sumOf { fits[it]!!.a } / members.size
                val b = members.sumOf { fits[it]!!.b } / members.size
                val explained = members.sumOf { fits[it]!!.explained } / members.size
                if (hypot(a, b) < .006) continue
                val candidate = Candidate(basis.cycles, Fit(a, b, explained), members.size)
                if (best == null || candidate.strips > best.strips ||
                    (candidate.strips == best.strips && candidate.fit.explained > best.fit.explained)) best = candidate
            }
        }
        return best
    }

    private class Basis(val cycles: Double) {
        val c = DoubleArray(BINS) { cos(2 * PI * cycles * ((it + .5) / BINS - .5)) }.also(::detrend)
        val s = DoubleArray(BINS) { sin(2 * PI * cycles * ((it + .5) / BINS - .5)) }.also(::detrend)
        val cc = (8 until 56).sumOf { c[it] * c[it] }
        val ss = (8 until 56).sumOf { s[it] * s[it] }
        val cs = (8 until 56).sumOf { c[it] * s[it] }
        fun fit(values: DoubleArray): Fit {
            var yc = 0.0; var ys = 0.0; var yy = 0.0
            for (i in 8 until 56) { yc += values[i] * c[i]; ys += values[i] * s[i]; yy += values[i] * values[i] }
            val det = cc * ss - cs * cs
            if (det <= 1e-12 || yy <= 1e-12) return Fit(0.0, 0.0, 0.0)
            val a = (yc * ss - ys * cs) / det; val b = (ys * cc - yc * cs) / det
            return Fit(a, b, ((a * yc + b * ys) / yy).coerceIn(0.0, 1.0))
        }
    }

    private fun interpolate(values: Array<DoubleArray>, x: Double, y: Double): Double {
        val xx = x.coerceIn(0.0, STRIPS - 1.0); val yy = y.coerceIn(0.0, BINS - 1.0)
        val x0 = xx.toInt(); val x1 = minOf(STRIPS - 1, x0 + 1); val dx = xx - x0
        val y0 = yy.toInt(); val y1 = minOf(BINS - 1, y0 + 1); val dy = yy - y0
        fun at(xx: Int) = values[xx][y0] * (1 - dy) + values[xx][y1] * dy
        return at(x0) * (1 - dx) + at(x1) * dx
    }

    private fun clearPhases() { phases.clear(); lastCycles = null; lastPhase = null; unwrapped = 0.0 }
    private fun emit(frame: LumaFrame, status: RollingLumaStatus, candidate: Candidate? = null,
        shift: Shift? = null, travel: Double = 0.0): RollingLumaEvidence {
        last = RollingLumaEvidence(status, frame.timestampNs, true, candidate?.cycles,
            candidate?.fit?.amplitude ?: 0.0, candidate?.fit?.explained ?: 0.0,
            candidate?.strips ?: 0, shift?.correlation ?: 0.0, shift?.y ?: 0.0, phases.size, travel,
            frame.streamId, frame.region, axis)
        return last
    }
    private fun wrap(value: Double) = atan2(sin(value), cos(value))

    private companion object {
        const val BINS = 64; const val STRIPS = 8; const val SCAN_INTERVAL = 50_000_000L
        fun detrend(values: DoubleArray) {
            val mean = (8 until 56).sumOf { values[it] } / 48
            val slope = (8 until 56).sumOf { (it - 31.5) * values[it] } /
                (8 until 56).sumOf { (it - 31.5).pow(2) }
            for (i in values.indices) values[i] -= mean + slope * (i - 31.5)
        }
    }
}
