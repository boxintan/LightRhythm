package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import java.nio.ByteBuffer
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class RealtimeRollingLumaTest {
    private fun image(index: Int, phase: Double = index * .35, amplitude: Double = 4.0,
        cycles: Double = 3.0, contentShift: Double = 0.0, anchors: Boolean = true,
        gain: Double = 1.0, partial: Boolean = false, timestamp: Long = index * 50_000_000L,
        transposed: Boolean = false): LumaFrame {
        val w = 512; val h = 384; val stride = if (transposed) h else w
        val data = ByteBuffer.allocate(w * h + 19)
        for (y in 0 until h) for (x in 0 until w) {
            val world = y - contentShift
            val glyph = anchors && x > w * .62 &&
                ((x / 12 * 17 + floor(world / 13).toInt() * 13).mod(11) < 4)
            val base = if (glyph) 70.0 else 185 + .01 * world + .006 * x
            val wave = if (partial && x >= w / 2) 0.0 else amplitude * cos(2 * PI * cycles * world / h + phase)
            val at = 7 + if (transposed) x * h + y else y * w + x
            data.put(at, ((base + wave) * gain).roundToInt().coerceIn(0, 255).toByte())
        }
        data.position(7); data.limit(7 + w * h)
        return LumaFrame(timestamp, if (transposed) h else w, if (transposed) w else h,
            data.asReadOnlyBuffer(), stride)
    }
    private fun run(count: Int = 30, axis: FrameStripeAxis = FrameStripeAxis.ROWS,
        make: (Int) -> LumaFrame = { image(it) }): List<RollingLumaEvidence> {
        val detector = RealtimeRollingLuma(axis)
        return (0 until count).map { detector.analyze(make(it)) }
    }

    @Test fun broadRollingLuminanceUsesRegisteredMultiFrameEvidence() {
        for (cycles in listOf(2.0, 3.0, 5.0)) {
            val results = run { image(it, cycles = cycles) }
            assertFalse(results.take(4).any { it.isSuspected })
            assertTrue("cycles=$cycles", results.count { it.isSuspected } >= 10)
            assertTrue(results.filter { it.isSuspected }.all {
                it.supportingStrips >= 3 && it.explainedFraction >= .65 && it.historyScans >= 4 && it.phaseTravelCycles >= .08
            })
        }
    }
    @Test fun partialBandsCanAgreeAcrossSeveralBackgroundStrips() {
        assertTrue(run { image(it, partial = true) }.any { it.isSuspected })
    }
    @Test fun aFrozenBandedSceneDoesNotAcquireRollingEvidence() {
        assertTrue(run { image(it, phase = .6, amplitude = 20.0) }.none { it.isSuspected })
    }
    @Test fun cameraTranslationOfStaticBandsIsCompensatedWithSceneAnchors() {
        for (speed in listOf(-4.0, -1.0, .5, 1.0, 2.0, 4.0)) {
            assertTrue("speed=$speed", run { image(it, phase = .6, amplitude = 12.0,
                contentShift = it * speed) }.none { it.isSuspected })
        }
    }
    @Test fun featurelessTranslationRemainsUnresolved() {
        val results = run { image(it, anchors = false) }
        assertTrue(results.none { it.isSuspected })
        assertTrue(results.any { it.status == RollingLumaStatus.CONTENT_UNRESOLVED })
    }
    @Test fun globalExposureChangesOnStaticContentAreNotRollingBands() {
        assertTrue(run { image(it, amplitude = 0.0, gain = 1 + .10 * sin(it * .25)) }.none { it.isSuspected })
    }
    @Test fun stationaryContrastBreathingIsNotPhaseTravel() {
        assertTrue(run(45) { image(it, phase = .6, amplitude = 8 + 6 * sin(it * .3)) }.none { it.isSuspected })
    }
    @Test fun oneAbruptPhaseChangeDoesNotCountAsSustainedRolling() {
        assertTrue(run { image(it, phase = if (it < 8) 0.0 else 1.1) }.none { it.isSuspected })
    }
    @Test fun stoppingPhaseTravelExpiresOldEvidence() {
        val results = run(45) { image(it, phase = minOf(it, 18) * .35) }
        assertTrue(results.take(18).any { it.isSuspected })
        assertFalse(results.last().isSuspected)
    }
    @Test fun timestampOriginAndFrameRateDoNotCreateMotion() {
        val a = run { image(it) }
        val b = run { image(it, timestamp = 4_000_000_000L + it * 50_000_000L) }
        assertEquals(a.map { it.status }, b.map { it.status })
        val monitor = RealtimeRollingLuma(FrameStripeAxis.ROWS)
        val first = monitor.analyze(image(0))
        val skipped = monitor.analyze(image(0, timestamp = 16_666_667L))
        assertEquals(first.timestampNs, skipped.timestampNs)
        assertFalse(skipped.didScan)
    }
    @Test fun staleGapStreamAndManualResetCannotReuseOldPositiveEvidence() {
        val monitor = RealtimeRollingLuma(FrameStripeAxis.ROWS)
        repeat(20) { monitor.analyze(image(it)) }
        assertEquals(RollingLumaStatus.STALE_FRAME, monitor.analyze(image(1)).status)
        assertEquals(RollingLumaStatus.WARMING_UP,
            monitor.analyze(image(30, timestamp = 3_000_000_000)).status)
        assertFalse(monitor.analyze(image(31, timestamp = 3_100_000_000).copy(streamId = 9)).isSuspected)
        monitor.reset()
        assertEquals(RollingLumaStatus.WARMING_UP, monitor.analyze(image(32)).status)
    }
    @Test fun axisTransposeAndInputOwnershipArePreserved() {
        val frame = image(0); val before = ByteArray(frame.buffer.remaining())
        frame.buffer.duplicate().get(before)
        val monitor = RealtimeRollingLuma(FrameStripeAxis.ROWS); monitor.analyze(frame)
        val after = ByteArray(frame.buffer.remaining()); frame.buffer.duplicate().get(after)
        assertArrayEquals(before, after)
        assertEquals(7, frame.buffer.position())
        assertTrue(run(axis = FrameStripeAxis.COLUMNS) { image(it, transposed = true) }.any { it.isSuspected })
    }
    @Test fun publicDetectorPromotesRollingDecisionWithoutInventingCorrectionGains() {
        val monitor = RealtimeBandingDetector()
        val results = (0 until 30).map { monitor.analyze(image(it)) }
        assertTrue(results.any { it.status == RealtimeDetectionStatus.SUSPECTED_ROLLING_LUMA && it.isSuspected })
        assertTrue(results.filter { it.rollingLuma.isSuspected }.all {
            it.luminanceStatus == RealtimeDetectionStatus.SUSPECTED_ROLLING_LUMA && it.rollingLuma.timestampNs!! <= it.timestampNs
        })
    }
    @Test fun independentNoiseAndSingleStripChangesCannotVoteAsWideRollingBands() {
        val random = Random(2037)
        val monitor = RealtimeRollingLuma(FrameStripeAxis.ROWS)
        repeat(30) { i ->
            val pixels = ByteArray(512 * 384) { (160 + random.nextInt(-18, 19)).toByte() }
            val result = monitor.analyze(LumaFrame(i * 50_000_000L, 512, 384, ByteBuffer.wrap(pixels), 512))
            assertFalse(result.isSuspected)
        }
        val narrow = RealtimeRollingLuma(FrameStripeAxis.ROWS)
        repeat(30) { i ->
            val original = image(i, amplitude = 0.0)
            val bytes = ByteArray(original.buffer.remaining()); original.buffer.duplicate().get(bytes)
            for (y in 0 until 384) for (x in 0 until 64) bytes[y * 512 + x] =
                (185 + 8 * cos(6 * PI * y / 384 + i * .35)).roundToInt().toByte()
            assertFalse(narrow.analyze(original.copy(buffer = ByteBuffer.wrap(bytes))).isSuspected)
        }
    }
    @Test fun aCutAfterPositiveEvidenceCannotInheritTheVerdict() {
        val monitor = RealtimeRollingLuma(FrameStripeAxis.ROWS)
        val results = (0 until 20).map { monitor.analyze(image(it)) }
        assertTrue(results.any { it.isSuspected })
        val random = Random(4721)
        val source = ByteArray(512 * 384) { random.nextInt(50, 230).toByte() }
        val changed = monitor.analyze(LumaFrame(1_000_000_000L, 512, 384, ByteBuffer.wrap(source), 512))
        assertEquals(RollingLumaStatus.CONTENT_UNRESOLVED, changed.status)
        assertFalse(changed.isSuspected)
    }
    @Test fun selectedRegionClientsCanDisableTheDuplicateRollingBranch() {
        val detector = RealtimeBandingDetector(RealtimeDetectionConfig(enableRollingLuma = false))
        repeat(20) { assertFalse(detector.analyze(image(it)).rollingLuma.isSuspected) }
    }
}
