package com.couli.feature.orders

import android.app.Application
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.core.orders.OrderJson
import com.couli.core.orders.OrderRateGate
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

/** 进入订单 Tab、回到前台的静默更新：第一页换成新的，条件、翻过的页和轮次不动；失败、限流、来回切换都不打扰用户。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class OrderListQuietRefreshTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val session = Session()
    private val api = Api()
    private var now = 1_000_000L
    private val gate = OrderRateGate(scope) { now }
    private val controller = OrderListController(api, session, null, scope, { now }, gate)

    @After fun tearDown() = scope.cancel()

    private class Session : OrderEnv {
        var user = "user-a"
        var epoch = 1L
        var updates = 0

        override fun loggedIn() = true

        override fun sessionEpoch() = epoch

        override fun account() = user

        override fun helpLinks(): JsonObject? = null

        override fun copy(text: String) = true

        override fun open(
            route: String,
            params: JsonObject,
        ) = Unit

        override fun forceUpdate() {
            updates += 1
        }
    }

    /** 服务端的订单，新的在前；每页 [PAGE] 笔，游标是下一笔的单号。 */
    private class Api : PageApi {
        var orders = ids(1..5)
        var status = "PAID"
        val calls = mutableListOf<ApiCall>()
        val cancelled = mutableListOf<CallOwnership>()
        var hold: CompletableDeferred<Unit>? = null
        var failure: ApiResult? = null

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            return if (call.operationId ==
                "listOrders"
            ) {
                list(call)
            } else {
                success(row(call.pathParams.getValue("order_id"), "CREDITED", DETAIL))
            }
        }

        private suspend fun list(call: ApiCall): ApiResult {
            val snapshot = orders
            val state = status
            hold?.await()
            failure?.let { return it }
            val from =
                call.query
                    ?.substringAfter("cursor=", "")
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(snapshot::indexOf) ?: 0
            val page = snapshot.drop(from).take(PAGE)
            val next = snapshot.getOrNull(from + PAGE)?.let { "\"$it\"" }
            return success(
                """{"items":[${page.joinToString(",") { row(it, state) }}],"next_cursor":$next,"earliest_visible_date":null}""",
            )
        }

        override fun cancelOwned(owner: CallOwnership) {
            cancelled += owner
        }

        override fun epochs() = CallEpochs(0, 0)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun state() = controller.state.value

    private fun shown() = state().items.map { it.orderId }

    private fun lists() = api.calls.count { it.operationId == "listOrders" }

    private fun open(pages: Int = 1) {
        controller.open(null)
        idle()
        repeat(pages - 1) {
            assertTrue(controller.loadMore())
            idle()
        }
        assertEquals(ids(1..(pages * PAGE).coerceAtMost(api.orders.size)), shown())
        now += LATER
    }

    private fun refresh(): Boolean = controller.refreshQuietly().also { idle() }

    @Test fun theFirstPageIsReplacedWithoutANewRoundOrSkeleton() {
        open()
        val before = state()
        api.orders = listOf("new") + api.orders
        api.status = "CREDITED"
        api.hold = CompletableDeferred()
        assertTrue(refresh())
        assertEquals("等的时候页面不变", before, state())
        api.hold?.complete(Unit)
        idle()
        assertEquals(listOf("new", "o1"), shown().take(2))
        assertEquals("CREDITED", state().items[1].displayStatusRaw)
        assertEquals("轮次不变，页面不滚回顶部", before.round, state().round)
        assertEquals(before.conditions, state().conditions)
        assertFalse(state().refreshing)
        assertNull(state().toast)
    }

    @Test fun conditionsAreSentAsTheyAre() {
        open()
        controller.selectGroup("credited")
        controller.submitQuery("牛奶")
        idle()
        now += LATER
        val before = state()
        assertTrue(refresh())
        assertEquals("scope=self&status_group=credited&q=%E7%89%9B%E5%A5%B6", api.calls.last().query)
        assertEquals(before.conditions, state().conditions)
        assertEquals(before.round, state().round)
    }

    @Test fun loadedPagesStayWithoutDuplicatesAndPagingGoesOn() {
        open(pages = 2)
        api.orders = listOf("new") + api.orders
        refresh()
        assertEquals(listOf("new", "o1", "o2", "o3", "o4"), shown())
        assertTrue("还能接着往后翻", controller.loadMore())
        idle()
        assertEquals(listOf("new", "o1", "o2", "o3", "o4", "o5"), shown())
        assertTrue(state().endReached)
    }

    @Test fun anOrderThatLeftTheFirstPageDisappears() {
        open(pages = 2)
        api.orders = api.orders - "o1"
        refresh()
        assertEquals(listOf("o2", "o3", "o4"), shown())
    }

    /** 离开太久，新订单超过一页：接不上旧列表，只留新的第一页，不留下中间的空档。 */
    @Test fun aGapOfMoreThanOnePageStartsOverFromTheNewFirstPage() {
        open(pages = 2)
        api.orders = listOf("n1", "n2", "n3") + api.orders
        refresh()
        assertEquals(listOf("n1", "n2"), shown())
        controller.loadMore()
        idle()
        assertEquals(listOf("n1", "n2", "n3", "o1"), shown())
    }

    @Test fun anEmptyListFillsInAndAFullListCanBecomeEmpty() {
        api.orders = emptyList()
        controller.open(null)
        idle()
        assertEquals(OrderListPhase.EMPTY, state().phase)
        now += LATER
        api.orders = ids(1..1)
        refresh()
        assertEquals(OrderListPhase.CONTENT, state().phase)
        now += LATER
        api.orders = emptyList()
        refresh()
        assertEquals(OrderListPhase.EMPTY, state().phase)
    }

    @Test fun openingAndQuickSwitchingSendOneRequest() {
        assertFalse("还没打开", refresh())
        controller.open(null)
        assertFalse("第一次还在取", controller.refreshQuietly())
        idle()
        assertFalse("刚取完", refresh())
        assertEquals(1, lists())
        now += LATER
        api.hold = CompletableDeferred()
        assertTrue(refresh())
        now += LATER
        assertFalse("上一次还没回来", refresh())
        api.hold?.complete(Unit)
        idle()
        assertEquals(2, lists())
    }

    @Test fun aManualRefreshCountsTowardsTheInterval() {
        open()
        controller.refresh()
        idle()
        assertFalse(refresh())
        assertEquals(2, lists())
    }

    @Test fun failuresKeepTheOldListSilently() {
        open(pages = 2)
        val before = state()
        listOf(
            ApiResult.TransportFailure("disconnect", null, null, false),
            failure(50_001),
            ApiResult.Success(Json.parseToJsonElement("[]"), "trace-000123", null),
        ).forEach {
            api.failure = it
            assertTrue(refresh())
            assertEquals(before, state())
            now += LATER
        }
        api.failure = null
        assertTrue("失败之后游标还在", controller.loadMore())
    }

    @Test fun rateLimitStopsFurtherRequestsWithoutAPrompt() {
        open()
        api.failure = failure(42_901)
        refresh()
        api.failure = null
        assertEquals(ids(1..PAGE), shown())
        assertNull(state().toast)
        assertNull(state().error)
        assertTrue(gate.active)
        now += LATER
        assertFalse("限流期内不请求", refresh())
        assertEquals(2, lists())
    }

    @Test fun anyUserQueryTakesOverTheQuietOne() {
        open()
        val held = CompletableDeferred<Unit>()
        api.hold = held
        refresh()
        val quiet = api.calls.last().ownership
        api.hold = null
        api.orders = ids(1..1)
        controller.selectGroup("credited")
        idle()
        assertTrue("在途的静默更新一并取消", api.cancelled.any { it === quiet })
        held.complete(Unit)
        idle()
        assertEquals("迟到的结果不盖掉新条件的列表", listOf("o1"), shown())
    }

    @Test fun pagingDuringAQuietRefreshIsNotInterrupted() {
        open()
        val held = CompletableDeferred<Unit>()
        api.orders = listOf("new") + api.orders
        api.hold = held
        refresh()
        api.hold = null
        assertTrue(controller.loadMore())
        idle()
        assertEquals(ids(1..4), shown())
        held.complete(Unit)
        idle()
        assertEquals(listOf("new", "o1", "o2", "o3", "o4"), shown())
    }

    @Test fun aNewerDetailResultIsNotOverwritten() {
        open()
        val held = CompletableDeferred<Unit>()
        api.hold = held
        refresh()
        controller.patch(OrderJson.detail(Json.parseToJsonElement(row("o1", "CREDITED", DETAIL)) as JsonObject)!!)
        held.complete(Unit)
        idle()
        assertEquals("CREDITED", state().items[0].displayStatusRaw)
        assertEquals("PAID", state().items[1].displayStatusRaw)
    }

    /** 列表只有一页：单独重取先回来，更早发出的静默更新后到，重取的那一行留着，其余照新的第一页。 */
    @Test fun aRetriedRowIsNotOverwrittenWhenTheWholeListIsOnePage() {
        api.orders = ids(1..2)
        open()
        val held = CompletableDeferred<Unit>()
        api.status = "REBATE_PENDING"
        api.hold = held
        refresh()
        assertTrue(controller.retryAmounts("o1", state().round, state().identity))
        idle()
        val retried = state().items[0]
        assertEquals("前提：这一笔已经补回", "CREDITED", retried.displayStatusRaw)
        held.complete(Unit)
        idle()
        assertEquals(retried, state().items[0])
        assertEquals("REBATE_PENDING", state().items[1].displayStatusRaw)
        assertTrue(state().endReached)
        now += LATER
        api.hold = null
        refresh()
        assertEquals("下一次更新照常换成新的", "REBATE_PENDING", state().items[0].displayStatusRaw)
    }

    @Test fun aChangedSessionOrALeftPageSendsNothingAndDropsTheAnswer() {
        open()
        session.epoch += 1
        session.user = "user-b"
        assertFalse("身份已换，等会话通知处理", refresh())
        session.epoch -= 1
        session.user = "user-a"
        api.hold = CompletableDeferred()
        api.orders = ids(3..4)
        refresh()
        session.epoch += 1
        api.hold?.complete(Unit)
        idle()
        assertEquals("换号后的结果不显示", ids(1..PAGE), shown())
        controller.leave()
        now += LATER
        assertFalse(refresh())
    }

    private companion object {
        const val PAGE = 2
        const val LATER = 60_000L
        const val LIMIT_MS = 600_000L
        const val DETAIL =
            ""","timeline":[],"reason_action":[],"expected_credit_period":null,"credit_overdue":false,"appeal_pending":false"""

        fun ids(range: IntRange) = range.map { "o$it" }

        fun success(text: String): ApiResult = ApiResult.Success(Json.parseToJsonElement(text), "trace-000123", null)

        fun failure(code: Int): ApiResult {
            val limited = code == 42_901
            val kind = if (limited) ErrorEffectKind.DISABLE_BUTTON else ErrorEffectKind.GENERIC_ERROR
            val effect = ErrorEffect(code, kind, ReplayMode.NONE, false, disableMillis = if (limited) LIMIT_MS else null)
            return ApiResult.Failure(code, "", JsonObject(emptyMap()), "trace-000123", effect, null)
        }

        fun row(
            id: String,
            status: String,
            extra: String = "",
        ) = """{"order_id":"$id","platform":"taobao","title":"样例商品","image_url":null,"pay_amount_fen":100,"quantity":1,""" +
            """"order_no":"3741234567890123456","display_status":"$status","reason":null,"est_rebate_fen":10,""" +
            """"paid_at":"2026-10-08T09:05:00+08:00","is_other_product":false$extra}"""
    }
}
