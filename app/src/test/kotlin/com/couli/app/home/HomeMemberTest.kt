package com.couli.app.home

import android.app.Application
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.MeVisualFixtures
import com.couli.app.me.UNREAD_OPERATION
import com.couli.app.me.unreadCount
import com.couli.app.share.PromotionFixture.Companion.orderRow
import com.couli.app.share.PromotionFixture.Companion.orders
import com.couli.core.home.HomeLevel
import com.couli.core.network.ApiResult
import com.couli.core.router.GuardReason
import com.couli.feature.home.HomeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 首页上属于会员本人的内容：铃铛的未读、「我的返利」那一笔订单。真实外壳与「我的」接线，只替换网络。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeMemberTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { HomeVisualTestHost(rule).also { it.withMe = true } }
    private var unread: ApiResult = unreadCount(0)
    private var order: ApiResult = MeVisualFixtures.ok(orders(orderRow()))

    @After fun close() = host.close()

    private fun launch(level: String = HomeLevel.MEMBER) {
        host.api.reply = { call ->
            when (call.operationId) {
                UNREAD_OPERATION -> unread
                "listOrders" -> order
                else -> MeVisualFixtures.ok()
            }
        }
        host.launch(level = level)
    }

    private fun sent(operation: String) = host.api.calls.count { it.operationId == operation }

    private fun bell(name: String) = rule.onNodeWithTag("home.messages").assertContentDescriptionEquals(name)

    private fun pull() {
        rule.onNodeWithTag(HomeTags.LIST).performTouchInput { swipeDown(startY = 12f, endY = height * 0.9f, durationMillis = 600) }
        host.idle()
    }

    private fun route() =
        checkNotNull(host.routing.router.lastOutcome.value)
            .request.route

    @Test fun theBellShowsUnreadAndPullingRefreshesIt() {
        unread = unreadCount(2)
        launch()
        bell("消息中心 未读")
        assertEquals(1, sent(UNREAD_OPERATION))
        // 取不到时保留上次的结果
        unread = MeVisualFixtures.offline()
        pull()
        bell("消息中心 未读")
        unread = unreadCount(0)
        pull()
        bell("消息中心")
        assertEquals(3, sent(UNREAD_OPERATION))
        rule.onNodeWithTag("home.messages").performClick()
        host.idle()
        assertEquals("Messages", route())
    }

    @Test fun theOrderRowFollowsTheServerOnEveryPull() {
        launch()
        rule.onNodeWithText("淘宝订单尾号 1201", useUnmergedTree = true).assertExists()
        assertEquals(1, sent("listOrders"))
        order = MeVisualFixtures.ok(orders())
        pull()
        rule.onNodeWithText("暂无待跟进的订单", useUnmergedTree = true).assertExists()
        assertEquals(2, sent("listOrders"))
    }

    /** 退出登录：铃铛的红点、「我的返利」和订单当场撤掉，换成登录引导。 */
    @Test fun signingOutTakesThePersonalPartsAway() {
        unread = unreadCount(2)
        launch()
        host.logout()
        bell("消息中心")
        rule.onAllNodesWithText("我的返利").assertCountEquals(0)
        rule.onNodeWithTag(HomeVisualFixtures.GUEST_CARD).assertExists()
    }

    /** 游客也有铃铛，点了去登录；游客不发本人的请求。 */
    @Test fun aGuestsBellLeadsToLogin() {
        launch(HomeLevel.GUEST)
        assertTrue(host.api.calls.none { it.operationId in setOf(UNREAD_OPERATION, "listOrders") })
        rule.onNodeWithTag("home.messages").performClick()
        host.idle()
        assertEquals("Messages", route())
        assertEquals(
            GuardReason.LOGIN_REQUIRED,
            host.routing.router.lastOutcome.value
                ?.decision
                ?.reason,
        )
    }
}
