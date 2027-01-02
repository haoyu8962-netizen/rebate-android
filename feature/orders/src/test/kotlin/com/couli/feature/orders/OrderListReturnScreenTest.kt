package com.couli.feature.orders

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.orders.OrderDraftTexts
import com.couli.core.orders.OrderQuery
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 真实的订单页：切走 Tab 再回来、从别的 App 回来时更新第一页，看到的位置不动；停在最上面的能直接看到新订单。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class OrderListReturnScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var now = 1_791_000_000_000L
    private val api = Api()
    private val host = Host()
    private var selected by mutableStateOf(true)

    private class Host : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    private object Session : OrderEnv {
        override fun loggedIn() = true

        override fun sessionEpoch() = 1L

        override fun account() = "user-a"

        override fun helpLinks(): JsonObject? = null

        override fun copy(text: String) = true

        override fun open(
            route: String,
            params: JsonObject,
        ) = Unit

        override fun forceUpdate() = Unit
    }

    private class Api : PageApi {
        var orders = (1..12).map { "商品$it" }
        val calls = mutableListOf<ApiCall>()

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            val items = orders.joinToString(",", transform = ::row)
            return ApiResult.Success(Json.parseToJsonElement("""{"items":[$items],"next_cursor":"more"}"""), "trace-000123", null)
        }

        private fun row(title: String) =
            """{"order_id":"$title","platform":"jd","title":"$title","image_url":null,"pay_amount_fen":100,"quantity":1,""" +
                """"order_no":"3741234567890123456","display_status":"PAID","reason":null,"est_rebate_fen":10,""" +
                """"paid_at":"2026-10-08T09:05:00+08:00","is_other_product":false}"""

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }

    @Before fun launch() {
        composeRule.runOnUiThread { host.lifecycle.currentState = Lifecycle.State.RESUMED }
        val config = OrderListConfig(api, Session, OrderDraftTexts, cache = null, mask = null, pending = null, clock = { now })
        composeRule.setContent {
            CouliTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides host) { if (selected) OrderListScreen(config) }
            }
        }
        settle()
        assertEquals("首次进页只请求一次", 1, firstPages())
        now += LATER
    }

    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
        }
    }

    private fun firstPages() = api.calls.count { "cursor" !in it.query.orEmpty() }

    private fun background() = composeRule.runOnUiThread { host.lifecycle.currentState = Lifecycle.State.CREATED }

    private fun foreground() {
        composeRule.runOnUiThread { host.lifecycle.currentState = Lifecycle.State.RESUMED }
        settle()
    }

    private fun switchTabs() {
        selected = false
        settle()
        selected = true
        settle()
    }

    private fun card(title: String) = hasTestTag(OrderTags.CARD_PREFIX + title)

    private fun top(title: String) =
        composeRule
            .onNode(card(title))
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .positionInRoot.y

    private fun scrollTo(title: String) {
        composeRule.onNodeWithTag(OrderTags.LIST).performScrollToNode(card(title))
        settle()
    }

    @Test fun switchingBackUpdatesTheFirstPageWithoutMovingTheList() {
        scrollTo("商品9")
        val before = top("商品9")
        api.orders = listOf("新订单") + api.orders
        switchTabs()
        assertEquals(2, firstPages())
        assertEquals("看到的位置不动", before, top("商品9"), 1f)
        switchTabs()
        assertEquals("马上再切一次不重复请求", 2, firstPages())
        scrollTo("新订单")
        composeRule.onNode(card("新订单")).assertIsDisplayed()
    }

    @Test fun comingBackFromAnotherAppShowsNewOrdersAtTheTop() {
        background()
        settle()
        api.orders = listOf("新订单") + api.orders
        foreground()
        assertEquals(2, firstPages())
        composeRule.onNode(card("新订单")).assertIsDisplayed()
    }

    /** 带筛选时列表最前面没有说明那一项：停在最上面也要直接看到新订单。 */
    @Test fun aFilteredListAtTheTopAlsoShowsTheNewOrder() {
        composeRule.runOnUiThread {
            composeRule
                .onNodeWithTag(OrderTags.LIST_PAGE)
                .fetchSemanticsNode()
                .config[OrderListActions.Key]
                .onGroup(OrderQuery.GROUPS[1])
        }
        settle()
        now += LATER
        background()
        settle()
        api.orders = listOf("新订单") + api.orders
        foreground()
        composeRule.onNode(card("新订单")).assertIsDisplayed()
        assertEquals("scope=self&status_group=${OrderQuery.GROUPS[1]}", api.calls.last { "cursor" !in it.query.orEmpty() }.query)
    }

    private companion object {
        const val LATER = 60_000L
    }
}
