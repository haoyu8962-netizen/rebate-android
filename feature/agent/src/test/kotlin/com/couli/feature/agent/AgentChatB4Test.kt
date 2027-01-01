package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.agent.AgentConsentGate
import com.couli.core.agent.AgentController
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AI 助手页第 4 批界面（docs/changes/20261216-第4批App界面开发放行）的验收：欢迎横幅、示例列表卡、带图标可横滑的快捷胶囊、图标发送键；
 * 以及稿子没画但规则要求保留的：标题取 agent.name（BR-TEXT-16）、公示固定在顶部（BR-ID-15）、首屏固定欢迎语（BR-TEXT-22）、【新对话】、
 * 粘贴只触发本机识别（BR-ID-16，见 AgentScreenTest.pasteOnlyStartsRecognitionAndLeavesTheDraftAlone）、发送中【停止】与全部置灰条件。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions")
class AgentChatB4Test {
    @get:Rule
    val composeRule = createComposeRule()

    private val kit = AgentUiKit()
    private var current by mutableStateOf<AgentController?>(null)
    private var helpOpens = 0

    private fun show(
        controller: AgentController,
        fontScale: Float = 1f,
        help: (() -> Unit)? = { helpOpens += 1 },
        blocked: Boolean = false,
    ) {
        current = controller
        val base = kit.ui()
        val ui =
            AgentPageUi(
                mapCard = base.mapCard,
                blocked = MutableStateFlow(blocked),
                memory = base.memory,
                paste = base.paste,
                openOrderHelp = help,
            )
        composeRule.setContent { Host(ui, fontScale) }
        idle()
    }

    @Composable
    private fun Host(
        ui: AgentPageUi,
        fontScale: Float,
    ) {
        val c = current ?: return
        CompositionLocalProvider(
            LocalProductImageLoader provides AgentUiKit.images,
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
        ) {
            CouliTheme { key(c.serial) { AgentScreen(c, ui) } }
        }
    }

    private fun idle() =
        repeat(ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
        }

    private fun has(tag: String): Boolean = composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun node(tag: String): SemanticsNode = composeRule.onNodeWithTag(tag).fetchSemanticsNode()

    /** 这个节点及其后代的全部可见文字。 */
    private fun texts(tag: String): List<String> = collect(composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode())

    private fun pageTexts(): List<String> = collect(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())

    private fun collect(node: SemanticsNode): List<String> =
        node.config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .map { it.text } + node.children.flatMap(::collect)

    private fun sent(c: AgentController): String =
        c.snapshot.value.turns
            .last()
            .userText

    // ---------------------------------------------------------------- 顶部：名称、公示、新对话

    @Test
    fun headerKeepsRuleNameFullFilingTextAndNewChat() {
        kit.filing = "模型名称：演示模型\n登记编号：TEST-0001"
        val c = kit.controller()
        show(c)
        assertTrue("标题取 agent.name", "凑狸 AI 助手" in pageTexts())
        val filing = texts(AgentTags.FILING).joinToString("\n")
        assertTrue(filing, filing.contains("模型名称：演示模型"))
        assertTrue(filing, filing.contains("登记编号：TEST-0001"))
        composeRule.onNodeWithTag(AgentTags.FILING).assertIsDisplayed()
        composeRule
            .onNodeWithTag(AgentTags.NEW_CHAT)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
        // 进入对话后仍固定在顶部
        composeRule.runOnIdle { kit.play(c, "normal") }
        idle()
        composeRule.onNodeWithTag(AgentTags.FILING).assertIsDisplayed()
        composeRule.onNodeWithTag(AgentTags.NEW_CHAT).assertIsDisplayed()
    }

    @Test
    fun emptyFilingTextShowsNoFilingRow() {
        kit.filing = ""
        show(kit.controller())
        assertFalse(has(AgentTags.FILING))
    }

    // ---------------------------------------------------------------- 欢迎横幅

    @Test
    fun bannerShowsHeadlineAndTheFixedWelcomeText() {
        val c = kit.controller()
        show(c)
        composeRule.onNodeWithTag(AgentTags.BANNER, useUnmergedTree = true).assertIsDisplayed()
        val banner = texts(AgentTags.BANNER)
        assertTrue(banner.toString(), "今天想买什么？" in banner)
        assertTrue(banner.toString(), "我是凑狸 AI 助手。说说想买什么，我帮你找货、查返利。" in banner)
        assertTrue("横幅只是说明，不可点", node(AgentTags.BANNER).config.getOrNull(SemanticsActions.OnClick) == null)
        // 有对话后不再显示
        composeRule.runOnIdle { kit.play(c, "normal") }
        idle()
        assertFalse(has(AgentTags.BANNER))
    }

    // ---------------------------------------------------------------- 示例列表卡

