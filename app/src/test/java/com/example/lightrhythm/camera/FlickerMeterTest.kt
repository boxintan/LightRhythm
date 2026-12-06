package com.example.lightrhythm.camera

import com.example.lightrhythm.model.FrameRegion
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class FlickerMeterTest {
    @Test fun periodMatchedExposureReducesBandsEvenWhenTheyDoNotMove() {
        val source = sampleExposure(5_000_000)
        val matched = sampleExposure(8_333_333)
        assertTrue(source.bands > .10)
        assertTrue(matched.bands < .01)
        assertTrue(matched.improves(source))
    }

    @Test fun smoothShadingAndTextureInTwoStripsDoNotScoreAsSharedBands() {
        val reading = sample { x, y ->
            135 + y / 4 + if (x < 80 && (y / 12) % 2 == 0) -45 else 0
        }
        assertTrue(reading.bands < .012)
    }

    @Test fun meterRejectsDarknessAndClippingInsteadOfCountingThemAsAnImprovement() {
        val source = sampleExposure(5_000_000)
        assertFalse(sample { _, _ -> 64 }.improves(source))
        assertFalse(FlickerReading(0.0, source.brightness, .20).improves(source))
        assertFalse(FlickerReading(source.bands, source.brightness, source.highlights).improves(source))
        assertFalse(sample { _, _ -> 95 }.consistentWith(source))
    }

    @Test fun proposedIsoCompensatesShutterWithinCameraAndFrameLimits() {
        val start = FlickerExposure(5_000_000, 240, 12_000_000)
        val candidates = FlickerMeter.candidates(start, 4_000_000L..20_000_000L, 100..400)
        assertEquals(listOf(4_166_667L, 8_333_333L, 10_000_000L), candidates.map { it.timeNs })
        assertEquals(listOf(288, 144, 120), candidates.map { it.iso })
        assertTrue(candidates.all { it.frameNs == start.frameNs })
    }

    @Test fun confirmsOnlyTheExposureThatTheCameraActuallyApplied() {
        val requested = FlickerExposure(8_333_333, 120, 33_333_333)
        assertTrue(requested.matches(FlickerExposure(8_300_000, 125, 33_400_000)))
        assertFalse(requested.matches(requested.copy(timeNs = 5_000_000)))
        assertFalse(requested.matches(requested.copy(iso = 250)))
        assertFalse(requested.matches(requested.copy(frameNs = 50_000_000)))
    }

    private fun sampleExposure(timeNs: Long): FlickerReading {
        val cyclesPerExposure = 120.0 * timeNs / 1_000_000_000.0
        val amplitude = sin(PI * cyclesPerExposure) / (PI * cyclesPerExposure) * 39
        return sample { x, y ->
            val blackText = if (x % 21 < 4 && y % 25 in 2..13) -45 else 0
            (135 + amplitude * sin(2 * PI * y / 43) + blackText).roundToInt()
        }
    }

    private fun sample(value: (Int, Int) -> Int): FlickerReading {
        val width = 200
        val height = 192
        val stride = width + 18
        val offset = 7
        val pixels = ByteBuffer.allocate(offset + stride * height)
        for (y in 0 until height) for (x in 0 until width) {
            pixels.put(offset + y * stride + x, value(x, y).toByte())
        }
        pixels.position(offset)
        return requireNotNull(FlickerMeter.read(pixels, stride, 1, FrameRegion(0, 0, width, height)))
    }
}
