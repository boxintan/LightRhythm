package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.*

class RealtimeColorBandingTest {
    private fun rgb(r: Double, g: Double, b: Double): Int = (255 shl 24) or
        (r.roundToInt().coerceIn(0, 255) shl 16) or (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)

    private fun wide(x: Int, y: Int, columns: Boolean = false): Int {
        val phase = PI * (if (columns) x else y) / 255
        val v = 42 * cos(phase)
        // Almost constant luminance: color-only information must not disappear into Y.
        return rgb(170 - .114 / .299 * v, 170.0, 170 + v)
    }

    private fun frame(index: Int, width: Int = 256, height: Int = 256, neutral: Boolean = true,
        region: FrameRegion = FrameRegion(0, 0, width, height), stride: Int = 3,
        prefix: Int = 0, padding: Int = 0, pixel: (Int, Int) -> Int = { x, y -> wide(x, y) }): LumaFrame {
        val y = ByteBuffer.allocate(width * height)
        val rowStride = width * stride + padding
        val data = ByteBuffer.allocate(prefix + (height - 1) * rowStride + (width - 1) * stride + 3)
        for (yy in 0 until height) for (x in 0 until width) {
            val color = pixel(x, yy)
            val r = (color ushr 16) and 255; val g = (color ushr 8) and 255; val b = color and 255
            y.put(yy * width + x, (.299 * r + .587 * g + .114 * b).roundToInt().toByte())
            val offset = prefix + yy * rowStride + x * stride
            data.put(offset, r.toByte()); data.put(offset + 1, g.toByte()); data.put(offset + 2, b.toByte())
        }
        data.position(prefix)
        return LumaFrame(index * 33_333_333L, width, height, y, width, region = region,
            color = RgbColorPlane(ColorPlane(data, rowStride, stride)), assumeNeutralBackground = neutral)
    }

    private fun repeated(detector: RealtimeBandingDetector = RealtimeBandingDetector(),
        count: Int = 5, make: (Int) -> LumaFrame = { frame(it) }) = (0 until count).map { detector.analyze(make(it)) }

    @Test fun stationaryWideColorBandDoesNotNeedPeriodOrPhaseMotion() {
        val results = repeated()
        assertTrue(results.take(2).all { !it.isSuspected && it.color.bands.isNotEmpty() })
        assertTrue(results.drop(2).all { it.isSuspected })
        val last = results.last()
        assertEquals(RealtimeDetectionStatus.SUSPECTED_BROAD_COLOR_BAND, last.status)
        assertEquals(RealtimeColorStatus.SUSPECTED_BROAD_COLOR_BAND, last.color.status)
        assertNull(last.measurement)
        assertEquals(TemporalStripeStatus.NO_TRACK, last.temporal.status)
        assertEquals(3, last.color.historyFrames)
        assertTrue(last.color.bands.any { it.axis == FrameStripeAxis.ROWS })
    }

    @Test fun colorPatternsWithoutNeutralSourcePriorStayAmbiguous() {
        val results = repeated(count = 12) { frame(it, neutral = false) }
        assertTrue(results.all { !it.isSuspected })
        assertTrue(results.all { it.color.bands.isNotEmpty() })
        assertEquals(RealtimeDetectionStatus.SPATIAL_COLOR_PATTERN, results.last().status)
        assertFalse(results.last().color.neutralBackgroundConfirmed)
    }

    @Test fun neutralSourceConfirmationChangeRestartsColorHistory() {
        val detector = RealtimeBandingDetector()
        repeated(detector) { frame(it, neutral = false) }
        val first = detector.analyze(frame(5))
        assertEquals(1, first.color.historyFrames)
        assertFalse(first.isSuspected)
        detector.analyze(frame(6))
        assertTrue(detector.analyze(frame(7)).isSuspected)
    }

    @Test fun onlyYIsExplicitlyUncoveredNotAColorNegative() {
        val result = RealtimeBandingDetector().analyze(frame(0).copy(color = null))
        assertEquals(RealtimeColorStatus.NO_COLOR_DATA, result.color.status)
        assertNull(result.measurement)
        assertFalse(result.isSuspected)
    }

