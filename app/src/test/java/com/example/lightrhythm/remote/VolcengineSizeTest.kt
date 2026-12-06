package com.example.lightrhythm.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolcengineSizeTest {

    @Test
    fun keepsAnInRangePhotoAtItsOwnSize() {
        assertEquals("1080x1920", VolcengineSize.fit(1080, 1920))
        assertEquals("4000x3000", VolcengineSize.fit(4000, 3000))
    }

    @Test
    fun upscalesATinyPhotoIntoTheAllowedPixelRange() {
        val (w, h) = parse(VolcengineSize.fit(512, 512))

        assertEquals("the aspect ratio must survive", w, h)
        assertTrue(w.toLong() * h >= VolcengineSize.MIN_PIXELS)
        assertEquals("960x960", VolcengineSize.fit(512, 512))
    }

    @Test
    fun downscalesAHugePhotoIntoTheAllowedPixelRange() {
        val (w, h) = parse(VolcengineSize.fit(6000, 4000))

        assertTrue(w.toLong() * h <= VolcengineSize.PRO_MAX_PIXELS)
        assertTrue("3:2 must be preserved", kotlin.math.abs(w * 2 - h * 3) <= 12)
    }

    @Test
    fun appliesTheTighterCapOfSeedream55() {
        val (w, h) = parse(
            VolcengineSize.fit(4000, 3000, VolcengineSize.maxPixelsFor("doubao-seedream-5-5-261028")),
        )

        assertTrue(w.toLong() * h <= VolcengineSize.V55_MAX_PIXELS)
        assertTrue("4:3 must be preserved", kotlin.math.abs(w * 3 - h * 4) <= 12)
    }

    @Test
    fun picksTheCapFromTheModelName() {
        assertEquals(VolcengineSize.V55_MAX_PIXELS, VolcengineSize.maxPixelsFor("doubao-seedream-5-5-261028"))
        assertEquals(VolcengineSize.FLASH_MAX_PIXELS, VolcengineSize.maxPixelsFor("doubao-seedream-5-0-flash-260915"))
        assertEquals(VolcengineSize.PRO_MAX_PIXELS, VolcengineSize.maxPixelsFor("doubao-seedream-5-0-pro-260628"))
    }

    @Test
    fun clampsAnExtremePanoramaToSixteenToOne() {
        val (w, h) = parse(VolcengineSize.fit(4000, 100))

        assertEquals(16.0, w.toDouble() / h, 0.05)
        assertTrue(w.toLong() * h >= VolcengineSize.MIN_PIXELS)
    }

    @Test
    fun alwaysProducesEvenSides() {
        listOf(333 to 777, 1081 to 1921, 512 to 512).forEach { (w, h) ->
            val (outW, outH) = parse(VolcengineSize.fit(w, h))
            assertEquals(0, outW % 2)
            assertEquals(0, outH % 2)
        }
    }

    private fun parse(size: String): Pair<Int, Int> {
        val parts = size.split('x')
        return parts[0].toInt() to parts[1].toInt()
    }
}
