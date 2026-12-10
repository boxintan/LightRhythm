package com.example.lightrhythm.restoration

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactRestorationTest {
    private val width = 320
    private val height = 240

    @Test fun realtimeColorMapsKeepHorizontalAndVerticalCompensation() {
        for (columns in listOf(false, true)) {
            val pixels = scene { x, y ->
                val gray = slide(x, y)
                val coordinate = if (columns) x.toDouble() / width else y.toDouble() / height
                val wave = sin(2 * PI * coordinate * 1.65 + .2)
                rgb(gray + (10 * wave).roundToInt(), gray - (10 * wave).roundToInt(),
                    gray + (26 * wave).roundToInt())
            }
            val maps = requireNotNull(PreviewRestoration.estimate(
                pixels, width, height, region = null, allowLuma = false, moireEvidence = false,
            ))
            assertEquals(listOf(RestorationMode.COLOR_BANDS), maps.modes)
            assertNull(maps.detailMap)
            fun blueAt(fraction: Double): Float {
                val x = ((if (columns) fraction else .5) * maps.width).toInt()
                val y = ((if (columns) .5 else fraction) * maps.height).toInt()
                return maps.colorMap[(y * maps.width + x) * 4]
            }
            assertTrue(blueAt(.12) < -5f)
            assertTrue(blueAt(.44) > 5f)
        }
    }

    @Test fun coloredBandWithFewerThanTwoCyclesDoesNotNeedAPeriod() {
        val clean = scene { x, y -> val gray = slide(x, y); rgb(gray, gray, gray) }
        val degraded = scene { x, y ->
            val gray = slide(x, y)
            val wave = sin(2 * PI * y / height * 1.25)
            rgb(gray + (8 * wave).roundToInt(), gray - (8 * wave).roundToInt(), gray + (27 * wave).roundToInt())
        }
        val before = degraded.copyOf()
        val repaired = requireNotNull(ArtifactRestoration.restore(degraded, width, height, RestorationMode.AUTO))
        assertTrue(RestorationMode.COLOR_BANDS in repaired.modes)
        assertTrue(error(repaired.pixels, clean) < error(degraded, clean) * .57)
        assertArrayEquals(before, degraded)
    }

    @Test fun previewRefitsBroadColorBandsAlongColumnsAsTheirPhaseChanges() {
        val clean = scene { x, y -> slide(x, y).let { rgb(it, it, it) } }
        for (phase in listOf(.2, .9, 2.1, 4.5, 5.7)) {
            val degraded = scene { x, y ->
                val gray = slide(x, y)
                val wave = sin(2 * PI * x / width * 1.65 + phase)
                rgb(gray + (10 * wave).roundToInt(), gray - (10 * wave).roundToInt(),
                    gray + (26 * wave).roundToInt())
            }
            val repaired = requireNotNull(ArtifactRestoration.restore(
                degraded, width, height, allowLuma = false, analysisLimit = 256, colorAcrossColumns = true,
            ))
            assertTrue(RestorationMode.COLOR_BANDS in repaired.modes)
            assertTrue(error(repaired.pixels, clean) < error(degraded, clean) * .58)
        }
    }

    @Test fun ordinaryColoredSidebarDoesNotTriggerTheAlternateBandAxis() {
        val source = scene { x, y ->
            val gray = slide(x, y)
            if (x in 56..120 && gray > 150) rgb(gray - 20, gray + 2, gray - 6) else rgb(gray, gray, gray)
        }
        assertNull(ArtifactRestoration.restore(
            source, width, height, allowLuma = false, analysisLimit = 256, colorAcrossColumns = true,
        ))
    }

    @Test fun curvedChromaSuppressionPreservesDarkText() {
        val clean = scene { x, y -> val gray = slide(x, y); rgb(gray, gray, gray) }
        val degraded = scene { x, y ->
            val gray = slide(x, y)
            val wave = (20 * sin(2 * PI * (x / 20.0 + y * y / 2500.0))).roundToInt()
            rgb(gray + wave, gray, gray - wave)
        }
        val repaired = requireNotNull(ArtifactRestoration.restore(degraded, width, height))
        assertTrue(RestorationMode.MOIRE in repaired.modes)
        assertTrue(error(repaired.pixels, clean) < error(degraded, clean) * .60)
        val letter = 61 * width + 28
        assertTrue(abs(brightness(repaired.pixels[letter]) - brightness(degraded[letter])) < 2)
    }

    @Test fun colorBandCanBeUnevenAcrossTheScreen() {
        val baseline = scene { x, y -> slide(x, y).let { rgb(it, it, it) } }
        val degraded = scene { x, y ->
            val gray = slide(x, y)
            val wave = sin(2 * PI * y / height * 1.8) * (.34 + 1.32 * x / (width - 1))
            rgb(gray + (7 * wave).roundToInt(), gray - (9 * wave).roundToInt(), gray + (26 * wave).roundToInt())
        }
        val fixed = requireNotNull(ArtifactRestoration.restore(degraded, width, height, RestorationMode.COLOR_BANDS))
        fun stripError(data: IntArray, range: IntRange): Double {
            val indices = (0 until height).flatMap { row -> range.map { row * width + it } }
            return indices.sumOf { abs((data[it] and 255) - (baseline[it] and 255)) }.toDouble() / indices.size
        }
        val left = 20..48
        val right = 272..299
        assertTrue(stripError(fixed.pixels, left) < stripError(degraded, left) * .65)
        assertTrue(stripError(fixed.pixels, right) < stripError(degraded, right) * .45)
    }

    @Test fun moireLuminanceRecoveryPreservesColoredLetterStrokes() {
        fun text(x: Int, y: Int): Boolean = y in 87..101 && x % 22 in 6..9
        val clean = scene { x, y -> if (text(x, y)) rgb(30, 45, 145) else rgb(179, 183, 198) }
        val degraded = scene { x, y ->
            if (text(x, y)) rgb(30, 45, 145)
            else {
                val wave = sin(2 * PI * (y / 22.0 + x * x / 8500.0))
                rgb(179 + (28 * wave).roundToInt(), 183 - (22 * wave).roundToInt(), 198 + (15 * wave).roundToInt())
            }
        }
        val fixed = requireNotNull(ArtifactRestoration.restore(degraded, width, height, RestorationMode.MOIRE))
        val background = clean.indices.filter { it / width in 115..205 }
        fun lumaError(data: IntArray) = background.sumOf {
            abs(brightness(data[it]) - brightness(clean[it])).toDouble()
        }
        assertTrue(lumaError(fixed.pixels) < lumaError(degraded) * .76)
        assertTrue(clean.indices.filter { text(it % width, it / width) }.all { fixed.pixels[it] == clean[it] })
    }

    @Test fun luminanceFlickerIsRefitForBothAxesAndSeveralPhases() {
        val clean = scene { x, y -> val gray = texturedField(x, y); rgb(gray, gray, gray) }
        for (columns in listOf(false, true)) for (phase in listOf(.1, 1.1, 2.4)) {
            val degraded = scene { x, y ->
                val y0 = texturedField(x, y)
                val coordinate = if (columns) x else y
                val gain = 1 + .19 * sin(2 * PI * coordinate / 22.0 + phase)
                val v = (y0 * gain).roundToInt()
                rgb(v, v, v)
            }
            val fixed = requireNotNull(ArtifactRestoration.restore(degraded, width, height, RestorationMode.LUMA_BANDS))
            assertTrue(error(fixed.pixels, clean) < error(degraded, clean) * .36)
        }
    }

    @Test fun sharedHarmonicsRemovePeakedFlickerBands() {
        val clean = scene { x, y -> texturedField(x, y).let { rgb(it, it, it) } }
        val degraded = scene { x, y ->
            val theta = 2 * PI * y / 32 + .3
            val gain = exp(.17 * sin(theta) + .078 * sin(2 * theta + .4) + .034 * sin(3 * theta - .3))
            val value = (texturedField(x, y) * gain).roundToInt()
            rgb(value, value, value)
        }
        val fixed = requireNotNull(ArtifactRestoration.restore(degraded, width, height, RestorationMode.LUMA_BANDS))
        assertTrue(error(fixed.pixels, clean) < error(degraded, clean) * .29)
    }

    @Test fun ordinaryStraightTextLinesAndBlindsAreLeftAloneInAuto() {
        val normal = scene { x, y -> val value = slide(x,y); rgb(value, value,value) }
        val blinds = scene { _, y ->
            val gray = (145 + 38 * sin(2 * PI * y / 20)).roundToInt()
            rgb(gray + 9, gray + 4, gray)
        }
        assertNull(ArtifactRestoration.restore(normal, width, height))
        assertNull(ArtifactRestoration.restore(blinds, width, height))
    }

    @Test fun selectionAndTransparencyKeepTheirOriginalPixels() {
        val source = scene { _, y ->
            val phase = 2 * PI * y / 24
            val v = (144f + 26 * sin(phase)).roundToInt()
            rgb(v, v, v)
        }
        source[width * 50 + 120] = 0x5588aaff
        val result = ArtifactRestoration.restore(source, width, height, RestorationMode.LUMA_BANDS,
            region = { x, _ -> if (x in .30f.. .78f) 1f else 0f })
        assertNotNull(result)
        val output = checkNotNull(result).pixels
        for (i in source.indices) {
            if ((i % width + .5f) / width !in .30f.. .78f || source[i] ushr 24 != 255) {
                assertTrue(source[i] == output[i])
            }
        }
    }

    @Test fun parallelPreviewMatchesSequentialPixelsAndPreservesTheSelection() {
        val width = 640
        val height = 481
        val region = { x: Float, y: Float ->
            if (x in 0.12f..0.90f && y in 0.06f..0.94f) 1f else 0f
        }

        for (mode in listOf(RestorationMode.COLOR_BANDS, RestorationMode.MOIRE)) {
            val source = IntArray(width * height) { index ->
                val x = index % width
                val y = index / width
                val base = if (y % 53 in 10..13 && x % 39 in 11..26) 58 else 174
                val phase = if (mode == RestorationMode.COLOR_BANDS) y * 2.1 / height
                    else y / 36.0 + x * x / 26000.0
                val wave = (26 * sin(2 * PI * phase)).roundToInt()
                rgb(base + wave, base, base - wave)
            }
            val original = source.copyOf()
            val sequential = requireNotNull(ArtifactRestoration.restore(
                source, width, height, mode, region = region, analysisLimit = 256,
            ))
            val parallel = requireNotNull(ArtifactRestoration.restore(
                source, width, height, mode, region = region, analysisLimit = 256, parallelRows = true,
            ))
            assertEquals(sequential.modes, parallel.modes)
            assertEquals(sequential.changedPixels, parallel.changedPixels)
            assertArrayEquals(sequential.pixels, parallel.pixels)
            assertArrayEquals(original, source)
        }
    }

    private fun scene(block: (Int, Int) -> Int) = IntArray(width * height) { i -> block(i % width, i / width) }

    private fun slide(x: Int, y: Int): Int =
        if (y in 56..70 && x % 24 in 3..8 || y in 151..158 && x % 19 in 3..9) 51 else 185 + y / 32

    private fun texturedField(x: Int, y: Int): Int = 100 + x / 8 + y / 15 + if (x % 37 in 4..10) 20 else 0

    private fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r.coerceIn(0,255) shl 16) or
        (g.coerceIn(0,255) shl 8) or b.coerceIn(0,255)

    private fun brightness(rgb: Int): Float =
        luma((rgb ushr 16 and 255).toFloat(), (rgb ushr 8 and 255).toFloat(), (rgb and 255).toFloat())

    private fun error(actual: IntArray, expected: IntArray): Double = actual.indices.sumOf { i ->
        listOf(0,8,16).sumOf { shift -> abs((actual[i] ushr shift and 255) - (expected[i] ushr shift and 255)) }.toDouble()
    } / (actual.size * 3)
}
