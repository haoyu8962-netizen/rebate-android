package com.couli.core.tradejump

import kotlin.coroutines.EmptyCoroutineContext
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 评审 r3（D10-3946）在适配层上的用例：
 * - r33_01–r33_02（R3-3）：logout 成功回来要停掉它的 10 秒定时器（之后等 onResume 的 2 秒不被它提前结束）；logout 回来时在后台、许可已作废，
 *   仍等满 2000 ms 才 NotLaunched；
 * - r34_01–r34_06（R3-4）：同一次 logout 只认第一个结果（等待窗里的第二次成功、排在 onResume 前面的第二次成功、先同步回调再抛异常；退出登录、
 *   撤回同意同样）；
 * - r32_01–r32_02（R3-2 的 core 侧）：port 报 logout 失败（回 false、抛异常）→ 不拉起、NotLaunched，下一次仍先 logout；
 * - z3_01–z3_02（Z3）：onResume 已排队、协程随后才取消：不拉起；z3_03–z3_04：协程取消收掉这一次（logout 回来不拉起、不留晚到令牌的去向）；
 * - z1_01–z1_05（Z1）：绑定层按 CODE_NOT_PERMITTED 交回是 NotPermitted、单飞放开、重复交回与晚到的「浮层已消失」都不影响下一次；
 *   发起页的许可原样交给端口，弹之前问到的是此刻的值，没带按允许。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SdkBaichuanAdapterFixR3Test {
    private class Port : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
        val events = mutableListOf<String>()
        val heldLogouts = mutableListOf<(Boolean) -> Unit>()
        val permits = mutableListOf<() -> Boolean>()
        val errors = mutableListOf<(Int, String?) -> Unit>()
        val successes = mutableListOf<(String, String?) -> Unit>()

        /** 非 null 时代替「扣住回调」。 */
        var onLogout: (((Boolean) -> Unit) -> Unit)? = null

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
        ): Unit = error("适配层要带许可调起（D10-3946 Z1）")

        override fun showAuth(
            activity: Any,
            appKey: String,
            permitted: () -> Boolean,
            onSuccess: (token: String, expire: String?) -> Unit,
            onError: (code: Int, msg: String?) -> Unit,
        ) {
            events += "showAuth"
            permits += permitted
            successes += onSuccess
            errors += onError
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) {
            events += "logout"
            onLogout?.invoke(onDone) ?: run { heldLogouts += onDone }
        }

        fun shows() = events.count { it == "showAuth" }
    }

    private val port = Port()
    private val front = Any()
    private var activity: Any? = front
    private val lines = mutableListOf<String>()

    private fun TestScope.ready(): SdkBaichuanAdapter {
        val a =
            SdkBaichuanAdapter(
                port = port,
                activity = { activity },
                currentUserId = { "u-1001" },
                main = StandardTestDispatcher(testScheduler),
                diagnostics = { lines += it },
                nowMillis = { testScheduler.currentTime },
            )
        a.initialize()
        port.inits.last()()
        runCurrent()
        assertTrue(a.ready)
        return a
    }

    private fun TestScope.start(
        a: SdkBaichuanAdapter,
        permit: (() -> Boolean)? = null,
    ): Deferred<BaichuanAuthResult> {
        val job = backgroundScope.async(permit?.let { BaichuanLaunchPermit(it) } ?: EmptyCoroutineContext) { a.authorize(APP_KEY) }
        runCurrent()
        return job
    }

    /** 已调起浮层（中转页盖上，凑狸页面 onPause）。 */
    private fun TestScope.shown(
        a: SdkBaichuanAdapter,
        permit: (() -> Boolean)? = null,
    ): Deferred<BaichuanAuthResult> {
        port.onLogout = { it(true) }
        val running = start(a, permit)
        assertEquals(1, port.shows())
        a.onActivityPaused()
        return running
    }

    private fun TestScope.resume(a: SdkBaichuanAdapter) {
        activity = front
        a.onActivityResumed()
        runCurrent()
    }

    private fun TestScope.pass(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun Deferred<BaichuanAuthResult>.assertResult(
        expected: BaichuanAuthResult,
        message: String,
    ) {
        assertTrue("$message：授权应已结束", isCompleted)
        assertEquals(message, expected, getCompleted())
    }

    // ---------------------------------------------------------------- R3-3

    @Test
    fun r33_01_aSuccessfulLogoutStopsItsOwnTimerSoTheResumeWaitGetsItsFullTwoSeconds() =
        runTest {
            val a = ready()
            val running = start(a)
            pass(SdkBaichuanAdapter.LOGOUT_TIMEOUT_MILLIS - 1_000L)
            activity = null
            port.heldLogouts.single()(true)
            runCurrent()
            pass(1_500L)
            assertFalse("logout 第 9.0 秒成功、开始等 2 秒：10.5 秒时仍在等（logout 的 10 秒定时器已停）", running.isCompleted)
            resume(a)
            assertEquals("窗口内回来：照常调起，恰一次", listOf("logout", "showAuth"), port.events)
            pass(SdkBaichuanAdapter.LOGOUT_TIMEOUT_MILLIS)
            assertFalse("等 SDK 结果", running.isCompleted)
        }

    @Test
    fun r33_02_aLogoutReturningInTheBackgroundWithARevokedPermitStillWaitsTheFullTwoSeconds() =
        runTest {
            val a = ready()
            var allowed = true
            val running = start(a) { allowed }
            // logout 期间按 Home：许可作废，logout 回来时仍在后台
            allowed = false
            activity = null
            port.heldLogouts.single()(true)
            runCurrent()
            assertFalse("没有 RESUMED 一律先等（D10-3929 ③(1)），不因许可作废立刻结束", running.isCompleted)
            pass(SdkBaichuanAdapter.RESUME_WAIT_MILLIS - 1)
            assertFalse(running.isCompleted)
            pass(1)
            running.assertResult(BaichuanAuthResult.NotLaunched, "满 2000 ms 没回来")
            assertEquals(0, port.shows())
        }

    // ---------------------------------------------------------------- R3-4

    @Test
    fun r34_01_aSecondSuccessfulLogoutCallbackDuringTheResumeWaitDoesNotEndIt() =
        runTest {
            val a = ready()
            val running = start(a)
            activity = null
            val done = port.heldLogouts.single()
            done(true)
            pass(500L)
            done(true)
            pass(500L)
            assertFalse("同一次 logout 的第二次成功：不提前结束等待", running.isCompleted)
            pass(999L)
            resume(a)
            assertEquals("第 1999 ms 回来照常调起", listOf("logout", "showAuth"), port.events)
        }

    @Test
    fun r34_02_aSecondSuccessfulLogoutCallbackQueuedBeforeTheResumeShowsOnlyOnce() =
        runTest {
            val a = ready()
            val running = start(a)
            activity = null
            val done = port.heldLogouts.single()
            done(true)
            runCurrent()
            // 第二次成功先排进主线程，onResume 紧接着到
            activity = front
            done(true)
            a.onActivityResumed()
            runCurrent()
            assertEquals("只 showAuth 一次", listOf("logout", "showAuth"), port.events)
            assertFalse(running.isCompleted)
            port.successes.single()("tok-1", "7200")
            runCurrent()
            assertTrue(running.getCompleted() is BaichuanAuthResult.Token)
        }

    @Test
    fun r34_03_aLogoutThatCallsBackAndThenThrowsCountsOnce() =
        runTest {
            val a = ready()
            port.onLogout = { done ->
                activity = null
                done(true)
                error("fixture: logout threw after its callback")
            }
            val running = start(a)
            assertFalse("已同步回过成功：抛的异常不再算一次失败，照常等 onResume", running.isCompleted)
            pass(SdkBaichuanAdapter.RESUME_WAIT_MILLIS - 1)
            assertFalse(running.isCompleted)
            resume(a)
            assertEquals(listOf("logout", "showAuth"), port.events)
        }

    @Test
    fun r34_04_aSessionResetCountsItsLogoutOnce() =
        runTest {
            val a = ready()
            shown(a)
            port.onLogout = null
            a.onSessionReset()
            runCurrent()
            port.heldLogouts.single()(true)
            port.heldLogouts.single()(false)
            runCurrent()
            assertEquals("退出登录：SDK 重复回调只认第一次", listOf("session reset logout ok logout_ms=0"), outcomes("session reset logout "))
            lines.clear()
            port.onLogout = { done ->
                done(false)
                error("fixture: logout threw after its callback")
            }
            a.onSessionReset()
            runCurrent()
            assertEquals("先回调再抛：也只算一次", listOf("session reset logout failed logout_ms=0"), outcomes("session reset logout "))
        }

    @Test
    fun r34_05_aWithdrawalCountsItsLogoutOnce() =
        runTest {
            val a = ready()
            shown(a)
            port.onLogout = { done ->
                done(true)
                done(false)
                error("fixture: logout threw after its callbacks")
            }
            a.onConsentWithdrawn()
            runCurrent()
            assertEquals("撤回同意：只认第一次", listOf("withdrawal logout ok logout_ms=0"), outcomes("withdrawal logout "))
        }

    /** 评审 r4 R4-5：「只认第一个结果」是每次 logout 各自一份，不是适配层共用一份。 */
    @Test
    fun r34_06_aLateCallbackOfTheTimedOutLogoutDoesNotUseUpTheNextOnesResult() =
        runTest {
            val a = ready()
            val first = start(a)
            pass(SdkBaichuanAdapter.LOGOUT_TIMEOUT_MILLIS)
            first.assertResult(BaichuanAuthResult.NotLaunched, "第一次 logout 超时")
            val second = start(a)
            assertEquals("再点：第二次 logout 已发出", listOf("logout", "logout"), port.events)
            port.heldLogouts.first()(true)
            runCurrent()
            assertEquals("第一次的晚到回调：不拉起", 0, port.shows())
            assertFalse("也不结束第二次", second.isCompleted)
            port.heldLogouts.last()(true)
            runCurrent()
            assertEquals("第二次自己的成功照常算数：showAuth 恰一次", listOf("logout", "logout", "showAuth"), port.events)
            assertFalse("等 SDK 结果", second.isCompleted)
        }

    private fun outcomes(prefix: String) = lines.filter { it.startsWith(prefix) }

    // ---------------------------------------------------------------- R3-2（logout 失败分支的去向，core 侧）

    @Test
    fun r32_01_aFailedLogoutLaunchesNothingAndTheNextAuthorizationStillLogsOutFirst() =
        runTest {
            val a = ready()
            val first = start(a)
            port.heldLogouts.single()(false)
            runCurrent()
            first.assertResult(BaichuanAuthResult.NotLaunched, "logout 失败：浮层里可能是上一个人的淘宝登录态，不拉起")
            assertEquals(listOf("logout"), port.events)
            val second = start(a)
            assertEquals("失败不算 logout 过：下一次仍先 logout", listOf("logout", "logout"), port.events)
            assertFalse(second.isCompleted)
            port.heldLogouts.last()(true)
            runCurrent()
            assertEquals("这一次成功了才拉起", listOf("logout", "logout", "showAuth"), port.events)
        }

    @Test
    fun r32_02_aThrowingLogoutLaunchesNothingAndTheNextAuthorizationStillLogsOutFirst() =
        runTest {
            val a = ready()
            port.onLogout = { error("fixture: logout threw") }
            start(a).assertResult(BaichuanAuthResult.NotLaunched, "logout 抛异常按失败")
            assertEquals(listOf("logout"), port.events)
            port.onLogout = null
            val second = start(a)
            assertEquals("下一次仍先 logout", listOf("logout", "logout"), port.events)
            assertFalse(second.isCompleted)
            assertEquals(0, port.shows())
        }

    // ---------------------------------------------------------------- Z3

    @Test
    fun z3_01_aCancellationAfterTheQueuedResumeLaunchesNothing() =
        runTest {
            val a = ready()
            activity = null
            val waiting = start(a)
            activity = front
            a.onActivityResumed()
            // onResume 的继续已排队，协程随后才取消（没带许可）
            waiting.cancel()
            runCurrent()
            assertEquals("协程已不在：不拉起，也不先 logout", emptyList<String>(), port.events)
            start(a)
            assertEquals("单飞已放开", listOf("logout"), port.events)
        }

    @Test
    fun z3_02_aCancellationAfterTheQueuedResumeLaunchesNothingEvenAfterTheLogout() =
        runTest {
            val a = ready()
            val waiting = start(a)
            activity = null
            port.heldLogouts.single()(true)
            runCurrent()
            activity = front
            a.onActivityResumed()
            waiting.cancel()
            runCurrent()
            assertEquals("已 logout 过、直接到 show 的那一支同样不拉起", listOf("logout"), port.events)
        }

    @Test
    fun z3_03_aCancellationDuringTheLogoutLaunchesNothingWhenItReturns() =
        runTest {
            val a = ready()
            val running = start(a)
            running.cancel()
            runCurrent()
            port.heldLogouts.single()(true)
            runCurrent()
            assertEquals("页面已离开：logout 成功回来也不拉起", 0, port.shows())
        }

    @Test
    fun z3_04_aCancellationDuringTheCountdownNeverHandsOverALateToken() =
        runTest {
            val a = ready()
            val handed = mutableListOf<String>()
            port.onLogout = { it(true) }
            val sink =
                BaichuanLateTokenSink {
                    handed += it.accessToken
                    true
                }
            val running = backgroundScope.async(sink) { a.authorize(APP_KEY) }
            runCurrent()
            a.onActivityPaused()
            a.onOverlayGone()
            a.onActivityResumed()
            running.cancel()
            pass(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 2)
            port.successes.single()("tok-late", "7200")
            runCurrent()
            assertEquals("协程取消之后不再判取消、不留晚到去向", emptyList<String>(), handed)
        }

    // ---------------------------------------------------------------- Z1

    @Test
    fun z1_01_aRevokedOverlayFromTheBindingIsNotPermittedAndFreesTheSingleFlight() =
        runTest {
            assertEquals("与绑定层自己的码、CODE_NOT_LAUNCHED 都不同", -107, BaichuanSdkPort.CODE_NOT_PERMITTED)
            val a = ready()
            val running = shown(a)
            start(a).assertResult(BaichuanAuthResult.NotLaunched, "等中转页期间同页再点：单飞忙碌")
            port.errors.single()(BaichuanSdkPort.CODE_NOT_PERMITTED, null)
            runCurrent()
            running.assertResult(BaichuanAuthResult.NotPermitted, "浮层没弹就作废：不是 NotLaunched，也不是 Failed")
            a.onActivityResumed()
            start(a)
            assertEquals("单飞已放开：同一用户直接调起", listOf("logout", "showAuth", "showAuth"), port.events)
        }

    @Test
    fun z1_02_aSecondReportAndTheLateGoneDoNotTouchTheNextAuthorization() =
        runTest {
            val a = ready()
            val first = shown(a)
            val report = port.errors.single()
            // 照中转页的次序：报许可作废、当场报「浮层已消失」，都在凑狸页面还没 onResume 时
            report(BaichuanSdkPort.CODE_NOT_PERMITTED, null)
            a.onOverlayGone()
            runCurrent()
            first.assertResult(BaichuanAuthResult.NotPermitted, "许可作废")
            a.onActivityResumed()
            val next = start(a)
            report(BaichuanSdkPort.CODE_NOT_PERMITTED, null)
            pass(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 2)
            assertFalse("上一次的重复交回、浮层已消失都不动这一次", next.isCompleted)
            assertEquals(2, port.shows())
        }

    @Test
    fun z1_03_thePortGetsThePagesPermitAndAsksItLive() =
        runTest {
            val a = ready()
            var allowed = true
            shown(a) { allowed }
            assertTrue(port.permits.single()())
            allowed = false
            assertFalse("弹之前问到的是此刻的许可", port.permits.single()())
        }

    @Test
    fun z1_04_withoutAPermitInTheContextThePortIsAllowed() =
        runTest {
            val a = ready()
            shown(a)
            assertTrue(port.permits.single()())
        }

    @Test
    fun z1_05_anOldPortWithoutThePermitOverloadStillGetsTheCall() {
        var seen: String? = null
        val old =
            object : BaichuanSdkPort {
                override fun init(
                    onSuccess: () -> Unit,
                    onFailure: (code: Int, msg: String?) -> Unit,
                ) = Unit

                override fun showAuth(
                    activity: Any,
                    appKey: String,
                    onSuccess: (token: String, expire: String?) -> Unit,
                    onError: (code: Int, msg: String?) -> Unit,
                ) {
                    seen = appKey
                }

                override fun logout(onDone: (succeeded: Boolean) -> Unit) = Unit
            }
        assertNull(seen)
        old.showAuth(front, APP_KEY, permitted = { false }, onSuccess = { _, _ -> }, onError = { _, _ -> })
        assertEquals("缺省不核许可，原样转给不带许可的那个", APP_KEY, seen)
    }

    private companion object {
        const val APP_KEY = "fixture-sdk-app-key"
    }
}
