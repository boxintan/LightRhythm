package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.*
import kotlin.random.Random

class RealtimeBandingDetectorTest {
    private fun frame(index: Int, width: Int = 160, height: Int = 240,
        region: FrameRegion = FrameRegion(0, 0, width, height), stream: Long = 0,
        pixelStride: Int = 1, padding: Int = 0, prefix: Int = 0,
        timestamp: Long = index * 33_333_333L,
        pixel: (Int, Int) -> Double = { x, y -> 100.0 + .03 * x + .04 * y }): LumaFrame {
        val rowStride = width * pixelStride + padding
        // Last row need not include trailing padding (as with an ImageProxy plane).
        val size = prefix + (height - 1) * rowStride + (width - 1) * pixelStride + 1
        val buffer = ByteBuffer.allocate(size + 7)
        for (y in 0 until height) for (x in 0 until width) {
            buffer.put(prefix + y * rowStride + x * pixelStride, pixel(x, y).roundToInt().coerceIn(0, 255).toByte())
        }
        buffer.position(prefix)
        buffer.limit(size)
        return LumaFrame(timestamp, width, height, buffer, rowStride, pixelStride, region, stream)
    }

    private fun striped(index: Int, period: Double = 24.0, phase: Double = index * .35,
        width: Int = 160, height: Int = 240, stream: Long = 0, base: Double = 110.0,
        amplitude: Double = 14.0, timestamp: Long = index * 33_333_333L): LumaFrame =
        frame(index, width, height, stream = stream, timestamp = timestamp) { x, y ->
            base + .03 * x + .025 * y + amplitude * cos(2 * PI * y / period + phase)
        }

    private fun analyzeSequence(detector: RealtimeBandingDetector, count: Int = 8,
        make: (Int) -> LumaFrame = { striped(it) }): List<RealtimeDetectionResult> =
        (0 until count).map { detector.analyze(make(it)) }

    @Test fun changingPhaseBuildsCausalEvidenceAndReportsCurrentFramePhase() {
        val results = analyzeSequence(RealtimeBandingDetector())
        assertTrue(results.take(3).all { !it.isSuspected })
        assertTrue(results.drop(3).all { it.isSuspected })
        for ((i, result) in results.withIndex()) {
            val m = result.measurement!!
            assertEquals(i * 33_333_333L, result.timestampNs)
            assertEquals(24.0, m.periodPixels, 0.0)
            assertEquals(0.0, atan2(sin(m.phaseRadians - i * .35), cos(m.phaseRadians - i * .35)), .08)
            assertTrue(m.regionSupport >= .75)
            assertTrue(m.explainedFraction > .9)
            assertEquals(240, m.periodicLumaComponent.size)
        }
        assertEquals(RealtimeSearchMode.FULL, results.first().searchMode)
        assertTrue(results.drop(1).any { it.searchMode == RealtimeSearchMode.TRACKED })
    }

    @Test fun frozenBlindLikeTextureRemainsUnresolvedRatherThanBecomingFlicker() {
        val results = analyzeSequence(RealtimeBandingDetector(), 20) { striped(it, phase = .6) }
        assertTrue(results.all { !it.isSuspected })
        assertEquals(RealtimeDetectionStatus.SPATIAL_CANDIDATE, results.last().status)
        assertEquals(TemporalStripeStatus.STATIONARY_OR_UNRESOLVED, results.last().temporal.status)
        assertEquals(8, results.last().temporal.historyFrames)
    }

    @Test fun tinyPhaseNoiseDoesNotPromoteStationaryTexture() {
        val random = Random(7401)
        val results = analyzeSequence(RealtimeBandingDetector(), 30) {
            striped(it, phase = .5 + random.nextDouble(-.025, .025))
        }
        assertTrue(results.all { !it.isSuspected })
    }

    @Test fun oneAbruptPhaseChangeIsNotSustainedTemporalEvidence() {
        val results = analyzeSequence(RealtimeBandingDetector(), 16) {
            striped(it, phase = if (it < 5) .4 else 1.2)
        }
        assertTrue(results.all { !it.isSuspected })
    }

    @Test fun slowContinuousPhaseTravelUsesTheConfiguredHistoryWindow() {
        for (window in listOf(4, 8, 12)) {
            val detector = RealtimeBandingDetector(RealtimeDetectionConfig(historySize = window))
            val phaseStep = 2 * PI * .12 / (window - 1)
            val results = analyzeSequence(detector, window + 4) { striped(it, phase = phaseStep * it) }
            assertTrue("window=$window", results.last().isSuspected)
            assertTrue(results.last().temporal.phaseChangingSteps >= 2)
        }
    }

