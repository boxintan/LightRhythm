package com.example.lightrhythm.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CurtainLocatorTest {
    private val width = 96
    private val height = 72
    private val expected = CurtainRegion(listOf(
        CurtainPoint(.14f, .18f), CurtainPoint(.84f, .29f),
        CurtainPoint(.88f, .83f), CurtainPoint(.11f, .79f),
    ))

    @Test
    fun locatesSlantedProjectionWithTextBandsAndPartialOcclusion() {
        val pixels = image { x, y ->
            when {
                x in 31..44 && y >= 52 -> 32
                !expected.contains(x.toFloat() / (width - 1), y.toFloat() / (height - 1)) -> 66
                x in 22..73 && y % 8 == 3 -> 104
                else -> 207 + (y % 15 - 7) * 3
            }
        }
        val region = CurtainLocator.locate(width, height, pixels)
        assertNotNull(region)
        checkNotNull(region)
        assertTrue(region.isNear(expected))
        assertTrue(region.contains(.5f, .5f))
        assertFalse(region.contains(.5f, .1f))
    }

    @Test
    fun rejectsFlatSceneBlindsAndProjectionWithMissingEdges() {
        assertNull(CurtainLocator.locate(width, height, image { _, _ -> 180 }))
        assertNull(CurtainLocator.locate(width, height, image { x, y ->
            if (x in 12..83 && y in 10..64 && y % 8 < 4) 219 else 69
        }))
        assertNull(CurtainLocator.locate(width, height, image { x, y ->
            if (x in 0..82 && y in 13..58) 219 else 69
        }))
    }

    @Test
    fun tracksOnlyCurrentRegionAndDropsItImmediatelyOnLossOrJump() {
        val tracker = CurtainRegionTracker()
        val shifted = CurtainRegion(expected.corners.map { it.copy(x = it.x + .015f) })
        val jumped = CurtainRegion(expected.corners.map { it.copy(x = it.x + .1f) })
        assertNull(tracker.update(expected))
        assertEquals(shifted, tracker.update(shifted))
        val firstStream = tracker.streamId
        assertNull(tracker.update(jumped))
        assertTrue(tracker.streamId > firstStream)
        assertEquals(jumped, tracker.update(jumped))
        assertNull(tracker.update(null))
        assertNull(tracker.update(expected))
        assertEquals(expected, tracker.update(expected))
    }

    private fun image(luminance: (x: Int, y: Int) -> Int): IntArray =
        IntArray(width * height) { i -> luminance(i % width, i / width) }
}
