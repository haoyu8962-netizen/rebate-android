package com.couli.app.price

import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardVisualDriver
import com.couli.app.discovery.DiscoveryActions
import com.couli.app.discovery.DiscoveryItem
import com.couli.app.discovery.DiscoveryPhase
import com.couli.app.discovery.DiscoverySource
import com.couli.app.discovery.DiscoveryState
import com.couli.app.discovery.FavoritesPage
import com.couli.app.discovery.HotRankPage
import com.couli.app.me.MeVisualFixtures
import com.couli.app.product.ProductVisualTestHost
import com.couli.app.search.visual.SearchVisualHost
import com.couli.app.share.HUB
import com.couli.app.share.PromotionFixture
import com.couli.app.share.ShareHubRoute
import com.couli.core.designsystem.CouliTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * BR-PRICE-09（负责人 2026-11-05）：界面任何情况都不显示「预估返后」；接口字段 est_net_price_fen 照常下发，客户端不读。
 * 整页的守卫（真实页面、控制器与映射，只替换网络与外部出口；样例卡都带 est_net_price_fen）：搜索单列与双列、商品详情、
 * 首页商品流、粘贴识别结果卡、收藏夹、热销榜、分享赚选品页上，可见文字和读屏都没有「预估返后」，也没有那笔金额；
 * 「预估返」标签（返利金额）照常在，证明商品卡确实画出来了（分享赚选品页的商品块只画主价，改查主价在）。组件层的逐种画法见 core/designsystem 的 EstNetNeverShownTest。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EstNetHiddenPagesTest {
    @get:Rule val rule = createComposeRule()
    private val opened = mutableListOf<AutoCloseable>()

    @After fun close() = opened.forEach { it.close() }

    /** 样例 normal 页三张卡（specs/search-visual-vectors.json）：est_net_price_fen 1289 / 1178 / 9749。 */
    @Test fun searchListCardsHideEstNet() {
        SearchVisualHost(rule).also(opened::add).launch()
        assertNoEstNet("搜索单列", "¥12.89", "¥11.78", "¥97.49")
    }

    @Test fun searchGridCardsHideEstNet() {
        SearchVisualHost(rule).also(opened::add).launch()
        rule.onNodeWithContentDescription("切换到双列").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("切换到单列").assertExists()
        assertNoEstNet("搜索双列", "¥12.89", "¥11.78", "¥97.49")
    }

    /** 拼多多页：pdd_coupon 的 est_net_price_fen 1178（pdd_plain 的 ¥12 是券后 ¥12.34 的前缀，不单独查）。 */
    @Test fun pddSearchCardsHideEstNet() {
        SearchVisualHost(rule).also(opened::add).launch("pdd")
        assertNoEstNet("搜索单列 · 拼多多", "¥11.78")
    }

    /** 详情：比价区间卡（est_net_price_fen 4555）。 */
    @Test fun productDetailWithRangeHidesEstNet() {
        ProductVisualTestHost(rule).also(opened::add).launch("tb_coupon_range")
        assertNoEstNet("商品详情 · 比价区间", "¥45.55")
    }

    /** 详情：单一金额卡（est_net_price_fen 4326）。 */
    @Test fun productDetailWithSingleRebateHidesEstNet() {
        ProductVisualTestHost(rule).also(opened::add).launch("jd_no_coupon_single")
        assertNoEstNet("商品详情 · 单一金额", "¥43.26")
    }

    /** 首页商品流（横滑、网格、信息流的样例卡 est_net_price_fen 838 / 1482 / 1178 / 4326 等），再粘贴链接出识别结果卡（1289）。 */
    @Test fun homeFeedAndClipboardResultCardHideEstNet() {
        val driver = ClipboardVisualDriver(rule).also(opened::add)
        driver.launch()
        assertNoEstNet("首页商品流", "¥8.38", "¥14.82", "¥11.78", "¥43.26")
        driver.parse()
        assertTrue("识别结果卡出来了（券后 ¥13.45）：${visible()}", visible().contains("¥13.45"))
        assertNoEstNet("粘贴识别结果卡", "¥12.89")
    }

    @Test fun favoritesHideEstNet() {
        rule.setContent { CouliTheme { FavoritesPage(discovery(DiscoverySource.Favorites), actions) } }
        rule.waitForIdle()
        assertNoEstNet("收藏夹", "¥76.66")
    }

    @Test fun hotRankHidesEstNet() {
        rule.setContent { CouliTheme { HotRankPage(discovery(DiscoverySource.Hot("jd")), listOf("jd"), actions) } }
        rule.waitForIdle()
        assertNoEstNet("热销榜", "¥76.66")
    }

    /** 分享赚选品页「从收藏夹选」出来的商品块：只画主价（券后 ¥79），没有副行；守住它以后也不出现「预估返后」。 */
    @Test fun shareHubChoiceHidesEstNet() {
        val host = PromotionFixture(rule).also(opened::add)
        host.start(HUB)
        host.show { ShareHubRoute(host.access, host.clipboard.clipboard, host.share) {} }
        val row = """{"invalid":false,"platform":"jd","product_key":"jd:7","product_card":$CARD}"""
        host.api.reply = { MeVisualFixtures.ok(PromotionFixture.favorites(row)) }
        rule.onNodeWithText("从收藏夹选").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("hub.choice").assertExists()
        val seen = visible()
        val heard = spoken()
        assertTrue("分享赚选品页的商品块画出来了（券后 ¥79）：$seen", seen.contains("¥79"))
        assertFalse("分享赚选品页可见文字没有「预估返后」：$seen", seen.contains(EST_NET) || seen.contains("¥76.66"))
        assertFalse("分享赚选品页读屏没有「预估返后」：$heard", heard.contains(EST_NET) || heard.contains("76.66 元"))
    }

    private val actions = DiscoveryActions({}, {}, {}, { "on" }, false)

    private fun discovery(source: DiscoverySource) =
        DiscoveryState(source, DiscoveryPhase.READY, items = listOf(DiscoveryItem.Product(PromotionFixture.json(CARD))))

    /**
     * 页面上有商品卡（「预估返」返利标签在），但可见文字与读屏都没有「预估返后」，也没有 [estNetAmounts]（各样例卡的预估返后金额）。
     */
    private fun assertNoEstNet(
        page: String,
        vararg estNetAmounts: String,
    ) {
        val seen = visible()
        val heard = spoken()
        assertTrue("$page 有商品卡（返利标签「预估返」在）：$seen", seen.contains("预估返"))
        assertFalse("$page 可见文字没有「预估返后」：$seen", seen.contains(EST_NET))
        assertFalse("$page 读屏没有「预估返后」：$heard", heard.contains(EST_NET))
        estNetAmounts.forEach { amount ->
            assertFalse("$page 可见文字没有预估返后金额 $amount：$seen", seen.contains(amount))
            assertFalse("$page 读屏没有预估返后金额 ${amount.removePrefix("¥")}：$heard", heard.contains(amount.removePrefix("¥") + " 元"))
        }
    }

    /** 画面上所有文字节点（未合并的树；弹层窗口里的也算）。 */
    private fun visible(): String =
        rule
            .onAllNodes(HAS_TEXT, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .joinToString("|") { it.text() }

    /** 读屏可能读到的全部内容：每个节点的读屏名与状态说明（合并与未合并两棵树都看）。 */
    private fun spoken(): String =
        listOf(true, false)
            .flatMap { unmerged -> rule.onAllNodes(ANY, useUnmergedTree = unmerged).fetchSemanticsNodes() }
            .flatMap { node ->
                listOfNotNull(
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(""),
                    node.config.getOrNull(SemanticsProperties.StateDescription),
                )
            }.joinToString("|")

    private fun SemanticsNode.text(): String = config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

    private companion object {
        const val EST_NET = "预估返后"

        /** 一件单值返利的京东商品（券后 ¥79、返 ¥2.34），接口照常带 est_net_price_fen = 7666。 */
        val CARD = PromotionFixture.card().trimEnd().removeSuffix("}") + ""","est_net_price_fen":7666}"""
        val HAS_TEXT = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        val ANY = SemanticsMatcher("任意节点") { true }
    }
}
