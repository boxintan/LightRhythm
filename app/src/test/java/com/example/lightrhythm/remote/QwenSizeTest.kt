package com.example.lightrhythm.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QwenSizeTest {

    @Test
    fun keepsAPhotoThatAlreadyFits() {
        assertEquals("1600*1200", QwenSize.fit(1600, 1200))
        assertEquals("1080*1920", QwenSize.fit(1080, 1920))
    }

    @Test
    fun downscalesTheLongSideTo2048() {
        assertEquals("2048*1536", QwenSize.fit(4000, 3000))
    }

    @Test
    fun upscalesATinyPhotoToTheMinimumSide() {
        assertEquals("384*384", QwenSize.fit(100, 100))
    }

    @Test
    fun sidesStayWithinTheApiRange() {
        listOf(4000 to 3000, 100 to 100, 3000 to 4000).forEach { (w, h) ->
            val (outW, outH) = QwenSize.fit(w, h).split('*').map { it.toInt() }
            assertTrue(outW in QwenSize.MIN_SIDE..QwenSize.MAX_SIDE)
            assertTrue(outH in QwenSize.MIN_SIDE..QwenSize.MAX_SIDE)
        }
    }
}
