package com.example.lightrhythm.camera

import kotlin.math.hypot
import kotlin.math.min

internal data class CurtainPoint(val x: Float, val y: Float)

/** Clockwise points in normalized coordinates, with the origin at the top left. */
internal data class CurtainRegion(val corners: List<CurtainPoint>) {
    init {
        require(corners.size == 4)
    }

    private val edgeLengths = FloatArray(corners.size) { i ->
        val a = corners[i]
        val b = corners[(i + 1) % corners.size]
        hypot(b.x - a.x, b.y - a.y)
    }

    fun moveCorner(index: Int, point: CurtainPoint): CurtainRegion {
        val points = corners.toMutableList()
        points[index] = CurtainPoint(point.x.coerceIn(0f, 1f), point.y.coerceIn(0f, 1f))
        val convex = points.indices.all { i ->
            edgeCross(points[i], points[(i + 1) % 4], points[(i + 2) % 4]) >= .008f
        }
        return if (convex) CurtainRegion(points) else this
    }

    fun inSensorCoordinates(rotation: Int): CurtainRegion = CurtainRegion(corners.map {
        when (rotation) {
            90 -> CurtainPoint(it.y, 1f - it.x)
            180 -> CurtainPoint(1f - it.x, 1f - it.y)
            270 -> CurtainPoint(1f - it.y, it.x)
            else -> it
        }
    })

    fun contains(x: Float, y: Float): Boolean = corners.indices.all { i ->
        val a = corners[i]
        val b = corners[(i + 1) % 4]
        (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0f
    }

    fun weight(x: Float, y: Float): Float {
        var distance = Float.POSITIVE_INFINITY
        for (i in corners.indices) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val cross = dx * (y - a.y) - dy * (x - a.x)
            if (cross <= 0f) return 0f
            distance = min(distance, cross / edgeLengths[i])
        }
        val t = (distance / FEATHER).coerceAtMost(1f)
        return t * t * (3f - 2f * t)
    }

    companion object {
        const val FEATHER = .012f
        val Default = CurtainRegion(listOf(
            CurtainPoint(.12f, .18f), CurtainPoint(.88f, .18f),
            CurtainPoint(.88f, .82f), CurtainPoint(.12f, .82f),
        ))

        private fun edgeCross(a: CurtainPoint, b: CurtainPoint, p: CurtainPoint): Float =
            (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
    }
}

internal data class FrameGeometry(val width: Int, val height: Int, val rotation: Int) {
    val uprightWidth: Int get() = if (rotation % 180 == 0) width else height
    val uprightHeight: Int get() = if (rotation % 180 == 0) height else width
}

internal data class FitArea(val left: Float, val top: Float, val width: Float, val height: Float) {
    fun toView(point: CurtainPoint): CurtainPoint =
        CurtainPoint(left + width * point.x, top + height * point.y)

    fun fromView(x: Float, y: Float): CurtainPoint =
        CurtainPoint((x - left) / width, (y - top) / height)

    companion object {
        fun of(width: Int, height: Int, geometry: FrameGeometry): FitArea {
            val scale = min(width.toFloat() / geometry.uprightWidth, height.toFloat() / geometry.uprightHeight)
            val drawWidth = geometry.uprightWidth * scale
            val drawHeight = geometry.uprightHeight * scale
            return FitArea((width - drawWidth) / 2, (height - drawHeight) / 2, drawWidth, drawHeight)
        }
    }
}
