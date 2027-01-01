package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.wallet.WalletVisualFixtures
import com.couli.core.me.MeLevel
import com.couli.core.me.MeView
import com.couli.feature.me.MeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1032dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeVisualBehaviorTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun m2BellIsOneOriginalRouteWithoutUnreadClaim() {
        host.launch()
        rule.meTag(MeTags.ME_BELL).performClick()
        assertEquals(listOf("Messages"), host.env.opened.map { it.first })
        assertTrue(rule.meReadouts(true).none { "未读" in it })
        host.assertReads(1)
    }

    // test-change ACCT-04（BR-WDR-05 细则「冻结时的【提现】按钮」、规格 app-me §1）：冻结仍可点，点了先问规则，答复是账号冻结就留在本页提示
    @Test fun m10FrozenStaysEnabledAsksRulesOnceAndStaysHere() {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch("me_frozen")
        rule.meTag(MeTags.ME_WITHDRAW).assertIsEnabled().performClick()
        rule.waitForIdle()
        assertTrue("留在本页：${host.env.opened}", host.env.opened.isEmpty())
        rule.onNodeWithText("提现已暂停，如有疑问请联系客服", useUnmergedTree = true).assertExists()
        host.assertReads(1, rules = 1)
    }

    // test-change ACCT-04（BR-TEXT-01、规格 app-me §1、§3）：负余额置灰，写契约 error.30302 这一句，不另写待抵扣金额
    @Test fun m10NegativeAvailableIsDisabledWithTheContractReason() {
        host.launch("me_negative")
        rule.meTag(MeTags.ME_WITHDRAW).assertIsNotEnabled().performClick()
        rule.onNodeWithText("账户有待抵扣金额，抵扣完成前暂不能提现", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("待抵扣 ¥", substring = true).assertDoesNotExist()
        assertTrue(host.env.opened.isEmpty())
        host.assertReads(1)
    }

    @Test fun m12EyeAnnouncesOnlyEachUserToggleOnce() {
        host.launch()
        assertTrue("首次进入不播报金额状态", host.spoken.isEmpty())
        rule.onNodeWithContentDescription("隐藏金额").performClick()
        rule.waitForIdle()
        assertEquals(listOf("金额已隐藏"), host.spoken)
        rule.waitForIdle()
        assertEquals(1, host.spoken.size)
        rule.onNodeWithContentDescription("显示金额").performClick()
        rule.waitForIdle()
        assertEquals(listOf("金额已隐藏", "金额已显示"), host.spoken)
        assertFalse(host.mask.hidden.value)
        host.assertReads(1)
    }

    @Test fun m12HiddenAmountsAreTwoIndependentReadoutsInBothTrees() {
        host.launch(hidden = true)
        for (unmerged in listOf(false, true)) {
            val descriptions = rule.meReadouts(unmerged)
            for (name in listOf("可提现余额 金额已隐藏", "预估收益 金额已隐藏")) {
                assertEquals("独立读法：$name", 1, descriptions.count { it == name })
                assertTrue("不能把两项合在一个名称里", descriptions.none { it.contains(name) && it != name })
            }
            assertTrue(descriptions.none { "12.34" in it || "56.78" in it })
        }
        rule.onNodeWithText("¥12.34", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("¥56.78", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(host.spoken.isEmpty())
    }

    @Test fun m13GuestHasOnlyTwoCellsAndLoginWithZeroReads() {
        host.env.identityFlow.value = host.env.identity().copy(level = MeLevel.GUEST, account = null)
        host.launch()
        rule.meTag(MeTags.ME_BELL).assertDoesNotExist()
        rule.meTag(MeTags.ME_BALANCE).assertDoesNotExist()
        rule.meTag(MeTags.ME_GUIDE_BAR).assertDoesNotExist()
        rule.meTag(MeTags.ME_LOGIN).performClick()
        assertEquals(listOf("Login"), host.env.opened.map { it.first })
        for (cell in MeView.GUEST_GRID) rule.onNodeWithText(cell.item).performClick()
        assertEquals(listOf("Login", "Help", "Settings"), host.env.opened.map { it.first })
        host.assertReads(0)
    }

    @Test fun m14EveryGridCellKeepsItsOriginalTargetExactlyOnce() {
        host.env.earnings = true
        host.env.routes = MeVisualFixtures.routes(public = true)
        host.launch()
        MeView.MEMBER_GRID.forEach { cell ->
            // B4 定稿：会员的【设置】从宫格挪到标题栏右上角的齿轮、【钱包】在余额卡右上角；去处都不变
            val entry = if (cell.route == "Settings") rule.onNodeWithTag("me.settings") else rule.onNodeWithText(cell.item)
            entry.performScrollTo().performClick()
        }
        assertEquals(MeView.MEMBER_GRID.mapNotNull { it.route }, host.env.opened.map { it.first })
        assertTrue(host.env.opened.all { it.second.isEmpty() })
        assertEquals(listOf("Me"), host.env.cs)
        host.assertReads(1)
    }

    @Test fun m14NoInviteCodeOnlyHidesCodeNotPromotion() {
        host.launch("me_no_invite_code")
        rule.meTag(MeTags.ME_COPY).assertDoesNotExist()
        rule.meTag(MeTags.ME_INVITE_CODE).assertDoesNotExist()
        rule.onNodeWithText("邀请好友").assertExists()
        rule.onNodeWithText("收藏夹").assertDoesNotExist()
        rule.onNodeWithText("分享赚").assertDoesNotExist()
        rule.onNodeWithText("收益看板").assertDoesNotExist()
    }

    @Test fun m14EarningsNeedsBothAvailabilityAndFlag() {
        host.env.earnings = true
        host.launch()
        rule.onNodeWithText("收益看板").assertDoesNotExist()
        rule.runOnIdle { host.env.routes = MeVisualFixtures.routes(true) }
        host.refresh(MeVisualFixtures.ok())
        rule.onNodeWithText("收益看板").assertExists()
        rule.runOnIdle { host.env.earnings = false }
        host.refresh(MeVisualFixtures.ok())
        rule.onNodeWithText("收益看板").assertDoesNotExist()
        host.assertReads(3)
    }
}
