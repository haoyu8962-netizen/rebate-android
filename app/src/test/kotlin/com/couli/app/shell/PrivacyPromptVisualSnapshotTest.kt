@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.shell

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.privacy.PromptStage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 首启弹窗与二次说明的参考图（BR-ID-11）：文字取自契约字典，字典换文案时这里会一起变。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrivacyPromptVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()

    @Test fun firstLight() = capture("first-light", PromptStage.FIRST)

    @Test fun firstDark() = capture("first-dark", PromptStage.FIRST, dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi", fontScale = 2f)
    fun firstNarrowFont200() = capture("first-320-font200-light", PromptStage.FIRST)

    /** 没有注销入口的安装包：说明里不写注销（BR-TEXT-14 表 D `.summary_beta`）。 */
    @Test fun firstNoDeletionLight() = capture("first-no-deletion-light", PromptStage.FIRST, deletionAvailable = false)

    @Test fun firstNoDeletionDark() = capture("first-no-deletion-dark", PromptStage.FIRST, dark = true, deletionAvailable = false)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi", fontScale = 2f)
    fun firstNoDeletionNarrowFont200() = capture("first-no-deletion-320-font200-light", PromptStage.FIRST, deletionAvailable = false)

    @Test fun secondLight() = capture("second-light", PromptStage.SECOND)

    @Test fun secondDark() = capture("second-dark", PromptStage.SECOND, dark = true)

    private fun capture(
        name: String,
        stage: PromptStage,
        dark: Boolean = false,
        deletionAvailable: Boolean = true,
    ) {
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                LaunchBackdrop()
                PrivacyPromptDialog(stage, PrivacyPromptActions({}, {}, {}, {}, {}), deletionAvailable)
            }
        }
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsDisplayed()
        captureScreenRoboImage("src/test/snapshots/privacy-prompt/$name.png")
    }
}
