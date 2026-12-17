package com.example.lightrhythm.camera

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test

class VividMotionTest {
    private val tracker = VividBandTracker()
    private var time = 0L

    private fun feed(phase: Double, amplitude: Int = 68): Boolean {
        val pixels = IntArray(320 * 240) { 0xff202020.toInt() }
        for (y in 42 until 198) {
            val angle = phase + 2 * PI * 1.4 * (y - 42) / 156
            fun channel(k: Int) = (182 + amplitude * sin(angle + k * 2 * PI / 3)).roundToInt().coerceIn(0, 255)
            val rgb = (255 shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
            pixels.fill(rgb, y * 320 + 48, y * 320 + 272)
        }
        time += 33_000_000L
        return tracker.update(pixels, 320, 240, time, 1L) != null
    }

    @Test fun steadyDriftSurvivesInBothDirectionsAndNearHalfACycle() {
        for (step in listOf(.18, -.18, 1.3, -1.3, 3.0)) {
            tracker.reset()
            val warmup = if (kotlin.math.abs(step) < .2) 3 else 2
            repeat(18) { i -> assertEquals("step=$step frame=$i", i >= warmup, feed(i * step)) }
        }
    }

    @Test fun clippedRollCrossesASingleNearHalfTurnAndDuplicateWithoutRewarming() {
        // Clipping weakens the slope match on the long step. The duplicate
        // afterwards must not turn one ambiguous step into three missed frames.
        val phases = listOf(1.3, 2.6, 3.9, 6.9, 6.9, 8.2, 9.5)
        phases.forEachIndexed { index, phase ->
            assertEquals("frame=$index", index >= 2, feed(phase, 95))
        }
    }

    @Test fun previousRollDoesNotLicenseAStationaryPulseOrAlternatingSlides() {
        fun warmUp() {
            tracker.reset()
            assertEquals(false, feed(1.3, 95))
            assertEquals(false, feed(2.6, 95))
            assertEquals(true, feed(3.9, 95))
        }
        warmUp()
        repeat(10) { assertEquals(false, feed(3.9, if (it % 2 == 0) 61 else 106)) }
        warmUp()
        assertEquals(true, feed(6.9, 95))
        repeat(10) { assertEquals(false, feed(if (it % 2 == 0) 3.9 else 6.9, 95)) }
    }

    @Test fun flashingSaturationWithoutTravelIsNotRolling() {
        repeat(18) { i -> assertEquals(false, feed(0.0, if (i % 2 == 0) 61 else 106)) }
        tracker.reset()
        repeat(18) { i -> assertEquals(false, feed(0.0, (85 + 24 * sin(i.toDouble())).roundToInt())) }
    }

    @Test fun alternatingStatesDoNotAccumulateMotionEvenWithDuplicates() {
        for (hold in 1..2) {
            tracker.reset()
            repeat(18) { i -> assertEquals(false, feed(if (i / hold % 2 == 0) .7 else -.7)) }
        }
        tracker.reset()
        assertEquals(7, (0 until 18).count { feed((it / 2) * 1.3) })
    }
}
