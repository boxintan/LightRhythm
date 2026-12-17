package com.example.lightrhythm.restoration

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class SlideColorGuardTest {
    @Test fun exportedGuardMatchesNumpyAndInvalidFeaturesAreNeutral() {
        // Seed 100393 in the guard training split. Non-saturated output tests layer ordering.
        val features = floatArrayOf(.31460017f, .5627468f, .5590439f, 10.618352f, .022993356f,
            1.4963759f, .015745502f, .99996316f, .81390774f, 1.6350483f, .32302836f,
            .53490365f, .8837099f, 1.1621853f)
        assertEquals(.35520252f, slideColorMultiplier(features), 1e-5f)
        assertEquals(1f, slideColorMultiplier(null), 0f)
        assertEquals(1f, slideColorMultiplier(FloatArray(3)), 0f)
        features[0] = Float.NaN
        assertEquals(1f, slideColorMultiplier(features), 0f)
    }

    // Force the same proposed map on both axes to isolate the guard from candidate selection.
    private fun proposal(columns: Boolean, panels: Boolean): RestorationPlan {
        val w = 192
        val h = 144
        val blue = FloatArray(w * h)
        val pixels = IntArray(w * h) { i ->
            val t = if (columns) (i % w).toDouble() / w else (i / w).toDouble() / h
            val wave = (sin(4 * PI * t) * if (panels) 4 else 19).roundToInt()
            val tint = wave + if (!panels) 0 else if ((t * 4).toInt() % 2 == 0) 18 else -18
            blue[i] = -.92f * tint
            (255 shl 24) or (210 shl 16) or ((210 - tint / 5) shl 8) or (210 + tint)
        }
        val image = AnalysisImage.create(pixels, w, h, 256, null)
        val shape = floatArrayOf(18f, 1.8f, .4f, .4f, .5f, .2f, 1.7f, .36f, .6f, 27f, .84f, 1.15f)
        val band = ColorBandCorrection(blue, FloatArray(w*h), null, columns, shape,
            BandDecision(.999f, .81f, columns))
        return RestorationPlan(image, band, null, null, listOf(RestorationMode.COLOR_BANDS),
            FloatArray(w * h) { 1f })
    }

    @Test fun protectsPanelsWithoutChangingMapOrAxis() {
        for (columns in listOf(false, true)) {
            val plan = proposal(columns, panels = true)
            val original = plan.color!!.blue.copyOf()
            val decision = requireNotNull(plan.guardedBandDecision())
            assertEquals(columns, decision.columns)
            assertTrue("panels: $decision", decision.gain in 0f..0.4f)
            assertArrayEquals(original, plan.color.blue, 0f)
            val wave = proposal(columns, panels = false)
            assertTrue(requireNotNull(wave.guardedBandDecision()).gain in .7f.. .81f)
        }
    }

    @Test fun sparseSupportCannotOverrideOriginalGain() {
        val plan = proposal(columns = true, panels = true)
        val mask = requireNotNull(plan.colorWeight)
        for (i in mask.indices) if (i >= mask.size / 4) mask[i] = 0f
        assertSame(plan.color!!.decision, plan.guardedBandDecision())
        assertNull(plan.copy(color = null).guardedBandDecision())
    }
}
