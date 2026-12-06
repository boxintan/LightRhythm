package com.example.lightrhythm.restoration

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactRestorationTest {
    private val width = 320
    private val height = 240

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
