package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanSdkPort
import com.couli.core.tradejump.SdkBaichuanAdapter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// TB-APP-AUTH-AND D10-3917 / D10-3929 在授权管理页上的用例（真实 SdkBaichuanAdapter，只换掉 SDK 端口）：
// - am01：拉起请求到达时页面还没 onResume，窗口内回来 → 调起恰一次；am02：2000 ms 没回来 → 提示授权失败，再点仍走 sdk_token；
// - am03：第一轮等待期间进过后台（许可作废）再回来 → 不拉起、不提示失败、按钮复原，再点照常调起；am09：第一轮 show() 复核同样；
// - am04 / am10：等待期间离开页面（第一轮 / 第二轮）→ 之后 onResume 不拉起、不刷新；
// - am05–am07（D10-3935）：第二轮许可作废（等待中、show() 复核、页面还被盖着）→ Interrupted：按钮复原、回前台刷新本页；am08：第二轮超时同第一轮。
@OptIn(ExperimentalCoroutinesApi::class)
class AuthManageSdkResumeWaitTest {
    private val api = FakeTradeApi()
    private val web = FakeWebCode()
    private val port = Port()
    private var front: Any? = "front"
    private var keySeq = 0

    private class Port : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
        val successes = mutableListOf<(String, String?) -> Unit>()
        val heldLogouts = mutableListOf<(Boolean) -> Unit>()
        var holdLogout = false
        var shows = 0

        override fun init(
            onSuccess: () -> Unit,
            onFailure: (code: Int, msg: String?) -> Unit,
        ) {
            inits += onSuccess
        }

