package com.couli.feature.orders

import android.app.Application
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.orders.OrderJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 【清除筛选条件】只查一次、不动搜索词；金额全缺的那一笔单独重取：只换那一行，换条件、换号、离开后结果作废。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class OrderListClearAndRetryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val session = Session()
    private val api = Api()
    private val controller = OrderListController(api, session, null, scope, { 0L })

    @After fun tearDown() = scope.cancel()

    private class Session : OrderEnv {
        var epoch = 1L

        override fun loggedIn() = true

        override fun sessionEpoch() = epoch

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
        val calls = mutableListOf<ApiCall>()
        val cancelled = mutableListOf<CallOwnership>()
        var detail: ApiResult = success(row("ord-1", pay = 4560, rebate = 234, extra = DETAIL))
        var hold: CompletableDeferred<Unit>? = null

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            if (call.operationId == "listOrders") {
                return success("""{"items":[${row("ord-1")},${row("ord-2", 100, 1)}],"next_cursor":null,"earliest_visible_date":null}""")
            }
            hold?.await()
            return detail
        }

        override fun cancelOwned(owner: CallOwnership) {
            cancelled += owner
        }

        override fun epochs() = CallEpochs(0, 0)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun open() {
        controller.open(null)
        idle()
        assertEquals(2, state().items.size)
    }

    private fun state() = controller.state.value

    private fun retry() = controller.retryAmounts("ord-1", state().round, state().identity)

    @Test fun clearFiltersResetsAllThreeWithOneRequestAndKeepsTheQuery() {
        open()
        assertFalse("没有筛选时不查", controller.clearFilters())
        controller.selectGroup("credited")
        controller.selectPlatform("jd")
        controller.selectMonth("2026-10")
        controller.submitQuery("纯牛奶")
        idle()
        val before = api.calls.size
        assertTrue(controller.clearFilters())
        idle()
        assertEquals(before + 1, api.calls.size)
        assertEquals("scope=self&q=%E7%BA%AF%E7%89%9B%E5%A5%B6", api.calls.last().query)
        assertTrue(state().filtered)
    }

    @Test fun retryReplacesOnlyThatRow() {
        open()
        val other = state().items[1]
        assertTrue(retry())
        idle()
        assertEquals("getOrder", api.calls.last().operationId)
        assertEquals(mapOf("order_id" to "ord-1"), api.calls.last().pathParams)
        assertEquals(234L, state().items[0].estRebateFen)
        assertEquals(4560L, state().items[0].payAmountFen)
        assertEquals(other, state().items[1])
        assertTrue(state().retryingRows.isEmpty())
        assertNull(state().toast)
    }

    @Test fun retryIsSingleFlightPerRowAndFailureKeepsTheRowWithAToast() {
        open()
        api.hold = CompletableDeferred()
        api.detail = ApiResult.TransportFailure("disconnect", null, null, false)
        assertTrue(retry())
        idle()
        assertEquals(setOf("ord-1"), state().retryingRows)
        assertFalse("进行中不重复发", retry())
        api.hold?.complete(Unit)
        idle()
        assertTrue(state().retryingRows.isEmpty())
        assertNull(state().items[0].estRebateFen)
        assertTrue(state().toast?.error == true)
        assertEquals(1, api.calls.count { it.operationId == "getOrder" })
    }

    @Test fun retryResultIsDroppedAfterTheConditionsChange() {
        open()
        api.hold = CompletableDeferred()
        retry()
        idle()
        controller.selectGroup("credited")
        idle()
        assertEquals("换条件时一并取消", 1, api.cancelled.count { it === api.calls.first { c -> c.operationId == "getOrder" }.ownership })
        api.hold?.complete(Unit)
        idle()
        assertNull("旧轮次的结果不写进新列表", state().items[0].estRebateFen)
        assertTrue(state().retryingRows.isEmpty())
    }

    /** 重取还没回来，下拉刷新先换了一份列表：这一笔仍缺金额时按钮要能再点，迟到的结果不写。 */
    @Test fun aRefreshThatLandsFirstFreesTheRetryButton() {
        open()
        api.hold = CompletableDeferred()
        retry()
        idle()
        controller.refresh()
        idle()
        assertTrue("新列表里可以再点", state().retryingRows.isEmpty())
        api.hold?.complete(Unit)
        idle()
        assertNull("旧请求的结果不写进新列表", state().items[0].estRebateFen)
        assertTrue(retry())
        idle()
        assertEquals(234L, state().items[0].estRebateFen)
    }

    /** 重取还没回来，详情页先给了这一笔的新结果：更早发出的重取不能盖回去。 */
    @Test fun theDetailPageResultIsNotOverwrittenByAnEarlierRetry() {
        open()
        api.hold = CompletableDeferred()
        retry()
        idle()
        val newer = row("ord-1", pay = 9900, rebate = 500, extra = DETAIL)
        controller.patch(OrderJson.detail(Json.parseToJsonElement(newer) as JsonObject)!!)
        assertTrue(state().retryingRows.isEmpty())
        api.hold?.complete(Unit)
        idle()
        assertEquals(500L, state().items[0].estRebateFen)
        assertEquals(9900L, state().items[0].payAmountFen)
        assertNull(state().toast)
    }

    @Test fun retryFromAnOldRenderOrAnotherSessionSendsNothing() {
        open()
        val round = state().round
        val identity = state().identity
        assertFalse("旧轮次", controller.retryAmounts("ord-1", round - 1, identity))
        assertFalse("不在列表里", controller.retryAmounts("ord-9", round, identity))
        session.epoch++
        controller.retryAmounts("ord-1", round, identity)
        idle()
        assertEquals("换号后不发详情请求", 0, api.calls.count { it.operationId == "getOrder" })
    }

    private companion object {
        const val DETAIL =
            ""","timeline":[],"reason_action":[],"expected_credit_period":null,"credit_overdue":false,"appeal_pending":false"""

        fun success(text: String): ApiResult = ApiResult.Success(Json.parseToJsonElement(text), "trace-000123", null)

        fun row(
            id: String,
            pay: Long? = null,
            rebate: Long? = null,
            extra: String = "",
        ) = """{"order_id":"$id","platform":"taobao","title":"样例商品","image_url":null,"pay_amount_fen":$pay,"quantity":1,""" +
            """"order_no":"3741234567890123456","display_status":"PAID","reason":null,"est_rebate_fen":$rebate,""" +
            """"paid_at":"2026-10-08T09:05:00+08:00","is_other_product":false$extra}"""
    }
}
