package com.couli.app.share

import android.app.Application
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.MeVisualFixtures
import com.couli.app.share.PromotionFixture.Companion.order
import com.couli.app.share.PromotionFixture.Companion.orderRow
import com.couli.core.me.GridCell
import com.couli.core.me.MeJson
import com.couli.core.me.MeView
import com.couli.core.me.promotionEntries
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 首页会员区「我的返利」：一行订单只写服务端给的状态与预估，隐藏金额时一起隐藏；推广入口和「我的」同一套条件。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w320dp-h900dp-xhdpi")
class HomeBenefitsTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }
    private val both = listOf(HUB, INVITE)
    private val opened = mutableListOf<String>()

    @After fun close() = host.close()

    private fun show(
        shortcuts: List<String> = both,
        link: String? = MeView.WALLET,
        order: HomeOrder = HomeOrder.Following(order()),
        hidden: Boolean = false,
        fontScale: Float = 1f,
    ) = host.show(dark = fontScale > 1f, fontScale = fontScale) {
        val open: (String) -> Unit = { opened += it }
        val actions = HomeBenefitsActions(open, open, open) { opened += "guide" }
        HomeBenefits(shortcuts, link, order, hidden, actions)
    }

    @Test fun theAmountIsTheOrdersEstimate() {
        show()
        rule.onNodeWithText("已付款，返利待确认", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("淘宝订单尾号 1201", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("预估返 ¥1.23", useUnmergedTree = true).assertExists()
        rule.onAllNodesWithText("¥", substring = true, useUnmergedTree = true).assertCountEquals(1)
        rule.onNodeWithTag("home.order").performClick()
        assertEquals(listOf("order-1"), opened)
    }

    @Test fun aHiddenAmountIsNotInAnyText() {
        show(hidden = true)
        rule.onNodeWithText("预估返 ****", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
        rule.onNode(hasContentDescription("1.23", substring = true), useUnmergedTree = true).assertDoesNotExist()
    }

    /** 本来应有预估的订单没给金额：标签照写，金额位写「—」，不补 0；读屏说取不到。 */
    @Test fun aMissingEstimateIsShownAsADash() {
        show(order = HomeOrder.Following(order(orderRow(est = null))))
        rule.onNodeWithText("预估返 —", useUnmergedTree = true).assertExists().assertContentDescriptionEquals("预估返，暂时取不到")
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun aMissingEstimateIsMaskedLikeAnyOther() {
        show(order = HomeOrder.Following(order(orderRow(est = null))), hidden = true)
        rule.onNodeWithText("预估返 ****", useUnmergedTree = true).assertExists().assertContentDescriptionEquals("预估返，金额已隐藏")
        rule.onNodeWithText("—", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    /** 0 是确实为 0，不算缺失。 */
    @Test fun aZeroEstimateIsNotMissing() {
        show(order = HomeOrder.Following(order(orderRow(est = 0))))
        rule.onNodeWithText("预估返 ¥0", useUnmergedTree = true).assertExists()
    }

    /** 已付定金、已扣回：这个状态没有预估，整格不出，服务端带了数也不写。 */
    @Test fun aStatusWithoutAnEstimateHasNoAmount() {
        assertEquals(null, homeEstimate(order(orderRow(status = "CLAWED_BACK", est = 500))))
        assertEquals(null, homeEstimate(order(orderRow(status = "DEPOSIT_PAID", est = 500))))
        show(order = HomeOrder.Following(order(orderRow(status = "DEPOSIT_PAID", est = null))))
        rule.onNodeWithText("已付定金", useUnmergedTree = true).assertExists()
        listOf("预估返", "—", "¥").forEach { rule.onNodeWithText(it, substring = true, useUnmergedTree = true).assertDoesNotExist() }
    }

    @Test fun noOrderLeadsToTheGuide() {
        show(order = HomeOrder.Empty)
        rule.onNodeWithText("暂无待跟进的订单", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("home.order").performClick()
        assertEquals(listOf("guide"), opened)
    }

    @Test fun aFailedReadShowsNoOrderRow() {
        show(order = HomeOrder.Missing)
        rule.onNodeWithText("我的返利").assertExists()
        rule.onNodeWithTag("home.order").assertDoesNotExist()
        rule.onNodeWithText("暂无待跟进的订单", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun waitingForTheOrderKeepsOneSpokenPlaceholder() {
        show(order = HomeOrder.Loading)
        rule.onNodeWithTag("home.order").assertContentDescriptionEquals("加载中")
    }

    /** 卡片只列开着的入口：分享赚的路由打不开时只剩邀请好友，占满一行，不留空格。 */
    @Test fun onlyOpenEntriesAreListed() {
        host.env.routes = setOf(INVITE, "OrderList")
        val open = checkNotNull(MeJson.me(host.profile())).promotionEntries(host.env.routes, true).mapNotNull { it.route }
        show(open)
        val row = rule.onNodeWithTag("home.order").getUnclippedBoundsInRoot()
        assertEquals(row.width, rule.onNodeWithTag("home.InviteShare").getUnclippedBoundsInRoot().width)
        listOf("分享赚", "收益看板", "补填邀请码").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test fun largeTextKeepsEveryActionReachable() {
        show(link = MeView.EARNINGS, fontScale = 2f)
        rule.onNodeWithTag("home.order").assertIsDisplayed().performClick()
        rule.onNodeWithTag("home.ShareHub").assertIsDisplayed().performClick()
        rule.onNodeWithTag("home.InviteShare").assertIsDisplayed().performClick()
        rule.onNodeWithText("收益看板").assertIsDisplayed().performClick()
        assertEquals(listOf("order-1", HUB, INVITE, MeView.EARNINGS), opened)
    }

    @Test fun nothingOpenLeavesNoHeadingOrAmount() {
        show(emptyList(), link = null, order = HomeOrder.Missing)
        rule.onNodeWithText("我的返利").assertDoesNotExist()
    }

    /** 首页只写入口名：没有可用邀请码时不会出现「分享邀请码」这类说法（BR-INV-18）。 */
    @Test fun theInviteTileDoesNotPromiseACodeThatIsMissing() {
        show()
        rule.onNodeWithText("邀请好友").assertExists()
        rule.onNodeWithText("邀请码", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    /** 未满 18 岁的本人：首页没有「分享赚」「邀请好友」（BR-INV-19）；收益看板跟服务端开关走，本机不多藏。 */
    @Test fun aMinorLosesOnlyShareAndInvite() {
        val minor = host.profile("invite_code" to JsonNull, "invite_blocked_reason" to JsonPrimitive("self_minor"))
        host.start(HUB, minor)
        var entries = emptyList<GridCell>()
        var link: String? = null
        rule.runOnUiThread {
            entries = host.access.entries()
            link = host.access.benefitsRoute()
            assertFalse(host.access.allows(HUB))
            assertFalse(host.access.allows(AppShare.PRODUCT_SHARE_ROUTE))
        }
        assertEquals(listOf(MeView.EARNINGS, BACKFILL), entries.map { it.route })
        show(entries.mapNotNull { it.route }, link)
        rule.onNodeWithTag("home.ShareHub").assertDoesNotExist()
        rule.onNodeWithTag("home.InviteShare").assertDoesNotExist()
        rule.onNodeWithText("收益看板").assertExists()
        // 之后的读取失败也不会把这两个入口放回来
        host.api.reply = { MeVisualFixtures.failure() }
        rule.runOnUiThread {
            host.access.refresh()
            assertEquals(listOf(MeView.EARNINGS, BACKFILL), host.access.entries().map { it.route })
        }
    }

    /** 右上角：收益看板放行又开着去收益看板，否则去钱包；两个都没有就不出。 */
    @Test fun theCornerLinkFallsBackToTheWallet() {
        host.start(HUB)
        rule.runOnUiThread {
            host.env.routes = setOf(MeView.EARNINGS, MeView.WALLET)
            assertEquals(MeView.EARNINGS, host.access.benefitsRoute())
            host.env.earnings = false
            assertEquals(MeView.WALLET, host.access.benefitsRoute())
            host.access.openBenefits(MeView.EARNINGS)
            assertTrue("画好以后开关关了：不打开收益看板", host.env.opened.isEmpty())
            host.access.openBenefits(MeView.WALLET)
            assertEquals(listOf(MeView.WALLET), host.env.opened.map { it.first })
            host.env.routes = emptySet()
            assertEquals(null, host.access.benefitsRoute())
        }
    }
}
