package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import java.util.ArrayDeque
import kotlin.math.*

/**
 * Stateful, causal luminance-stripe detector: one instance per serial camera stream.
 * No CameraX, Bitmap, repair, network, trained AI or raw-frame retention. Not thread-safe.
 * Tracks only bounded feature history; caller remains responsible for scheduling and frame IDs.
 */
class RealtimeBandingDetector(val config: RealtimeDetectionConfig = RealtimeDetectionConfig()) {
    private val colorDetector = RealtimeColorBanding(config)
    private val rollingDetector = RealtimeRollingLuma(config.axis)
    private data class Geometry(val width: Int, val height: Int, val region: FrameRegion, val stream: Long)
    private data class PhaseSample(val phase: Double)
    private data class Fit(val cosine: Double, val sine: Double, val explained: Double) {
        val amplitude: Double get() = hypot(cosine, sine)
        val phase: Double get() = atan2(-sine, cosine)
    }
    private data class Candidate(
        val period: Int, val fit: Fit, val component: DoubleArray,
        val rms: Double, val autocorrelation: Double, val support: Double,
    )
    private var geometry: Geometry? = null
    private var lastTimestamp: Long? = null
    private var previousSignature: DoubleArray? = null
    private var previousMean: Double? = null
    private var previousPeriod: Int? = null
    private var previousPhase: Double? = null
    private var unwrappedPhase = 0.0
    private var framesSinceSearch = 0
    private val history = ArrayDeque<PhaseSample>()
    private var pendingReset: RealtimeResetReason? = RealtimeResetReason.START

    /** Use on explicit source changes; streamId changes also reset automatically. */
    fun reset() {
        colorDetector.reset()
        rollingDetector.reset()
        clearTrack()
        geometry = null
        lastTimestamp = null
        previousSignature = null
        previousMean = null
        pendingReset = RealtimeResetReason.MANUAL
    }

    fun analyze(frame: LumaFrame): RealtimeDetectionResult {
        validateRealtimeFrame(frame)
        val luminance = analyzeLuminance(frame)
        if (luminance.status == RealtimeDetectionStatus.STALE_FRAME) {
            return luminance.copy(color = RealtimeColorResult(RealtimeColorStatus.STALE_FRAME),
                rollingLuma = RollingLumaEvidence(RollingLumaStatus.STALE_FRAME))
        }
        val resetColor = luminance.resetReason in setOf(RealtimeResetReason.START,
            RealtimeResetReason.MANUAL, RealtimeResetReason.GEOMETRY_OR_STREAM_CHANGED,
            RealtimeResetReason.FRAME_GAP, RealtimeResetReason.SCENE_OR_EXPOSURE_CHANGED)
        val color = colorDetector.analyze(frame, resetColor)
        val rolling = if (config.enableRollingLuma) rollingDetector.analyze(frame) else
            RollingLumaEvidence(RollingLumaStatus.INSUFFICIENT_DATA)
        val lumaStatus = if (rolling.isSuspected) RealtimeDetectionStatus.SUSPECTED_ROLLING_LUMA else luminance.status
        val status = when {
            color.isSuspected -> RealtimeDetectionStatus.SUSPECTED_BROAD_COLOR_BAND
            color.bands.isNotEmpty() && !luminance.isSuspected && !rolling.isSuspected -> RealtimeDetectionStatus.SPATIAL_COLOR_PATTERN
            else -> lumaStatus
        }
        return luminance.copy(status = status, color = color, luminanceStatus = lumaStatus, rollingLuma = rolling)
    }

