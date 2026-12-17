package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.agent.AgentController
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AI 助手页第 4 批界面的快照：空对话与对话中，浅色 / 深色 / 200% 字号 / 320 宽。公示用「模型名称 + 登记编号」两行的示例文字，示例问题三条，
 * 【订单帮助】按已接线显示。数据全是合成样例。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentChatB4SnapshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var frame by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var contentSet = false

    private fun kit() =
        AgentUiKit().apply {
            filing = "模型名称：演示模型\n登记编号：TEST-0001"
            examples = listOf("帮我找 500 元以内的降噪耳机", "这个链接有返利吗", "返利什么时候到账")
        }

    private fun render(
        kit: AgentUiKit,
        controller: AgentController,
        look: Look = Look(),
    ) {
        if (!contentSet) {
            contentSet = true
            composeRule.setContent { frame?.invoke() }
        }
        val base = kit.ui()
        val ui = AgentPageUi(mapCard = base.mapCard, memory = base.memory, paste = base.paste, openOrderHelp = {})
        composeRule.runOnIdle { frame = { key(controller.serial, look) { Frame(controller, ui, look) } } }
        idle()
    }

    @Composable
    private fun Frame(
        controller: AgentController,
        ui: AgentPageUi,
        look: Look,
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(LocalDensity.current.density, look.fontScale),
            LocalProductImageLoader provides AgentUiKit.images,
        ) {
            CouliTheme(darkTheme = look.dark) {
                Box(modifier = Modifier.width(look.widthDp.dp).fillMaxHeight().background(CouliColors.backgroundCanvas)) {
                    AgentScreen(controller, ui)
                }
            }
        }
    }

    private fun idle() =
        repeat(ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
        }

    private fun shot(name: String) = composeRule.onRoot().captureRoboImage("src/test/snapshots/$name.png")

    private fun controller(kit: AgentUiKit) = composeRule.runOnIdle { kit.controller() }

    @Test
    fun emptyConversation() {
        LOOKS.forEach { (name, look) ->
            val kit = kit()
            render(kit, controller(kit), look)
            shot("b4-01-empty-$name")
        }
    }

    @Test
    fun emptyConversationWithDraftAndWithoutExamples() {
        val typed = kit()
        render(typed, controller(typed))
        composeRule.onNodeWithTag(AgentTags.INPUT).performTextInput("帮我找纯牛奶，24 盒装")
        idle()
        shot("b4-02-empty-draft")
        val bare = kit().apply { examples = emptyList() }
        render(bare, controller(bare))
        shot("b4-03-empty-no-examples")
    }

    @Test
    fun conversation() {
        LOOKS.forEach { (name, look) ->
            val kit = kit()
            val c = controller(kit)
            composeRule.runOnIdle { kit.play(c, "normal-page-guide", "提现进度在哪看") }
            render(kit, c, look)
            shot("b4-04-conversation-$name")
        }
    }

    private data class Look(
        val dark: Boolean = false,
        val fontScale: Float = 1f,
        val widthDp: Int = 390,
    )

    private companion object {
        const val ROUNDS = 4
        val LOOKS =
            listOf(
                "light" to Look(),
                "dark" to Look(dark = true),
                "font200" to Look(fontScale = 2f),
                "dark-font200" to Look(dark = true, fontScale = 2f),
                "w320-font200" to Look(fontScale = 2f, widthDp = 320),
            )
    }
}
