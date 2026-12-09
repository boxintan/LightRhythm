package com.example.lightrhythm.camera

import android.graphics.Bitmap
import com.example.lightrhythm.detection.RealtimeBandingDetector
import com.example.lightrhythm.detection.RealtimeMoireMonitor
import com.example.lightrhythm.detection.RealtimeMoireResult
import com.example.lightrhythm.detection.RealtimeMoireStatus
import com.example.lightrhythm.detection.RealtimeRollingLuma
import com.example.lightrhythm.model.FrameRegion
import com.example.lightrhythm.model.LumaFrame
import com.example.lightrhythm.model.RealtimeDetectionResult
import com.example.lightrhythm.model.RealtimeDetectionStatus
import com.example.lightrhythm.model.ArgbColorPixels
import com.example.lightrhythm.model.RealtimeColorResult
import com.example.lightrhythm.model.RealtimeColorStatus
import com.example.lightrhythm.model.RealtimeDetectionConfig
import com.example.lightrhythm.model.FrameStripeAxis
import com.example.lightrhythm.model.RollingLumaEvidence
import com.example.lightrhythm.model.RollingLumaStatus
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class CurtainFrameDetections(
    val banding: RealtimeDetectionResult?,
    val moire: RealtimeMoireResult,
    val rollingLuma: RollingLumaEvidence,
    val previewColor: RealtimeColorResult?,
)

/** Only called serially on the camera analyzer thread, before repair/rendering. */
internal class CurtainLumaProbe {
    private val detector = RealtimeBandingDetector(RealtimeDetectionConfig(enableRollingLuma = false))
    private val moireMonitor = RealtimeMoireMonitor()
    private val rollingMonitor = RealtimeRollingLuma(FrameStripeAxis.ROWS)
    private var pixels = IntArray(0)
    private var luminance = ByteBuffer.allocate(0)

    /** Uses the same cropped, unrotated Bitmap as the repair/render path. No matrix guessing. */
    fun analyze(bitmap: Bitmap, timestampNs: Long, streamId: Long,
        sensorRegion: CurtainRegion, neutralSource: Boolean): RealtimeDetectionResult? {
        val frame = bitmapFrame(bitmap, timestampNs, streamId, neutralSource, needsLuma = true)
        return analyze(frame, frame.region, sensorRegion)
    }

    /** Moire always sees the entire ORIGINAL preview, including when no curtain is located.
     * The camera epoch is independent of manual curtain selection and neutral-source consent.
     */
    fun inspect(bitmap: Bitmap, timestampNs: Long, cameraStreamId: Long, selectionStreamId: Long,
        sensorRegion: CurtainRegion?, neutralSource: Boolean, analyzeMoire: Boolean = true,
        moireOverride: RealtimeMoireResult? = null,
        allowColorFallback: Boolean = true): CurtainFrameDetections {
        val raw = bitmapFrame(bitmap, timestampNs, cameraStreamId, neutralSource, needsLuma = true)
        val moire = if(analyzeMoire) moireMonitor.analyze(raw) else moireOverride ?: RealtimeMoireResult(
            timestampNs,cameraStreamId,raw.region,RealtimeMoireStatus.SCANNING,emptyList(),0,116,false,null)
        val rolling = rollingMonitor.analyze(raw)
        val banding = sensorRegion?.let { analyze(raw.copy(streamId = selectionStreamId), raw.region, it) }
        val focusedColor = banding?.color
        val previewColor = if (allowColorFallback && focusedColor?.bands.isNullOrEmpty()) {
            detectPreviewColor(raw) ?: focusedColor
        } else focusedColor
        return CurtainFrameDetections(banding, moire, rolling, previewColor)
    }

    private fun bitmapFrame(bitmap: Bitmap, timestampNs: Long, streamId: Long,
        neutralSource: Boolean, needsLuma: Boolean): LumaFrame {
        val count = bitmap.width * bitmap.height
        if (pixels.size != count) {
            pixels = IntArray(count)
            luminance = ByteBuffer.allocate(count)
        }
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        if (needsLuma) for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p ushr 16) and 255; val g = (p ushr 8) and 255; val b = p and 255
            luminance.put(i, ((299 * r + 587 * g + 114 * b + 500) / 1000).toByte())
        }
        return LumaFrame(timestampNs, bitmap.width, bitmap.height, luminance, bitmap.width,
            streamId = streamId, color = ArgbColorPixels(pixels, bitmap.width),
            assumeNeutralBackground = neutralSource)
    }

    fun analyze(frame: LumaFrame, crop: FrameRegion, sensorRegion: CurtainRegion): RealtimeDetectionResult? {
        val bounds = sensorRegion.inscribedLumaRegion(crop) ?: return null
        return detector.analyze(frame.copy(region = bounds))
    }
}

