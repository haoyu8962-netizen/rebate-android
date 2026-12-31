package com.couli.app.price

import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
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
import com.couli.app.routing.RouteDestination
import com.couli.app.search.visual.SearchVisualHost
import com.couli.app.share.HUB
import com.couli.app.share.PromotionFixture
import com.couli.app.share.ShareHubRoute
import com.couli.core.designsystem.CouliTheme
import com.couli.feature.product.ProductShareScreen
import com.couli.feature.product.ShareHandoff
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
 * 首页商品流、粘贴识别结果卡、收藏夹、热销榜、分享赚选品页、商品分享页上，可见文字和读屏都没有「预估返后」，也没有那笔金额；
 * 「预估返」标签（返利金额）照常在，证明商品卡确实画出来了（分享赚两页的商品块只画主价，改查主价在）。组件层的逐种画法见 core/designsystem 的 EstNetNeverShownTest。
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
        assertNoEstNet("搜索单列", "12.89", "11.78", "97.49")
    }

    @Test fun searchGridCardsHideEstNet() {
        SearchVisualHost(rule).also(opened::add).launch()
        rule.onNodeWithContentDescription("切换到双列").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("切换到单列").assertExists()
        assertNoEstNet("搜索双列", "12.89", "11.78", "97.49")
    }

    /** 拼多多页：pdd_coupon 的 est_net_price_fen 1178（pdd_plain 的 12 和标题里的「× 12 盒」撞字，不单独查）。 */
    @Test fun pddSearchCardsHideEstNet() {
        SearchVisualHost(rule).also(opened::add).launch("pdd")
        assertNoEstNet("搜索单列 · 拼多多", "11.78")
    }

    /** 详情：比价区间卡（est_net_price_fen 4555）。区间不拼进按钮，价格卡也不写返利，改查主价在。 */
    @Test fun productDetailWithRangeHidesEstNet() {
        ProductVisualTestHost(rule).also(opened::add).launch("tb_coupon_range")
        assertNoEstNetBesides("商品详情 · 比价区间", "¥46.78", "45.55")
    }

    /** 详情：单一金额卡（est_net_price_fen 4326）。 */
    @Test fun productDetailWithSingleRebateHidesEstNet() {
        ProductVisualTestHost(rule).also(opened::add).launch("jd_no_coupon_single")
        assertNoEstNet("商品详情 · 单一金额", "43.26")
    }

    /** 首页商品流（横滑、网格、信息流的样例卡 est_net_price_fen 838 / 1482 / 1178 / 4326 等），再粘贴链接出识别结果卡（1289）。 */
    @Test fun homeFeedAndClipboardResultCardHideEstNet() {
        val driver = ClipboardVisualDriver(rule).also(opened::add)
        driver.launch()
        assertNoEstNet("首页商品流", "8.38", "14.82", "11.78", "43.26")
        driver.parse()
        assertTrue("识别结果卡出来了（券后 ¥13.45）：${visible()}", visible().contains("¥13.45"))
        assertNoEstNet("粘贴识别结果卡", "12.89")
    }

    @Test fun favoritesHideEstNet() {
        rule.setContent { CouliTheme { FavoritesPage(discovery(DiscoverySource.Favorites), actions) } }
        rule.waitForIdle()
        assertNoEstNet("收藏夹", "76.66")
    }

    @Test fun hotRankHidesEstNet() {
        rule.setContent { CouliTheme { HotRankPage(discovery(DiscoverySource.Hot("jd")), listOf("jd"), actions) } }
        rule.waitForIdle()
        assertNoEstNet("热销榜", "76.66")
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
        assertNoEstNetBesides("分享赚选品页", "¥79", "76.66")
    }

    /** 商品分享页，从详情进来（带详情那一刻的商品卡，接口照常带 est_net_price_fen = 7666）：商品摘要只画主价与券额。 */
    @Test fun productShareWithDetailCardHidesEstNet() = productShare(withCard = true)

    /** 商品分享页，没有商品卡（摘要改用分享素材里的价格行）。 */
    @Test fun productShareWithoutCardHidesEstNet() = productShare(withCard = false)

    private fun productShare(withCard: Boolean) {
        val host = PromotionFixture(rule).also(opened::add)
        host.start(HUB)
        if (withCard) rule.runOnUiThread { host.share.openFromDetail("jd", "jd:7", PromotionFixture.json(CARD)) }
        host.api.reply = { MeVisualFixtures.ok(PromotionFixture.json(SHARE_MATERIALS)) }
        val page = RouteDestination("ProductShare", """{"platform":"jd","product_key":"jd:7"}""", false)
        val config = checkNotNull(host.share.config(page, "entry", ShareHandoff { true }, {}, {}))
        assertTrue("商品卡${if (withCard) "带上了" else "没有带"}", (config.product != null) == withCard)
        host.show { ProductShareScreen(config) }
        rule.waitForIdle()
        // 摘要自己的那个文字节点（分享文案框里也有「¥79」，整段不算）：带卡是主价「¥79」，无卡是素材价格行
        val summary = if (withCard) "¥79" else "券后 ¥79.00 · 12-17 取价"
        val nodes = rule.onAllNodes(hasText(summary, substring = false), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("商品分享页摘要画出来了（独立节点「$summary」）：${visible()}", nodes.isNotEmpty())
        assertNoEstNetBesides("商品分享页${if (withCard) "（带商品卡）" else "（无商品卡）"}", "¥79", "76.66")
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
        assertNoEstNetBesides(page, "预估返", *estNetAmounts)
    }

    /** 页面上 [shown] 在（证明画出来了），可见文字与读屏都没有「预估返后」，也没有 [estNetAmounts]（按数字边界找，¥、空格、「元」怎么写都算）。 */
    private fun assertNoEstNetBesides(
        page: String,
        shown: String,
        vararg estNetAmounts: String,
    ) {
        val seen = visible()
        val heard = spoken()
        assertTrue("$page 画出来了（「$shown」在）：$seen", seen.contains(shown))
        assertFalse("$page 可见文字没有「预估返后」：$seen", seen.contains(EST_NET))
        assertFalse("$page 读屏没有「预估返后」：$heard", heard.contains(EST_NET))
        estNetAmounts.forEach { amount ->
            val found = Regex("""(?<![0-9.])${Regex.escape(amount)}(?![0-9])""")
            assertFalse("$page 可见文字没有预估返后金额 $amount：$seen", found.containsMatchIn(seen))
            assertFalse("$page 读屏没有预估返后金额 $amount：$heard", found.containsMatchIn(heard))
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

        /** 分享素材（同 PromotionVisualSnapshotTest）：标题、价格行、推广收益 ¥2.34；素材本身不带预估返后。 */
        const val SHARE_MATERIALS =
            """{"link_id":"link-1","share_url":"https://share.example.test/s/1","tpwd":null,"poster_url":null,"images":[],
            "copy":{"default_text":"复古蓝牙音箱\n券后 ¥79.00 · 12-17 取价\n下单链接 https://share.example.test/s/1\n价格以下单页为准",
            "parts":{"title":"复古蓝牙音箱","price_line":"券后 ¥79.00 · 12-17 取价","pre_coupon_line":"券前价 ¥89.00",
            "coupon_line":"券面额 ¥10.00","link_line":"下单链接 https://share.example.test/s/1"},
            "include_default":["title","price_line","link_line"]},
            "est_promo":{"rebate_min_fen":234,"rebate_max_fen":234,"rebate_basis":"normal"},"quoted_at":"2026-12-17T09:30:00+08:00"}"""
        val HAS_TEXT = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        val ANY = SemanticsMatcher("任意节点") { true }
    }
}
