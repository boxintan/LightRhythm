package com.example.lightrhythm.restoration

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class BandPolicyTest {
    @Test fun exportedNetworkMatchesTrainingInferenceAndRejectsInvalidInputs() {
        // First generated training candidate, used only for float/export parity.
        val x = floatArrayOf(24.872467f, 1.6168977f, .28910655f, .9658138f, .59938776f,
            .097940095f, .29017317f, 0f, .18223476f, 27.145964f, .94229466f, 1.2760465f)
        val out = requireNotNull(BandPolicy.predict(x, false))
        assertEquals(.99999903f, out.probability, 1e-5f)
        assertEquals(1.1435571f, out.gain, 1e-5f)
        assertNull(BandPolicy.predict(null, false))
        assertNull(BandPolicy.predict(FloatArray(7), false))
        x[2] = Float.NaN
        assertNull(BandPolicy.predict(x, false))
        x[2] = Float.POSITIVE_INFINITY
        assertNull(BandPolicy.predict(x, false))
    }

    @Test fun confidentAxisCanNeedLessCorrectionOrNoAdjustment() {
        // Paired training fixtures 21 and 22. The first contains tinted sections
        // with a least-squares gain of 0.427. The second is near the neutral target.
        val sections = floatArrayOf(18.338163f, 1.9090027f, .4442939f, .42260784f, .53825176f,
            .19462433f, 1.6421206f, .33500117f, .61036545f, 26.66218f, .82202667f, 1.1460556f)
        val header = floatArrayOf(26.265947f, 1.5788674f, .2604175f, .50376487f, .17268187f,
            .08318028f, 1.01085f, .11269668f, .21678437f, 19.15498f, .8964272f, 1.1898855f)
        val reduced = requireNotNull(BandPolicy.predict(sections, false))
        val neutral = requireNotNull(BandPolicy.predict(header, false))
        assertTrue(reduced.probability > .99f && neutral.probability > .99f)
        assertEquals(.813474f, reduced.gain, 1e-5f)
        assertEquals(1f, neutral.gain, 0f)
    }

    private fun slide(tint: (Int, Int) -> Int) = IntArray(240 * 180) { i ->
        val y = i / 240
        val x = i % 240
        val gray = if (y % 19 in 3..7 && x % 11 in 1..4) 48 else 211
        val b = tint(x, y)
        (255 shl 24) or ((gray - b / 3) shl 16) or ((gray - b / 5) shl 8) or (gray + b)
    }

    private fun maps(scene: IntArray, enabled: Boolean) =
        PreviewRestoration.estimate(scene, 240, 180, null, false, false, useBandModel = enabled)

    @Test fun selectsActualCandidateAxisWithoutChangingSharedMapOrSource() {
        for (columns in listOf(false, true)) {
            val pixels = slide { x, y ->
                val position = if (columns) x / 240.0 else y / 180.0
                (22 * sin(2 * PI * position * 2.4)).roundToInt()
            }
            val source = pixels.copyOf()
            val old = requireNotNull(maps(pixels, false))
            val new = requireNotNull(maps(pixels, true))
            val decision = requireNotNull(new.bandDecision)
            assertNull(old.bandDecision)
            assertArrayEquals(old.colorMap, new.colorMap, 0f)
            assertEquals(columns, decision.columns)
            assertTrue("wave $decision", decision.probability > .80f && decision.gain in 1f..BandPolicy.MAX_GAIN)
            assertArrayEquals(source, pixels)
        }
    }

    @Test fun protectsAFlatColoredHeaderThatTheRuleWouldCorrect() {
        val scene = slide { _, y -> if (y in 31..62) 22 else 0 }
        val map = requireNotNull(maps(scene, true))
        val decision = requireNotNull(map.bandDecision)
        assertTrue(map.colorMap.any { it > 2f })
        assertTrue("header $decision", decision.gain < .25f)
        assertNull(maps(slide { _, _ -> 0 }, true)?.bandDecision)
    }

    @Test fun moireBypassesBandPolicy() {
        val scene = slide { x, y -> (18 * sin(2 * PI * (x / 20.0 + y*y / 2500.0))).roundToInt() }
        val result = requireNotNull(maps(scene, true))
        assertTrue(result.moire)
        assertNull(result.bandDecision)
    }

    @Test fun smoothsOnlyAdjacentDecisionsForTheSameViewAndDirection() {
        val history = BandGainHistory()
        val a = BandDecision(.98f, 1.02f, false)
        val b = a.copy(gain = 1.16f)
        assertEquals(a.gain, history.update(a, 0, 1, 1, 0), 0f)
        val gain = history.update(b, 33_000_000, 1, 1, 0)
        assertTrue(gain > a.gain && gain < b.gain)
        assertEquals(a.gain, history.update(a, 66_000_000, 2, 1, 0), 0f)
        assertEquals(b.gain, history.update(b, 99_000_000, 2, 2, 0), 0f)
        assertEquals(a.gain, history.update(a.copy(columns = true), 132_000_000, 2, 2, 0), 0f)
        assertEquals(1f, history.update(null, 165_000_000, 2, 2, 0), 0f)
        assertEquals(b.gain, history.update(b, 198_000_000, 2, 2, 0), 0f)
        assertEquals(a.gain, history.update(a, 231_000_000, 2, 2, 1), 0f)
        assertEquals(b.gain, history.update(b, 600_000_000, 2, 2, 1), 0f)
        assertEquals(0f, history.update(a.copy(gain = 0f), 630_000_000, 2, 2, 1), 0f)
    }
}