/** A uses a rectangle. Intersect two horizontal slices of the convex curtain polygon. */
internal fun CurtainRegion.inscribedLumaRegion(crop: FrameRegion): FrameRegion? {
    if (crop.width <= 0 || crop.height <= 0) return null
    val low = corners.minOf { it.y }
    val high = corners.maxOf { it.y }
    val inset = (high - low) * .10f
    val top = low + inset
    val bottom = high - inset
    fun crossings(y: Float): List<Float> = corners.indices.mapNotNull { i ->
        val a = corners[i]
        val b = corners[(i + 1) % 4]
        if (a.y == b.y || y !in min(a.y, b.y)..max(a.y, b.y)) null
        else a.x + (b.x - a.x) * (y - a.y) / (b.y - a.y)
    }
    val upper = crossings(top)
    val lower = crossings(bottom)
    if (upper.size < 2 || lower.size < 2) return null
    val left = max(upper.min(), lower.min())
    val right = min(upper.max(), lower.max())
    val region = FrameRegion(
        crop.left + ceil(left * crop.width).toInt(),
        crop.top + ceil(top * crop.height).toInt(),
        crop.left + floor(right * crop.width).toInt(),
        crop.top + floor(bottom * crop.height).toInt(),
    )
    return region.takeIf { it.width >= 32 && it.height >= 64 &&
        it.left >= crop.left && it.top >= crop.top && it.right <= crop.right && it.bottom <= crop.bottom }
}

internal fun RealtimeDetectionResult?.curtainStatus(rolling: RollingLumaEvidence? = null): String {
    if (rolling?.isSuspected == true) return "疑似滚动明暗横纹"
    return when (this?.luminanceStatus) {
        RealtimeDetectionStatus.TEMPORAL_CANDIDATE -> {
            val period = measurement?.periodPixels?.roundToInt()
            if (period == null) "疑似移动明暗条纹" else "疑似移动明暗条纹，周期约 " + period + " 像素"
        }
        RealtimeDetectionStatus.SPATIAL_CANDIDATE -> "有周期起伏，正在确认是否移动"
        RealtimeDetectionStatus.UNSTABLE_SCENE -> "场景变化，正在重新检测"
        RealtimeDetectionStatus.STALE_FRAME -> "等待新帧"
        else -> when (rolling?.status) {
            RollingLumaStatus.WARMING_UP -> "正在积累滚动横纹证据"
            RollingLumaStatus.SPATIAL_CANDIDATE -> "发现跨帧明暗变化，正在确认滚动"
            RollingLumaStatus.CONTENT_UNRESOLVED -> "画面内容或运动证据不足，尚未确认滚动横纹"
            RollingLumaStatus.STALE_FRAME -> "等待新帧"
            RollingLumaStatus.NO_EVIDENCE -> if (this == null) "原图暂无明确滚动横纹" else "暂无明确明暗条纹"
            else -> if (this == null) "当前区域证据不足" else "暂无明确明暗条纹"
        }
    }
}

internal fun RealtimeColorResult?.curtainColorStatus(rotationDegrees: Int): String = when (this?.status) {
    RealtimeColorStatus.SUSPECTED_BROAD_COLOR_BAND, RealtimeColorStatus.SPATIAL_COLOR_PATTERN -> {
        val axis = bands.maxByOrNull { it.chromaSpread }?.axis
        val direction = if (axis == null) "" else if (
            (axis == FrameStripeAxis.COLUMNS) != (rotationDegrees % 180 != 0)
        ) "竖向" else "横向"
        "疑似${direction}宽幅彩色条带"
    }
    RealtimeColorStatus.NO_CLEAR_COLOR_BANDING -> "暂无明确宽幅彩色条带"
    RealtimeColorStatus.NO_COLOR_DATA -> "当前帧缺少颜色数据"
    RealtimeColorStatus.STALE_FRAME -> "等待新帧"
    else -> "当前区域颜色证据不足"
}

/** Capture admission is a detection verdict, not proof that preview repair already succeeded. */
internal fun RealtimeDetectionResult?.curtainColorConfirmed(streamId: Long, timestampNs: Long): Boolean =
    this != null && this.streamId == streamId && this.timestampNs == timestampNs && color.isSuspected

internal fun RealtimeMoireResult?.curtainMoireStatus(): String = when (this?.status) {
    RealtimeMoireStatus.SUSPECTED_MOIRE -> if(this?.singleFrameResult?.isLocalSuspected==true)
        "近期疑似局部摩尔纹" else "近期疑似摩尔纹"
    RealtimeMoireStatus.SPATIAL_CANDIDATE -> if(this?.singleFrameResult?.isSuspected==true)
        "发现摩尔纹特征，正在连续确认" else "近期有局部颜色纹理线索，继续检测"
    RealtimeMoireStatus.SCANNING -> "正在检测原始画面"
    RealtimeMoireStatus.NO_CLEAR_MOIRE -> "近期采样未见明确摩尔纹"
    RealtimeMoireStatus.SCENE_CHANGED -> "场景变化，正在重新扫描"
    RealtimeMoireStatus.NO_COLOR_DATA -> "当前帧缺少颜色数据"
    RealtimeMoireStatus.INSUFFICIENT_DATA -> "原图尺寸不足，暂未评估"
    RealtimeMoireStatus.STALE_FRAME -> "等待新帧"
    null -> "等待原始画面"
}