    @Test fun packedArgbFromPreviewUsesTheSameRegionAndDoesNotRetainThePixelArray() {
        val source = frame(0)
        val reader = realtimeColorReader(source)!!
        val stride = source.width + 5
        val pixels = IntArray(7 + stride * source.height)
        for (y in 0 until source.height) for (x in 0 until source.width) pixels[7 + y * stride + x] = reader(x, y)
        val before = pixels.copyOf()
        val input = source.copy(color = ArgbColorPixels(pixels, stride, 7))
        val result = repeated { input.copy(timestampNs = it * 33_333_333L) }.last()
        assertTrue(result.color.isSuspected)
        assertArrayEquals(before, pixels)
        val bins = result.color.bands.first().binProfile.copyOf()
        pixels.fill(0)
        assertArrayEquals(bins, result.color.bands.first().binProfile, 0f)
        assertThrows(IllegalArgumentException::class.java) {
            RealtimeBandingDetector().analyze(source.copy(color = ArgbColorPixels(IntArray(8), stride)))
        }
    }

    @Test fun brightStrongColorIsNotDiscardedAsAnInvalidPixel() {
        val results = repeated { i -> frame(i) { _, y ->
            val v = 65 * cos(PI * y / 255)
            rgb(145 - v, 160.0, 145 + v)
        } }
        assertTrue(results.last().color.isSuspected)
        assertTrue(results.last().color.bands.maxOf { it.chromaSpread } > 40)
    }

    @Test fun columnColorBandsAreFoundWithoutRotatingOrChangingLuminanceAxis() {
        val result = repeated { i -> frame(i) { x, y -> wide(x, y, columns = true) } }.last()
        assertTrue(result.isSuspected)
        assertEquals(FrameStripeAxis.ROWS, result.axis)
        assertTrue(result.color.bands.any { it.axis == FrameStripeAxis.COLUMNS })
    }

    @Test fun grayGradientUniformCastDarkFrameAndThinColorLineDoNotBecomeBands() {
        val patterns: List<(Int, Int) -> Int> = listOf(
            { _, y -> val v = 90 + y / 2.0; rgb(v, v, v) },
            { _, _ -> rgb(135.0, 165.0, 190.0) },
            { _, _ -> rgb(12.0, 8.0, 15.0) },
            { _, y -> if (y in 125..127) rgb(110.0, 170.0, 220.0) else rgb(170.0, 170.0, 170.0) },
        )
        for (pattern in patterns) {
            val results = repeated { frame(it, pixel = pattern) }
            assertTrue(results.all { !it.color.isSuspected && it.color.bands.isEmpty() })
        }
    }

    @Test fun neutralSlatsUnderAFixedColorCastDoNotBecomeChromaBands() {
        val results = repeated { i -> frame(i) { _, y ->
            val value = if (y % 14 < 5) 95.0 else 185.0
            rgb(value * .90, value, value * 1.05)
        } }
        assertTrue(results.all { it.color.bands.isEmpty() && !it.color.isSuspected })
    }

    @Test fun colorPatternMustPersistAndKeepItsAxisBeforeConfirmation() {
        val transient = repeated(count = 7) { i -> frame(i) { x, y ->
            if (i == 3) wide(x, y) else rgb(170.0, 170.0, 170.0)
        } }
        assertTrue(transient.all { !it.color.isSuspected })
        val changingAxis = repeated(count = 8) { i -> frame(i) { x, y -> wide(x, y, i % 2 == 0) } }
        assertTrue(changingAxis.all { !it.color.isSuspected })
    }

    @Test fun localColoredObjectCannotBorrowVotesFromNeutralStrips() {
        val results = repeated { i -> frame(i) { x, y ->
            if (x < 65) wide(x, y) else rgb(170.0, 170.0, 170.0)
        } }
        assertTrue(results.all { !it.color.isSuspected })
    }

    @Test fun textLikeDarkOcclusionsRetainBackgroundColorEvidence() {
        val result = repeated { i -> frame(i) { x, y ->
            if (x % 17 < 5 && y % 19 < 7) rgb(10.0, 10.0, 10.0) else wide(x, y)
        } }.last()
        assertTrue(result.color.isSuspected)
    }

