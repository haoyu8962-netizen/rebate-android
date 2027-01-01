package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.agent.AgentClipAction
import com.couli.core.agent.AgentClipItem
import com.couli.core.agent.AgentConsentGate
import com.couli.core.agent.AgentController
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.ProductCardList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** AI 助手页的外框：顶部佣金披露（ORD-47）、未开放时的【去搜索】（ORD-50）、共用控件（ORD-57）与本机查返利结果块的显示。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentPageFrameTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val kit = AgentUiKit()
    private val ready = MutableStateFlow(true)
    private var searches = 0

    private fun show(
        c: AgentController,
        fontScale: Float = 1f,
        search: Boolean = true,
    ) {
        val base = kit.ui()
        val ui =
            AgentPageUi(
                mapCard = base.mapCard,
                memory = base.memory,
                pasteReady = ready,
                openSearch = if (search) ({ searches += 1 }) else null,
            )
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                CouliTheme { AgentScreen(c, ui) }
            }
        }
        idle()
    }

    private fun idle() =
        repeat(ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
        }

    private fun count(tag: String) = composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    // ---------------------------------------------------------------- ORD-47

    @Test
    fun theCommissionNoticeStaysOnTopBeforeAndDuringAConversation() {
        val c = kit.controller()
        show(c)
        composeRule.onNodeWithTag(AgentTags.COMMISSION).assertIsDisplayed().assertTextEquals(COMMISSION)
        composeRule.runOnIdle { kit.play(c, "normal") }
        idle()
        composeRule.onNodeWithTag(AgentTags.COMMISSION).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun theCommissionNoticeWrapsInsteadOfBeingCutAtLargeFont() {
        show(kit.controller(), fontScale = 2f)
        val node = composeRule.onNodeWithTag(AgentTags.COMMISSION).assertIsDisplayed()
        node.assertHeightIsAtLeast(WRAPPED_HEIGHT.dp)
        composeRule.onNodeWithTag(AgentTags.NEW_CHAT).assertIsDisplayed()
        composeRule.onNodeWithTag(AgentTags.INPUT).assertIsDisplayed()
    }

    @Test
    fun thereIsNoCommissionNoticeWhileTheAssistantIsUnavailable() {
        show(kit.controller(contract = null))
        assertEquals(0, count(AgentTags.COMMISSION))
    }

    // ---------------------------------------------------------------- ORD-50

    @Test
    fun theUnavailablePageLeadsToSearch() {
        show(kit.controller(contract = null))
        composeRule
            .onNode(hasText("去搜索") and hasClickAction() and hasAnyAncestor(hasTestTag(AgentTags.UNAVAILABLE)))
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        idle()
        assertEquals(1, searches)
        assertEquals("不发请求", 0, kit.port.streams.size)
    }

    // ---------------------------------------------------------------- ORD-57

    @Test
    fun theTitleIsAHeading() {
        show(kit.controller())
        val title = composeRule.onNode(hasText("凑狸 AI 助手"), useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(SemanticsProperties.Heading in title.config)
    }

    @Test
    fun theInputGrowsToFourLinesAndStaysReadable() {
        show(kit.controller())
        val input = composeRule.onNodeWithTag(AgentTags.INPUT)
        input.assertHeightIsAtLeast(48.dp)
        input.performTextInput("第一行\n第二行\n第三行\n第四行")
        idle()
        val four = input.fetchSemanticsNode().size.height
        input.performTextInput("\n第五行\n第六行")
        idle()
        assertEquals("超过四行在框里滚动，不继续长高", four, input.fetchSemanticsNode().size.height)
        val label = input.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
        assertEquals(listOf("说说想买什么，或粘贴商品链接"), label)
    }

    @Test
    fun backToBottomIsALabelledButtonAndReturnsToTheEnd() {
        val c = kit.controller()
        show(c)
        repeat(SCREENS) {
            composeRule.runOnIdle { kit.play(c, "normal", "第 $it 问") }
            idle()
        }
        assertEquals(0, count(AgentTags.BACK_TO_BOTTOM))
        composeRule.onNodeWithTag(AgentTags.LIST).performTouchInput { swipeDown() }
        idle()
        val button = composeRule.onNodeWithTag(AgentTags.BACK_TO_BOTTOM)
        button.assertTouchHeightIsEqualTo(48.dp).assertTouchWidthIsEqualTo(48.dp)
        val config = button.fetchSemanticsNode().config
        assertEquals(listOf("回到底部"), config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(Role.Button, config.getOrNull(SemanticsProperties.Role))
        button.performClick()
        idle()
        assertEquals(0, count(AgentTags.BACK_TO_BOTTOM))
    }

    @Test
    fun reportReasonsAreRadioButtons() {
        val c = kit.controller()
        show(c)
        composeRule.runOnIdle { kit.play(c, "normal") }
        idle()
        composeRule.runOnIdle {
            val reply =
                checkNotNull(
                    c.snapshot.value.turns
                        .single()
                        .actions,
                ).ticket
            c.openReport(reply)
        }
        idle()
        val row = composeRule.onNodeWithTag(AgentTags.reportReason(1))
        assertEquals(Role.RadioButton, row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        row.assertHeightIsAtLeast(48.dp).performClick()
        idle()
        row.assertIsSelected()
    }

    // ---------------------------------------------------------------- 结果块

    @Test
    fun aNewResultScrollsIntoViewEvenWhenReadingOlderMessages() {
        val c = kit.controller()
        show(c)
        repeat(SCREENS) {
            composeRule.runOnIdle { kit.play(c, "normal", "第 $it 问") }
            idle()
        }
        composeRule.onNodeWithTag(AgentTags.LIST).performTouchInput { swipeDown() }
        idle()
        assertEquals("前提：已离开底部", 1, count(AgentTags.BACK_TO_BOTTOM))
        composeRule.runOnIdle { c.showClip(checkNotNull(c.beginClip()), listOf(AgentClipItem(text = NOTICE)), count = 1, manual = true) }
        idle()
        composeRule.onNode(hasText(NOTICE), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun anAutomaticResultDoesNotPullTheReaderAway() {
        val c = kit.controller()
        show(c)
        repeat(SCREENS) {
            composeRule.runOnIdle { kit.play(c, "normal", "第 $it 问") }
            idle()
        }
        composeRule.onNodeWithTag(AgentTags.LIST).performTouchInput { swipeDown() }
        idle()
        composeRule.runOnIdle { c.showClip(checkNotNull(c.beginClip()), listOf(AgentClipItem(text = NOTICE)), count = 1, manual = false) }
        idle()
        assertEquals(1, count(AgentTags.BACK_TO_BOTTOM))
    }

    @Test
    fun onlyRetryWaitsWhileLookupsAreLimited() {
        val c = kit.controller()
        show(c)
        composeRule.runOnIdle {
            val items =
                listOf(
                    AgentClipItem(text = NOTICE, action = AgentClipAction.SEARCH_BY_NAME),
                    AgentClipItem(text = "网络不可用", action = AgentClipAction.RETRY),
                )
            c.showClip(checkNotNull(c.beginClip()), items, count = 2, manual = true)
            ready.value = false
        }
        idle()
        composeRule.onNode(hasText("用商品名搜索") and hasClickAction()).assertIsEnabled().assertHeightIsAtLeast(48.dp)
        composeRule.onNode(hasText("重试") and hasClickAction()).assertIsNotEnabled()
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsNotEnabled()
        assertFalse(
            c.snapshot.value.clips
                .isEmpty(),
        )
    }

    /** 对话接不了结果时点【重试】不会有反应，所以一起置灰；去搜索不受影响。 */
    @Test
    fun retryWaitsWhileTheConversationCannotTakeResults() {
        val c = kit.controller()
        composeRule.runOnIdle {
            val items =
                listOf(
                    AgentClipItem(text = NOTICE, action = AgentClipAction.SEARCH_BY_NAME),
                    AgentClipItem(text = "网络不可用", action = AgentClipAction.RETRY),
                )
            c.showClip(checkNotNull(c.beginClip()), items, count = 2, manual = true)
        }
        val open = c.snapshot.value
        var shown by mutableStateOf(open)
        composeRule.setContent { CouliTheme { ClipBlock(open.clips.single(), shown, c, kit.ui()) } }
        val retry = composeRule.onNode(hasText("重试") and hasClickAction())
        retry.assertIsEnabled()
        for (closed in listOf(open.copy(readOnly = true), open.copy(consentGate = AgentConsentGate.AWAITING))) {
            composeRule.runOnIdle { shown = closed }
            idle()
            retry.assertIsNotEnabled()
            composeRule.onNode(hasText("用商品名搜索") and hasClickAction()).assertIsEnabled()
        }
        composeRule.runOnIdle { shown = open.copy(quotaExhausted = true, sending = true) }
        idle()
        retry.assertIsEnabled()
    }

    /** 页面规格 app-agent-chat §2「剪贴板查返利卡」：共用商品卡的普通列表形态，不是 AI 推荐卡那种小一号的价格。 */
    @Test
    fun aPastedProductUsesTheOrdinaryListCard() {
        val c = kit.controller()
        composeRule.runOnIdle { c.showClip(checkNotNull(c.beginClip()), listOf(AgentClipItem(product = CARD)), count = 1, manual = true) }
        val s = c.snapshot.value
        val ui = kit.ui()
        composeRule.setContent {
            CouliTheme {
                Column {
                    ClipBlock(s.clips.single(), s, c, ui)
                    Box(Modifier.testTag(ORDINARY)) { ProductCardList(data = ui.mapCard(CARD).data, onBuy = {}) }
                }
            }
        }
        idle()

        fun price(tag: String) =
            composeRule
                .onNode(hasContentDescription("29.9", substring = true) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
                .fetchSemanticsNode()
                .size
        assertEquals(price(ORDINARY), price(AgentTags.CLIP))
    }

    private companion object {
        const val ORDINARY = "ordinary"
        val CARD =
            Json.parseToJsonElement(
                """{"product_key":"tb:1","platform":"taobao","title":"儿童保温杯","price_fen":2990,"coupon_fen":0,"final_price_fen":2990,""" +
                    """"rebate_min_fen":269,"rebate_max_fen":269,"rebate_basis":"normal","link_id":"link-1","availability":"ok",""" +
                    """"cta":{"text_key":"btn.buy.rebate"}}""",
            ) as JsonObject
        const val ROUNDS = 4
        const val SCREENS = 4
        const val WRAPPED_HEIGHT = 60
        const val COMMISSION = "推荐商品含推广链接，购买后本平台可能获得佣金。"
        const val NOTICE = "这个链接或口令暂时识别不了"
    }
}
