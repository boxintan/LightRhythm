package com.example.lightrhythm.camera

import com.example.lightrhythm.model.FrameRegion
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class FlickerMeterTest {
    @Test fun automaticSweepRequiresRecurringBands() {
        val trigger = FlickerScanTrigger()
        assertFalse(trigger.observe(true))
        assertFalse(trigger.observe(false))
        assertFalse(trigger.observe(true))
        assertFalse(trigger.observe(true))
        assertTrue(trigger.observe(true))
    }

    @Test fun failedSweepWaitsForTheBandsToClearOrTheTargetToChange() {
        val trigger = FlickerScanTrigger()
        repeat(3) { trigger.observe(true) }
        trigger.markAttempted()
        repeat(5) { assertFalse(trigger.observe(false)) }
        repeat(6) { assertFalse(trigger.observe(true)) }
        repeat(6) { assertFalse(trigger.observe(false)) }
        assertFalse(trigger.observe(true))
        assertFalse(trigger.observe(true))
        assertTrue(trigger.observe(true))
        trigger.markAttempted()
        trigger.reset()
        assertFalse(trigger.observe(true))
        assertFalse(trigger.observe(true))
        assertTrue(trigger.observe(true))
    }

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

    @Test fun projectorColorCycleCanImproveWithNoChangeInLuminance() {
        val baseline = projector(5_000_000)
        val matched = projector(20_000_000)
        assertTrue(baseline.hasBands)
        assertTrue(baseline.colorBands > .06)
        assertEquals(baseline.bands, matched.bands, 0.0)
        assertTrue(matched.colorBands < .005)
        assertTrue(matched.improves(baseline))
        assertFalse(baseline.improves(baseline))
        assertFalse(matched.consistentWith(baseline))
    }

    @Test fun rejectsAColorImprovementThatIntroducesGreyBands() {
        val source = projector(5_000_000)
        val candidate = FlickerReading(.05, source.brightness, source.highlights, colorBands = .001)
        val reference = FlickerReading(source.bands, source.brightness, source.highlights, source.colorBands)
        assertFalse(candidate.improves(reference))
    }

    @Test fun rejectsAChangedSceneEvenIfTheColorBandsDisappear() {
        val baseline = projector(5_000_000)
        val nextSlide = sample(
            value = { x, y -> if (x % 20 < 8 && y % 32 < 20) 88 else 155 },
        )
        assertFalse(nextSlide.improves(baseline))
    }

    @Test fun aShorterOrLongerExposureIsOnlyTriedWhenCameraAndBrightnessAllowIt() {
        val start = FlickerExposure(10_000_000, 320, 33_333_333)
        val range = 4_000_000L..40_000_000L
        val initial = FlickerMeter.candidates(start, range, 100..800)
        assertTrue(initial.any { it.timeNs == 20_000_000L && it.iso == 160 })
        assertTrue(initial.all { it.timeNs <= start.frameNs })
        val best = FlickerExposure(12_500_000, 256, start.frameNs)
        val refined = FlickerMeter.candidates(start, range, 100..800, around = best)
        assertEquals(listOf(11_750_000L, 13_250_000L), refined.map { it.timeNs })
        assertTrue(refined.none { best.matches(it) })
    }

    private fun projector(timeNs: Long): FlickerReading {
        val cycles = 150.0 * timeNs / 1_000_000_000
        val amplitude = 45 * sin(PI * cycles) / (PI * cycles)
        return sample(
            value = { x, y -> if (x % 26 < 3 && y % 35 in 3..14) 82 else 155 },
            cb = { _, y -> (128 + amplitude * sin(2 * PI * y / 56)).roundToInt() },
            cr = { _, y -> (128 + amplitude * sin(2 * PI * y / 56 + 2 * PI / 3)).roundToInt() },
        )
    }

    private fun sampleExposure(timeNs: Long): FlickerReading {
        val cyclesPerExposure = 120.0 * timeNs / 1_000_000_000.0
        val amplitude = sin(PI * cyclesPerExposure) / (PI * cyclesPerExposure) * 39
        return sample { x, y ->
            val blackText = if (x % 21 < 4 && y % 25 in 2..13) -45 else 0
            (135 + amplitude * sin(2 * PI * y / 43) + blackText).roundToInt()
        }
    }

    private fun sample(
        cb: (Int, Int) -> Int = { _, _ -> 128 },
        cr: (Int, Int) -> Int = { _, _ -> 128 },
        value: (Int, Int) -> Int,
    ): FlickerReading {
        val width = 224
        val height = 212
        return requireNotNull(FlickerMeter.read(
            plane(width, height, 1, 7, value),
            plane(width / 2, height / 2, 2, 5) { x, y -> cb(x * 2, y * 2) },
            plane(width / 2, height / 2, 2, 9) { x, y -> cr(x * 2, y * 2) },
            FrameRegion(8, 6, 208, 198),
        ))
    }

    private fun plane(
        width: Int, height: Int, pixelStride: Int, offset: Int, value: (Int, Int) -> Int,
    ): FlickerPlane {
        val stride = width * pixelStride + 18
        val pixels = ByteBuffer.allocate(offset + stride * height)
        for (y in 0 until height) for (x in 0 until width) {
            pixels.put(offset + y * stride + x * pixelStride, value(x, y).toByte())
        }
        pixels.position(offset)
        return FlickerPlane(pixels, stride, pixelStride)
    }
}