    @Test fun cropPaddingRgbPositionAndRgbaStrideAreHonoredWithoutMutation() {
        val detector = RealtimeBandingDetector()
        val roi = FrameRegion(32, 32, 224, 224)
        var input = frame(0, region = roi, stride = 4, prefix = 11, padding = 17)
        val source = (input.color as RgbColorPlane).plane
        val before = source.buffer.array().copyOf()
        val position = source.buffer.position()
        repeat(5) { i -> input = input.copy(timestampNs = i * 33_333_333L); detector.analyze(input) }
        val result = detector.analyze(input.copy(timestampNs = 6 * 33_333_333L))
        assertTrue(result.color.isSuspected)
        assertEquals(roi, result.region)
        assertArrayEquals(before, source.buffer.array())
        assertEquals(position, source.buffer.position())
    }

    private fun toYuv(input: LumaFrame, matrix: YuvColorMatrix, range: YuvColorRange,
        interleaved: Boolean = false): LumaFrame {
        val reader = realtimeColorReader(input)!!
        val kr = when (matrix) { YuvColorMatrix.BT601 -> .299; YuvColorMatrix.BT709 -> .2126; YuvColorMatrix.BT2020 -> .2627 }
        val kb = when (matrix) { YuvColorMatrix.BT601 -> .114; YuvColorMatrix.BT709 -> .0722; YuvColorMatrix.BT2020 -> .0593 }
        val y = ByteBuffer.allocate(input.width * input.height)
        val cw = (input.width + 1) / 2; val ch = (input.height + 1) / 2
        val step = if (interleaved) 2 else 1
        val uvStride = cw * step + 5
        val shared = ByteArray(7 + (ch - 1) * uvStride + (cw - 1) * step + 2)
        val u = ByteBuffer.wrap(shared)
        val v = if (interleaved) ByteBuffer.wrap(shared) else ByteBuffer.allocate(shared.size)
        u.position(if (interleaved) 8 else 7); v.position(7)
        fun components(x: Int, yy: Int): DoubleArray {
            val p = reader(x, yy)
            val r = ((p ushr 16) and 255).toDouble(); val g = ((p ushr 8) and 255).toDouble(); val b = (p and 255).toDouble()
            val luma = kr * r + (1 - kr - kb) * g + kb * b
            return doubleArrayOf(luma, (b - luma) / (2 * (1 - kb)), (r - luma) / (2 * (1 - kr)))
        }
        for (yy in 0 until input.height) for (x in 0 until input.width) {
            val luma = components(x, yy)[0]
            y.put(yy * input.width + x, (if (range == YuvColorRange.FULL) luma else 16 + luma * 219 / 255).roundToInt().toByte())
        }
        for (yy in 0 until ch) for (x in 0 until cw) {
            val c = components(minOf(2 * x, input.width - 1), minOf(2 * yy, input.height - 1))
            val scale = if (range == YuvColorRange.FULL) 1.0 else 224.0 / 255
            u.put(u.position() + yy * uvStride + x * step, (128 + c[1] * scale).roundToInt().toByte())
            v.put(v.position() + yy * uvStride + x * step, (128 + c[2] * scale).roundToInt().toByte())
        }
        return input.copy(buffer = y, rowStride = input.width, color = Yuv420ColorPlanes(
            ColorPlane(u, uvStride, step), ColorPlane(v, uvStride, step), matrix, range))
    }

    @Test fun fullAndLimitedYuvAllMatricesPreserveColorOnlyBands() {
        for (matrix in YuvColorMatrix.entries) for (range in YuvColorRange.entries) {
            val rgb = frame(0)
            val yuv = toYuv(rgb, matrix, range)
            val expected = realtimeColorReader(rgb)!!(70, 80)
            val actual = realtimeColorReader(yuv)!!(70, 80)
            for (shift in listOf(0, 8, 16)) assertEquals(matrix.name + range.name,
                ((expected ushr shift) and 255).toDouble(), ((actual ushr shift) and 255).toDouble(), 3.0)
            val result = repeated { yuv.copy(timestampNs = it * 33_333_333L) }.last()
            assertTrue("$matrix/$range", result.color.isSuspected)
        }
    }

