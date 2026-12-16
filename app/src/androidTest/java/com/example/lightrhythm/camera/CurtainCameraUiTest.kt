package com.example.lightrhythm.camera

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

class CurtainCameraUiTest {
    @get:Rule(order = 0)
    val developerMode = object : ExternalResource() {
        private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
        private var previous = false

        override fun before() {
            previous = context.developerCameraMode
            context.developerCameraMode = true
        }

        override fun after() {
            context.developerCameraMode = previous
        }
    }

    @get:Rule(order = 1) val compose = createAndroidComposeRule<CurtainCameraActivity>()

    @Test fun antiFlickerStartsEnabledAndCanBePaused() {
        compose.waitUntil(30_000) { hasText("暂停防频闪") }
        val button = compose.onNodeWithText("暂停防频闪").performScrollTo()
        if (hasText("当前相机不支持手动设置快门")) {
            button.assertIsNotEnabled()
            return
        }
        button.performClick()
        compose.waitUntil(5_000) { hasText("启用防频闪") }
        compose.onNodeWithText("防频闪已暂停，使用相机自动曝光").assertExists()
        compose.onNodeWithText("启用防频闪").performClick()
        compose.waitUntil(5_000) { hasText("暂停防频闪") }
    }

    private fun hasText(text: String): Boolean =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test fun bandModelComparisonFollowsRepairPreviewOnlyInLabBuild() {
        compose.waitUntil(30_000) { hasText("手动调框") }
        val baseline = compose.onNodeWithText("A 原算法")
        val assisted = compose.onNodeWithText("B AI 辅助")
        if (!compose.activity.packageName.endsWith(".bandlab")) {
            baseline.assertDoesNotExist()
            assisted.assertDoesNotExist()
            return
        }

        val preview = compose.onNodeWithContentDescription("修复预览")
        preview.assertIsOn()
        assisted.assertIsEnabled().assertIsSelected()
        baseline.performScrollTo().assertIsNotSelected().performClick().assertIsSelected()
        assisted.assertIsNotSelected()

        preview.performScrollTo().performClick().assertIsOff()
        baseline.assertIsNotEnabled()
        assisted.assertIsNotEnabled()
        preview.performClick().assertIsOn()
        baseline.assertIsEnabled().assertIsSelected()
        assisted.performScrollTo().assertIsEnabled().performClick().assertIsSelected()
        baseline.assertIsNotSelected()
    }

    @Test fun cameraZoomCanUseShortcutsAndPinch() {
        compose.waitUntil(30_000) { hasText("手动调框") }
        assumeTrue("The camera has a 2× zoom shortcut", hasText("2×"))
        compose.onNodeWithText("1×").assertIsSelected()
        compose.onNodeWithText("2×").performClick().assertIsSelected()
        compose.onNodeWithText("1×").performClick().assertIsSelected()

        compose.onNodeWithContentDescription("相机取景").performTouchInput {
            val offset = Offset(width * .12f, 0f)
            down(0, center - offset)
            down(1, center + offset)
            updatePointerTo(0, center - offset * 1.5f)
            updatePointerTo(1, center + offset * 1.5f)
            move()
            up(0)
            up(1)
        }
        val zoom = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "当前变焦 1.5×")
        compose.waitUntil(5_000) { compose.onAllNodes(zoom).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun cameraFeedsColorDataAndDisplaysDetectionSeparatelyFromRepair() {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("手动调框").fetchSemanticsNodes().isNotEmpty()
        }
        // Monitoring must start in automatic mode, without a manually selected screen.
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("原图摩尔纹 · ", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("暂停防频闪").performScrollTo().assertExists()
        compose.onNodeWithText("手动调框").performScrollTo().performClick()
        compose.onNodeWithContentDescription("修复预览").performScrollTo().assertIsOn()
        compose.onNodeWithContentDescription("修复预览").performClick().assertIsOff()
        compose.onNodeWithContentDescription("修复预览").performClick().assertIsOn()
        compose.onNodeWithContentDescription("确认原画面为白色或灰色").performScrollTo().performClick().assertIsOn()
        compose.waitUntil(30_000) {
            listOf("彩色检测 · 暂无明确宽幅彩色横纹", "彩色检测 · 发现宽幅颜色变化", "彩色检测 · 疑似宽幅彩色横纹").any { text ->
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        compose.onNodeWithText("实时修复 · ", substring = true).assertExists()
        compose.onNodeWithText("明暗检测 · ", substring = true).assertExists()
        compose.onNodeWithText("彩色检测 · ", substring = true).assertExists()
        compose.onNodeWithText("原图摩尔纹 · ", substring = true).assertExists()
        val output = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "curtain-detection-ui.png")
        output.outputStream().use {
            assertTrue(compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
