package com.example.lightrhythm.camera

import android.view.SurfaceView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.viewinterop.AndroidView
import org.junit.Rule
import org.junit.Test

class CurtainZoomControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun zoomShortcutsAndPinchWorkOverTheViewfinderSurface() {
        val ratio = mutableFloatStateOf(1f)
        compose.setContent {
            Box(
                Modifier.fillMaxSize().testTag("viewfinder")
                    .pinchCameraZoom(enabled = true) { ratio.floatValue *= it },
            ) {
                AndroidView(factory = { SurfaceView(it) }, modifier = Modifier.fillMaxSize())
                CurtainZoomControls(CurtainZoom(ratio.floatValue, .5f, 8f), enabled = true,
                    onZoom = { ratio.floatValue = it }, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
        compose.onNodeWithText("1×").assertIsSelected()
        compose.onNodeWithText("2×").performClick().assertIsSelected()
        compose.onNodeWithText("1×").performClick().assertIsSelected()

        compose.onNodeWithTag("viewfinder").performTouchInput {
            val offset = Offset(100f, 0f)
            down(0, center - offset)
            down(1, center + offset)
            updatePointerTo(0, center - offset * 1.5f)
            updatePointerTo(1, center + offset * 1.5f)
            move()
            up(0)
            up(1)
        }
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "当前变焦 1.5×"))
            .assertExists()
    }
}
