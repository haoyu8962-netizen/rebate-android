package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.agent.AgentController
import com.couli.core.agent.AgentDraftTexts
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.DisclaimerKeys
import com.couli.core.designsystem.LocalProductImageLoader
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 第 4 批 AI 卡片（界面层）：单列商品卡、卡内唯一标记、卡内【换一批】、说明弹窗、组底口径，以及引导、订单、登录卡的版式与唯一入口。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h2400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每条规则一个用例 + 读节点
class AgentCardB4Test {
    @get:Rule
    val rule = createComposeRule()

    private val kit = AgentUiKit()
    private lateinit var controller: AgentController

    private fun show(lines: List<String>) {
        controller = kit.controller()
        val ui = kit.ui()
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides AgentUiKit.images) { CouliTheme { AgentScreen(controller, ui) } }
        }
        idle()
        rule.runOnIdle { kit.playLines(controller, lines) }
        idle()
    }

    @Test
    fun anOldGridCardShowsAllItemsInOneColumn() {
        show(AgentUiKit.oldGridOfFour())
        val bounds = (1..4).map { rule.onNodeWithTag(AgentTags.product(CARD, "c1$it")).fetchSemanticsNode().boundsInRoot }
        assertEquals("同一列", 1, bounds.map { it.left to it.width }.distinct().size)
        bounds.zipWithNext { a, b -> assertTrue("自上而下", b.top >= a.bottom) }
    }

    @Test
    fun eachCardHasExactlyOneMarkInsideTheCard() {
        show(AgentUiKit.fixtureLines("normal"))
        val shows = AgentDraftTexts.format("agent.match.title_shows", mapOf("spec" to "250ml×24"))
        assertEquals("符合条件且有规格", listOf(shows), marks("c1", "c2", shows))
        assertEquals("放宽条件不再写标题显示为", listOf(text("agent.match.relaxed")), marks("c1", "c3", shows))
        assertEquals("规格待确认", listOf(text("agent.match.spec_unconfirmed")), marks("c4", "c5", shows))
    }

    private fun marks(
        card: String,
        item: String,
        shows: String,
    ): List<String> {
        val all = listOf(shows) + listOf("matched", "relaxed", "spec_unconfirmed").map { text("agent.match.$it") }
        return texts(hasAnyAncestor(hasTestTag(AgentTags.product(card, item)))).filter { it in all }
    }

    @Test
    fun couponGoneNoteAndRefreshSitInsideTheCardAndRefreshAsksAgain() {
        show(AgentUiKit.constructed("coupon_gone"))
        val inside = hasAnyAncestor(hasTestTag(AgentTags.product(CARD, "c2")))
        rule.onAllNodes(inside and hasText(text("agent.coupon_gone")), useUnmergedTree = true).assertCountEquals(1)
        rule.onNode(inside and hasTestTag(AgentTags.refresh(CARD, "c2"))).performClick()
        idle()
        assertEquals("【换一批】发出一条新消息，不打开详情", 2, kit.port.streams.size)
        assertEquals(emptyList<Any>(), kit.opens)
    }

    @Test
    fun theInfoDialogDisclosesCommissionOnlyForRecommendedCards() {
        show(AgentUiKit.fixtureLines("normal"))
        openInfo("c1", "c2")
        val price = checkNotNull(DisclaimerKeys.text(DisclaimerKeys.PRICE_BASIS))
        val estimate = checkNotNull(DisclaimerKeys.text(DisclaimerKeys.REBATE_ESTIMATE))
        assertEquals(listOf(price, estimate, text(COMMISSION)), dialogLines(price, estimate))
        rule.onNodeWithText(text("card.disclaimer_close")).performClick()
        idle()
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        // 弹窗关闭动画之后才还焦点
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        idle()
        info("c1", "c2").assertIsFocused()

        openInfo("c4", "c5")
        assertEquals("用户自己粘贴的商品不加佣金句", listOf(price, estimate), dialogLines(price, estimate))
    }

    @Test
    fun eachProductGroupStatesTheBasisOnceBelowTheCards() {
        show(AgentUiKit.fixtureLines("normal"))
        val general = checkNotNull(DisclaimerKeys.text(DisclaimerKeys.PRICE_BASIS_GENERAL))
        val price = checkNotNull(DisclaimerKeys.text(DisclaimerKeys.PRICE_BASIS))
        val estimate = checkNotNull(DisclaimerKeys.text(DisclaimerKeys.REBATE_ESTIMATE))
        assertEquals("有券无券混排", listOf(general, estimate, text(COMMISSION)), footer("c1"))
        assertEquals("粘贴的单张", listOf(price, estimate), footer("c4"))
        val last = rule.onNodeWithTag(AgentTags.product("c1", "c3")).fetchSemanticsNode().boundsInRoot
        val below = rule.onNodeWithTag(AgentTags.disclaimer("c1")).fetchSemanticsNode().boundsInRoot
        assertTrue("在整组卡片下面", below.top >= last.bottom)
    }

    @Test
    fun guideButtonOpensItsPageOnlyWhenTapped() {
        show(AgentUiKit.fixtureLines("normal-page-guide"))
        assertEquals("不自动打开", emptyList<Any>(), kit.opens)
        val card = rule.onNodeWithTag(AgentTags.card("c1")).fetchSemanticsNode().boundsInRoot
        val button = rule.onNodeWithTag(AgentTags.guide("c1")).fetchSemanticsNode().boundsInRoot
        assertTrue("通栏按钮", button.width > card.width * WIDE)
        rule.onNodeWithTag(AgentTags.guide("c1")).performClick()
        idle()
        assertEquals(listOf("WithdrawRecords"), kit.opens.map { it.route })
    }

    @Test
    fun orderCardHasOneVisibleEntry() {
        show(AgentUiKit.orderCard())
        val inside = hasAnyAncestor(hasTestTag(AgentTags.card("c1")))
        rule.onAllNodes(inside and hasClickAction()).assertCountEquals(1)
        rule.onAllNodes(hasTestTag(AgentTags.card("c1")) and hasClickAction()).assertCountEquals(0)
        assertTrue("看得见的按钮", texts(inside).contains("查看订单"))
        rule.onNodeWithTag(AgentTags.order("c1")).performClick()
        idle()
        assertEquals(listOf("OrderDetail"), kit.opens.map { it.route })
    }

    @Test
    fun maskedOrderCardNeverReadsTheAmount() {
        show(AgentUiKit.orderCard())
        rule.runOnIdle { kit.mask.value = true }
        idle()
        val heard =
            rule
                .onAllNodes(SemanticsMatcher("任意节点") { true }, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { n ->
                    n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                        n.config
                            .getOrNull(SemanticsProperties.Text)
                            .orEmpty()
                            .map { it.text }
                }
        assertEquals(emptyList<String>(), heard.filter { it.contains("1234") || it.contains("1,234") })
        assertTrue(heard.any { it.contains(text("agent.draft.amount_hidden")) })
    }

    @Test
    fun loginCardForEarningsShowsTheEarningsSentenceOnly() {
        show(AgentUiKit.authCard("login", "agent.earnings.need_login"))
        val seen = texts(hasAnyAncestor(hasTestTag(AgentTags.card("c1"))))
        assertTrue("$seen", seen.contains(text("agent.earnings.need_login")))
        assertTrue("不说成查订单：$seen", seen.none { it.contains("订单") })
        rule.onNodeWithTag(AgentTags.auth("c1")).performClick()
        idle()
        assertEquals(listOf("Login"), kit.opens.map { it.route })
    }

    private fun info(
        card: String,
        item: String,
    ) = rule.onNode(hasAnyAncestor(hasTestTag(AgentTags.product(card, item))) and hasClickAction() and hasContentDescription(INFO))

    private fun openInfo(
        card: String,
        item: String,
    ) {
        info(card, item).performScrollTo().performClick()
        idle()
        rule.onAllNodes(isDialog()).assertCountEquals(1)
    }

    /** 弹窗里的说明句（不含标题与按钮），按画面顺序。 */
    private fun dialogLines(vararg known: String): List<String> {
        val all = texts(hasAnyAncestor(isDialog()))
        assertTrue("弹窗写明标题：$all", all.contains(text("card.disclaimer_title")))
        return all.filter { it in known || it == text(COMMISSION) }
    }

    private fun footer(card: String): List<String> = texts(hasAnyAncestor(hasTestTag(AgentTags.disclaimer(card))))

    private fun texts(matcher: SemanticsMatcher): List<String> =
        rule
            .onAllNodes(matcher and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.top }
            .map { n -> n.config[SemanticsProperties.Text].joinToString("") { it.text } }

    private fun text(key: String): String = AgentDraftTexts.text(key).also { check(it.isNotEmpty()) { key } }

    private fun idle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    private companion object {
        const val CARD = "c1"
        const val COMMISSION = "agent.disclaimer.commission"
        const val INFO = "价格与返利说明"
        const val WIDE = 0.8f
    }
}