        override fun showAuth(
            activity: Any,
            appKey: String,
            onSuccess: (token: String, expire: String?) -> Unit,
            onError: (code: Int, msg: String?) -> Unit,
        ) {
            shows += 1
            successes += onSuccess
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) {
            if (holdLogout) heldLogouts += onDone else onDone(true)
        }
    }

    private lateinit var adapter: SdkBaichuanAdapter

    private fun TestScope.page(): AuthManageController {
        adapter =
            SdkBaichuanAdapter(port, activity = { front }, currentUserId = { "u-1001" }, main = StandardTestDispatcher(testScheduler))
        adapter.initialize()
        port.inits.single()()
        runCurrent()
        val executor = TradeJumpExecutor(FakePorts(), adapter, { }, { 0L }, { TradeFixtures.NOW })
        val c = AuthManageController(api, executor, FakePorts(), web, adapter, backgroundScope, { "bind-key-${++keySeq}" }, { 0L })
        c.load()
        runCurrent()
        api.succeed(api.calls.last(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
        runCurrent()
        return c
    }

    private fun TestScope.tap(c: AuthManageController) {
        c.authorize("taobao")
        runCurrent()
        api.succeed(
            api.last(TradeOperations.GET_UNION_AUTH_URL),
            """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["sdk_token","web_code"],""" +
                """"sdk_app_key":"fixture-sdk-app-key"}""",
        )
        runCurrent()
    }

    private fun TestScope.resume() {
        front = "front"
        adapter.onActivityResumed()
        runCurrent()
    }

    private fun lists() = api.calls.count { it.call.operationId == TradeOperations.LIST_UNION_BINDINGS }

    private fun refreshAuthUrl() {
        api.succeed(
            api.last(TradeOperations.GET_UNION_AUTH_URL),
            """{"auth_url":"https://oauth.example.test/a","state":"st_02","auth_methods":["sdk_token","web_code"],""" +
                """"sdk_app_key":"fixture-sdk-app-key-2"}""",
        )
    }

    /** 第一轮拿到令牌、bindings 30104、刷新授权上下文；[beforeRefresh] 在第二轮到达之前做。 */
    private fun TestScope.toSecondRound(
        c: AuthManageController,
        beforeRefresh: () -> Unit,
    ) {
        tap(c)
        port.successes.single()("fixture-first-token", "3600")
        runCurrent()
        beforeRefresh()
        runCurrent()
        api.fail(api.last(TradeOperations.BIND_UNION), 30104)
        runCurrent()
        refreshAuthUrl()
        runCurrent()
        assertEquals("第二轮还没拉起", 1, port.shows)
        assertEquals("taobao", c.state.value.busyPlatform)
    }

    private fun assertInterrupted(
        c: AuthManageController,
        before: Int,
    ) {
        assertEquals("不再自动拉起", 1, port.shows)
        assertNull("按钮复原", c.state.value.busyPlatform)
        assertNull("不提示授权失败", c.state.value.toast)
        assertEquals("回前台刷新本页一次（向服务端复查）", before + 1, lists())
    }

    @Test
    fun am05_theSecondRoundWaitingWithARevokedPermitIsInterruptedAndReloads() =
        runTest {
            val c = page()
            toSecondRound(c) { front = null }
            val before = lists()
            c.onBackground()
            c.onForeground()
            runCurrent()
            resume()
            assertInterrupted(c, before)
        }

    @Test
    fun am06_theSecondRoundsLogoutWithARevokedPermitIsInterruptedAndReloads() =
        runTest {
            val c = page()
            toSecondRound(c) {
                port.holdLogout = true
                adapter.onSessionReset()
            }
            val before = lists()
            c.onBackground()
            c.onForeground()
            runCurrent()
            port.heldLogouts.last()(true)
            runCurrent()
            assertInterrupted(c, before)
        }

    @Test
    fun am07_interruptedWhileCoveredReloadsOnlyAfterThePageComesBack() =
        runTest {
            val c = page()
            toSecondRound(c) { front = null }
            val before = lists()
            c.onBackground()
            resume()
            assertNull(c.state.value.busyPlatform)
            assertEquals("还没回前台：不刷新", before, lists())
            c.onForeground()
            runCurrent()
            assertInterrupted(c, before)
        }

    @Test
    fun am08_theSecondRoundWithoutAResumeInTimeIsAnAuthFailure() =
        runTest {
            val c = page()
            toSecondRound(c) { front = null }
            val before = lists()
            c.onBackground()
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            runCurrent()
            assertNull(c.state.value.busyPlatform)
            c.onForeground()
            runCurrent()
            val toast = c.state.value.toast
            assertEquals("满 2000 ms：两轮一样按授权失败，回来提示", AuthManageController.AUTH_FAILED_KEY, toast?.key)
            assertEquals("超时不是 Interrupted：不刷新", before, lists())
        }

    @Test
    fun am09_theFirstRoundsLogoutWithARevokedPermitRestoresTheButtonWithoutReloading() =
        runTest {
            val c = page()
            port.holdLogout = true
            tap(c)
            val before = lists()
            c.onBackground()
            c.onForeground()
            port.heldLogouts.single()(true)
            runCurrent()
            assertEquals("第一轮：不拉起", 0, port.shows)
            assertNull("按钮复原", c.state.value.busyPlatform)
            assertNull("不提示授权失败", c.state.value.toast)
            assertEquals("第一轮不刷新", before, lists())
        }

    @Test
    fun am10_leavingThePageWhileTheSecondRoundWaitsNeitherLaunchesNorReloads() =
        runTest {
            val c = page()
            toSecondRound(c) { front = null }
            val before = lists()
            c.leave()
            resume()
            assertEquals("不拉起", 1, port.shows)
            assertEquals("页面已离开：不刷新", before, lists())
            assertNull("不提示", c.state.value.toast)
        }

    @Test
    fun am01_aResumeInTimeLaunchesExactlyOnce() =
        runTest {
            val c = page()
            front = null
            tap(c)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS - 1)
            runCurrent()
            assertEquals("还没 onResume：不拉起", 0, port.shows)
            resume()
            adapter.onActivityResumed()
            runCurrent()
            assertEquals("恰一次", 1, port.shows)
            assertEquals("taobao", c.state.value.busyPlatform)
        }

    @Test
    fun am02_noResumeInTimeIsAnAuthFailureAndTheNextTapStillUsesSdkToken() =
        runTest {
            val c = page()
            front = null
            tap(c)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            runCurrent()
            assertEquals(
                AuthManageController.AUTH_FAILED_KEY,
                c.state.value.toast
                    ?.key,
            )
            assertNull(c.state.value.busyPlatform)
            resume()
            assertEquals("超时之后的 onResume 不拉起", 0, port.shows)
            tap(c)
            assertEquals(1, port.shows)
            assertTrue("没有改走 web_code", web.urls.isEmpty())
        }

    @Test
    fun am03_aRevokedPermitRestoresTheButtonWithoutAFailureAndTheNextTapLaunches() =
        runTest {
            val c = page()
            front = null
            tap(c)
            val before = lists()
            c.onBackground()
            c.onForeground()
            resume()
            assertEquals("许可已撤销：不拉起", 0, port.shows)
            assertNull("按钮复原", c.state.value.busyPlatform)
            assertNull("不提示授权失败", c.state.value.toast)
            assertEquals("第一轮不刷新", before, lists())
            tap(c)
            assertEquals("再点照常走 sdk_token 调起", 1, port.shows)
            assertTrue("没有改走 web_code", web.urls.isEmpty())
        }

    @Test
    fun am04_leavingThePageWhileWaitingLaunchesNothing() =
        runTest {
            val c = page()
            front = null
            tap(c)
            c.leave()
            resume()
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS * 2)
            adapter.onActivityResumed()
            runCurrent()
            assertEquals(0, port.shows)
        }
}
