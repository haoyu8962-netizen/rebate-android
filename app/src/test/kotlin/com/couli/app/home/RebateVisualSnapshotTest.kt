package com.couli.app.home

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.RebatePage
import com.couli.app.me.MeVisualFixtures
import com.couli.app.me.UNREAD_OPERATION
import com.couli.app.me.unreadCount
import com.couli.app.share.PromotionFixture.Companion.orderRow
import com.couli.app.share.PromotionFixture.Companion.orders
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.DeckSurface
import com.couli.core.home.HomeLevel
import com.couli.core.network.ApiResult
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 首页、查返利、新手指南和平台教程的整页截图（B4-03～B4-05）：浅色、深色、200% 字号。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RebateVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { HomeVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun homeLight() = home("Home-light")

    @Test fun homeDark() = home("Home-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2400dp-xhdpi")
    fun homeFont200() = home("Home-font200-w390", fontScale = 2f)

    /** 会员首页：未读红点、「我的返利」一笔订单与邀请好友（正式包现有的入口）。 */
    @Test fun homeMember() = member("Home-member-light")

    @Test fun homeMemberDark() = member("Home-member-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h1400dp-xhdpi")
    fun homeMemberNarrow() = member("Home-member-w320")

    @Test fun homeGuest() {
        launch(level = HomeLevel.GUEST)
        capture("Home-guest-light")
    }

    @Test fun homeGuestDark() {
        launch(dark = true, level = HomeLevel.GUEST)
        capture("Home-guest-dark")
    }

    @Test
    @Config(qualifiers = "w390dp-h2400dp-xhdpi")
    fun homeGuestFont200() {
        launch(fontScale = 2f, level = HomeLevel.GUEST)
        capture("Home-guest-font200-w390")
    }

    @Test
    @Config(qualifiers = "w390dp-h260dp-xhdpi")
    fun deckOne() = deck("Deck-one", 1)

    @Test
    @Config(qualifiers = "w390dp-h260dp-xhdpi")
    fun deckFive() = deck("Deck-five", 5)

    @Test fun lookupLight() = lookup("Lookup-light")

    @Test fun lookupDark() = lookup("Lookup-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2400dp-xhdpi")
    fun lookupFont200() = lookup("Lookup-font200-w390", fontScale = 2f)

    @Test fun guideLight() = guide("Guide-light")

    @Test fun guideDark() = guide("Guide-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h3000dp-xhdpi")
    fun guideFont200() = guide("Guide-font200-w390", fontScale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h1600dp-xhdpi")
    fun guideNarrow() = guide("Guide-light-w320")

    @Test fun guideStarted() {
        launch()
        val desk = host.clipboard.rebateLookup
        rule.runOnUiThread {
            desk.show(RebatePage.GUIDE)
            desk.openChapter(0)
            desk.advance(RebateLessons.chapters.size)
            desk.back()
        }
        host.idle()
        capture("Guide-started")
    }

    @Test fun chapterLight() = chapter("Chapter-light")

    @Test fun chapterDark() = chapter("Chapter-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2400dp-xhdpi")
    fun chapterFont200() = chapter("Chapter-font200-w390", fontScale = 2f)

    @Test fun chapterOrders() = chapter("Chapter-orders", index = 3)

    @Test fun lessonLight() = lesson("Lesson-light", "taobao")

    @Test fun lessonJd() = lesson("Lesson-jd", "jd")

    @Test fun lessonPdd() = lesson("Lesson-pdd", "pdd")

    @Test fun lessonDark() = lesson("Lesson-dark", "taobao", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2400dp-xhdpi")
    fun lessonFont200() = lesson("Lesson-font200-w390", "pdd", fontScale = 2f)

    private fun launch(
        dark: Boolean = false,
        fontScale: Float = 1f,
        level: String = HomeLevel.MEMBER,
    ) {
        host.launch(level = level, dark = dark, fontScale = fontScale, statusBar = true)
        rule.runOnUiThread {
            host.clipboard.purchaseStatus = { "on" }
            host.clipboard.onPurchaseStatusChanged()
        }
        host.idle()
    }

    private fun home(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch(dark, fontScale)
        capture(name)
    }

    private fun member(
        name: String,
        dark: Boolean = false,
    ) {
        host.withMe = true
        host.api.reply = { call ->
            when (call.operationId) {
                UNREAD_OPERATION -> unreadCount(2)
                "listOrders" -> MeVisualFixtures.ok(orders(orderRow()))
                else -> MeVisualFixtures.ok()
            }
        }
        launch(dark)
        capture(name)
    }

    /** 卡组只看样子：带日期的卡、长标题的卡都在里面，停在第二张（只有一张时就是它）。 */
    private fun deck(
        name: String,
        count: Int,
    ) {
        val cards =
            List(count) { index ->
                DeckCard(
                    id = "card$index",
                    title = if (index == 1) "周末囤货清单：日用百货一起看" else "这周常买的东西",
                    note = "先看券后价",
                    action = "去看看",
                    surface = DeckSurface.entries[index % DeckSurface.entries.size],
                    dates = "10.1–10.7",
                ) {}
            }
        val memory = DeckMemory().apply { cardId = "card1" }
        rule.setContent {
            CouliTheme {
                Box(Modifier.background(CouliColors.backgroundCanvas).padding(CouliSpacing.space4)) { RebateDeck(cards, memory = memory) }
            }
        }
        capture(name)
    }

    /** 一次查三条：有返利、无返利、识别不了。 */
    private fun lookup(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch(dark, fontScale)
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(RESULTS), "trace-b4", null) }
        rule.onNodeWithTag("home_rebate_action").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("$LINK\nhttps://e.tb.cn/h.Other1\nhttps://e.tb.cn/h.Other2")
        rule.onNodeWithTag("rebate.submit").performClick()
        host.idle()
        capture(name)
    }

    private fun guide(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch(dark, fontScale)
        rule.runOnUiThread { host.clipboard.rebateLookup.show(RebatePage.GUIDE) }
        host.idle()
        capture(name)
    }

    private fun chapter(
        name: String,
        index: Int = 0,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch(dark, fontScale)
        rule.runOnUiThread {
            host.clipboard.rebateLookup.show(RebatePage.GUIDE)
            host.clipboard.rebateLookup.openChapter(index)
        }
        host.idle()
        capture(name)
    }

    private fun lesson(
        name: String,
        shop: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch(dark, fontScale)
        rule.runOnUiThread { host.clipboard.rebateLookup.show(RebatePage.LESSON, shop) }
        host.idle()
        capture(name)
    }

    private fun capture(name: String) = rule.onRoot().captureRoboImage("src/test/snapshots/rebate-v/$name.png")

    private companion object {
        const val RESULTS =
            """{"results":[{"card":{"product_key":"tb:1","item_ref":"v1.a.b","platform":"taobao","title":"维达抽纸 3 层 100 抽 24 包 整箱",
            "price_fen":5990,"final_price_fen":4990,"coupon_fen":1000,"rebate_min_fen":312,"rebate_max_fen":312,"rebate_basis":"normal",
            "availability":"ok"}},{"card":{"product_key":"tb:2","platform":"taobao","title":"没有返利的商品","final_price_fen":2990,
            "rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}},{"error_code":30141}]}"""
    }
}
