package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.*
import kotlin.random.Random

class RealtimeMoireMonitorTest {
    private fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or
        (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    private fun pattern(x: Int, y: Int): Int {
        val wave = (18 * sin(2 * PI * (y / 15.0 + x * x / 18000.0))).roundToInt()
        return rgb(185 + wave, 185, 185 - wave)
    }
    private fun frame(index: Int, width: Int = 384, height: Int = 384,
        timestamp: Long = index * 110_000_000L, region: FrameRegion = FrameRegion(0, 0, width, height),
        pixel: (Int, Int) -> Int = ::pattern): LumaFrame {
        val pixels = IntArray(width * height) { pixel(it % width, it / width) }
        return LumaFrame(timestamp, width, height, ByteBuffer.allocate(pixels.size), width,
            region = region, color = ArgbColorPixels(pixels, width))
    }

    @Test fun aCompleteRecentNegativeScanIsRequiredBeforeReportingNoClearMoire() {
        val monitor = RealtimeMoireMonitor()
        val clean = frame(0) { _, _ -> rgb(185, 185, 185) }
        for (i in 0 until 8) {
            val result = monitor.analyze(clean.copy(timestampNs = i * 110_000_000L))
            assertEquals(RealtimeMoireStatus.SCANNING, result.status)
            assertEquals(i + 1, result.testedCells)
            assertTrue(result.didScan)
        }
        val last = monitor.analyze(clean.copy(timestampNs = 8 * 110_000_000L))
        assertEquals(RealtimeMoireStatus.NO_CLEAR_MOIRE, last.status)
        assertEquals(9, last.testedCells)
    }

    @Test fun recurringChromaAccumulatesIndependentCellsAndKeepsTheirTimes() {
        val monitor = RealtimeMoireMonitor()
        val source = frame(0)
        val results = (0 until 12).map { monitor.analyze(source.copy(timestampNs = it * 110_000_000L)) }
        assertFalse(results.first().isSuspected)
        assertTrue(results.any { it.isSuspected })
        val last = results.last()
        assertTrue(last.observations.all { it.timestampNs <= last.timestampNs })
        assertTrue(hasIndependentMoireSupport(last.observations.map { it.tile }))
        assertTrue(last.observations.all { it.tile.x >= 0 && it.tile.y >= 0 && it.tile.x + it.tile.size <= 384 && it.tile.y + it.tile.size <= 384 })
        assertTrue(last.observations.size <= 9)
    }

    @Test fun schedulingSkipsExpensiveScansWithoutCallingSkippedFramesClean() {
        val monitor = RealtimeMoireMonitor()
        val source = frame(0)
        val first = monitor.analyze(source)
        val skipped = monitor.analyze(source.copy(timestampNs = 30_000_000))
        assertFalse(skipped.didScan)
        assertEquals(first.testedCells, skipped.testedCells)
        assertNotEquals(RealtimeMoireStatus.NO_CLEAR_MOIRE, skipped.status)
        assertEquals(first.latestObservationTimestampNs, skipped.latestObservationTimestampNs)
        assertTrue(monitor.analyze(source.copy(timestampNs = 110_000_000)).didScan)
    }

    @Test fun timestampOriginDoesNotChangeScanScheduling() {
        fun sequence(origin: Long): List<Boolean> {
            val monitor = RealtimeMoireMonitor()
            val source = frame(0) { _, _ -> rgb(180, 180, 180) }
            return (0 until 20).map { monitor.analyze(source.copy(timestampNs = origin + it * 33_333_333L)).didScan }
        }
        assertEquals(sequence(0), sequence(1_000_000_000_000))
    }

    @Test fun missingColorSmallFramesAndStaleFramesAreNotNegativeResults() {
        val monitor = RealtimeMoireMonitor()
        assertEquals(RealtimeMoireStatus.NO_COLOR_DATA, monitor.analyze(frame(0).copy(color = null)).status)
        assertEquals(RealtimeMoireStatus.INSUFFICIENT_DATA, monitor.analyze(frame(1, 128, 128)).status)
        val source = frame(2)
        monitor.analyze(source)
        val stale = monitor.analyze(source)
        assertEquals(RealtimeMoireStatus.STALE_FRAME, stale.status)
        assertFalse(stale.didScan)
    }

    @Test fun staleFramesDoNotDamageFutureEvidence() {
        val a = RealtimeMoireMonitor(); val b = RealtimeMoireMonitor()
        val source = frame(0)
        repeat(5) { i -> a.analyze(source.copy(timestampNs = i * 110_000_000L)); b.analyze(source.copy(timestampNs = i * 110_000_000L)) }
        a.analyze(source.copy(timestampNs = 1))
        val actual = a.analyze(source.copy(timestampNs = 550_000_000))
        val expected = b.analyze(source.copy(timestampNs = 550_000_000))
        assertEquals(expected.status, actual.status)
        assertEquals(expected.observations, actual.observations)
    }

    @Test fun gapStreamGeometryAndManualResetClearOldPositiveTiles() {
        for (mode in 0..3) {
            val monitor = RealtimeMoireMonitor()
            val source = frame(0)
            repeat(10) { monitor.analyze(source.copy(timestampNs = it * 110_000_000L)) }
            val changed = when (mode) {
                0 -> source.copy(timestampNs = 2_000_000_000L)
                1 -> source.copy(timestampNs = 0, streamId = 1)
                2 -> source.copy(timestampNs = 1_100_000_000L, region = FrameRegion(16, 16, 368, 368))
                else -> { monitor.reset(); source }
            }
            val result = monitor.analyze(changed)
            assertFalse(result.isSuspected)
            assertEquals(1, result.testedCells)
            assertNotNull(result.resetReason)
        }
    }

    @Test fun largeContentChangeImmediatelyInvalidatesPreviousScene() {
        val monitor = RealtimeMoireMonitor()
        repeat(10) { monitor.analyze(frame(it)) }
        val changed = monitor.analyze(frame(10) { _, _ -> rgb(50, 50, 50) })
        assertEquals(RealtimeMoireStatus.SCENE_CHANGED, changed.status)
        assertTrue(changed.observations.isEmpty())
        assertFalse(changed.isSuspected)
    }

    @Test fun expiredCellsCannotBeMixedIntoACompleteNegativeScan() {
        val monitor = RealtimeMoireMonitor(RealtimeMoireConfig(maxEvidenceAgeNs = 300_000_000,
            maxFrameGapNs = 300_000_000))
        val source = frame(0) { _, _ -> rgb(180, 180, 180) }
        repeat(12) { i ->
            val result = monitor.analyze(source.copy(timestampNs = i * 110_000_000L))
            assertTrue(result.testedCells <= 3)
            assertNotEquals(RealtimeMoireStatus.NO_CLEAR_MOIRE, result.status)
        }
    }

    @Test fun oneLocalPatternDoesNotSupplyThreeSpatialVotes() {
        val monitor = RealtimeMoireMonitor()
        val source = frame(0, 512, 512) { x, y ->
            val wave = if (x in 40..140 && y in 40..140) (20 * sin(2 * PI * y / 12)).roundToInt() else 0
            rgb(180 + wave, 180, 180 - wave)
        }
        repeat(14) { assertFalse(monitor.analyze(source.copy(timestampNs = it * 110_000_000L)).isSuspected) }
    }

    @Test fun broadColorAndTintedNeutralTextureAreNotFineColorRecurrence() {
        for (mode in 0..1) {
            val monitor = RealtimeMoireMonitor()
            val source = frame(0, 512, 512) { _, y ->
                if (mode == 0) { val v = (20 * sin(2 * PI * y / 512)).toInt(); rgb(185 + v, 185, 185 - v) }
                else { val light = (140 + 60 * sin(2 * PI * y / 17)).roundToInt(); rgb(light + 42, light + 14, light) }
            }
            repeat(12) { assertFalse(monitor.analyze(source.copy(timestampNs = it * 110_000_000L)).isSuspected) }
        }
    }

    @Test fun independentNoiseDoesNotCreateStableSpatialRecurrence() {
        val random = Random(9551)
        val source = frame(0) { _, _ -> rgb(180 + random.nextInt(-20, 21), 180, 180 + random.nextInt(-20, 21)) }
        val monitor = RealtimeMoireMonitor()
        repeat(12) { assertFalse(monitor.analyze(source.copy(timestampNs = it * 110_000_000L)).isSuspected) }
    }

    @Test fun cleanRefreshEventuallyRemovesOldCandidatesWithoutHoldingAnAlarm() {
        val monitor = RealtimeMoireMonitor(RealtimeMoireConfig(maxSceneDifference = 1.0))
        val source = frame(0)
        repeat(12) { monitor.analyze(source.copy(timestampNs = it * 110_000_000L)) }
        val clean = frame(12) { _, _ -> rgb(185, 185, 185) }
        var last = monitor.analyze(clean)
        for (i in 13..23) last = monitor.analyze(clean.copy(timestampNs = i * 110_000_000L))
        assertEquals(RealtimeMoireStatus.NO_CLEAR_MOIRE, last.status)
        assertTrue(last.observations.isEmpty())
    }

    @Test fun sourceRoiOffsetsAndInputOwnershipArePreserved() {
        val monitor = RealtimeMoireMonitor()
        val source = frame(0, region = FrameRegion(30, 40, 350, 360))
        val pixels = (source.color as ArgbColorPixels).pixels
        val before = pixels.copyOf()
        var last = monitor.analyze(source)
        repeat(12) { last = monitor.analyze(source.copy(timestampNs = (it + 1) * 110_000_000L)) }
        assertArrayEquals(before, pixels)
        assertTrue(last.observations.all { it.tile.x >= 30 && it.tile.y >= 40 && it.tile.x + it.tile.size <= 350 && it.tile.y + it.tile.size <= 360 })
        assertEquals(0, source.buffer.position())
    }

    @Test fun incrementalKernelMatchesFullGridWithoutChangingPhotoPredicates() {
        val width = 384; val height = 384
        val pixels = IntArray(width * height) { pattern(it % width, it / width) }
        val read: PixelTileReader = { x, y, w, h, out ->
            for (row in 0 until h) pixels.copyInto(out, row * w, (y + row) * width + x, (y + row) * width + x + w)
        }
        val sizes = intArrayOf(16, 32, 64)
        val full = analyzeMoireCells(width, height, 3, IntArray(9) { it }, sizes, read)
        val partial = (0..8).flatMap { analyzeMoireCells(width, height, 3, intArrayOf(it), sizes, read).tiles }
        assertEquals(full.tiles, partial)
    }

    @Test fun invalidColorInputDoesNotAdvanceScheduling() {
        val monitor = RealtimeMoireMonitor()
        val source = frame(0)
        monitor.analyze(source)
        assertThrows(IllegalArgumentException::class.java) {
            monitor.analyze(source.copy(timestampNs = 110_000_000,
                color = ArgbColorPixels(IntArray(4), source.width)))
        }
        val result = monitor.analyze(source.copy(timestampNs = 110_000_000))
        assertEquals(2, result.testedCells)
    }
}
