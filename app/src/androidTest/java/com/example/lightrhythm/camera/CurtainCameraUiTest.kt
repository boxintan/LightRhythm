package com.example.lightrhythm.camera

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CurtainCameraUiTest {
    @get:Rule val compose = createAndroidComposeRule<CurtainCameraActivity>()

    @Test fun antiFlickerFinishesTheSweepOrReportsMissingManualExposure() {
        compose.waitUntil(30_000) { hasText("自动防频闪") }
        val button = compose.onNodeWithText("自动防频闪").performScrollTo()
        if (hasText("当前相机不支持手动设置快门")) {
            button.assertIsNotEnabled()
            return
        }
        button.performClick()
        compose.waitUntil(12_000) {
            hasText("恢复自动曝光") || hasText("未测到更好的快门，使用相机自动曝光")
        }
        if (hasText("恢复自动曝光")) {
            compose.onNodeWithText("恢复自动曝光").performScrollTo().performClick()
        }
        compose.onNodeWithText("自动防频闪").assertIsEnabled()
    }

    private fun hasText(text: String): Boolean =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test fun cameraFeedsColorDataAndDisplaysDetectionSeparatelyFromRepair() {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("手动调框").fetchSemanticsNodes().isNotEmpty()
        }
        // Monitoring must start in automatic mode, without a manually selected screen.
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("原图摩尔纹 · ", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("自动防频闪").performScrollTo().assertExists()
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
