package com.couli.app.share

import com.couli.app.me.MeVisualEnv
import com.couli.app.me.MeVisualFixtures
import com.couli.app.share.PromotionFixture.Companion.orderRow
import com.couli.app.share.PromotionFixture.Companion.orders
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 首页取哪一笔订单：只用服务端「预估中」分组的第一条，失败不说成没有，换账号不带过去。 */
class HomeOrderFeedTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val env = MeVisualEnv()
    private val api = Api()
    private val feed = HomeOrderFeed(MeDeps(api, env, MeGates(scope, clock = { 0L }), clock = { 0L }, service = scope))
    private val order get() = feed.state.value.of(env.identity())

    @After fun close() = scope.cancel()

    private fun load(result: ApiResult) {
        api.next = { result }
        feed.load(env.identity())
    }

    @Test fun itAsksForOneEstimatedOrderOfTheMember() {
        load(MeVisualFixtures.ok(orders(orderRow("newest"), orderRow("older"))))
        val call = api.calls.single()
        assertEquals("listOrders", call.operationId)
        assertEquals("scope=self&status_group=estimating&limit=1", call.query)
        assertEquals(env.identity().account, call.expectedAccount)
        assertEquals("newest", (order as HomeOrder.Following).item.orderId)
    }

    @Test fun anEmptyGroupIsTheOnlyWayToSayThereIsNoOrder() {
        load(MeVisualFixtures.ok(orders()))
        assertEquals(HomeOrder.Empty, order)
    }

    @Test fun aFirstFailureShowsNothingAndALaterOneKeepsTheOrder() {
        load(MeVisualFixtures.failure())
        assertEquals(HomeOrder.Missing, order)
        load(MeVisualFixtures.ok(orders(orderRow("a"))))
        load(MeVisualFixtures.offline())
        assertEquals("a", (order as HomeOrder.Following).item.orderId)
        // 退款后离开这个分组：下次读取就不再显示
        load(MeVisualFixtures.ok(orders()))
        assertEquals(HomeOrder.Empty, order)
    }

    /** 有行但读不懂：不能说成「没有订单」。 */
    @Test fun anUnreadableRowIsNotAnEmptyList() {
        load(MeVisualFixtures.ok(orders("""{"platform":"taobao"}""")))
        assertEquals(HomeOrder.Missing, order)
    }

    @Test fun repeatedLoadsShareOneRequestAndLeavingDropsTheAnswer() {
        val answer = CompletableDeferred<ApiResult>()
        api.next = { answer.await() }
        repeat(2) { feed.load(env.identity()) }
        assertEquals(1, api.calls.size)
        feed.leave()
        answer.complete(MeVisualFixtures.ok(orders(orderRow())))
        assertEquals(HomeOrder.Loading, order)
        assertTrue(api.cancelled.single() === api.calls.single().ownership)
    }

    @Test fun aLateAnswerNeverReachesTheNextAccount() {
        val answer = CompletableDeferred<ApiResult>()
        api.next = { answer.await() }
        val first = env.identity()
        feed.load(first)
        env.identityFlow.value = first.copy(account = "me-visual-b", epoch = first.epoch + 1)
        feed.clear()
        answer.complete(MeVisualFixtures.ok(orders(orderRow())))
        assertEquals(HomeOrder.Loading, order)
        assertEquals("上一个账号的结果也清掉了", HomeOrder.Loading, feed.state.value.of(first))
    }

    @Test fun onlyAFullMemberSessionIsAsked() {
        env.scope = "deletion_only"
        load(MeVisualFixtures.ok(orders(orderRow())))
        assertTrue(api.calls.isEmpty())
        assertEquals(HomeOrder.Loading, order)
    }

    private class Api : PageApi {
        val calls = mutableListOf<ApiCall>()
        val cancelled = mutableListOf<CallOwnership>()
        var next: suspend () -> ApiResult = { MeVisualFixtures.offline() }

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            return next()
        }

        override fun cancelOwned(owner: CallOwnership) {
            cancelled += owner
        }

        override fun epochs(): CallEpochs = CallEpochs(0, 0)
    }
}
