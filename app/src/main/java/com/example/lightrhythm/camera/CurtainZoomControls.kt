package com.example.lightrhythm.camera

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal fun Modifier.pinchCameraZoom(enabled: Boolean, onScale: (Float) -> Unit): Modifier =
    pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var accumulatedScale = 1f
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed && it.previousPressed } >= 2) {
                    val scale = event.calculateZoom()
                    if (scale.isFinite() && scale != 1f) {
                        accumulatedScale *= scale
                        if (abs(accumulatedScale - 1f) >= .01f) {
                            onScale(accumulatedScale)
                            accumulatedScale = 1f
                        }
                        event.changes.forEach { it.consume() }
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }

@Composable
internal fun CurtainZoomControls(
    zoom: CurtainZoom, enabled: Boolean, onZoom: (Float) -> Unit, modifier: Modifier = Modifier,
) {
    val shortcuts = zoom.shortcuts()
    val selectedIndex = shortcuts.indexOfFirst { abs(it - zoom.ratio) < .015f }
    Surface(modifier, color = Color(0xDC0B1018), contentColor = Color.White, shape = CircleShape) {
        Row(
            Modifier.padding(horizontal = 4.dp).semantics { stateDescription = "当前变焦 ${zoomText(zoom.ratio)}" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            shortcuts.forEachIndexed { index, ratio ->
                val active = index == selectedIndex
                TextButton(
                    onClick = { onZoom(ratio) },
                    enabled = enabled,
                    modifier = Modifier.widthIn(max = 52.dp).semantics { selected = active },
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = if (active) Color(0xFF26394F) else Color.Transparent,
                        contentColor = if (active) Color(0xFFE8F2FF) else Color.White,
                        disabledContentColor = Color.White.copy(alpha = .45f),
                    ),
                ) { Text(zoomText(ratio), maxLines = 1) }
            }
            if (selectedIndex < 0) {
                Text(zoomText(zoom.ratio), Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
