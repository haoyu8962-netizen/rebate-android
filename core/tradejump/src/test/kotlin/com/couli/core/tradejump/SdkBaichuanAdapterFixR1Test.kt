package com.couli.core.tradejump

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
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
 * TB-APP-AUTH-AND 评审 r1 修复（D10-3889）在适配层上的用例（SdkBaichuanAdapterTest 离 detekt 类大小上限太近，另开本类）：
 * - F1：取消判定从「中转页结束」（[SdkBaichuanAdapter.onOverlayGone]）开始计时，不看窗口焦点；onPause 停表，浮层已消失后再 onResume 重新计时；
 *   中转页还没结束时 onResume 不计时；中转页结束时凑狸页面仍被盖着（onPause 里）就等它 onResume；
 * - F3：只有本进程真的调起过 TopAuth（调过 showAuth），退出登录、撤回同意才 logout；没调起过不碰 SDK；
 * - F4：晚到令牌交给发起那次授权协程上下文里的 [BaichuanLateTokenSink]，不交构造参数的缺省去向，也不交别的协程的 sink；
 * - F5：会话 reset 时在途那次按 NotLaunched 结束，判了取消的那次不再交出晚到令牌；
 * - F6：本端原因（前置拒绝、单飞忙碌、没有 Activity、logout 失败或超时、绑定层报 CODE_NOT_LAUNCHED）是 NotLaunched；SDK 的 onError、有效期不合法、
 *   调起抛异常是 Failed；
 * - F7：新一次授权已发起之后，旧那次的晚到令牌丢弃；撤回同意收掉在途与晚到。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SdkBaichuanAdapterFixR1Test {
    private class FakePort : BaichuanSdkPort {
        class Auth(
            val onSuccess: (String, String?) -> Unit,
            val onError: (Int, String?) -> Unit,
        )

        val events = mutableListOf<String>()
        val inits = mutableListOf<() -> Unit>()
        val auths = mutableListOf<Auth>()
        var logoutResult: Boolean? = true
        var showThrows = false

        override fun init(
            onSuccess: () -> Unit,
            onFailure: (code: Int, msg: String?) -> Unit,
        ) {
            events += "init"
            inits += onSuccess
        }

        override fun showAuth(
            activity: Any,
            appKey: String,
            onSuccess: (token: String, expire: String?) -> Unit,
            onError: (code: Int, msg: String?) -> Unit,
        ) {
            events += "showAuth"
            check(!showThrows) { "fixture: show threw" }
            auths += Auth(onSuccess, onError)
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) {
            events += "logout"
            logoutResult?.let(onDone)
        }
    }

    private val port = FakePort()
    private val front = Any()
    private var activity: Any? = front
    private var user: String? = "u-1001"

    /** 构造参数的缺省去向（发起页没带 sink 时才用）。 */
    private val defaultLate = mutableListOf<String>()

    private fun TestScope.main(): CoroutineDispatcher = StandardTestDispatcher(testScheduler)

    private fun TestScope.ready(): SdkBaichuanAdapter {
        val a =
            SdkBaichuanAdapter(
                port = port,
                activity = { activity },
                currentUserId = { user },
                lateToken = {
                    defaultLate += it.accessToken
                    true
                },
                main = main(),
                nowMillis = { testScheduler.currentTime },
            )
        a.initialize()
        port.inits.last()()
        runCurrent()
        assertTrue(a.ready)
        return a
    }

    /** 发起一次授权；[sink] 非 null 时带在协程上下文里（同发起页 `scope.launch(BaichuanLateTokenSink(…))`）。 */
    private fun TestScope.start(
        a: SdkBaichuanAdapter,
        sink: MutableList<String>? = null,
    ): Deferred<BaichuanAuthResult> {
        val context =
            sink?.let {
                BaichuanLateTokenSink { token ->
                    it += token.accessToken
                    true
                }
            }
        val job = backgroundScope.async(context ?: EmptyCoroutineContext) { a.authorize(APP_KEY) }
        runCurrent()
        return job
    }

    /** 中转页拉起（凑狸页面 onPause）→ 中转页结束（凑狸页面 onResume，之后中转页 onDestroy → onOverlayGone），再静默满 T。 */
    private fun TestScope.cancelBySilence(a: SdkBaichuanAdapter) {
        a.onActivityPaused()
        a.onActivityResumed()
        a.onOverlayGone()
        advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
        runCurrent()
    }

    private fun Deferred<BaichuanAuthResult>.assertResult(
        expected: BaichuanAuthResult,
        message: String,
    ) {
        assertTrue("$message：授权应已结束", isCompleted)
        assertEquals(message, expected, getCompleted())
    }

    private fun logouts() = port.events.count { it == "logout" }

    // ---------------------------------------------------------------- F1

    @Test
    fun f1_01_theCountdownStartsWhenTheTrampolineEndsWithoutAnyWindowFocus() =
        runTest {
            val a = ready()
            val running = start(a)
            // 拉起中转页：凑狸页面 onPause；中转页结束：凑狸页面 onResume，焦点回到 AuthSheet 的 Dialog 窗口，主窗口一直没有焦点事件
            a.onActivityPaused()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 3)
            runCurrent()
            assertFalse("中转页还在（浮层还在）：不计时", running.isCompleted)
            a.onActivityResumed()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 3)
            runCurrent()
            assertFalse("只有 onResume、中转页的 onDestroy 还没报：不计时", running.isCompleted)
            a.onOverlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS - 1)
            runCurrent()
            assertFalse("不到 T", running.isCompleted)
            advanceTimeBy(1)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "中转页结束后静默满 T：判取消，不依赖主窗口焦点")
        }

    @Test
    fun f1_02_onPauseStopsAndOnResumeAfterTheOverlayIsGoneRestarts() =
        runTest {
            val a = ready()
            val running = start(a)
            a.onActivityPaused()
            a.onActivityResumed()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 3)
            runCurrent()
            assertFalse("浮层还没消失时的 onResume 不计时", running.isCompleted)
            a.onOverlayGone()
            advanceTimeBy(5_000L)
            a.onActivityPaused()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 3)
            runCurrent()
            assertFalse("跳淘宝 / 登录页（onPause）：停表、继续等回调", running.isCompleted)
            a.onActivityResumed()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS - 1)
            runCurrent()
            assertFalse("回来（onResume）重新计时", running.isCompleted)
            advanceTimeBy(1)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "回来后静默满 T")
        }

    @Test
    fun f1_04_anOverlayGoneWhileThePageIsStillCoveredWaitsForTheResume() =
        runTest {
            val a = ready()
            val running = start(a)
            a.onActivityPaused()
            // SDK 在中转页结束前又拉起了登录页，盖在凑狸页面上：中转页 onDestroy 时凑狸页面仍在 onPause 里
            a.onOverlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 3)
            runCurrent()
            assertFalse("凑狸页面还被盖着（用户在登录页）：不计时", running.isCompleted)
            a.onActivityResumed()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS - 1)
            runCurrent()
            assertFalse(running.isCompleted)
            advanceTimeBy(1)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "回到凑狸页面后静默满 T")
        }

    @Test
    fun f1_03_aResumeWithoutAPauseDoesNotRestartARunningCountdown() =
        runTest {
            val a = ready()
            val running = start(a)
            a.onOverlayGone()
            advanceTimeBy(5_000L)
            a.onActivityResumed()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS - 5_000L)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "没进过 onPause 的 onResume 不把计时拖长")
        }

    // ---------------------------------------------------------------- F3

    @Test
    fun f3_01_withoutTopAuthEverOpenedResetAndWithdrawalDoNotTouchTheSdk() =
        runTest {
            val a = ready()
            port.events.clear()
            a.onSessionReset()
            runCurrent()
            assertEquals("没调起过 TopAuth：退出登录不调 logout", 0, logouts())
            a.onConsentWithdrawn()
            runCurrent()
            assertEquals("没调起过 TopAuth：撤回同意也不调 logout（不让 SDK 第一次 common 初始化）", emptyList<String>(), port.events)
            assertFalse("撤回之后本进程照样不再用 SDK", a.ready)
        }

    @Test
    fun f3_02_aFailedPreLogoutWithoutOpeningDoesNotCountAsOpened() =
        runTest {
            val a = ready()
            port.logoutResult = false
            start(a).assertResult(BaichuanAuthResult.NotLaunched, "换人先 logout 失败：没调起")
            port.events.clear()
            a.onSessionReset()
            runCurrent()
            assertEquals("只做过换人先 logout、没调起 TopAuth：退出登录不再 logout", 0, logouts())
        }

    @Test
    fun f3_03_onceTopAuthWasOpenedResetAndWithdrawalLogOut() =
        runTest {
            val a = ready()
            val running = start(a)
            port.auths.single().onSuccess("tok-1", "7200")
            runCurrent()
            assertTrue(running.isCompleted)
            port.events.clear()
            a.onSessionReset()
            runCurrent()
            assertEquals("调起过 TopAuth：退出登录照调 logout", listOf("logout"), port.events)
            a.onConsentWithdrawn()
            runCurrent()
            assertEquals("调起过 TopAuth：撤回同意照调 logout", listOf("logout", "logout"), port.events)
        }

    @Test
    fun f3_04_anOpenThatThrewStillCountsAsOpened() =
        runTest {
            val a = ready()
            port.showThrows = true
            start(a).assertResult(BaichuanAuthResult.Failed, "调起抛异常：SDK 失败（排除 sdk_token）")
            port.events.clear()
            a.onSessionReset()
            runCurrent()
            assertEquals("调起抛了异常也按调起过算（宁可多 logout 一次）", listOf("logout"), port.events)
        }

    // ---------------------------------------------------------------- F4

    @Test
    fun f4_01_theLateTokenGoesToTheSinkOfTheCoroutineThatStartedIt() =
        runTest {
            val a = ready()
            val sinkA = mutableListOf<String>()
            val sinkB = mutableListOf<String>()
            val first = start(a, sinkA)
            val authA = port.auths.single()
            cancelBySilence(a)
            first.assertResult(BaichuanAuthResult.Cancelled, "A 判取消")
            authA.onSuccess("tok-late-a", "7200")
            runCurrent()
            assertEquals("A 的晚到令牌交给 A 协程上下文里的 sink", listOf("tok-late-a"), sinkA)
            assertTrue("不交构造参数的缺省去向", defaultLate.isEmpty())
            assertTrue("不交别的页面", sinkB.isEmpty())
            // 另一个页面（B）的授权：它的晚到令牌只到 B
            val second = start(a, sinkB)
            val authB = port.auths.last()
            cancelBySilence(a)
            second.assertResult(BaichuanAuthResult.Cancelled, "B 判取消")
            authB.onSuccess("tok-late-b", "7200")
            runCurrent()
            assertEquals(listOf("tok-late-b"), sinkB)
            assertEquals("A 的 sink 没有多收", listOf("tok-late-a"), sinkA)
        }

    @Test
    fun f4_02_withoutASinkInTheContextTheConstructorDefaultIsUsed() =
        runTest {
            val a = ready()
            start(a)
            val auth = port.auths.single()
            cancelBySilence(a)
            auth.onSuccess("tok-late-default", "7200")
            runCurrent()
            assertEquals("发起页没带 sink：交缺省去向", listOf("tok-late-default"), defaultLate)
        }

    // ---------------------------------------------------------------- F5

    @Test
    fun f5_01_aSessionResetEndsTheAuthorizationInFlight() =
        runTest {
            val a = ready()
            val running = start(a)
            val auth = port.auths.single()
            a.onSessionReset()
            runCurrent()
            running.assertResult(BaichuanAuthResult.NotLaunched, "会话结束：在途那次按本端原因结束（页面显示授权失败、不排除 sdk_token）")
            auth.onSuccess("tok-after-reset", "7200")
            runCurrent()
            assertTrue("之后到的令牌不交任何去向", defaultLate.isEmpty())
        }

    @Test
    fun f5_02_aSessionResetDropsTheLateCandidate() =
        runTest {
            val a = ready()
            val sink = mutableListOf<String>()
            val running = start(a, sink)
            val auth = port.auths.single()
            cancelBySilence(a)
            running.assertResult(BaichuanAuthResult.Cancelled, "先判取消")
            user = "u-2002"
            a.onSessionReset()
            runCurrent()
            auth.onSuccess("tok-of-previous-user", "7200")
            runCurrent()
            assertTrue("换人之后上一个人的晚到令牌不交给发起页：$sink", sink.isEmpty())
            assertTrue(defaultLate.isEmpty())
        }

    // ---------------------------------------------------------------- F6

    @Test
    fun f6_01_localRefusalsAreNotLaunched() =
        runTest {
            val a = ready()
            val first = start(a)
            start(a).assertResult(BaichuanAuthResult.NotLaunched, "单飞忙碌")
            port.auths.single().onSuccess("tok-1", "7200")
            runCurrent()
            assertTrue(first.isCompleted)
            activity = null
            val unseen = start(a)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            runCurrent()
            unseen.assertResult(BaichuanAuthResult.NotLaunched, "没有前台 Activity")
            activity = front
            user = null
            start(a).assertResult(BaichuanAuthResult.NotLaunched, "游客")
            user = "u-2002"
            port.logoutResult = false
            start(a).assertResult(BaichuanAuthResult.NotLaunched, "换人先 logout 失败")
            port.logoutResult = null
            val waiting = start(a)
            advanceTimeBy(SdkBaichuanAdapter.LOGOUT_TIMEOUT_MILLIS)
            runCurrent()
            waiting.assertResult(BaichuanAuthResult.NotLaunched, "换人先 logout 超时")
            assertEquals("这几次都没再调起浮层", 1, port.auths.size)
        }

    @Test
    fun f6_02_aBindingNotLaunchedCodeIsNotLaunchedButSdkErrorsStayFailed() =
        runTest {
            val a = ready()
            val watchdog = start(a)
            port.auths.last().onError(BaichuanSdkPort.CODE_NOT_LAUNCHED, null)
            runCurrent()
            watchdog.assertResult(BaichuanAuthResult.NotLaunched, "绑定层报本端没调起（中转页看门狗）")
            for (code in listOf(-104, -103, -102, -1, 10004)) {
                val failed = start(a)
                port.auths.last().onError(code, "msg")
                runCurrent()
                failed.assertResult(BaichuanAuthResult.Failed, "SDK / 调起报错 $code")
            }
            val badExpire = start(a)
            port.auths.last().onSuccess("tok-bad", "abc")
            runCurrent()
            badExpire.assertResult(BaichuanAuthResult.Failed, "有效期不合法")
        }

    // ---------------------------------------------------------------- F7

    @Test
    fun f7_01_aNewAuthorizationDropsTheOldLateCandidate() =
        runTest {
            val a = ready()
            val sinkA = mutableListOf<String>()
            val sinkB = mutableListOf<String>()
            start(a, sinkA)
            val authA = port.auths.single()
            cancelBySilence(a)
            // B 已经发起（浮层在），A 的晚到才到
            start(a, sinkB)
            authA.onSuccess("tok-late-a", "7200")
            runCurrent()
            assertTrue("新的一次授权发起之后，旧那次的晚到令牌一律丢弃：$sinkA", sinkA.isEmpty())
            assertTrue(sinkB.isEmpty())
            assertTrue(defaultLate.isEmpty())
        }

    @Test
    fun f7_02_consentWithdrawalEndsTheAuthorizationInFlight() =
        runTest {
            val a = ready()
            val sink = mutableListOf<String>()
            val running = start(a, sink)
            a.onConsentWithdrawn()
            runCurrent()
            running.assertResult(BaichuanAuthResult.NotLaunched, "撤回同意：在途那次按本端原因结束")
            port.auths.single().onSuccess("tok-in-flight", "7200")
            runCurrent()
            assertTrue("撤回之后到的令牌不交出：$sink", sink.isEmpty())
            assertTrue(defaultLate.isEmpty())
        }

    @Test
    fun f7_03_consentWithdrawalDropsALateCandidateWithNothingInFlight() =
        runTest {
            val a = ready()
            val sink = mutableListOf<String>()
            start(a, sink)
            val auth = port.auths.single()
            cancelBySilence(a)
            a.onConsentWithdrawn()
            runCurrent()
            auth.onSuccess("tok-late", "7200")
            runCurrent()
            assertTrue("撤回之后判了取消的那次也不再交出：$sink", sink.isEmpty())
        }

    private companion object {
        const val APP_KEY = "fixture-union-app-key"
    }
}
