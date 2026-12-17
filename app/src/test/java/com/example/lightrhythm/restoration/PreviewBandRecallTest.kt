package com.example.lightrhythm.restoration

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class PreviewBandRecallTest {
    private val width = 240
    private val height = 180
    private fun scene(color: (x: Int, y: Int) -> Int): IntArray =
        IntArray(width * height) { i ->
            val tint = color(i % width, i / width)
            (255 shl 24) or ((194 - tint / 2) shl 16) or (194 shl 8) or (194 + tint)
        }
    private fun wave(coordinate: Int, period: Double, amplitude: Int) =
        (amplitude * sin(2 * PI * coordinate / period + .3)).roundToInt()
    private fun preview(pixels: IntArray, lab: Boolean = true, moire: Boolean = false) =
        PreviewRestoration.estimate(pixels, width, height, null, false, moire, useBandModel = lab)

    @Test fun aColoredHeaderCannotHideThePerpendicularWave() {
        for (period in listOf(53.0, 81.0, 133.0)) {
            val pixels = scene { x, y -> wave(x, period, 20) + if (y in 20..54) 20 else 0 }
            val original = pixels.copyOf()
            val maps = requireNotNull(preview(pixels))
            assertEquals(listOf(RestorationMode.COLOR_BANDS), maps.modes)
            val decision = requireNotNull(maps.bandDecision)
            assertTrue(decision.columns && decision.gain > 0f)
            assertArrayEquals(original, pixels)
            // The non-lab path still uses the original row-first rule.
            if (period == 53.0) assertTrue(preview(pixels, lab = false)?.moire == true)
        }
    }

    @Test fun weakWaveSurvivesSlantedTableFillsAndNoiseOnEitherAxis() {
        val w = 174
        val h = 130
        for (columns in listOf(true, false)) for (tilt in listOf(5, 12)) for (phase in listOf(1, 2, 7)) {
            val random = java.util.Random(300)
            val pixels = IntArray(w * h) { i ->
                val x = i % w
                val y = i / w
                val angle = phase + 2 * PI * (if (columns) x.toDouble() / w else 1.25 * y / h)
                val r = 3.6 * sin(angle + 2)
                val b = 6 * (sin(angle) + .18 * sin(2 * angle))
                val fill = if (((y + tilt * x / w) / 28) % 2 == 0) 11 else -11
                val tone = 202 + 10 * x / w + random.nextGaussian() * 2
                fun channel(offset: Double) = (tone + offset + random.nextGaussian() * 1.5).roundToInt()
                (255 shl 24) or (channel(r + fill) shl 16) or
                    (channel(-.5 * r - .32 * b) shl 8) or channel(b - .55 * fill)
            }
            val maps = PreviewRestoration.estimate(pixels, w, h, null, false, false, useBandModel = true)
            val band = requireNotNull(maps?.bandDecision)
            val label = "columns=$columns tilt=$tilt phase=$phase"
            assertEquals(label, columns, band.columns)
            assertTrue(label, band.gain > 0f)
        }
    }

    @Test fun clippedAndFaintWavesTurnBackAcrossSeveralStrips() {
        val w = 180
        val h = 135
        fun detect(amplitude: Int, cycles: Double, phase: Double, tilt: Int, columns: Boolean = true): BandDecision? {
            val random = java.util.Random(41)
            val pixels = IntArray(w * h) { i ->
                val x = i % w
                val y = i / w
                val along = if (columns) x.toDouble() / w else y.toDouble() / h
                val angle = 2 * PI * cycles * along + phase
                val r = amplitude * .6 * sin(angle + 2.5)
                val b = amplitude * sin(angle)
                val fill = when {
                    tilt == 0 -> 0
                    ((y + tilt * x / w) / 30) % 2 == 0 -> 13
                    else -> -13
                }
                val tone = 200 + 16 * x / w + random.nextGaussian() * 2
                fun channel(offset: Double) = (tone + offset + random.nextGaussian()).roundToInt()
                (255 shl 24) or (channel(r + fill) shl 16) or
                    (channel(-.5 * r - .34 * b) shl 8) or channel(b - .6 * fill)
            }
            return PreviewRestoration.estimate(pixels, w, h, null, false, false, useBandModel = true)?.bandDecision
        }
        // Row waves share the axis of the tilted fills. Their unequal
        // endpoints should not suppress a turn visible across the panel.
        for (tilt in listOf(10, 23)) {
            for (phase in listOf(1.5, 3.75, 4.5)) {
                val band = requireNotNull(detect(8, .75, phase, tilt, columns = false))
                assertTrue(!band.columns && band.gain > 0f)
            }
            assertEquals(0f, detect(0, .75, 0.0, tilt, columns = false)?.gain ?: 0f, 0f)
        }
        for (phase in listOf(.75, 2.25, 3.75, 5.25)) {
            val band = requireNotNull(detect(18, .6, phase, tilt = 23))
            assertTrue(band.columns && band.gain > 0f)
        }
        for (phase in listOf(1.5, 4.5)) {
            val band = requireNotNull(detect(3, .9, phase, tilt = 0))
            assertTrue(band.columns && band.gain > 0f)
        }
        for (tilt in listOf(0, 10, 23)) assertEquals(0f, detect(0, .6, 0.0, tilt)?.gain ?: 0f, 0f)
    }

    @Test fun horizontalGradientCannotHideAReversingColumnWave() {
        for (period in listOf(75.0, 91.0, 205.0)) {
            val pixels = scene { x, y ->
                val background = (22 * sin(1.5 * PI * y / height)).roundToInt()
                background + wave(x, period, 10)
            }
            val result = requireNotNull(preview(pixels))
            val decision = requireNotNull(result.bandDecision)
            assertTrue(decision.columns && decision.gain > 0f)
            assertTrue(result.colorMap.all { it.isFinite() })
        }
    }

    @Test fun tiltedPanelsNeedAContinuousSignalBetweenTheirEdges() {
        fun panels(x: Int, y: Int) = if ((x + y / 12) / 50 % 2 == 1) 14 else -14
        assertNull(preview(scene(::panels))?.bandDecision)
        for (period in listOf(205.0, 240.0, 259.0)) {
            val pixels = scene { x, y -> panels(x, y) + wave(x, period, 6) }
            val maps = requireNotNull(preview(pixels))
            assertTrue(maps.bandDecision?.columns == true)
            assertTrue(maps.colorMap.all { it.isFinite() })
        }
    }

    @Test fun monotoneColumnTintDoesNotReplaceRealRows() {
        val pixels = scene { x, y -> wave(y, 75.0, 14) + 32 * x / width - 16 }
        val result = requireNotNull(preview(pixels)?.bandDecision)
        assertFalse(result.columns)
        assertTrue(result.gain > 0f)
    }

    @Test fun weakSmoothBandsNeedAgreementAcrossTheSurface() {
        for (columns in listOf(false, true)) {
            val pixels = scene { x, y -> wave(if (columns) x else y, 67.0, 3) }
            assertNull(preview(pixels, lab = false))
            val decision = requireNotNull(preview(pixels)?.bandDecision)
            assertEquals(columns, decision.columns)
            assertTrue(decision.gain > 0f)
        }
        assertNull(preview(scene { x, y -> if (x < width / 3) wave(y, 67.0, 3) else 0 })?.bandDecision)
        assertNull(preview(scene { _, y -> if (y / 30 % 2 == 0) 2 else -2 })?.bandDecision)
    }

    @Test fun verticalFillsAreNotPartOfTheRecoveredWave() {
        fun fill(x: Int) = if (x / 45 % 2 == 0) 14 else -14
        assertNull(preview(scene { x, _ -> fill(x) })?.bandDecision)
        val pixels = scene { x, _ -> wave(x, 81.0, 14) + fill(x) }
        val maps = requireNotNull(preview(pixels))
        val decision = requireNotNull(maps.bandDecision)
        assertTrue(decision.columns)
        var before = 0.0
        var after = 0.0
        for (x in 0 until width) {
            val tint = wave(x, 81.0, 14)
            val blueOffset = tint - .299 * (-tint / 2) - .114 * tint
            val corrected = blueOffset + maps.colorMap[4 * x] * decision.gain
            before += blueOffset * blueOffset
            after += corrected * corrected
        }
        assertTrue("before=$before after=$after", after < before * .5)
    }

    @Test fun gapsAndIsolatedSamplesProduceFiniteMaps() {
        val pixels = scene { x, _ ->
            if (x in 103..115 && x != 109) 55
            else wave(x, 81.0, 14) + if (x / 45 % 2 == 0) 14 else -14
        }
        val maps = requireNotNull(preview(pixels))
        assertTrue(maps.bandDecision?.columns == true)
        assertTrue(maps.colorMap.all { it.isFinite() })
    }

    @Test fun independentMoireEvidenceRetainsPriorityOverSectionEdges() {
        val pixels = scene { x, y -> wave(x, 53.0, 14) + if (y / 35 % 2 == 0) 14 else -14 }
        assertTrue(preview(pixels)?.bandDecision?.columns == true)
        assertTrue(preview(pixels, moire = true)?.moire == true)
    }

    @Test fun separatedShortRunsDoNotFormOneLongFringeTrain() {
        for (period in listOf(10.0, 14.0, 18.0, 22.0)) {
            val pixels = scene { x, y ->
                val ripple = if (x % 53 in 10..30) wave(x + y * y / 310, period, 14) else 0
                wave(y, 83.0, 20) + ripple
            }
            // Thin rules leave the slide connected at the top and bottom.
            for (y in 4 until height - 4) for (x in 40 until width step 53) {
                pixels[y * width + x] = 0xff202020.toInt()
            }
            val result = requireNotNull(preview(pixels))
            assertFalse(result.moire)
            assertTrue(result.bandDecision?.columns == false)
        }
    }

    @Test fun aContinuousLocalFringeTrainStillWinsWithoutExternalEvidence() {
        for (period in listOf(10.0, 14.0, 18.0, 22.0)) {
            val pixels = scene { x, y ->
                val ripple = if (x in 55..184) wave(x + y * y / 310, period, 14) else 0
                wave(y, 83.0, 20) + ripple
            }
            val result = requireNotNull(preview(pixels))
            assertTrue(result.moire)
            assertNull(result.bandDecision)
        }
    }

    @Test fun steepCurvedFringesStillWinOverABroadBand() {
        for (period in listOf(7.0, 12.0, 18.0)) {
            val pixels = scene { x, y -> wave(y, 86.0, 18) + wave(x + y * y / 300, period, 16) }
            for (evidence in listOf(false, true)) {
                val maps = requireNotNull(preview(pixels, moire = evidence))
                assertTrue(maps.moire)
                assertNull(maps.bandDecision)
            }
        }
    }
}
