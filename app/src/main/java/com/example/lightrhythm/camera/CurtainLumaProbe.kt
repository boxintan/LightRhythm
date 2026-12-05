package com.example.lightrhythm.camera

import android.graphics.Bitmap
import com.example.lightrhythm.detection.RealtimeBandingDetector
import com.example.lightrhythm.model.FrameRegion
import com.example.lightrhythm.model.LumaFrame
import com.example.lightrhythm.model.RealtimeDetectionResult
import com.example.lightrhythm.model.RealtimeDetectionStatus
import com.example.lightrhythm.model.ArgbColorPixels
import com.example.lightrhythm.model.RealtimeColorStatus
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Only called on the analyzer thread while CameraX owns the Y plane. */
internal class CurtainLumaProbe {
    private val detector = RealtimeBandingDetector()
    private var pixels = IntArray(0)
    private var luminance = ByteBuffer.allocate(0)

    /** Uses the same cropped, unrotated Bitmap as the repair/render path. No matrix guessing. */
    fun analyze(bitmap: Bitmap, timestampNs: Long, streamId: Long,
        sensorRegion: CurtainRegion, neutralSource: Boolean): RealtimeDetectionResult? {
        val count = bitmap.width * bitmap.height
        if (pixels.size != count) {
            pixels = IntArray(count)
            luminance = ByteBuffer.allocate(count)
        }
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p ushr 16) and 255; val g = (p ushr 8) and 255; val b = p and 255
            luminance.put(i, ((299 * r + 587 * g + 114 * b + 500) / 1000).toByte())
        }
        return analyze(LumaFrame(timestampNs, bitmap.width, bitmap.height, luminance, bitmap.width,
            streamId = streamId, color = ArgbColorPixels(pixels, bitmap.width),
            assumeNeutralBackground = neutralSource), FrameRegion(0, 0, bitmap.width, bitmap.height), sensorRegion)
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

internal fun RealtimeDetectionResult?.curtainStatus(): String = when (this?.luminanceStatus) {
    RealtimeDetectionStatus.TEMPORAL_CANDIDATE -> {
        val period = measurement?.periodPixels?.roundToInt()
        if (period == null) "疑似移动明暗条纹" else "疑似移动明暗条纹，周期约 " + period + " 像素"
    }
    RealtimeDetectionStatus.SPATIAL_CANDIDATE -> "有周期起伏，正在确认是否移动"
    RealtimeDetectionStatus.UNSTABLE_SCENE -> "场景变化，正在重新检测"
    RealtimeDetectionStatus.STALE_FRAME -> "等待新帧"
    RealtimeDetectionStatus.INSUFFICIENT_DATA, null -> "当前区域证据不足"
    else -> "暂无明确明暗条纹"
}

internal fun RealtimeDetectionResult?.curtainColorStatus(): String = when (this?.color?.status) {
    RealtimeColorStatus.SUSPECTED_BROAD_COLOR_BAND -> "疑似宽幅彩色横纹"
    RealtimeColorStatus.SPATIAL_COLOR_PATTERN -> if (this?.color?.neutralBackgroundConfirmed == true)
        "发现宽幅颜色变化，正在确认" else "发现宽幅颜色变化，请确认原画面颜色"
    RealtimeColorStatus.NO_CLEAR_COLOR_BANDING -> "暂无明确宽幅彩色横纹"
    RealtimeColorStatus.NO_COLOR_DATA -> "当前帧缺少颜色数据"
    RealtimeColorStatus.STALE_FRAME -> "等待新帧"
    else -> "当前区域颜色证据不足"
}

/** Capture admission is a detection verdict, not proof that preview repair already succeeded. */
internal fun RealtimeDetectionResult?.curtainColorConfirmed(streamId: Long, timestampNs: Long): Boolean =
    this != null && this.streamId == streamId && this.timestampNs == timestampNs && color.isSuspected
