package com.example.lightrhythm

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test

class RhythmHomeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun homeShowsItsActionsAndCanOpenTheSampleAfterReturningFromRepair() {
        compose.onNodeWithText("选择照片").assertHasClickAction()
        compose.onNodeWithText("实时修复").assertHasClickAction()
        compose.onNodeWithText("设置").assertHasClickAction()
        if (isUpdatableBuild) {
            compose.onNodeWithText("检查更新").assertHasClickAction()
        }
        compose.onNodeWithContentDescription("返回首页").assertDoesNotExist()

        openBundledSample()
        compose.onNodeWithContentDescription("返回首页").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("所选照片预览").assertDoesNotExist()
        compose.onNodeWithText("选择照片").assertHasClickAction()

        openBundledSample()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithContentDescription("返回首页").assertDoesNotExist()
        compose.onNodeWithText("选择照片").assertHasClickAction()
    }

    private fun openBundledSample() {
        compose.onNodeWithText("体验演示样片").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("所选照片预览").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("所选照片预览").assertIsDisplayed()
    }
}
