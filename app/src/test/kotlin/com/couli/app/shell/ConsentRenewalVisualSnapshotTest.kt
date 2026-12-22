@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.shell

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.ConsentRenewalDocument
import com.couli.app.privacy.ConsentRenewalFailure
import com.couli.app.privacy.ConsentRenewalState
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConsentRenewalVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()

    @Test fun readyLight() = capture("ready-light", ready)

    @Test fun readyDark() = capture("ready-dark", ready, dark = true)

    @Test fun loadingLight() = capture("loading-light", ConsentRenewalState.Loading)

    @Test fun loadingDark() = capture("loading-dark", ConsentRenewalState.Loading, dark = true)

    @Test fun submittingLight() = capture("submitting-light", submitting)

    @Test fun submittingDark() = capture("submitting-dark", submitting, dark = true)

    @Test fun failedWithBodyLight() = capture("failed-with-body-light", failedWithBody)

    @Test fun failedWithBodyDark() = capture("failed-with-body-dark", failedWithBody, dark = true)

    @Test fun failedWithoutBodyLight() = capture("failed-without-body-light", failedWithoutBody)

    @Test fun failedWithoutBodyDark() = capture("failed-without-body-dark", failedWithoutBody, dark = true)

    @Test fun secondNoticeLight() = capture("second-notice-light", ready, declining = true)

    @Test fun secondNoticeDark() = capture("second-notice-dark", ready, dark = true, declining = true)

    @Test
    @Config(fontScale = 2f)
    fun readyFont200() = capture("ready-font200-light", ready)

    private fun capture(
        name: String,
        state: ConsentRenewalState,
        dark: Boolean = false,
        declining: Boolean = false,
    ) {
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) {
                    ConsentRenewalDialog(state, declining, actions)
                }
            }
        }
        rule.onNodeWithTag(CONSENT_RENEWAL_TAG).assertIsDisplayed()
        val agree = rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsDisplayed()
        val declineTag = if (declining) PRIVACY_STILL_DISAGREE_TAG else PRIVACY_DISAGREE_TAG
        val decline = rule.onNodeWithTag(declineTag).assertIsDisplayed()
        if (state is ConsentRenewalState.Ready) agree.assertIsEnabled() else agree.assertIsNotEnabled()
        if (state is ConsentRenewalState.Submitting) decline.assertIsNotEnabled() else decline.assertIsEnabled()
        if (state is ConsentRenewalState.Failed) {
            rule.onNodeWithTag(CONSENT_RENEWAL_RETRY_TAG).assertIsDisplayed().assertIsEnabled()
        }
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(FOCUS_SETTLE_MILLIS)
        captureScreenRoboImage("src/test/snapshots/consent-renewal/$name.png")
    }

    private companion object {
        const val FOCUS_SETTLE_MILLIS = 200L
        val actions = ConsentRenewalActions({}, {}, {}, {}, {}, openLink = {})
        val document =
            ConsentRenewalDocument(
                title = "隐私政策",
                version = 3,
                body =
                    Json
                        .parseToJsonElement(
                            """
                            {"type":"doc","content":[
                              {"type":"heading","attrs":{"level":1},"content":[{"type":"text","text":"我们如何处理个人信息"}]},
                              {"type":"paragraph","content":[{"type":"text","text":"请阅读新版隐私政策。"},
                                {"type":"text","text":"查看相关说明","marks":[{"type":"link","attrs":{"href":"https://example.test/privacy"}}]}]},
                              {"type":"orderedList","content":[
                                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"登录时使用手机号验证身份。"}]}]},
                                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"使用订单信息查询返利。"}]}]}
                              ]},
                              {"type":"blockquote","content":[{"type":"paragraph","content":[{"type":"text","text":"你可以在隐私中心查看或撤回同意。"}]}]},
                              {"type":"horizontalRule"},
                              {"type":"heading","attrs":{"level":2},"content":[{"type":"text","text":"你的选择"}]},
                              {"type":"paragraph","content":[{"type":"text","text":"你可以在设置中管理系统权限。"}]}
                            ]}
                            """.trimIndent(),
                        ).jsonObject,
            )
        val ready = ConsentRenewalState.Ready(document)
        val submitting = ConsentRenewalState.Submitting(document)
        val failedWithBody = ConsentRenewalState.Failed(ConsentRenewalFailure.SUBMIT, document, 0L)
        val failedWithoutBody = ConsentRenewalState.Failed(ConsentRenewalFailure.LOAD, null, 0L)
    }
}
