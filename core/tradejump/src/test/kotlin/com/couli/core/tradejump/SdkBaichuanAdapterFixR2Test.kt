package com.couli.core.tradejump

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 评审 r2（N1 / N3）在适配层上的用例（SdkBaichuanAdapterTest 离 detekt 类大小上限太近，另开本类）。换人先 logout 由本类的端口
 * 扣住回调，好在 logout 期间改前台 Activity、撤回同意、送来晚到的「浮层已消失」：
 * - n1_01（也是 N3 的「show 时没 Activity」）：logout 期间凑狸进了后台（AuthActivityHolder.current 给 null），logout 成功回来不调起浮层，
 *   等 onResume 2 秒没等到（D10-3917）按 NotLaunched 结束（不是 Failed，不排除 sdk_token），单飞放开，回到前台同页再点照常调起；
 * - n3_02：logout 成功的回报已排进主线程、撤回同意随后才到：show 时已不就绪，同样 NotLaunched、不调起；
 * - n3_03：logout 阶段（还没调起浮层）收到上一次中转页晚到的「浮层已消失」，不计时；调起之后照常；
 * - n1_02：绑定层看门狗（中转页没建起来）按 CODE_NOT_LAUNCHED 交回：NotLaunched，单飞放开。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SdkBaichuanAdapterFixR2Test {
    private class HoldingPort : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
        val heldLogouts = mutableListOf<(Boolean) -> Unit>()
        val notLaunched = mutableListOf<() -> Unit>()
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
            notLaunched += { onError(BaichuanSdkPort.CODE_NOT_LAUNCHED, null) }
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) {
            heldLogouts += onDone
        }
    }

    private val port = HoldingPort()
    private val front = Any()
    private var activity: Any? = front

    private fun TestScope.ready(): SdkBaichuanAdapter {
        val a =
            SdkBaichuanAdapter(
                port = port,
                activity = { activity },
                currentUserId = { "u-1001" },
                main = StandardTestDispatcher(testScheduler),
                nowMillis = { testScheduler.currentTime },
            )
        a.initialize()
        port.inits.last()()
        runCurrent()
        assertTrue(a.ready)
        return a
    }

    private fun TestScope.start(a: SdkBaichuanAdapter): Deferred<BaichuanAuthResult> {
        val job = backgroundScope.async { a.authorize(APP_KEY) }
        runCurrent()
        return job
    }

    /** 放行最近一次扣住的 logout（成功），并跑完主线程上的投递。 */
    private fun TestScope.logoutReturns() {
        port.heldLogouts.last()(true)
        runCurrent()
    }

    private fun Deferred<BaichuanAuthResult>.assertResult(
        expected: BaichuanAuthResult,
        message: String,
    ) {
        assertTrue("$message：授权应已结束", isCompleted)
        assertEquals(message, expected, getCompleted())
    }

    @Test
    fun n1_01_theAppWentToTheBackgroundDuringTheLogoutSoNothingIsLaunched() =
        runTest {
            val a = ready()
            val running = start(a)
            assertEquals("本进程第一次授权：先 logout", 1, port.heldLogouts.size)
            // 用户按 Home / 锁屏：MainActivity 不到 RESUMED，AuthActivityHolder.current 给 null
            activity = null
            logoutReturns()
            assertFalse("一次性等 onResume（D10-3917），还没到 2 秒", running.isCompleted)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            runCurrent()
            running.assertResult(BaichuanAuthResult.NotLaunched, "logout 回来时宿主不在前台：本端没调起（不是 Failed）")
            assertEquals("没有调起浮层（不拉起中转页）", 0, port.shows)
            activity = front
            val again = start(a)
            assertFalse("单飞已放开：同页再点照常进行（不是 busy）", again.isCompleted)
            logoutReturns()
            assertEquals("这一次照常调起", 1, port.shows)
        }

    @Test
    fun n3_02_aWithdrawalLandingRightAfterTheLogoutIsNotLaunchedAndNothingIsLaunched() =
        runTest {
            val a = ready()
            val running = start(a)
            // logout 成功的回报先排进主线程，撤回同意随后才到（它收在途的那一步排在后面）：show 时已不就绪
            port.heldLogouts.single()(true)
            a.onConsentWithdrawn()
            runCurrent()
            running.assertResult(BaichuanAuthResult.NotLaunched, "show 那道拒绝（已撤回同意，不就绪）")
            assertEquals("撤回之后不调起浮层", 0, port.shows)
        }

    @Test
    fun n3_03_aLateOverlayGoneDuringTheLogoutDoesNotStartTheCountdown() =
        runTest {
            val a = ready()
            val running = start(a)
            // 上一次授权的中转页 onDestroy 晚到，落在这一次的 logout 阶段
            a.onOverlayGone()
            advanceTimeBy(1_000L)
            logoutReturns()
            assertEquals(1, port.shows)
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 2)
            runCurrent()
            assertFalse("浮层还在（中转页没结束）：没有在计时", running.isCompleted)
            a.onActivityPaused()
            a.onActivityResumed()
            a.onOverlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS - 1)
            runCurrent()
            assertFalse(running.isCompleted)
            advanceTimeBy(1)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "这一次的中转页结束后静默满 T 才判取消")
        }

    @Test
    fun n1_02_aWatchdogNotLaunchedFromTheBindingFreesTheSingleFlight() =
        runTest {
            val a = ready()
            val running = start(a)
            logoutReturns()
            assertEquals(1, port.shows)
            start(a).assertResult(BaichuanAuthResult.NotLaunched, "等中转页期间同页再点：单飞忙碌")
            port.notLaunched.single()()
            runCurrent()
            running.assertResult(BaichuanAuthResult.NotLaunched, "中转页没建起来，绑定层看门狗放弃")
            val again = start(a)
            assertFalse(again.isCompleted)
            assertEquals("单飞已放开：同一用户直接调起", 2, port.shows)
        }

    private companion object {
        const val APP_KEY = "fixture-sdk-app-key"
    }
}