    private fun analyzeLuminance(frame: LumaFrame): RealtimeDetectionResult {
        val nextGeometry = Geometry(frame.width, frame.height, frame.region, frame.streamId)
        var resetReason = pendingReset
        if (geometry != null && geometry != nextGeometry) {
            clearTrack()
            previousSignature = null
            previousMean = null
            lastTimestamp = null
            resetReason = RealtimeResetReason.GEOMETRY_OR_STREAM_CHANGED
        }
        val last = lastTimestamp
        if (last != null && frame.timestampNs <= last) {
            return result(frame, RealtimeDetectionStatus.STALE_FRAME)
        }
        if (last != null && frame.timestampNs - last > config.maxFrameGapNs) {
            clearTrack()
            previousSignature = null
            previousMean = null
            resetReason = RealtimeResetReason.FRAME_GAP
        }
        geometry = nextGeometry
        lastTimestamp = frame.timestampNs
        pendingReset = null
        val profiles = sampleRealtimeProfiles(frame, config)
        if (profiles == null) {
            clearTrack()
            previousSignature = null
            previousMean = null
            return result(frame, RealtimeDetectionStatus.INSUFFICIENT_DATA, resetReason = resetReason)
        }

        val maxLag = minOf(config.maxPeriodPixels, profiles.length / config.minCycles)
        if (maxLag < config.minPeriodPixels) {
            clearTrack()
            return result(frame, RealtimeDetectionStatus.INSUFFICIENT_DATA, resetReason = resetReason)
        }
        val residuals = profiles.regions.map { raw ->
            val trend = localLinearTrend(raw, maxLag)
            DoubleArray(raw.size) { raw[it] - trend[it] }
        }
        val width = profiles.widths.sum().toDouble()
        val whole = DoubleArray(profiles.length) { y ->
            residuals.indices.sumOf { residuals[it][y] * profiles.widths[it] / width }
        }
        val rms = sqrt(whole.sumOf { it * it } / whole.size)
        var searchMode = RealtimeSearchMode.NONE
        var status = RealtimeDetectionStatus.LOW_AMPLITUDE
        var candidate: Candidate? = null
        if (rms >= config.minAmplitudeLuma) {
            var period: BandingPeriod? = null
            val tracked = previousPeriod
            if (tracked != null && framesSinceSearch < config.fullSearchInterval - 1) {
                period = trackedPeriod(whole, tracked, maxLag)
                searchMode = RealtimeSearchMode.TRACKED
            }
            if (period == null) {
                period = selectBandingPeriod(whole, maxLag, spatialConfig())
                searchMode = RealtimeSearchMode.FULL
                framesSinceSearch = 0
            } else framesSinceSearch++
            status = RealtimeDetectionStatus.NO_CLEAR_PERIODICITY
            if (period != null) {
                candidate = measure(whole, residuals, rms, period)
                if (candidate == null) status = RealtimeDetectionStatus.INCONSISTENT_REGIONS
            }
        }

        val signature = sceneSignature(profiles, candidate?.component)
        val sceneDifference = previousSignature?.let { old ->
            signature.indices.sumOf { abs(signature[it] - old[it]) } / signature.size
        } ?: 0.0
        val mean = profiles.mean
        val exposureChange = previousMean?.let { abs(mean - it) / maxOf(16.0, it) } ?: 0.0
        previousSignature = signature
        previousMean = mean
        if (sceneDifference > config.maxSceneDifference || exposureChange > config.maxRelativeExposureChange) {
            clearTrack()
            return result(frame, RealtimeDetectionStatus.UNSTABLE_SCENE, sceneDifference = sceneDifference,
                resetReason = RealtimeResetReason.SCENE_OR_EXPOSURE_CHANGED, searchMode = searchMode)
        }
        if (candidate == null) {
            val lost = previousPeriod != null
            clearTrack()
            return result(frame, status, sceneDifference = sceneDifference, searchMode = searchMode,
                resetReason = resetReason ?: if (lost) RealtimeResetReason.TRACK_LOST else null)
        }
        val previous = previousPeriod
        if (previous != null && abs(previous - candidate.period) > maxOf(2.0, previous * .15)) {
            clearTrack()
            resetReason = resetReason ?: RealtimeResetReason.TRACK_LOST
        }
        val phase = candidate.fit.phase
        // Anchor temporal phase at the ROI center. Comparing origin phases when the selected
        // integer period changes by one pixel can manufacture motion in a stationary pattern.
        val trackingPhase = wrapPhase(phase + PI * (profiles.length - 1) / candidate.period)
        val oldPhase = previousPhase
        if (oldPhase != null) unwrappedPhase += wrapPhase(trackingPhase - oldPhase)
        previousPhase = trackingPhase
        previousPeriod = candidate.period
        history.addLast(PhaseSample(unwrappedPhase))
        while (history.size > config.historySize) history.removeFirst()
        val travel = (history.maxOf { it.phase } - history.minOf { it.phase }) / (2 * PI)
        var previousSample: Double? = null
        var changingSteps = 0
        for (sample in history) {
            val preceding = previousSample
            if (preceding != null && abs(sample.phase - preceding) / (2 * PI) >=
                config.minPhaseTravelCycles / (config.historySize - 1)) {
                changingSteps++
            }
            previousSample = sample.phase
        }
        val temporalStatus = when {
            history.size < config.minHistoryFrames -> TemporalStripeStatus.WARMING_UP
            travel < config.minPhaseTravelCycles || changingSteps < 2 -> TemporalStripeStatus.STATIONARY_OR_UNRESOLVED
            else -> TemporalStripeStatus.PHASE_VARIATION
        }
        val measurement = RealtimeStripeMeasurement(
            periodPixels = candidate.period.toDouble(), phaseRadians = phase,
            amplitudeLuma = candidate.fit.amplitude, residualRmsLuma = candidate.rms,
            autocorrelation = candidate.autocorrelation, explainedFraction = candidate.fit.explained,
            regionSupport = candidate.support,
            spatialScore = (candidate.autocorrelation * candidate.fit.explained * candidate.support).coerceIn(0.0, 1.0),
            periodicLumaComponent = FloatArray(candidate.component.size) { candidate.component[it].toFloat() },
        )
        return RealtimeDetectionResult(frame.timestampNs, frame.streamId, frame.width, frame.height,
            frame.region, config.axis,
            if (temporalStatus == TemporalStripeStatus.PHASE_VARIATION) RealtimeDetectionStatus.TEMPORAL_CANDIDATE
            else RealtimeDetectionStatus.SPATIAL_CANDIDATE,
            measurement, TemporalStripeEvidence(temporalStatus, history.size, travel, sceneDifference, changingSteps),
            searchMode, resetReason)
    }

