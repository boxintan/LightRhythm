package com.example.lightrhythm.camera

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class CurtainBandingTest {
    private val width = 640
    private val height = 480
    private val region = CurtainRegion.Default

    @Test fun sameFixedColorPatternIsLeftAloneButMovingBandsAreCorrected() {
        val engine = ProjectionBandingEngine()
        repeat(6) { index ->
            assertNull(engine.analyze(frame(index.toLong() + 1, phase = .5)).correction)
        }
        engine.reset()
        val history = (1L..6L).map { i -> engine.analyze(frame(i, phase = i * .7)) }
        val corrected = requireNotNull(history.last().correction)
        assertTrue(corrected.matches(6, height))
        assertFalse(corrected.matches(5, height))
        assertTrue(corrected.rgbGains.any { it < .98f })
        engine.reset()
        assertNull(engine.analyze(frame(7, phase = .2)).correction)
    }

    @Test fun stillEstimatesTheCapturedPhaseWithoutASequence() {
        val engine = ProjectionBandingEngine()
        val a = requireNotNull(engine.analyze(frame(1, .3), still = true).correction)
        val b = requireNotNull(engine.analyze(frame(2, 1.4), still = true).correction)
        assertFalse(a.rgbGains.contentEquals(b.rgbGains))
        assertTrue(b.matches(2, height))
        assertNull(engine.analyze(frame(3, .3, grayscale = true), still = true).correction)
    }

    @Test fun regionRejectsCrossingCornersAndKeepsItsSensorLocationOnRotation() {
        assertEquals(region, region.moveCorner(0, CurtainPoint(.99f, .99f)))
        val rotated = region.inSensorCoordinates(90)
        assertTrue(rotated.contains(.5f, .5f))
        assertEquals(0f, rotated.weight(.03f, .03f))
        assertEquals(1f, rotated.weight(.5f, .5f))
        assertEquals(.18f, rotated.corners.first().x, .0001f)
        assertEquals(.88f, rotated.corners.first().y, .0001f)
    }

    @Test fun failingOrMalformedAiPolicyFallsBackToTheRule() {
        val evidence = CurtainEvidence(70.0, .2, .8, 4, .01)
        val rule = FallbackCurtainStrength().strength(evidence)
        assertEquals(rule, FallbackCurtainStrength { error("model") }.strength(evidence))
        assertEquals(rule, FallbackCurtainStrength { Float.NaN }.strength(evidence))
        assertEquals(.35f, FallbackCurtainStrength { .35f }.strength(evidence))
    }

    private fun frame(id: Long, phase: Double, grayscale: Boolean = false): CurtainFrameInput =
        CurtainFrameInput(id, id * 60_000_000, FrameGeometry(width, height, 0), region) { y, pixels ->
            val wave = sin(2 * PI * y / 70 + phase)
            val r = (190 + 12 * wave).toInt()
            val g = (201 - 7 * wave).toInt()
            val b = (205 + 23 * wave).toInt()
            for (x in pixels.indices) {
                pixels[x] = if (grayscale) rgb(r, r, r) else rgb(r, g, b)
            }
        }

    private fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b
}
