package com.example.lightrhythm.camera

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VividBandTrackerTest {
    private val width = 320
    private val height = 240
    private val tracker = VividBandTracker()
    private var time = 0L

    private fun frame(phase: Double, cycles: Double = 1.4, amplitude: Int = 68): IntArray {
        val pixels = IntArray(width * height) { 0xff202020.toInt() }
        for (y in 42 until 198) {
            val angle = phase + 2 * PI * cycles * (y - 42) / 156
            fun channel(k: Int) = (182 + amplitude * sin(angle + k * 2 * PI / 3)).roundToInt()
            val rgb = (255 shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
            pixels.fill(rgb, y * width + 48, y * width + 272)
        }
        return pixels
    }

    private fun feed(pixels: IntArray, revision: Long = 1): VividPreview? {
        time += 33_000_000L
        return tracker.update(pixels, width, height, time, revision)
    }

    @Test fun staticRainbowAndSingleSlideCutAreNotMotion() {
        repeat(9) { assertNull(feed(frame(if (it < 4) 0.0 else 1.6))) }
    }

    @Test fun solidColorFlashesAndSubtleTintAreNotVividBands() {
        repeat(8) { assertNull(feed(frame(it * 1.3, cycles = 0.0))) }
        repeat(8) { assertNull(feed(frame(it * 1.3, amplitude = 8))) }
    }

    @Test fun movingRainbowOnlyModifiesTheLocatedScreen() {
        assertNull(feed(frame(0.0)))
        assertNull(feed(frame(1.3)))
        val result = (2..8).firstNotNullOf { feed(frame(it * 1.3)) }
        val maps = result.maps
        assertTrue(maps.vivid && maps.bandDecision != null)
        assertTrue(result.region.contains(.5f, .5f))
        var covered = 0
        for (i in 0 until maps.width * maps.height) {
            if (maps.colorMap[i * 4 + 2] == 0f) continue
            val x = (i % maps.width + .5f) / maps.width
            val y = (i / maps.width + .5f) / maps.height
            assertTrue(result.region.contains(x, y))
            assertTrue(x in 0.15f..0.85f && y in 0.175f..0.825f)
            covered++
        }
        assertTrue(covered > maps.width * maps.height / 8)
    }

    @Test fun resetAndSelectionChangeDiscardMotionHistory() {
        for (revision in 1L..2L) {
            assertNull(feed(frame(0.0), revision))
            assertNull(feed(frame(1.3), revision))
            (2..8).firstNotNullOf { feed(frame(it * 1.3), revision) }
        }
        tracker.reset()
        assertNull(feed(frame(0.0), 2L))
        assertNull(feed(frame(1.3), 2L))
    }
}
