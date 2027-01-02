package com.couli.app.share

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.discovery.DiscoveryActions
import com.couli.app.discovery.DiscoveryItem
import com.couli.app.discovery.DiscoveryPhase
import com.couli.app.discovery.DiscoverySource
import com.couli.app.discovery.DiscoveryState
import com.couli.app.discovery.FavoriteKey
import com.couli.app.discovery.FavoriteManager
import com.couli.app.discovery.FavoritesPage
import com.couli.app.login.AfterLoginFill
import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.RouteDestination
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.favorites
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.app.share.PromotionFixture.Companion.order
import com.couli.app.share.PromotionFixture.Companion.orderRow
import com.couli.core.me.MeView
import com.couli.feature.product.ProductShareScreen
import com.couli.feature.product.ShareHandoff
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 第 4 批分享赚、分享商品、收藏夹、填写邀请码和首页返利区的截图：浅色、深色、200% 字号。数据全部是本机样例。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 五个页面各三种外观
class PromotionVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }

    @After fun close() = host.close()

    @Test fun hubLight() = hub("ShareHub-light")

    @Test fun hubDark() = hub("ShareHub-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2600dp-xhdpi")
    fun hubFont200() = hub("ShareHub-font200-w390", fontScale = 2f)

    @Test fun hubPastedLight() = hub("ShareHub-pasted-light") { pasted() }

    @Test fun hubPastedDark() = hub("ShareHub-pasted-dark", dark = true) { pasted() }

    @Test
    @Config(qualifiers = "w320dp-h3800dp-xhdpi")
    fun hubPastedNarrow() = hub("ShareHub-pasted-font200-w320", fontScale = 2f) { pasted() }

    @Test fun productLight() = product("ProductShare-light")

    @Test fun productDark() = product("ProductShare-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2600dp-xhdpi")
    fun productFont200() = product("ProductShare-font200-w390", fontScale = 2f)

    @Test fun favoritesLight() = favoritesPage("Favorites-light")

    @Test fun favoritesDark() = favoritesPage("Favorites-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2600dp-xhdpi")
    fun favoritesFont200() = favoritesPage("Favorites-font200-w390", fontScale = 2f)

    @Test fun favoritesManage() = favoritesPage("Favorites-manage-light", manage = true)

    @Test
    @Config(qualifiers = "w320dp-h1600dp-xhdpi")
    fun favoritesManageFont200() = favoritesPage("Favorites-manage-font200-w320", dark = true, fontScale = 2f, manage = true)

    @Test fun favoritesPaused() = favoritesPage("Favorites-paused-light", status = "not_launched")

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun favoritesLoading() {
        host.show { FavoritesPage(DiscoveryState(DiscoverySource.Favorites), DiscoveryActions({}, {}, {}, { "on" }, false)) }
        capture("Favorites-loading-light")
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillLight() = backfill("InviteBackfill-light")

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillDark() = backfill("InviteBackfill-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillFont200() = backfill("InviteBackfill-font200-w390", fontScale = 2f)

    /** 刚进来还没填：框里是【粘贴】，按钮置灰。 */
    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillEmpty() {
        backfillPage(code = null)
        capture("InviteBackfill-empty-light")
    }

    /** 新号登录后的那一步：多一行选填说明和【跳过】。 */
    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillAfterLogin() {
        backfillPage(code = null, login = AfterLoginFill())
        capture("InviteBackfill-login-light")
    }

    /** 随登录带的码没生效：原因写在页面顶部。 */
    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillAfterLoginRejected() {
        backfillPage(dark = true, login = AfterLoginFill(REJECTED))
        capture("InviteBackfill-login-rejected-dark")
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun backfillAfterLoginRejectedFont200() {
        backfillPage(fontScale = 2f, code = null, login = AfterLoginFill(REJECTED))
        capture("InviteBackfill-login-rejected-font200-w320")
    }

    /** 登录后的那一步要重新取资料又没取到：原因、【重试】和【跳过】都在。 */
    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillUnavailable() = unavailable("InviteBackfill-login-unavailable-light")

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillUnavailableDark() = unavailable("InviteBackfill-login-unavailable-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun backfillUnavailableFont200() = unavailable("InviteBackfill-login-unavailable-font200-w320", fontScale = 2f)

    /** 断网：轻提示在按钮上方，框下没有红字。 */
    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillOffline() {
        backfillPage()
        host.api.reply = { MeVisualFixtures.offline() }
        rule.mainClock.autoAdvance = false
        confirm()
        rule.mainClock.advanceTimeBy(300)
        capture("InviteBackfill-offline-light")
    }

    /** 服务端拒绝：红字写在输入框下面，已填的码还在。 */
    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillRefused() {
        backfillPage()
        host.api.reply = { MeVisualFixtures.failure(30401) }
        confirm()
        capture("InviteBackfill-refused")
    }

    /** 点一次【确认绑定】就提交，中间没有确认框；绑定成功的轻提示盖在页面上，随后自动回来源页。 */
    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backfillConfirm() {
        backfillPage()
        rule.mainClock.autoAdvance = false
        confirm()
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("确认邀请人").assertDoesNotExist()
        rule.onNodeWithTag("backfill.bound").assertExists()
        captureScreenRoboImage("$DIR/InviteBackfill-confirm.png")
    }

    @Test
    @Config(qualifiers = "w390dp-h400dp-xhdpi")
    fun benefitsLight() = benefits("HomeBenefits-light")

    @Test
    @Config(qualifiers = "w390dp-h400dp-xhdpi")
    fun benefitsDark() = benefits("HomeBenefits-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h700dp-xhdpi")
    fun benefitsFont200() = benefits("HomeBenefits-font200-w390", fontScale = 2f)

    /** 正式包现在的样子：没有分享赚和收益看板。 */
    @Test
    @Config(qualifiers = "w390dp-h400dp-xhdpi")
    fun benefitsRelease() = benefits("HomeBenefits-release") { Benefits(shortcuts = listOf(INVITE), link = MeView.WALLET) }

    @Test
    @Config(qualifiers = "w390dp-h400dp-xhdpi")
    fun benefitsNoOrder() = benefits("HomeBenefits-no-order") { Benefits(HomeOrder.Empty) }

    @Test
    @Config(qualifiers = "w390dp-h400dp-xhdpi")
    fun benefitsLoading() = benefits("HomeBenefits-loading") { Benefits(HomeOrder.Loading) }

    /** 最窄的屏加放大字号：金额换行放下，不截断；金额遮罩打开。 */
    @Test
    @Config(qualifiers = "w320dp-h800dp-xhdpi")
    fun benefitsNarrow() =
        benefits("HomeBenefits-font200-w320", fontScale = 2f) {
            Benefits(HomeOrder.Following(order(orderRow(est = 9_999_999))))
        }

    @Test
    @Config(qualifiers = "w320dp-h400dp-xhdpi")
    fun benefitsMasked() = benefits("HomeBenefits-masked-w320") { Benefits(hidden = true) }

    /** 服务端没给预估：标签和「—」都在。 */
    @Test
    @Config(qualifiers = "w390dp-h400dp-xhdpi")
    fun benefitsMissingAmount() = benefits("HomeBenefits-missing-amount") { Benefits(HomeOrder.Following(order(orderRow(est = null)))) }

    private fun hub(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
        before: () -> Unit = {},
    ) {
        host.start(HUB)
        host.env.routes += setOf("Favorites", "Help")
        host.config = json("""{"help_links":{"share_rules":{"route":"Help","params":{"article_id":"share-rules"}}}}""")
        val second = favorite("tb:3", "青瓷手绘花朵马克杯 350ml").replace("\"platform\":\"jd\"", "\"platform\":\"taobao\"")
        host.api.reply = {
            MeVisualFixtures.ok(favorites(favorite(), second, favorite("jd:8", "不含返利的杯子", basis = "no_rebate")))
        }
        host.show(dark, fontScale) { ShareHubRoute(host.access, host.clipboard.clipboard, host.share) {} }
        before()
        capture(name)
    }

    /** 一次贴了几条：能分享的、没认出来的、暂无返利的各占一行，重复和认不出的那几条另列。 */
    private fun pasted() {
        host.clipboard.response =
            MeVisualFixtures.ok(
                json(
                    """{"results":[{"card":${card(
                        "jd:1",
                        "复古蓝牙音箱",
                    )}},{"hit":{"platform":"taobao","kind":"url","raw":"$BAD"},"error_code":30132},
                    {"card":${card("jd:2", "不含返利的杯子", "no_rebate")}}]}""",
                ),
            )
        rule.onNode(hasSetTextAction()).performTextReplacement("$GOOD\n$BAD\nabc123xyz\n$GOOD\n$PLAIN")
        rule.onNodeWithTag("hub.parse").performClick()
        rule.runOnUiThread { host.clipboard.settle() }
    }

    private fun product(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.start(HUB)
        host.api.reply = { MeVisualFixtures.ok(json(MATERIALS)) }
        val page = RouteDestination("ProductShare", """{"platform":"jd","product_key":"jd:7"}""", false)
        val config = checkNotNull(host.share.config(page, "entry", ShareHandoff { true }, {}, {}))
        host.show(dark, fontScale) { ProductShareScreen(config) }
        capture(name)
    }

    private fun favoritesPage(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
        manage: Boolean = false,
        status: String = "on",
    ) {
        val state =
            DiscoveryState(
                DiscoverySource.Favorites,
                DiscoveryPhase.READY,
                items =
                    listOf(
                        DiscoveryItem.Product(json(card())),
                        DiscoveryItem.Product(json(card("jd:8", "不含返利的杯子", "no_rebate"))),
                        DiscoveryItem.Invalid(FavoriteKey("jd", "jd:9")),
                    ),
            )
        val manager = FavoriteManager(host.deps, host.env.identity(), { state }, {}, {})
        host.show(dark, fontScale) { FavoritesPage(state, DiscoveryActions({}, {}, {}, { status }, false, manager = manager)) }
        if (manage) {
            rule.onNodeWithText("管理").performClick()
            rule.onNodeWithText("复古蓝牙音箱", substring = true).performClick()
        }
        capture(name)
    }

    private fun backfillPage(
        dark: Boolean = false,
        fontScale: Float = 1f,
        code: String? = "K7M2QX",
        login: AfterLoginFill? = null,
    ) {
        host.start(BACKFILL)
        host.config = json("""{"invite":{"backfill_hours":168}}""")
        host.show(dark, fontScale) { InviteBackfillRoute(host.access, { null }, afterLogin = { login }) {} }
        code?.let { rule.onNode(hasSetTextAction()).performTextReplacement(it) }
    }

    private fun unavailable(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.show(dark, fontScale) { BackfillUnavailable(REJECTED, ShareDraftTexts.text("hub.error"), retry = {}, skip = {}) }
        capture(name)
    }

    private fun backfill(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        backfillPage(dark, fontScale)
        capture(name)
    }

    private fun confirm() {
        rule.onNodeWithTag("backfill.submit").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    private fun benefits(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
        content: @Composable () -> Unit = { Benefits() },
    ) {
        host.show(dark, fontScale) { Box(Modifier.padding(16.dp)) { content() } }
        capture(name)
    }

    @Composable
    private fun Benefits(
        order: HomeOrder = HomeOrder.Following(order()),
        hidden: Boolean = false,
        shortcuts: List<String> = listOf(HUB, INVITE),
        link: String = MeView.EARNINGS,
    ) = HomeBenefits(shortcuts, link, order, hidden, HomeBenefitsActions({}, {}, {}, {}))

    private fun capture(name: String) {
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("$DIR/$name.png")
    }

    private companion object {
        const val GOOD = "https://u.jd.com/AbC123"
        const val BAD = "https://e.tb.cn/h.Bad001"
        const val PLAIN = "https://u.jd.com/AbC124"
        const val DIR = "src/test/snapshots/promo-v"
        const val REJECTED = "刚才的邀请码未生效：邀请码无效"
        const val MATERIALS =
            """{"link_id":"link-1","share_url":"https://share.example.test/s/1","tpwd":null,"poster_url":null,"images":[],
            "copy":{"default_text":"复古蓝牙音箱\n券后 ¥79.00 · 12-17 取价\n下单链接 https://share.example.test/s/1\n价格以下单页为准",
            "parts":{"title":"复古蓝牙音箱","price_line":"券后 ¥79.00 · 12-17 取价","pre_coupon_line":"券前价 ¥89.00",
            "coupon_line":"券面额 ¥10.00","link_line":"下单链接 https://share.example.test/s/1"},
            "include_default":["title","price_line","link_line"]},
            "est_promo":{"rebate_min_fen":234,"rebate_max_fen":234,"rebate_basis":"normal"},"quoted_at":"2026-12-17T09:30:00+08:00"}"""
    }
}
