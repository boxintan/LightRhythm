package com.example.lightrhythm.camera

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.lightrhythm.BuildConfig
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

/** Exercise the viewfinder judges see, without enabling the developer controls. */
class ContestPreviewUiTest {
    @get:Rule(order = 0)
    val standardCamera = object : ExternalResource() {
        private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
        private var previous = false

        override fun before() {
            assumeTrue("Requires the competition APK", BuildConfig.CONTEST_BUILD)
            check(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                "Grant camera permission to ${context.packageName} before running this test"
            }
            previous = context.developerCameraMode
            context.developerCameraMode = false
        }

        override fun after() {
            context.developerCameraMode = previous
        }
    }

    @get:Rule(order = 1) val compose = createAndroidComposeRule<CurtainCameraActivity>()

    private fun awaitViewfinder() {
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasText("B AI 辅助") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("拍照").assertIsDisplayed()
    }

    @Test fun sameInputSwitchesInferenceWithoutResettingCameraSelection() {
        awaitViewfinder()
        // A tinted header crosses a column wave. A shared AI map with gain=1 would fail this test.
        val width = 240
        val height = 180
        val pixels = IntArray(width * height) { index ->
            val wave = (20 * sin(2 * PI * (index % width) / 53.0 + .3)).roundToInt()
            val tint = wave + if (index / width in 20..54) 20 else 0
            (255 shl 24) or ((194 - tint / 2) shl 16) or (194 shl 8) or (194 + tint)
        }
        fun estimate(request: CurtainFrameRequest) =
            requireNotNull(request.estimatePreview(pixels, width, height, null, false, false))

        val first = compose.activity.currentFrameRequest
        val model = requireNotNull(estimate(first).bandDecision)
        assertTrue(model.columns && model.gain > 0f)
        compose.onNodeWithText("A 原算法").performClick()
        val baseline = compose.activity.currentFrameRequest
        assertEquals(first.revision, baseline.revision)
        assertTrue(baseline.previewRevision > first.previewRevision)
        val original = estimate(baseline)
        assertNull(original.bandDecision)
        assertTrue(original.moire)
        compose.onNodeWithText("B AI 辅助").performClick()
        val again = compose.activity.currentFrameRequest
        assertTrue(again.previewRevision > baseline.previewRevision)
        assertEquals(first.revision, again.revision)
        assertEquals(model, estimate(again).bandDecision)
    }

    @Test fun startsAssistedAndRetainsTheComparisonAcrossRecreation() {
        awaitViewfinder()
        val assisted = compose.onNodeWithText("B AI 辅助")
        val baseline = compose.onNodeWithText("A 原算法")
        assisted.assertIsDisplayed().assertIsSelected()
        baseline.assertIsDisplayed().assertIsNotSelected().performClick().assertIsSelected()
        assisted.assertIsNotSelected()

        compose.activityRule.scenario.recreate()
        awaitViewfinder()
        baseline.assertIsSelected()
        assisted.assertIsNotSelected().performClick().assertIsSelected()
        baseline.assertIsNotSelected()
    }
}
