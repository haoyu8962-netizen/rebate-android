package com.couli.app.share

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.MeVisualFixtures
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

/** 首页会员区「我的返利」：金额只取本人资料里的预估合计，隐藏金额时一起隐藏；推广入口和「我的」同一套条件。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w320dp-h900dp-xhdpi")
class HomeBenefitsTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }
    private val cells = listOf(HUB, "InviteShare", MeView.EARNINGS, BACKFILL).map { GridCell(MeView.GROUP_PROMO, it, it) }

    @After fun close() = host.close()

    @Test fun theAmountIsTheAccountEstimate() {
        host.show { HomeBenefits(cells, 234L, {}, {}) }
        rule.onNodeWithText("¥2.34").assertExists()
    }

    @Test fun aHiddenAmountIsNotInAnyText() {
        host.show { HomeBenefits(cells, null, {}, {}) }
        rule.onNodeWithText(MeView.MASK).assertExists()
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    /** 卡片只列开着的入口：分享赚、收益看板的路由打不开时只剩邀请好友和订单进度（整张卡什么时候出现见 HomePromotionsTest）。 */
    @Test fun onlyOpenEntriesAreListed() {
        host.env.routes = setOf("InviteShare", "OrderList")
        val open = checkNotNull(MeJson.me(host.profile())).promotionEntries(host.env.routes, true)
        host.show { HomeBenefits(open, 234L, {}, {}) }
        rule.onNodeWithTag("home.InviteShare").assertExists()
        rule.onNodeWithTag("home.orders").assertExists()
        listOf("分享赚", "收益看板", "补填邀请码").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test fun largeTextKeepsEveryActionReachable() {
        val opened = mutableListOf<String>()
        host.show(dark = true, fontScale = 2f) { HomeBenefits(cells, 0L, { opened += it }, { opened += "OrderList" }) }
        rule.onNodeWithTag("home.orders").assertIsDisplayed().performClick()
        rule.onNodeWithTag("home.ShareHub").assertIsDisplayed().performClick()
        rule.onNodeWithTag("home.InviteShare").assertIsDisplayed().performClick()
        rule.onNodeWithText("收益看板").assertIsDisplayed().performClick()
        assertEquals(listOf("OrderList", HUB, "InviteShare", MeView.EARNINGS), opened)
    }

    @Test fun nothingOpenLeavesNoHeadingOrAmount() {
        host.show { HomeBenefits(emptyList(), 234L, {}, null) }
        rule.onNodeWithText("我的返利").assertDoesNotExist()
        rule.onNodeWithText("¥2.34").assertDoesNotExist()
    }

    /** 没有可用邀请码时不写「分享邀请码」（BR-INV-18）。 */
    @Test fun theInviteTileDoesNotPromiseACodeThatIsMissing() {
        host.show { HomeBenefits(cells, 0L, {}, {}, inviteReady = false) }
        rule.onNodeWithText("分享邀请码").assertDoesNotExist()
        rule.onNodeWithText("查看邀请说明").assertExists()
    }

    /** 未满 18 岁的本人：首页没有「分享赚」「邀请好友」（BR-INV-19）；收益看板跟服务端开关走，本机不多藏。 */
    @Test fun aMinorLosesOnlyShareAndInvite() {
        val minor = host.profile("invite_code" to JsonNull, "invite_blocked_reason" to JsonPrimitive("self_minor"))
        host.start(HUB, minor)
        var entries = emptyList<GridCell>()
        rule.runOnUiThread {
            entries = host.access.entries()
            assertFalse(host.access.allows(HUB))
            assertFalse(host.access.allows(AppShare.PRODUCT_SHARE_ROUTE))
        }
        assertEquals(listOf(MeView.EARNINGS, BACKFILL), entries.map { it.route })
        host.show { HomeBenefits(entries, 234L, {}, {}) }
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
}
