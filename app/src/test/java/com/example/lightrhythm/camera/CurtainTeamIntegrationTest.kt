package com.example.lightrhythm.camera

import com.example.lightrhythm.model.FrameRegion
import com.example.lightrhythm.model.LumaFrame
import com.example.lightrhythm.model.RealtimeDetectionStatus
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class CurtainTeamIntegrationTest {
    private val width = 320
    private val height = 280
    private val crop = FrameRegion(12, 20, 308, 260)
    private val region = CurtainRegion.Default.moveCorner(1, CurtainPoint(.82f, .28f))

    @Test fun rotatedCurtainUsesAnInnerCropInTheUnrotatedPlane() {
        val sensor = region.inSensorCoordinates(90)
        val bounds = requireNotNull(sensor.inscribedLumaRegion(crop))
        assertTrue(bounds.left > crop.left && bounds.top > crop.top)
        assertTrue(bounds.right < crop.right && bounds.bottom < crop.bottom)
        for (x in listOf(bounds.left, bounds.right)) for (y in listOf(bounds.top, bounds.bottom)) {
            assertTrue(sensor.contains((x - crop.left).toFloat() / crop.width, (y - crop.top).toFloat() / crop.height))
        }
    }

    @Test fun luminanceBranchConsumesPaddedYRowsAndResetsOnNewRegionRevision() {
        val probe = CurtainLumaProbe()
        val fixed = (1..8).map { frame ->
            probe.analyze(lumaFrame(frame, 7) { _, y -> brightness(y, .5) }, crop, region)
        }
        assertFalse(fixed.any { it?.status == RealtimeDetectionStatus.TEMPORAL_CANDIDATE })
        val moving = (9..17).map { frame ->
            probe.analyze(lumaFrame(frame, 8) { _, y -> brightness(y, frame * .43) }, crop, region)
        }
        val detected = requireNotNull(moving.last())
        assertEquals(RealtimeDetectionStatus.TEMPORAL_CANDIDATE, detected.status)
        assertEquals(24.0, requireNotNull(detected.measurement).periodPixels, 1.0)
        assertEquals(17 * 60_000_000L, detected.timestampNs)
        assertEquals(8L, detected.streamId)
        val next = probe.analyze(lumaFrame(18, 9) { _, y -> brightness(y, 7.8) }, crop, region)
        assertFalse(next?.isSuspected == true)
    }

    @Test fun colorOnlyBandsStillCorrectWhenTheLuminanceChannelHasNoCandidate() {
        val probe = CurtainLumaProbe()
        val colorEngine = ProjectionBandingEngine()
        for (i in 1..8) {
            val rgb = IntArray(height) { y ->
                val wave = 26 * sin(2 * PI * y / 45 + i * .7)
                val g = (194 - .114 / .587 * wave).roundToInt()
                val b = (194 + wave).roundToInt()
                (255 shl 24) or (194 shl 16) or (g shl 8) or b
            }
            val y = lumaFrame(i, 23) { _, row ->
                val pixel = rgb[row]
                (299 * 194 + 587 * (pixel ushr 8 and 255) + 114 * (pixel and 255) + 500) / 1000
            }
            val yResult = requireNotNull(probe.analyze(y, crop, CurtainRegion.Default))
            val color = colorEngine.analyze(
                CurtainFrameInput(i.toLong(), y.timestampNs, FrameGeometry(width, height, 0), CurtainRegion.Default) { row, pixels ->
                    pixels.fill(rgb[row])
                },
            )
            assertFalse(yResult.isSuspected)
            if (i >= 4) assertEquals(i.toLong(), color.correction?.frameId)
        }
    }

    private fun lumaFrame(id: Int, stream: Long, sample: (Int, Int) -> Int): LumaFrame {
        val stride = width * 2 + 7
        val offset = 11
        val buffer = ByteBuffer.allocate(offset + stride * height).apply { position(offset) }
        for (y in 0 until height) for (x in 0 until width) {
            buffer.put(offset + y * stride + x * 2, sample(x, y).toByte())
        }
        return LumaFrame(id * 60_000_000L, width, height, buffer.asReadOnlyBuffer(), stride,
            pixelStride = 2, streamId = stream)
    }

    private fun brightness(y: Int, phase: Double) = (152 + 25 * sin(2 * PI * y / 24 + phase)).roundToInt()
}