    @Test fun temporalEvidenceExpiresAfterThePatternStopsChanging() {
        val results = analyzeSequence(RealtimeBandingDetector(), 20) {
            striped(it, phase = minOf(it, 7) * .35)
        }
        assertTrue(results[7].isSuspected)
        assertFalse(results.last().isSuspected)
        assertEquals(TemporalStripeStatus.STATIONARY_OR_UNRESOLVED, results.last().temporal.status)
    }

    @Test fun fractionalPeriodQuantizationDoesNotManufactureTemporalPhaseTravel() {
        for (period in listOf(16.5, 24.5, 37.5, 60.5)) {
            val random = Random(7404)
            val results = analyzeSequence(RealtimeBandingDetector(), 30) { i ->
                frame(i, height = 320) { x, y ->
                    110 + .01 * x + 15 * cos(2 * PI * y / period + .4) + random.nextDouble(-1.0, 1.0)
                }
            }
            assertTrue("period=$period", results.all { !it.isSuspected })
        }
    }

    @Test fun uniformGradientStepAndNoiseNeverCreateTemporalTrack() {
        val cases: List<(Int, Int) -> Double> = listOf(
            { _, _ -> 110.0 }, { x, y -> 70.0 + .2 * y + .1 * x },
            { _, y -> if (y < 120) 80.0 else 150.0 },
            { x, y -> 110.0 + Random(y * 160 + x).nextDouble(-20.0, 20.0) },
        )
        for (pattern in cases) {
            val results = analyzeSequence(RealtimeBandingDetector()) { frame(it, pixel = pattern) }
            assertTrue(results.all { !it.isSuspected })
        }
    }

    @Test fun independentRandomNoiseEachFrameDoesNotBuildEvidence() {
        val random = Random(7402)
        val results = analyzeSequence(RealtimeBandingDetector(), 20) {
            frame(it) { _, _ -> 110.0 + random.nextDouble(-30.0, 30.0) }
        }
        assertTrue(results.all { !it.isSuspected })
    }

    @Test fun localizedOrOppositePhaseStripsDoNotGetFourSpatialVotes() {
        for (localOnly in listOf(true, false)) {
            val results = analyzeSequence(RealtimeBandingDetector()) { i ->
                frame(i) { x, y ->
                    110.0 + if (localOnly && x >= 40) 0.0 else
                        18 * cos(2 * PI * y / 24 + .35 * i + if (!localOnly && x >= 80) PI else 0.0)
                }
            }
            assertTrue(results.all { !it.isSuspected })
        }
    }

    @Test fun honorsCropBufferPositionRowPaddingAndPixelStrideWithoutMutation() {
        val r = FrameRegion(43, 19, 171, 211)
        val input = frame(0, 200, 240, r, pixelStride = 2, padding = 13, prefix = 11) { x, y ->
            if (x in r.left until r.right && y in r.top until r.bottom)
                110 + 16 * cos(2 * PI * (y - r.top) / 24 + .4) else 20.0
        }
        val before = input.buffer.array().copyOf()
        val position = input.buffer.position()
        val limit = input.buffer.limit()
        val result = RealtimeBandingDetector().analyze(input)
        assertEquals(r, result.region)
        assertEquals(24.0, result.measurement!!.periodPixels, 0.0)
        assertEquals(.4, result.measurement.phaseRadians, .08)
        assertEquals(r.height, result.measurement.periodicLumaComponent.size)
        assertArrayEquals(before, input.buffer.array())
        assertEquals(position, input.buffer.position())
        assertEquals(limit, input.buffer.limit())
    }

    @Test fun readsReadOnlyDirectPlanes() {
        val source = striped(0)
        val direct = ByteBuffer.allocateDirect(source.buffer.remaining())
        direct.put(source.buffer.duplicate()).flip()
        val input = source.copy(buffer = direct.asReadOnlyBuffer())
        assertEquals(24.0, RealtimeBandingDetector().analyze(input).measurement!!.periodPixels, 0.0)
        assertEquals(0, input.buffer.position())
    }

    @Test fun columnAxisUsesInputCoordinatesAndTracksVerticalStripes() {
        val detector = RealtimeBandingDetector(RealtimeDetectionConfig(axis = FrameStripeAxis.COLUMNS))
        val region = FrameRegion(17, 21, 209, 149)
        val results = analyzeSequence(detector) { i ->
            frame(i, width = 240, height = 180, region = region) { x, y ->
                110 + .01 * y + 16 * cos(2 * PI * (x - region.left) / 24 + .35 * i)
            }
        }
        assertTrue(results.last().isSuspected)
        assertEquals(FrameStripeAxis.COLUMNS, results.last().axis)
        assertEquals(region.width, results.last().measurement!!.periodicLumaComponent.size)
    }

