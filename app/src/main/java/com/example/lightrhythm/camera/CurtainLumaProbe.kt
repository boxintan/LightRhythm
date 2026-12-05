package com.example.lightrhythm.camera

import com.example.lightrhythm.detection.RealtimeBandingDetector
import com.example.lightrhythm.model.FrameRegion
import com.example.lightrhythm.model.LumaFrame
import com.example.lightrhythm.model.RealtimeDetectionResult
import com.example.lightrhythm.model.RealtimeDetectionStatus
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class CurtainLumaRequest(val revision: Long, val region: CurtainRegion)

/** Only called on the analyzer thread while CameraX owns the Y plane. */
internal class CurtainLumaProbe {
    private val detector = RealtimeBandingDetector()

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

internal fun RealtimeDetectionResult?.curtainStatus(): String = when (this?.status) {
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
