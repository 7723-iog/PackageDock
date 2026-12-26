package com.packagedock.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.packagedock.app.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppSmokeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun mainTabsRenderSearchCloudTasksAndAboutScreens() {
        composeRule.waitForIdle()
        composeRule.onNodeWithText("搜索 GitHub 仓库").assertExists()
        composeRule.onNodeWithText("网盘").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("网盘分享解析").assertIsDisplayed()
        composeRule.onNodeWithText("任务").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("下载任务").assertIsDisplayed()
        composeRule.onNodeWithText("关于").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("开源与许可证").assertIsDisplayed()
    }
}