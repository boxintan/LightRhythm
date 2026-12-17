package com.example.lightrhythm.restoration

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoireBoundaryTest {
    private val width = 240
    private val height = 180

    // A broad row band is common to both scenes. Vary only the geometry and
    // peak-to-peak B-R step of the overlaid pattern, keeping luma nearly fixed.
    private fun scene(jump: Int, halfPeriod: Int, curved: Boolean) = IntArray(width * height) { i ->
        val x = i % width
        val y = i / width
        val band = (10 * sin(2 * PI * y / 145.0 + .3)).roundToInt()
        val phase = if (curved) y * y / 310 else 0
        val offset = when {
            curved && x !in 55..184 -> 0
            (x + phase) / halfPeriod % 2 == 0 -> jump - jump / 2
            else -> -jump / 2
        }
        val red = 194 - band / 2
        val green = 194 - (offset * .114 / .587).roundToInt()
        val blue = 194 + band + offset
        (255 shl 24) or (red shl 16) or (green shl 8) or blue
    }

    private fun preview(pixels: IntArray, evidence: Boolean) =
        PreviewRestoration.estimate(pixels, width, height, null, false, evidence, useBandModel = true)

    @Test fun increasingContrastDoesNotHideCurvedSquareFringes() {
        for (halfPeriod in listOf(4, 6, 10, 12)) for (jump in listOf(8, 9, 10, 11, 12, 13, 16)) {
            val pixels = scene(jump, halfPeriod, curved = true)
            for (evidence in listOf(false, true)) {
                val label = "halfPeriod=$halfPeriod jump=$jump evidence=$evidence"
                val maps = requireNotNull(preview(pixels, evidence)) { label }
                assertTrue(label, maps.moire)
                assertNull(label, maps.bandDecision)
            }
        }
    }

    @Test fun fixedPanelBoundariesDoNotHideTheBroadRowBand() {
        for (cellWidth in listOf(22, 30)) for (jump in listOf(9, 10, 11, 12, 13, 16)) {
            val label = "cellWidth=$cellWidth jump=$jump"
            val pixels = scene(jump, cellWidth, curved = false)
            val maps = requireNotNull(preview(pixels, evidence = false)) { label }
            assertFalse(label, maps.moire)
            val band = requireNotNull(maps.bandDecision) { label }
            assertFalse(label, band.columns)
            assertTrue(label, band.gain > 0f)
        }
    }
}