    @Test
    fun examplesAreFullWidthRowsFromConfigAndTapSendsThatText() {
        kit.examples = listOf("帮我找 500 元以内的降噪耳机", "这个链接有返利吗", "返利什么时候到账")
        val c = kit.controller()
        show(c)
        val card = texts(AgentTags.EXAMPLES)
        assertEquals("卡内只有标题和配置里的示例，不写死稿子上的样例", listOf("你可以这样问我") + kit.examples, card)
        val cardBounds = node(AgentTags.EXAMPLES).boundsInRoot
        var lastBottom = 0f
        kit.examples.indices.forEach { i ->
            val row = composeRule.onNodeWithTag(AgentTags.chip("example", i))
            row.assertHeightIsAtLeast(48.dp).assertIsEnabled()
            val b = row.fetchSemanticsNode().boundsInRoot
            assertTrue("整行可点（宽 ${b.width} / ${cardBounds.width}）", b.width >= cardBounds.width * ROW_WIDTH_RATIO)
            assertTrue("一行一条", b.top >= lastBottom - 1f)
            lastBottom = b.bottom
            assertEquals(
                Role.Button,
                row
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Role),
            )
        }
        assertTrue("没点不发", kit.port.streams.isEmpty())
        composeRule.onNodeWithTag(AgentTags.chip("example", 1)).performClick()
        idle()
        assertEquals(1, kit.port.streams.size)
        assertEquals("这个链接有返利吗", sent(c))
    }

    @Test
    fun noConfiguredExamplesHidesTheWholeCard() {
        kit.examples = emptyList()
        show(kit.controller())
        assertFalse(has(AgentTags.EXAMPLES))
        assertFalse("你可以这样问我" in pageTexts())
        assertTrue(has(AgentTags.BANNER))
    }

    @Test
    fun rateLimitedNewConversationDisablesExamplesAndSendingChipsButKeepsHelp() {
        val c = kit.controller()
        show(c)
        composeRule.runOnIdle { kit.json(c, 42901, status = 429) }
        idle()
        composeRule.runOnIdle { c.newChat(c.snapshot.value.page) }
        idle()
        assertTrue(
            "前提：空对话且在禁用期",
            c.snapshot.value.turns
                .isEmpty() && c.snapshot.value.limited,
        )
        listOf(AgentTags.chip("example", 0), AgentTags.PASTE, AgentTags.ORDERS_CHIP, AgentTags.BALANCE_CHIP).forEach {
            composeRule.onNodeWithTag(it).assertIsNotEnabled()
        }
        composeRule.onNodeWithTag(AgentTags.HELP_CHIP).assertIsEnabled()
    }

    // ---------------------------------------------------------------- 快捷胶囊

    @Test
    fun toolChipsAreOneScrollableLineInDesignOrder() {
        show(kit.controller())
        assertToolsOnOneLine()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun toolChipsStayOneScrollableLineOnNarrowScreenWithLargeFont() {
        show(kit.controller(), fontScale = 2f)
        assertToolsOnOneLine()
    }

    private fun assertToolsOnOneLine() {
        assertEquals(listOf("让 AI 查返利", "查订单", "订单帮助", "查余额"), texts(AgentTags.TOOLS))
        val scroll = composeRule.onNodeWithTag(AgentTags.TOOLS, useUnmergedTree = true).fetchSemanticsNode().config
        assertNotNull("胶囊行横向滑动", scroll.getOrNull(SemanticsProperties.HorizontalScrollAxisRange))
        val tops =
            CHIPS.map {
                composeRule
                    .onNodeWithTag(it)
                    .assertHeightIsAtLeast(48.dp)
                    .assertWidthIsAtLeast(48.dp)
                    .fetchSemanticsNode()
                    .positionInRoot.y
            }
        assertEquals("同一行", 1, tops.distinct().size)
        // 滑到最后一个能完整看到、能点
        composeRule.onNodeWithTag(AgentTags.BALANCE_CHIP).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun balanceChipSendsTheEarningsQuestion() {
        val c = kit.controller()
        show(c)
        composeRule.onNodeWithTag(AgentTags.BALANCE_CHIP).performScrollTo().performClick()
        idle()
        assertEquals(1, kit.port.streams.size)
        assertEquals("我余额还有多少", sent(c))
    }

    @Test
    fun ordersChipStillSendsAsBefore() {
        val c = kit.controller()
        show(c)
        composeRule.onNodeWithTag(AgentTags.ORDERS_CHIP).performClick()
        idle()
        assertEquals("查订单", sent(c))
    }

    @Test
    fun helpChipOpensHelpWithoutSendingAndWorksWhileStreaming() {
        val c = kit.controller()
        show(c)
        composeRule.onNodeWithTag(AgentTags.HELP_CHIP).performScrollTo().performClick()
        idle()
        assertEquals(1, helpOpens)
        assertTrue("打开帮助页不发消息", kit.port.streams.isEmpty())
        composeRule.runOnIdle { kit.play(c, "normal", upTo = 3, end = false) }
        idle()
        composeRule.onNodeWithTag(AgentTags.BALANCE_CHIP).assertIsNotEnabled()
        composeRule.onNodeWithTag(AgentTags.HELP_CHIP).assertIsEnabled().performClick()
        idle()
        assertEquals(2, helpOpens)
        assertEquals(1, kit.port.streams.size)
    }

    @Test
    fun helpChipIsHiddenWhenAppDoesNotProvideIt() {
        show(kit.controller(), help = null)
        assertFalse(has(AgentTags.HELP_CHIP))
        assertEquals(listOf("让 AI 查返利", "查订单", "查余额"), texts(AgentTags.TOOLS))
    }

    // ---------------------------------------------------------------- 发送键

    @Test
    fun sendIsAnIconButtonWithSpokenNameAndKeepsDisabledAndStopRules() {
        val c = kit.controller()
        show(c)
        val send = composeRule.onNodeWithTag(AgentTags.SEND)
        send.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).assertIsNotEnabled()
        val config = send.fetchSemanticsNode().config
        assertEquals(listOf("发送"), config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(Role.Button, config.getOrNull(SemanticsProperties.Role))
        assertFalse("不再显示「发送」两个字", "发送" in pageTexts())
        // 只有空白不能发
        composeRule.onNodeWithTag(AgentTags.INPUT).performTextInput("  ")
        idle()
        send.assertIsNotEnabled()
        composeRule.onNodeWithTag(AgentTags.INPUT).performTextInput("帮我找纯牛奶")
        idle()
        send.assertIsEnabled().performClick()
        idle()
        assertEquals(1, kit.port.streams.size)
        assertTrue(sent(c).contains("帮我找纯牛奶"))
        // 发送中：换成【停止】，没有发送键；草稿已清空
        assertFalse(has(AgentTags.SEND))
        composeRule.onNodeWithTag(AgentTags.STOP).assertIsEnabled().assertHeightIsAtLeast(48.dp)
        assertTrue("停止" in pageTexts())
        val input = composeRule.onNodeWithTag(AgentTags.INPUT).fetchSemanticsNode().config
        assertEquals("", input.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    /** 粘贴查返利不占每日次数，用完后仍可点；会发消息的输入、发送键和胶囊置灰（BR-AI-15 细则）。 */
    @Test
    fun quotaExhaustedDisablesSendingButKeepsPaste() {
        val c = kit.controller()
        show(c)
        composeRule.runOnIdle { kit.json(c, 30502) }
        idle()
        assertTrue(c.snapshot.value.quotaExhausted)
        listOf(AgentTags.INPUT, AgentTags.SEND, AgentTags.ORDERS_CHIP, AgentTags.BALANCE_CHIP).forEach {
            composeRule.onNodeWithTag(it).assertIsNotEnabled()
        }
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsEnabled()
        assertTrue("今日次数已用完，明天恢复" in pageTexts())
    }

    /** AI 同意还没答完（同意框被别的弹层挡着）：会发消息的胶囊全部置灰，只有【订单帮助】可点。 */
    @Test
    fun pendingAiConsentDisablesSendingChipsButKeepsHelp() {
        val c = kit.controller()
        show(c, blocked = true)
        composeRule.runOnIdle {
            c.send(c.snapshot.value.page, "帮我找纯牛奶")
            val s = kit.port.streams.last()
            s.sink.onHeaders(403, mapOf("Content-Type" to "application/json"))
            s.sink.onData("""{"code":10004,"msg":"m","data":{"consent_type":"ai_third_party"},"trace_id":"t"}""")
            s.sink.onEnd()
        }
        idle()
        assertEquals("前提：同意还没答", AgentConsentGate.AWAITING, c.consentState)
        assertFalse("前提：不是因为发送中才置灰", c.snapshot.value.sending)
        val before = kit.port.streams.size
        listOf(AgentTags.PASTE, AgentTags.ORDERS_CHIP, AgentTags.BALANCE_CHIP).forEach {
            composeRule.onNodeWithTag(it).assertIsNotEnabled().performClick()
        }
        idle()
        composeRule.onNodeWithTag(AgentTags.HELP_CHIP).assertIsEnabled()
        assertEquals("没答同意前不再发请求", before, kit.port.streams.size)
    }

    // ---------------------------------------------------------------- 大字号

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun largeFontNarrowScreenKeepsEverythingReachable() {
        kit.filing = "模型名称：演示模型\n登记编号：TEST-0001"
        val c = kit.controller()
        show(c, fontScale = 2f)
        composeRule.onNodeWithTag(AgentTags.FILING).assertIsDisplayed()
        composeRule.onNodeWithTag(AgentTags.INPUT).assertIsDisplayed()
        composeRule.onNodeWithTag(AgentTags.SEND).assertIsDisplayed()
        // 欢迎区纵向可滚，最后一条示例能滚到并能点
        composeRule
            .onNodeWithTag(AgentTags.chip("example", kit.examples.lastIndex))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        idle()
        assertEquals(kit.examples.last(), sent(c))
        assertTrue(composeRule.onRoot(useUnmergedTree = true).printToString().contains("登记编号：TEST-0001"))
    }

    private companion object {
        const val ROUNDS = 4
        const val ROW_WIDTH_RATIO = 0.85f
        val CHIPS = listOf(AgentTags.PASTE, AgentTags.ORDERS_CHIP, AgentTags.HELP_CHIP, AgentTags.BALANCE_CHIP)
    }
}
