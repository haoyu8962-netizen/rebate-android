package com.couli.app.share

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.share.PromotionFixture.Companion.order
import com.couli.core.designsystem.CouliFormat
import com.couli.core.me.MeView
import com.couli.feature.me.MeSnapshot
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 首页「我的返利」什么时候出现、画谁的东西：会员本人就有这一段，不等分享赚放行；推广入口要等本人资料，订单和资料都只认当前这个账号；
 * 注销冷静期不画；金额遮罩打开时金额不进任何文字。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class HomePromotionsTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }

    @After fun close() = host.close()

    private fun snapshot() = host.deps.repo.state.value

    private fun following() = HomeOrderState(host.access.user, HomeOrder.Following(order()))

    private fun start() {
        host.start(HUB)
        host.env.routes += setOf("OrderDetail", MeView.WALLET)
    }

    private fun show(
        snapshot: MeSnapshot = snapshot(),
        hidden: Boolean = false,
    ) = host.show { HomePromotionsContent(host.access, snapshot, following(), hidden) {} }

    /** 分享赚、收益看板没放行（正式包现在就是这样）：订单、钱包、邀请好友照常，那两格不出。 */
    @Test fun theSectionDoesNotWaitForShareHub() {
        start()
        host.env.routes = setOf(INVITE, "OrderList", "OrderDetail", MeView.WALLET)
        show()
        rule.onNodeWithText("我的返利").assertExists()
        rule.onNodeWithText("我的钱包").performClick()
        rule.onNodeWithTag("home.order").performClick()
        rule.onNodeWithTag("home.InviteShare").performClick()
        assertEquals(listOf(MeView.WALLET, "OrderDetail", INVITE), host.env.opened.map { it.first })
        assertEquals(
            "order-1",
            host.env.opened[1]
                .second
                .getValue("order_id")
                .jsonPrimitive.content,
        )
        listOf("分享赚", "收益看板").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test fun theMemberSeesTheOrderEstimateAndTheOrderEntry() {
        start()
        show()
        rule.onNodeWithText("我的返利").assertExists()
        rule.onNodeWithText(CouliFormat.money(123L), substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("home.order").assertExists()
    }

    @Test fun aHiddenAmountIsNotInAnyText() {
        start()
        show(hidden = true)
        rule.onNodeWithText(MeView.MASK, substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    /** 注销冷静期只能办注销相关的事：首页不出这一段。 */
    @Test fun aCoolingOffAccountSeesNothing() {
        start()
        host.env.scope = "deletion_only"
        show()
        rule.onNodeWithText("我的返利").assertDoesNotExist()
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    /** 资料还没取到、取失败，或者快照是别的账号的：推广入口不出；订单不受资料影响。 */
    @Test fun shortcutsNeedTheCurrentAccountsLoadedProfile() {
        start()
        val loaded = snapshot()
        val other = host.access.user.copy(epoch = host.access.user.epoch + 1L)
        var state by mutableStateOf(loaded)
        host.show { HomePromotionsContent(host.access, state, following(), false) {} }
        rule.onNodeWithTag("home.InviteShare").assertExists()
        listOf(
            loaded.copy(phase = MeSnapshot.LOADING),
            loaded.copy(phase = MeSnapshot.ERROR),
            loaded.copy(identity = other),
        ).forEach { next ->
            state = next
            rule.waitForIdle()
            listOf("home.InviteShare", "home.ShareHub").forEach { rule.onNodeWithTag(it).assertDoesNotExist() }
            rule.onNodeWithTag("home.order").assertExists()
        }
    }

    /** 上一个账号的订单不会带到这个账号：账号对不上时只显示占位。 */
    @Test fun anotherAccountsOrderIsNeverShown() {
        start()
        val other = host.access.user.copy(account = "someone-else")
        host.show {
            HomePromotionsContent(host.access, snapshot(), HomeOrderState(other, HomeOrder.Following(order())), false) {}
        }
        rule.onNodeWithText("我的返利").assertExists()
        rule.onNodeWithTag("home.order").assertContentDescriptionEquals("加载中")
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }
}
