package com.example.lightrhythm.camera

import java.util.Locale
import kotlin.math.abs

internal data class CurtainZoom(
    val ratio: Float,
    val minimum: Float,
    val maximum: Float,
    val pending: Boolean = false,
) {
    val supported: Boolean get() = maximum - minimum >= .01f

    fun shortcuts(): List<Float> = buildList {
        if (minimum < .99f) add(minimum)
        add(1f.coerceIn(minimum, maximum))
        if (2f in minimum..maximum) add(2f)
        if (3f in minimum..maximum) add(3f)
        if (size == 1 && abs(maximum - first()) >= .01f) add(maximum)
    }.distinct()
}

internal fun zoomText(ratio: Float): String =
    String.format(Locale.ROOT, "%.2f", ratio).trimEnd('0').trimEnd('.') + "×"