    private fun spatialConfig() = DetectionConfig(config.minPeriodPixels, config.maxPeriodPixels,
        config.minCycles, config.minAmplitudeLuma, config.minAutocorrelation, config.minRegionSupport)

    private fun trackedPeriod(values: DoubleArray, previous: Int, maxLag: Int): BandingPeriod? {
        var best: BandingPeriod? = null
        val start = maxOf(config.minPeriodPixels, previous - config.trackedSearchRadius)
        val end = minOf(maxLag, previous + config.trackedSearchRadius)
        for (p in start..end) {
            val c = correlation(values, values, p)
            if (c < config.minAutocorrelation || c < correlation(values, values, p - 1) ||
                c <= correlation(values, values, p + 1) || correlation(values, values, p / 2) > -.15) continue
            if (best == null || c > best.correlation + .03) best = BandingPeriod(p, c)
        }
        return best
    }

    private fun measure(whole: DoubleArray, residuals: List<DoubleArray>, rms: Double,
        period: BandingPeriod): Candidate? {
        val cosine = DoubleArray(whole.size) { cos(2 * PI * it / period.period) }
        val sine = DoubleArray(whole.size) { sin(2 * PI * it / period.period) }
        val fit = fit(whole, cosine, sine)
        if (fit.explained < config.minExplainedFraction || fit.amplitude < config.minAmplitudeLuma) return null
        val supported = residuals.count { values ->
            sqrt(values.sumOf { it * it } / values.size) >= config.minAmplitudeLuma &&
                correlation(values, values, period.period) >= config.minAutocorrelation &&
                correlation(values, whole) >= .7 && fit(values, cosine, sine).explained >= config.minExplainedFraction
        }
        val support = supported / 4.0
        if (support < config.minRegionSupport) return null
        val component = DoubleArray(whole.size) { fit.cosine * cosine[it] + fit.sine * sine[it] }
        val mean = component.average()
        for (i in component.indices) component[i] -= mean
        return Candidate(period.period, fit, component, rms, period.correlation, support)
    }

    /** Least squares with an intercept: non-integral cycle counts must not bias the phase. */
    private fun fit(values: DoubleArray, cosine: DoubleArray, sine: DoubleArray): Fit {
        val mean = values.average()
        val mc = cosine.average()
        val ms = sine.average()
        var cc = 0.0; var ss = 0.0; var cs = 0.0
        var yc = 0.0; var ys = 0.0; var yy = 0.0
        for (i in values.indices) {
            val c = cosine[i] - mc; val s = sine[i] - ms; val y = values[i] - mean
            cc += c * c; ss += s * s; cs += c * s
            yc += y * c; ys += y * s; yy += y * y
        }
        val determinant = cc * ss - cs * cs
        if (determinant <= 1e-12 || yy <= 1e-12) return Fit(0.0, 0.0, 0.0)
        val a = (yc * ss - ys * cs) / determinant
        val b = (ys * cc - yc * cs) / determinant
        val explained = ((a * yc + b * ys) / yy).coerceIn(0.0, 1.0)
        return Fit(a, b, explained)
    }

    /** Four strips x sixteen axis bins after removing the measured periodic component.
     * Deliberately a coarse guard: it cannot identify all motion or changes hidden by averaging. */
    private fun sceneSignature(profiles: RealtimeProfiles, component: DoubleArray?): DoubleArray {
        val mean = profiles.mean
        return DoubleArray(64) { index ->
            val values = profiles.regions[index / 16]
            val bin = index % 16
            val start = bin * values.size / 16
            val end = (bin + 1) * values.size / 16
            var total = 0.0
            for (i in start until end) total += values[i] - (component?.get(i) ?: 0.0)
            (total / (end - start) - mean) / 255.0
        }
    }

    private fun clearTrack() {
        history.clear()
        previousPeriod = null
        previousPhase = null
        unwrappedPhase = 0.0
        framesSinceSearch = 0
    }

    private fun result(frame: LumaFrame, status: RealtimeDetectionStatus,
        sceneDifference: Double = 0.0, resetReason: RealtimeResetReason? = null,
        searchMode: RealtimeSearchMode = RealtimeSearchMode.NONE) =
        RealtimeDetectionResult(frame.timestampNs, frame.streamId, frame.width, frame.height,
            frame.region, config.axis, status, null,
            TemporalStripeEvidence(TemporalStripeStatus.NO_TRACK, 0, 0.0, sceneDifference), searchMode, resetReason)

    private fun wrapPhase(value: Double): Double = atan2(sin(value), cos(value))
}
