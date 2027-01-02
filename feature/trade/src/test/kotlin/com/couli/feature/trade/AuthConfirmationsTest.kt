package com.couli.feature.trade

import com.couli.core.network.SessionIdentity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「正在确认授权结果」的账（08 BR-ID-17 细则「授权结果只以服务端响应为准」）：只算此刻登录的这个人、这一次登录的；限流一到，打开着的每一页一起置灰。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthConfirmationsTest {
    private var identity = member(loginEpoch = 1)

    private fun member(loginEpoch: Long) =
        SessionIdentity(known = true, account = "fixture-member-a", loginEpoch = loginEpoch, partition = null)

    private fun TestScope.confirmations() = AuthConfirmations(backgroundScope, { identity }, { testScheduler.currentTime })

    /** 没有谁来清：只凭登录世代不同就不算数。 */
    @Test
    fun a01_theSameAccountSignedInAgainDoesNotInheritTheConfirmation() =
        runTest {
            val c = confirmations()
            val ticket = c.begin("taobao")
            assertEquals("前提：在确认", setOf("taobao"), c.platforms)
            identity = member(loginEpoch = 2)
            assertEquals("重新登录后没有在确认的平台", emptySet<String>(), c.platforms)
            assertFalse("旧的那次结果不再使用", c.end(ticket))
        }

    /** 会话身份不变：只凭清理就不算数。 */
    @Test
    fun a02_clearingForgetsTheConfirmation() =
        runTest {
            val c = confirmations()
            val ticket = c.begin("taobao")
            c.clear()
            assertEquals("清理后没有在确认的平台", emptySet<String>(), c.platforms)
            assertFalse("旧的那次结果不再使用", c.end(ticket))
        }

    /** 取授权地址被限流：另一页没发过请求也一起置灰，到期一起恢复。 */
    @Test
    fun a03_aRateLimitHoldsEveryOpenPageUntilRetryAfterEnds() =
        runTest {
            val shared = confirmations()
            val api = FakeTradeApi()
            val below = page(api, shared)
            below.onBackground()
            val front = page(api, shared)
            front.authorize("taobao")
            runCurrent()
            api.fail(api.last(TradeOperations.GET_UNION_AUTH_URL), 42901, disableMillis = RETRY_AFTER)
            runCurrent()
            assertTrue("发起的那一页置灰", front.state.value.rateLimited)
            assertTrue("另一页也置灰", below.state.value.rateLimited)
            front.leave()
            below.onForeground()
            val sent = api.calls.size
            below.authorize("taobao")
            advanceTimeBy(RETRY_AFTER - 1)
            runCurrent()
            assertTrue("没到期仍置灰", below.state.value.rateLimited)
            assertEquals("没到期什么都不发", sent, api.calls.size)
            advanceTimeBy(1)
            runCurrent()
            assertFalse("到期恢复", below.state.value.rateLimited)
            below.authorize("taobao")
            runCurrent()
            assertEquals("到期后可以发起", sent + 1, api.calls.size)
        }

    private fun TestScope.page(
        api: FakeTradeApi,
        shared: AuthConfirmations,
    ): AuthManageController {
        val ports = FakePorts()
        val page =
            AuthManageController(
                api,
                TradeJumpExecutor(ports, FakeBaichuan(), { }, { 0L }, { TradeFixtures.NOW }),
                ports,
                FakeWebCode(),
                FakeBaichuan(),
                backgroundScope,
                clock = { testScheduler.currentTime },
                identity = { identity },
                confirmations = shared,
            )
        page.load()
        runCurrent()
        api.succeed(api.calls.last(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
        runCurrent()
        return page
    }

    private companion object {
        const val RETRY_AFTER = 60_000L
    }
}