    @Test fun warmupIsRequiredAfterLongGapOrTrackLoss() {
        for (gap in listOf(true, false)) {
            val detector = RealtimeBandingDetector()
            assertTrue(analyzeSequence(detector).last().isSuspected)
            if (!gap) {
                val noBand = detector.analyze(frame(8))
                assertFalse(noBand.isSuspected)
                assertNull(noBand.measurement)
                assertEquals(RealtimeResetReason.TRACK_LOST, noBand.resetReason)
            }
            val resumed = if (gap) detector.analyze(striped(9, timestamp = 1_000_000_000L))
                else detector.analyze(striped(9))
            assertFalse(resumed.isSuspected)
            assertEquals(1, resumed.temporal.historyFrames)
            if (gap) assertEquals(RealtimeResetReason.FRAME_GAP, resumed.resetReason)
        }
    }

    @Test fun staleAndDuplicateTimestampsDoNotChangeTrackerState() {
        val detector = RealtimeBandingDetector()
        val reference = RealtimeBandingDetector()
        for (i in 0..4) {
            detector.analyze(striped(i))
            reference.analyze(striped(i))
        }
        for (timestamp in listOf(0L, 4 * 33_333_333L)) {
            val stale = detector.analyze(striped(0, timestamp = timestamp))
            assertEquals(RealtimeDetectionStatus.STALE_FRAME, stale.status)
            assertNull(stale.measurement)
        }
        val expected = reference.analyze(striped(5))
        val actual = detector.analyze(striped(5))
        assertEquals(expected.temporal, actual.temporal)
        assertEquals(expected.measurement!!.phaseRadians, actual.measurement!!.phaseRadians, 0.0)
    }

    @Test fun newStreamMayRestartItsTimestampAndMustWarmUp() {
        val detector = RealtimeBandingDetector()
        analyzeSequence(detector)
        val result = detector.analyze(striped(0, stream = 1))
        assertEquals(RealtimeResetReason.GEOMETRY_OR_STREAM_CHANGED, result.resetReason)
        assertEquals(1, result.temporal.historyFrames)
        assertFalse(result.isSuspected)
    }

    @Test fun cropAndDimensionsChangesResetHistory() {
        for (changeSize in listOf(true, false)) {
            val detector = RealtimeBandingDetector()
            analyzeSequence(detector)
            val input = if (changeSize) striped(8, width = 192)
                else striped(8).copy(region = FrameRegion(8, 0, 152, 240))
            val result = detector.analyze(input)
            assertEquals(RealtimeResetReason.GEOMETRY_OR_STREAM_CHANGED, result.resetReason)
            assertFalse(result.isSuspected)
            assertEquals(1, result.temporal.historyFrames)
        }
    }

    @Test fun manualResetClearsAllTrackingAndAcceptsRestartedClock() {
        val detector = RealtimeBandingDetector()
        analyzeSequence(detector)
        detector.reset()
        val result = detector.analyze(striped(0))
        assertEquals(RealtimeResetReason.MANUAL, result.resetReason)
        assertEquals(1, result.temporal.historyFrames)
        assertFalse(result.isSuspected)
    }

    @Test fun exposureJumpAndLargeContentChangeInvalidateCurrentDecision() {
        for (exposureOnly in listOf(true, false)) {
            val detector = RealtimeBandingDetector()
            analyzeSequence(detector)
            val changed = if (exposureOnly) striped(8, base = 170.0) else
                frame(8) { x, y ->
                    110 + (if (x < 80) 65.0 else -65.0) + 14 * cos(2 * PI * y / 24 + .35 * 8)
                }
            val result = detector.analyze(changed)
            assertEquals(RealtimeDetectionStatus.UNSTABLE_SCENE, result.status)
            assertEquals(RealtimeResetReason.SCENE_OR_EXPOSURE_CHANGED, result.resetReason)
            assertNull(result.measurement)
            assertEquals(0, result.temporal.historyFrames)
        }
    }

    @Test fun phaseWrapDoesNotCreateFalseDiscontinuity() {
        val results = analyzeSequence(RealtimeBandingDetector(), 10) { striped(it, phase = 2.9 + .2 * it) }
        assertTrue(results.last().isSuspected)
        assertTrue(results.last().temporal.phaseTravelCycles < .3)
    }

