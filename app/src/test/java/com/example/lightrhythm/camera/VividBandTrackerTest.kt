package com.example.lightrhythm.camera

import com.example.lightrhythm.restoration.BandPolicy
import com.example.lightrhythm.restoration.PreviewRestoration
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VividBandTrackerTest {
    private val width = 320
    private val height = 240
    private val tracker = VividBandTracker()
    private var time = 0L

    private fun frame(phase: Double, cycles: Double = 1.4, amplitude: Int = 68): IntArray {
        val pixels = IntArray(width * height) { 0xff202020.toInt() }
        for (y in 42 until 198) {
            val angle = phase + 2 * PI * cycles * (y - 42) / 156
            fun channel(k: Int) = (182 + amplitude * sin(angle + k * 2 * PI / 3)).roundToInt().coerceIn(0, 255)
            val rgb = (255 shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
            pixels.fill(rgb, y * width + 48, y * width + 272)
        }
        return pixels
    }

    private fun feed(pixels: IntArray, revision: Long = 1, exposureRevision: Long = 0): VividPreview? {
        time += 33_000_000L
        return tracker.update(pixels, width, height, time, revision, exposureRevision)
    }

    @Test fun staticRainbowAndSingleSlideCutAreNotMotion() {
        repeat(9) { assertNull(feed(frame(if (it < 4) 0.0 else 1.6))) }
    }

    @Test fun primaryDetectionLeavesMovingSaturatedFramesForTheTracker() {
        repeat(18) { i ->
            val pixels = frame(i * .18)
            assertNull(PreviewRestoration.estimate(pixels, width, height, null, false, false, useBandModel = true))
            val result = feed(pixels)
            if (i < 3) assertNull(result) else assertTrue(result != null)
        }
    }

    @Test fun clippedWideRainbowNeedsMotionAndKeepsEffectiveGain() {
        // A saturated projector can clip individual channels. The ordinary slide
        // classifier used to reset this sequence before motion could accumulate.
        val still = frame(0.0, cycles = 1.0, amplitude = 105)
        repeat(8) { assertNull(feed(still)) }
        tracker.reset()
        repeat(12) { i ->
            val pixels = frame(i * 1.3, cycles = 1.0, amplitude = 105)
            assertNull(PreviewRestoration.estimate(pixels, width, height, null, false, false, useBandModel = true))
            val result = feed(pixels)
            if (i < 2) assertNull(result) else {
                val decision = requireNotNull(result?.maps?.bandDecision)
                assertTrue(!decision.columns && decision.probability >= .9f)
                assertTrue(decision.gain in 1f..BandPolicy.MAX_GAIN)
            }
        }
    }

    @Test fun malformedVividFeaturesCannotProvideMotionEvidence() {
        assertNull(BandPolicy.predictVivid(null))
        assertNull(BandPolicy.predictVivid(FloatArray(7)))
        assertNull(BandPolicy.predictVivid(FloatArray(12) { Float.NaN }))
    }

    @Test fun slowMovingRainbowBuildsEvidenceWithoutCountingStationaryJitter() {
        repeat(12) { assertNull(feed(frame(if (it % 2 == 0) .12 else -.12))) }
        tracker.reset()
        // Net displacement can exceed the threshold even though the last step reverses.
        for (phase in listOf(0.0, .24, .48, .37)) assertNull(feed(frame(phase)))
        for (step in listOf(.18, -.18)) {
            tracker.reset()
            repeat(3) { assertNull(feed(frame(it * step))) }
            for (i in 3 until 18) assertTrue("Missing slow drift at $i, step $step", feed(frame(i * step)) != null)
        }
    }

    @Test fun animatedInsetOnAStaticRainbowIsNotProjectorMotion() {
        val background = frame(0.0)
        repeat(10) { index ->
            val pixels = background.copyOf()
            val inset = frame(if (index % 2 == 0) .4 else -.4)
            for (y in 42 until 198) {
                val start = y * width + 128
                inset.copyInto(pixels, start, start, start + 64)
            }
            assertNull(feed(pixels))
        }
    }

    private fun splitFrame(leftPhase: Double, rightPhase: Double, splitX: Int): IntArray {
        val pixels = frame(leftPhase)
        val right = frame(rightPhase)
        for (y in 42 until 198) {
            val start = y * width + splitX
            right.copyInto(pixels, start, start, y * width + 272)
        }
        return pixels
    }

    @Test fun opposingAnimationAcrossTheScreenIsNotProjectorMotion() {
        // The larger pane dominates the fitted map at 60/40 and 70/30 splits.
        for (splitX in listOf(183, 205)) {
            tracker.reset()
            repeat(8) { i ->
                val phase = if (i % 2 == 0) .30 else -.30
                val pixels = splitFrame(phase, -phase, splitX)
                assertNull(PreviewRestoration.estimate(pixels, width, height, null, false, false, useBandModel = true))
                assertNull(feed(pixels))
            }
        }
    }

    @Test fun commonMotionSurvivesASmallPhaseOffsetBetweenPanes() {
        repeat(8) { i ->
            val phase = i * 1.3
            val result = feed(splitFrame(phase, phase + .1, 183))
            if (i < 2) assertNull(result) else assertTrue(result != null)
        }
    }

    @Test fun shutterChangesAndLongGapsRequireFreshEvidence() {
        repeat(5) { assertNull(feed(frame(it * 1.3), exposureRevision = it.toLong())) }
        assertNull(feed(frame(6.5), exposureRevision = 4L))
        assertTrue(feed(frame(7.8), exposureRevision = 4L) != null)
        time += 150_000_000L
        assertNull(feed(frame(9.1), exposureRevision = 4L))
        assertNull(feed(frame(10.4), exposureRevision = 4L))
    }

    @Test fun solidColorFlashesAndSubtleTintAreNotVividBands() {
        repeat(8) { assertNull(feed(frame(it * 1.3, cycles = 0.0))) }
        repeat(8) { assertNull(feed(frame(it * 1.3, amplitude = 8))) }
    }

    @Test fun movingRainbowOnlyModifiesTheLocatedScreen() {
        assertNull(feed(frame(0.0)))
        assertNull(feed(frame(1.3)))
        val result = (2..8).firstNotNullOf { feed(frame(it * 1.3)) }
        val maps = result.maps
        assertTrue(maps.vivid && maps.bandDecision != null)
        assertTrue(result.region.contains(.5f, .5f))
        var covered = 0
        for (i in 0 until maps.width * maps.height) {
            if (maps.colorMap[i * 4 + 2] == 0f) continue
            val x = (i % maps.width + .5f) / maps.width
            val y = (i / maps.width + .5f) / maps.height
            assertTrue(result.region.contains(x, y))
            assertTrue(x in 0.15f..0.85f && y in 0.175f..0.825f)
            covered++
        }
        assertTrue(covered > maps.width * maps.height / 8)
    }

    @Test fun resetAndSelectionChangeDiscardMotionHistory() {
        for (revision in 1L..2L) {
            assertNull(feed(frame(0.0), revision))
            assertNull(feed(frame(1.3), revision))
            (2..8).firstNotNullOf { feed(frame(it * 1.3), revision) }
        }
        tracker.reset()
        assertNull(feed(frame(0.0), 2L))
        assertNull(feed(frame(1.3), 2L))
    }
}