    @Test fun oddDimensionsInterleavedUvAndReadOnlyDirectColorBuffersWork() {
        val input = toYuv(frame(0, width = 129, height = 257), YuvColorMatrix.BT601, YuvColorRange.FULL, true)
        val color = input.color as Yuv420ColorPlanes
        val before = color.u.buffer.array().copyOf()
        val result = repeated { input.copy(timestampNs = it * 33_333_333L) }.last()
        assertTrue(result.color.isSuspected)
        assertArrayEquals(before, color.u.buffer.array())
        val rgb = frame(0)
        val plane = (rgb.color as RgbColorPlane).plane
        val direct = ByteBuffer.allocateDirect(plane.buffer.remaining()).put(plane.buffer.duplicate())
        direct.flip()
        val readOnly = rgb.copy(color = RgbColorPlane(ColorPlane(direct.asReadOnlyBuffer(), plane.rowStride, 3)))
        assertTrue(repeated { readOnly.copy(timestampNs = it * 33_333_333L) }.last().color.isSuspected)
    }

    @Test fun staleColorFrameCannotAdvanceOrInvalidateColorHistory() {
        val detector = RealtimeBandingDetector()
        detector.analyze(frame(0)); detector.analyze(frame(1))
        val stale = detector.analyze(frame(0))
        assertEquals(RealtimeColorStatus.STALE_FRAME, stale.color.status)
        assertTrue(detector.analyze(frame(2)).color.isSuspected)
    }

    @Test fun missingColorGapCropAndStreamChangesRequireNewColorEvidence() {
        for (mode in 0..3) {
            val detector = RealtimeBandingDetector()
            assertTrue(repeated(detector).last().color.isSuspected)
            val input = when (mode) {
                0 -> { detector.analyze(frame(5).copy(color = null)); frame(6) }
                1 -> frame(6).copy(timestampNs = 1_000_000_000L)
                2 -> frame(6, region = FrameRegion(16, 0, 240, 256))
                else -> frame(0).copy(streamId = 1)
            }
            val result = detector.analyze(input)
            assertEquals(1, result.color.historyFrames)
            assertFalse(result.color.isSuspected)
        }
    }

    @Test fun lossOfColorPatternDoesNotHoldPreviousCandidate() {
        val detector = RealtimeBandingDetector()
        repeated(detector)
        val clean = detector.analyze(frame(6) { _, _ -> rgb(170.0, 170.0, 170.0) })
        assertFalse(clean.color.isSuspected)
        assertTrue(clean.color.bands.isEmpty())
    }

    @Test fun returnedColorBinsAreSnapshotsAndNeverRetainedAsHistory() {
        val detector = RealtimeBandingDetector()
        val first = detector.analyze(frame(0))
        val bins = first.color.bands.first().binProfile
        val original = bins.copyOf()
        detector.analyze(frame(1))
        assertArrayEquals(original, bins, 0f)
        bins.fill(1000f)
        val next = detector.analyze(frame(2))
        assertTrue(next.color.isSuspected)
        assertTrue(next.color.bands.all { band -> band.binProfile.all { !it.isFinite() || abs(it) < 100 } })
    }

    @Test fun invalidColorPlanesFailBeforeEitherTrackerMutates() {
        val detector = RealtimeBandingDetector()
        detector.analyze(frame(0)); detector.analyze(frame(1))
        val badRgb = frame(2).copy(color = RgbColorPlane(ColorPlane(ByteBuffer.allocate(8), 768, 3)))
        assertThrows(IllegalArgumentException::class.java) { detector.analyze(badRgb) }
        val badUv = frame(2).copy(color = Yuv420ColorPlanes(ColorPlane(ByteBuffer.allocate(1), 128),
            ColorPlane(ByteBuffer.allocate(1), 128), YuvColorMatrix.BT601, YuvColorRange.FULL))
        assertThrows(IllegalArgumentException::class.java) { detector.analyze(badUv) }
        assertTrue(detector.analyze(frame(2)).color.isSuspected)
    }
}
