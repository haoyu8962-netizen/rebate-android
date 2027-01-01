@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.shell

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.LegalCopy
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
class AgreementVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()

    @Test fun light() = capture("light")

    @Test fun dark() = capture("dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi", fontScale = 2f)
    fun narrowFont200() = capture("320-font200-light")

    @Test
    @Config(qualifiers = "w840dp-h844dp-xhdpi")
    fun wide() = capture("840-light")

    /** 长文滚到底：卡片四边仍在，最后一段完整、不贴边。 */
    @Test fun longScrolledToTheEnd() {
        val last = "全文完"
        val paragraphs = List(LONG_PARAGRAPHS) { "第 ${it + 1} 段。使用不同功能时，需要的信息也有所不同，具体见个人信息收集清单。" } + last
        val content = paragraphs.joinToString(",") { """{"type":"paragraph","content":[{"type":"text","text":"$it"}]}""" }
        val body = Json.parseToJsonElement("""{"type":"doc","content":[$content]}""").jsonObject
        val long = LegalCopy(type = copy.type, version = copy.version, title = copy.title, publishedAt = copy.publishedAt, body = body)
        rule.setContent {
            CouliTheme(darkTheme = false) { AgreementPage(long, onBack = {}, onOpenLink = {}) }
        }
        rule.onNodeWithText(last).assertDoesNotExist()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(last))
        rule.onNodeWithText(last).assertIsDisplayed()
        captureScreenRoboImage("src/test/snapshots/agreement/long-end-light.png")
    }

    private fun capture(
        name: String,
        dark: Boolean = false,
    ) {
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                AgreementPage(copy, onBack = {}, onOpenLink = {})
            }
        }
        rule.onNode(hasText(copy.title) and isHeading()).assertIsDisplayed()
        rule.onNodeWithText("版本 3").assertIsDisplayed()
        rule.onNodeWithText("更新日期 2026-10-01").assertIsDisplayed()
        rule.onNode(hasText("我们如何使用个人信息") and isHeading()).assertIsDisplayed()
        rule.onNodeWithText("3.").assertIsDisplayed()
        captureScreenRoboImage("src/test/snapshots/agreement/$name.png")
    }

    private companion object {
        const val LONG_PARAGRAPHS = 40
        val copy =
            LegalCopy(
                type = "privacy",
                version = 3,
                title = "隐私政策",
                publishedAt = "2026-09-30T16:00:00Z",
                body =
                    Json
                        .parseToJsonElement(
                            """
                            {"type":"doc","content":[
                              {"type":"heading","attrs":{"level":1},"content":[{"type":"text","text":"我们如何使用个人信息"}]},
                              {"type":"paragraph","content":[{"type":"text","text":"使用不同功能时，需要的信息也有所不同。"}]},
                              {"type":"orderedList","attrs":{"start":3},"content":[
                                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"登录时使用手机号验证身份。"}]}]},
                                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"查询返利时使用订单信息。"}]}]}
                              ]},
                              {"type":"blockquote","content":[{"type":"paragraph","content":[{"type":"text","text":"你可以随时在隐私中心撤回同意。"}]}]},
                              {"type":"heading","attrs":{"level":2},"content":[{"type":"text","text":"了解详情"}]},
                              {"type":"paragraph","content":[{"type":"text","text":"查看个人信息收集清单",
                                "marks":[{"type":"link","attrs":{"href":"https://example.test/collect"}}]}]}
                            ]}
                            """.trimIndent(),
                        ).jsonObject,
            )
    }
}