    @Test fun genuinePeriodSwitchRestartsWarmupAndNeverReusesOldWaveform() {
        val detector = RealtimeBandingDetector()
        analyzeSequence(detector)
        val result = detector.analyze(striped(8, period = 40.0))
        assertEquals(40.0, result.measurement!!.periodPixels, 0.0)
        assertEquals(1, result.temporal.historyFrames)
        assertFalse(result.isSuspected)
    }

    @Test fun fullSearchIsPeriodicallyRefreshedWhileTracking() {
        val results = analyzeSequence(RealtimeBandingDetector(RealtimeDetectionConfig(fullSearchInterval = 4)), 12)
        assertEquals(listOf(0, 4, 8), results.indices.filter { results[it].searchMode == RealtimeSearchMode.FULL })
    }

    @Test fun noPhaseVariationMeansUnresolvedEvenWhenAmplitudeVaries() {
        val results = analyzeSequence(RealtimeBandingDetector(), 12) {
            striped(it, phase = .6, amplitude = 10.0 + (it % 3) * 3)
        }
        assertTrue(results.all { !it.isSuspected })
    }

    @Test fun belowMinimumPeriodCannotAliasIntoAcceptedLongerPeriod() {
        val results = analyzeSequence(RealtimeBandingDetector()) { striped(it, period = 3.0) }
        assertTrue(results.all { !it.isSuspected && it.measurement == null })
    }

    @Test fun shortAndOverBudgetAxisLengthsReturnInsufficientData() {
        for (input in listOf(frame(0, height = 48), frame(0, width = 24), frame(0, height = 2161))) {
            val result = RealtimeBandingDetector().analyze(input)
            assertEquals(RealtimeDetectionStatus.INSUFFICIENT_DATA, result.status)
            assertNull(result.measurement)
        }
    }

    @Test fun returnedComponentsAreIndependentSnapshots() {
        val detector = RealtimeBandingDetector()
        val first = detector.analyze(striped(0))
        val expected = first.measurement!!.periodicLumaComponent.copyOf()
        detector.analyze(striped(1))
        assertArrayEquals(expected, first.measurement.periodicLumaComponent, 0f)
        first.measurement.periodicLumaComponent.fill(200f)
        val result = detector.analyze(striped(2))
        assertTrue(result.measurement!!.periodicLumaComponent.all { abs(it) < 25 })
    }

    @Test fun fixedSeedDifferentPeriodsNoiseAndGradientsTrackWithoutFutureFrames() {
        for (period in listOf(8.0, 16.0, 24.0, 37.0, 64.0)) {
            val random = Random(7403)
            val results = analyzeSequence(RealtimeBandingDetector(), 10) { i ->
                frame(i, height = 320) { x, y ->
                    95 + .07 * y + .04 * x + 16 * cos(2 * PI * y / period + .3 * i) + random.nextDouble(-2.0, 2.0)
                }
            }
            assertTrue("period=$period status=${results.last().status}", results.last().isSuspected)
            assertEquals(period, results.last().measurement!!.periodPixels, 1.0)
        }
    }

    @Test fun invalidInputThrowsBeforeMutatingTheTracker() {
        val detector = RealtimeBandingDetector()
        val reference = RealtimeBandingDetector()
        detector.analyze(striped(0)); reference.analyze(striped(0))
        val good = striped(1)
        val invalid = listOf(
            good.copy(timestampNs = -1), good.copy(width = 0), good.copy(pixelStride = 0),
            good.copy(rowStride = 2), good.copy(buffer = ByteBuffer.allocate(4)),
            good.copy(region = FrameRegion(-1, 0, 100, 100)),
            good.copy(region = FrameRegion(0, 0, 0, 100)),
            good.copy(pixelStride = Int.MAX_VALUE, rowStride = Int.MAX_VALUE),
        )
        for (input in invalid) assertThrows(IllegalArgumentException::class.java) { detector.analyze(input) }
        assertEquals(reference.analyze(good).temporal, detector.analyze(good).temporal)
    }

    @Test fun invalidConfigurationIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { RealtimeDetectionConfig(minHistoryFrames = 9) }
        assertThrows(IllegalArgumentException::class.java) { RealtimeDetectionConfig(minPhaseTravelCycles = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { RealtimeDetectionConfig(minAmplitudeLuma = Double.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { RealtimeDetectionConfig(minPeriodPixels = 3) }
    }
}
