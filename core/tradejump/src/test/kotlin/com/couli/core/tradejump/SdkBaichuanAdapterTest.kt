package com.couli.core.tradejump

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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 计划 §4.2、§7 第 1 行；D10-3717 Q1（超时判取消、晚到令牌两种去向）、Q5（logout 与「换人先 logout」兜底）、Q11。
 * 只测逻辑层 [SdkBaichuanAdapter]，SDK 用 [FakePort] 代替；主线程用测试调度器（[main]），8 秒取消判定走虚拟时钟。
 *
 * - 初始化：异步，成功后 ready；失败经 onInitFailed 报出；只重试 1 次；没失败过不重试；撤回同意后不再初始化；
 * - 授权前置：appKey 为空、没有前台 Activity、没就绪、游客都直接 Failed，不调 SDK；同一时刻只允许一次；
 * - 回调可能在后台线程：结果与晚到令牌都切回主线程；
 * - expire：正整数秒才是 Token，其余 Failed；onError 一律 Failed；
 * - 取消判定（Q1）：焦点回来后 T 秒内没有 onPause、没有回调 → Cancelled；中途 onPause 就继续等；T 可注入；
 *   判了取消之后晚到的 onSuccess：交给 lateToken，它接手（页面还在、AuthSheet 还开着）就交出令牌，不接手（页面已离开）就丢弃；
 *   协程取消（页面离开）之后到的回调直接丢弃；
 * - Q5：每次授权前比对上次百川授权时的凑狸用户 id 与当前用户 id，不同（含本进程还没授权过）就先 logout、等 logout 成功再拉起浮层；
 *   logout 失败不拉起；onSessionReset / onConsentWithdrawn 都 logout，撤回之后本进程不再用 SDK；
 * - 令牌不进诊断日志、不进 toString；
 * - 耗时诊断（D10-3815）：`tap_to_show_ms`、`logout_ms` 走注入的时钟（这里是虚拟时间），logout 慢、超时、超时后才回来都钉住格式和数值。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SdkBaichuanAdapterTest {
    /** 记下每次端口调用；回调由测试手动触发。 */
    private class FakePort : BaichuanSdkPort {
        class Auth(
            val activity: Any,
            val appKey: String,
            val onSuccess: (String, String?) -> Unit,
            val onError: (Int, String?) -> Unit,
        )

        val events = mutableListOf<String>()
        val inits = mutableListOf<Pair<() -> Unit, (Int, String?) -> Unit>>()
        val auths = mutableListOf<Auth>()

        /** 非 null：logout 当场以这个结果回调；null：先挂着（[heldLogouts]）。 */
        var logoutResult: Boolean? = true
        val heldLogouts = mutableListOf<(Boolean) -> Unit>()

        override fun init(
            onSuccess: () -> Unit,
            onFailure: (code: Int, msg: String?) -> Unit,
        ) {
            events += "init"
            inits += onSuccess to onFailure
        }

        override fun showAuth(
            activity: Any,
            appKey: String,
            onSuccess: (token: String, expire: String?) -> Unit,
            onError: (code: Int, msg: String?) -> Unit,
        ) {
            events += "showAuth:$appKey"
            auths += Auth(activity, appKey, onSuccess, onError)
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) {
            events += "logout"
            val result = logoutResult
            if (result != null) onDone(result) else heldLogouts += onDone
        }
    }

    private val port = FakePort()
    private val front = Any()
    private var activity: Any? = front
    private var user: String? = "u-1001"
    private var initFailures = 0
    private val diagnostics = mutableListOf<String>()

    /** 晚到令牌的去向：记下交来的令牌与所在线程，按 [acceptLate] 回答。 */
    private val lateTokens = mutableListOf<BaichuanAuthResult.Token>()
    private val lateThreads = mutableListOf<Thread>()
    private var acceptLate = true

    private fun TestScope.main(): CoroutineDispatcher = StandardTestDispatcher(testScheduler)

    private fun TestScope.adapter(timeoutMillis: Long = SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS): SdkBaichuanAdapter =
        SdkBaichuanAdapter(
            port = port,
            activity = { activity },
            currentUserId = { user },
            onInitFailed = { initFailures += 1 },
            lateToken = {
                lateTokens += it
                lateThreads += Thread.currentThread()
                acceptLate
            },
            main = main(),
            cancelTimeoutMillis = timeoutMillis,
            diagnostics = { diagnostics += it },
            nowMillis = { testScheduler.currentTime },
        )

    private fun initSuccess(index: Int = port.inits.lastIndex) {
        assertTrue("应已调 SDK init（第 ${index + 1} 次）：${port.events}", index in port.inits.indices)
        port.inits[index].first()
    }

    private fun initFailure(index: Int = port.inits.lastIndex) {
        assertTrue("应已调 SDK init（第 ${index + 1} 次）：${port.events}", index in port.inits.indices)
        port.inits[index].second(-1, "init failed")
    }

    /** 初始化成功、就绪的适配层。 */
    private fun TestScope.ready(timeoutMillis: Long = SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS): SdkBaichuanAdapter {
        val a = adapter(timeoutMillis)
        assertTrue("initialize 发起后返回 true", a.initialize())
        initSuccess()
        runCurrent()
        assertTrue("init 成功之后 ready", a.ready)
        return a
    }

    private fun TestScope.start(
        a: SdkBaichuanAdapter,
        appKey: String = APP_KEY,
    ): Deferred<BaichuanAuthResult> = backgroundScope.async { a.authorize(appKey) }.also { runCurrent() }

    private fun lastAuth(): FakePort.Auth {
        assertTrue("应已调起授权浮层：${port.events}", port.auths.isNotEmpty())
        return port.auths.last()
    }

    private fun shows(): List<String> = port.events.filter { it.startsWith("showAuth:") }

    /** 带耗时字段的诊断行（`tap_to_show_ms` / `logout_ms`）。 */
    private fun timings(): List<String> = diagnostics.filter { it.contains("_ms=") }

    /** 浮层调起后窗口失焦、又拿回焦点（浮层消失）。 */
    private fun SdkBaichuanAdapter.overlayGone() {
        onActivityPaused()
        onActivityResumed()
        onOverlayGone()
    }

    private fun Deferred<BaichuanAuthResult>.token(): BaichuanAuthResult.Token {
        assertTrue("授权应已结束", isCompleted)
        val r = getCompleted()
        assertTrue("应为 Token：$r", r is BaichuanAuthResult.Token)
        return r as BaichuanAuthResult.Token
    }

    private fun Deferred<BaichuanAuthResult>.assertResult(
        expected: BaichuanAuthResult,
        message: String,
    ) {
        assertTrue("$message：授权应已结束", isCompleted)
        assertEquals(message, expected, getCompleted())
    }

    // ---------------------------------------------------------------- 初始化

    @Test
    fun i01_initializeStartsTheSdkAndBecomesReadyOnlyAfterItsCallback() =
        runTest {
            val a = adapter()
            assertFalse("同意之前不就绪", a.ready)
            assertTrue("发起即返回 true（SDK 初始化是异步的）", a.initialize())
            assertEquals(listOf("init"), port.events)
            assertFalse("回调之前不就绪", a.ready)
            assertFalse(a.supportsSdkToken)
            initSuccess()
            runCurrent()
            assertTrue(a.ready)
            assertTrue("已编进包、初始化成功、没撤回过同意 → 支持 sdk_token", a.supportsSdkToken)
            assertEquals("没有失败报告", 0, initFailures)
        }

    @Test
    fun i02_asyncInitFailureIsReportedOnceAndLeavesTheAdapterUnavailable() =
        runTest {
            val a = adapter()
            a.initialize()
            initFailure()
            runCurrent()
            assertEquals("失败经 onInitFailed 报出（AppTrade 照旧报 sdk_init_failed）", 1, initFailures)
            assertFalse(a.ready)
            assertFalse(a.supportsSdkToken)
        }

    @Test
    fun i03_retryInitializesExactlyOnceMore() =
        runTest {
            val a = adapter()
            a.initialize()
            initFailure()
            runCurrent()
            a.retryInitIfFailed()
            assertEquals("失败之后重试 1 次", 2, port.inits.size)
            initFailure()
            runCurrent()
            assertFalse("重试仍失败", a.retryInitIfFailed())
            assertEquals("只重试 1 次（BR-ATTR-27）", 2, port.inits.size)
            assertFalse("重试后仍失败：不支持 sdk_token，客户端自动改走 web_code", a.supportsSdkToken)
        }

    @Test
    fun i04_aSuccessfulRetryMakesTheAdapterReady() =
        runTest {
            val a = adapter()
            a.initialize()
            initFailure()
            runCurrent()
            a.retryInitIfFailed()
            initSuccess(1)
            runCurrent()
            assertTrue(a.ready)
            assertTrue(a.supportsSdkToken)
            assertTrue("已可用：不再重试", a.retryInitIfFailed())
            assertEquals(2, port.inits.size)
        }

    @Test
    fun i05_retryNeverInitializesBeforeConsentAndInitializeIsNotRepeated() =
        runTest {
            val a = adapter()
            assertFalse("从未初始化（还没同意）：不重试、不调 SDK", a.retryInitIfFailed())
            assertTrue("同意之前一次 init 都没有", port.inits.isEmpty())
            assertTrue(a.initialize())
            a.initialize()
            assertEquals("同一进程只发起一次初始化", 1, port.inits.size)
        }

    // ---------------------------------------------------------------- 授权前置

    @Test
    fun a01_blankAppKeyNoActivityNotReadyOrGuestFailWithoutCallingTheSdk() =
        runTest {
            val a = ready()
            for (key in listOf("", "   ")) {
                start(a, key).assertResult(BaichuanAuthResult.NotLaunched, "appKey 为空（\"$key\"）")
            }
            activity = null
            val unseen = start(a)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            runCurrent()
            unseen.assertResult(BaichuanAuthResult.NotLaunched, "没有前台 Activity")
            activity = front
            user = null
            start(a).assertResult(BaichuanAuthResult.NotLaunched, "游客（没有凑狸用户 id）")
            assertTrue("以上都不调 SDK：${port.events}", shows().isEmpty())

            val notReady = adapter()
            start(notReady).assertResult(BaichuanAuthResult.NotLaunched, "没就绪")
            assertTrue(shows().isEmpty())
        }

    @Test
    fun a02_appKeyAndActivityArePassedToTheSdkVerbatim() =
        runTest {
            val a = ready()
            start(a, "  key-with-spaces  ")
            assertEquals("appKey 原样交给 SDK（不 trim、不补）", "  key-with-spaces  ", lastAuth().appKey)
            assertSame("前台 Activity 原样交给 SDK", front, lastAuth().activity)
        }

    @Test
    fun a03_onlyOneAuthorizationAtATime() =
        runTest {
            val a = ready()
            val first = start(a)
            val second = start(a)
            second.assertResult(BaichuanAuthResult.NotLaunched, "并发的第二次直接 Failed（不叠两层浮层）")
            assertEquals("浮层只调起一次", 1, shows().size)
            lastAuth().onSuccess("tok-first", "7200")
            runCurrent()
            assertEquals("第一次不受影响", "tok-first", first.token().accessToken)
        }

    // ---------------------------------------------------------------- 回调线程

    @Test
    fun t01_aCallbackFromABackgroundThreadResumesOnMain() =
        runTest {
            val a = ready()
            val testThread = Thread.currentThread()
            var resumedOn: Thread? = null
            val running =
                backgroundScope.async {
                    a.authorize(APP_KEY).also { resumedOn = Thread.currentThread() }
                }
            runCurrent()
            val auth = lastAuth()
            Thread { auth.onSuccess("tok-bg", "7200") }.apply {
                start()
                join()
            }
            assertFalse("回调线程上不直接恢复：等主线程", running.isCompleted)
            runCurrent()
            assertEquals("tok-bg", running.token().accessToken)
            assertSame("在主线程恢复", testThread, resumedOn)
        }

    @Test
    fun t02_aLateTokenFromABackgroundThreadIsHandedOverOnMain() =
        runTest {
            val a = ready()
            val running = start(a)
            val auth = lastAuth()
            a.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "超时判取消")
            Thread { auth.onSuccess("tok-late-bg", "7200") }.apply {
                start()
                join()
            }
            assertTrue("后台线程上不直接交出", lateTokens.isEmpty())
            runCurrent()
            assertEquals(1, lateTokens.size)
            assertSame("在主线程交给 lateToken", Thread.currentThread(), lateThreads.single())
        }

    // ---------------------------------------------------------------- 回调映射

    @Test
    fun m01_expireMustBeAPositiveIntegerNumberOfSeconds() =
        runTest {
            val a = ready()
            val ok = start(a)
            lastAuth().onSuccess("tok-7200", "7200")
            runCurrent()
            val token = ok.token()
            assertEquals("tok-7200", token.accessToken)
            assertEquals(7200L, token.expiresIn)
            for (expire in listOf("0", "-1", "abc", "2026-11-28 12:00:00", "", null)) {
                val bad = start(a)
                lastAuth().onSuccess("tok-bad", expire)
                runCurrent()
                bad.assertResult(BaichuanAuthResult.Failed, "expire=$expire 解析不成正整数秒")
            }
        }

    @Test
    fun m02_onErrorIsAlwaysFailed() =
        runTest {
            val a = ready()
            for (code in listOf(-1, 0, 1, 10004, 20001)) {
                val running = start(a)
                lastAuth().onError(code, "msg $code")
                runCurrent()
                running.assertResult(BaichuanAuthResult.Failed, "onError($code)")
            }
            assertEquals("每次都真的调起了浮层", 5, shows().size)
        }

    // ---------------------------------------------------------------- 取消判定（Q1）

    @Test
    fun c01_silenceForTSecondsAfterTheOverlayIsGoneIsCancelled() =
        runTest {
            val a = ready()
            val running = start(a)
            a.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS - 1)
            runCurrent()
            assertFalse("不到 T 秒：还在等", running.isCompleted)
            advanceTimeBy(1)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "满 T 秒没有回调、没有 onPause")
            assertEquals("T 默认 8 秒", 8_000L, SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
        }

    @Test
    fun c02_tIsInjectable() =
        runTest {
            val a = ready(timeoutMillis = 3_000L)
            val running = start(a)
            a.overlayGone()
            advanceTimeBy(2_999L)
            runCurrent()
            assertFalse(running.isCompleted)
            advanceTimeBy(1L)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "注入的 T = 3 秒")
        }

    @Test
    fun c03_onPauseDuringTheCountdownKeepsWaitingForTheCallback() =
        runTest {
            val a = ready()
            val running = start(a)
            a.overlayGone()
            advanceTimeBy(3_000L)
            a.onActivityPaused()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 10)
            runCurrent()
            assertFalse("进了 onPause（跳淘宝 / 登录页）：停止计时、继续等", running.isCompleted)
            lastAuth().onSuccess("tok-after-pause", "7200")
            runCurrent()
            assertEquals("tok-after-pause", running.token().accessToken)
        }

    @Test
    fun c04_afterOnPauseTheCountdownRestartsWhenTheFocusComesBackAgain() =
        runTest {
            val a = ready()
            val running = start(a)
            a.overlayGone()
            advanceTimeBy(5_000L)
            a.onActivityPaused()
            advanceTimeBy(60_000L)
            a.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS - 1)
            runCurrent()
            assertFalse("从焦点再次回来重新计时", running.isCompleted)
            advanceTimeBy(1L)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "回来后又静默满 T 秒")
        }

    @Test
    fun c05_withoutTheFocusComingBackThereIsNoCountdown() =
        runTest {
            val a = ready()
            val running = start(a)
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 10)
            runCurrent()
            assertFalse("浮层还在（焦点没回来）：不判取消", running.isCompleted)
            a.onActivityPaused()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 10)
            runCurrent()
            assertFalse("只失焦、焦点没回来：不判取消", running.isCompleted)
        }

    @Test
    fun c06_aLateTokenGoesToTheLateSinkWhenThePageStillTakesIt() =
        runTest {
            acceptLate = true
            val a = ready()
            val running = start(a)
            val auth = lastAuth()
            a.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
            runCurrent()
            running.assertResult(BaichuanAuthResult.Cancelled, "先判了取消")
            auth.onSuccess("tok-late", "7200")
            runCurrent()
            assertEquals("晚到的 onSuccess 交给 lateToken（页面还在、AuthSheet 还开着 → 照常提交）", 1, lateTokens.size)
            assertEquals("tok-late", lateTokens.single().accessToken)
            assertEquals(7200L, lateTokens.single().expiresIn)
            auth.onSuccess("tok-late-again", "7200")
            runCurrent()
            assertEquals("同一次授权只交一次", 1, lateTokens.size)
        }

    @Test
    fun c07_aLateTokenThePageNoLongerTakesIsDroppedAndNotKept() =
        runTest {
            acceptLate = false
            val a = ready()
            start(a)
            val auth = lastAuth()
            a.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
            runCurrent()
            auth.onSuccess("tok-dropped", "7200")
            runCurrent()
            assertEquals("问过 lateToken（页面已离开 → 不接手）", 1, lateTokens.size)
            // 丢弃：不存——下一次授权照常调起新浮层、拿新令牌，不会拿到被丢弃的那个
            acceptLate = true
            val next = start(a)
            assertEquals("下一次照常调起浮层", 2, shows().size)
            lastAuth().onSuccess("tok-next", "7200")
            runCurrent()
            assertEquals("tok-next", next.token().accessToken)
            assertEquals("被丢弃的令牌没有再交出去", 1, lateTokens.size)
            assertTrue("诊断日志不含被丢弃的令牌", diagnostics.none { it.contains("tok-dropped") })
        }

    @Test
    fun c08_lateErrorsAndUnparseableLateTokensAreNotHandedOver() =
        runTest {
            val a = ready()
            start(a)
            val first = lastAuth()
            a.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
            runCurrent()
            first.onError(10004, "late error")
            runCurrent()
            start(a)
            val second = lastAuth()
            a.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
            runCurrent()
            second.onSuccess("tok-bad-expire", "abc")
            runCurrent()
            assertTrue("晚到的 onError、expire 解析不了的令牌都不交出", lateTokens.isEmpty())
        }

    @Test
    fun c09_callbacksAfterTheCoroutineIsCancelledAreDropped() =
        runTest {
            val a = ready()
            val running = start(a)
            val auth = lastAuth()
            running.cancel()
            runCurrent()
            auth.onSuccess("tok-after-leave", "7200")
            runCurrent()
            assertTrue("协程取消（页面离开）之后到的令牌直接丢弃，不交给 lateToken", lateTokens.isEmpty())
            assertTrue(diagnostics.none { it.contains("tok-after-leave") })
            val next = start(a)
            assertEquals("取消之后可以再授权", 2, shows().size)
            lastAuth().onSuccess("tok-next", "7200")
            runCurrent()
            assertEquals("tok-next", next.token().accessToken)
        }

    @Test
    fun c10_focusEventsWithoutAnAuthorizationInFlightDoNothing() =
        runTest {
            val a = ready()
            a.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 2)
            runCurrent()
            val running = start(a)
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 2)
            runCurrent()
            assertFalse("授权之前的焦点变化不算数", running.isCompleted)
        }

    // ---------------------------------------------------------------- Q5：登录态

    @Test
    fun u01_theFirstAuthorizationInThisProcessLogsOutFirstAndWaitsForIt() =
        runTest {
            val a = ready()
            port.logoutResult = null
            start(a)
            assertEquals("本进程还没授权过（上次的用户不明）：先 logout，等它回来", listOf("init", "logout"), port.events)
            assertTrue("logout 回来之前不拉起浮层", shows().isEmpty())
            assertEquals(1, port.heldLogouts.size)
            port.heldLogouts.single()(true)
            runCurrent()
            assertEquals(listOf("init", "logout", "showAuth:$APP_KEY"), port.events)
        }

    @Test
    fun u02_theSameCouliUserDoesNotLogOutAgain() =
        runTest {
            val a = ready()
            val first = start(a)
            lastAuth().onSuccess("tok-1", "7200")
            runCurrent()
            first.token()
            val logoutsBefore = port.events.count { it == "logout" }
            start(a)
            assertEquals("同一个凑狸用户：不 logout", logoutsBefore, port.events.count { it == "logout" })
            assertEquals(2, shows().size)
        }

    @Test
    fun u03_aDifferentCouliUserLogsOutBeforeAuthorizing() =
        runTest {
            val a = ready()
            val first = start(a)
            lastAuth().onSuccess("tok-1", "7200")
            runCurrent()
            first.token()
            user = "u-2002"
            port.events.clear()
            start(a)
            assertEquals("换了凑狸用户（没走 onSessionEnded 的换人路径）：先 logout 再授权", listOf("logout", "showAuth:$APP_KEY"), port.events)
        }

    @Test
    fun u04_aFailedLogoutDoesNotOpenTheOverlay() =
        runTest {
            val a = ready()
            port.logoutResult = false
            val running = start(a)
            running.assertResult(BaichuanAuthResult.NotLaunched, "logout 失败：不冒用上一个人的淘宝登录态")
            assertTrue(shows().isEmpty())
        }

    @Test
    fun u05_sessionResetLogsOutButKeepsTheSdkUsable() =
        runTest {
            val a = ready()
            port.events.clear()
            a.onSessionReset()
            assertEquals("退出登录 / 切换账号：本进程没调起过 TopAuth，不 logout（F3）", emptyList<String>(), port.events)
            assertTrue("退出登录之后仍可用（下一个用户还能用 SDK）", a.supportsSdkToken)
        }

    @Test
    fun u06_consentWithdrawalLogsOutAndStopsUsingTheSdkInThisProcess() =
        runTest {
            val a = ready()
            port.events.clear()
            a.onConsentWithdrawn()
            assertEquals("撤回同意：本进程没调起过 TopAuth，不 logout（F3）", emptyList<String>(), port.events)
            assertFalse("撤回之后本进程不支持 sdk_token", a.supportsSdkToken)
            assertFalse(a.ready)
            start(a).assertResult(BaichuanAuthResult.NotLaunched, "撤回之后授权直接 Failed")
            assertFalse("撤回之后再同意也不重新初始化（本进程不再用 SDK）", a.initialize())
            assertFalse(a.retryInitIfFailed())
            assertEquals("撤回之后没有再调 init / showAuth", emptyList<String>(), port.events)
        }

    // ---------------------------------------------------------------- 耗时诊断（D10-3815）

    @Test
    fun d01_aSlowLogoutIsTimedAndTapToShowCountsFromTheTap() =
        runTest {
            val a = ready()
            port.logoutResult = null
            advanceTimeBy(1_234L)
            start(a)
            advanceTimeBy(3_250L)
            port.heldLogouts.single()(true)
            runCurrent()
            val show = "auth show app_key_len=${APP_KEY.length} tap_to_show_ms=3250"
            assertEquals("从点授权（不是从进程起点）算到调起浮层", listOf("auth logout ok logout_ms=3250", show), timings())
            assertTrue("只打毫秒数，不打 appKey、用户 id：$diagnostics", diagnostics.none { it.contains(APP_KEY) || it.contains("u-1001") })
        }

    @Test
    fun d02_aLogoutTimeoutIsLoggedAsTimeoutAndTheLateCallbackWithItsRealMs() =
        runTest {
            val a = ready()
            port.logoutResult = null
            val running = start(a)
            advanceTimeBy(SdkBaichuanAdapter.LOGOUT_TIMEOUT_MILLIS)
            runCurrent()
            running.assertResult(BaichuanAuthResult.NotLaunched, "logout 10 秒没回来")
            advanceTimeBy(2_500L)
            port.heldLogouts.single()(true)
            runCurrent()
            val late = "auth logout late ok logout_ms=12500: not opening"
            assertEquals(listOf("auth logout timeout: not opening logout_ms=timeout", late), timings())
            assertTrue("超时之后才回来也不拉起浮层", shows().isEmpty())
        }

    @Test
    fun d03_failedResetAndWithdrawalLogoutsCarryTheirMs() =
        runTest {
            val a = ready()
            port.logoutResult = null
            start(a)
            advanceTimeBy(80L)
            port.heldLogouts.single()(true)
            runCurrent()
            a.onSessionReset()
            advanceTimeBy(700L)
            port.heldLogouts.last()(false)
            a.onConsentWithdrawn()
            advanceTimeBy(40L)
            port.heldLogouts.last()(true)
            runCurrent()
            val expected = listOf("auth logout ok logout_ms=80", "auth show app_key_len=${APP_KEY.length} tap_to_show_ms=80")
            assertEquals(expected + "session reset logout failed logout_ms=700" + "withdrawal logout ok logout_ms=40", timings())
        }

    // ---------------------------------------------------------------- 令牌安全

    @Test
    fun s01_tokensAndMessagesNeverReachDiagnosticsOrToString() =
        runTest {
            val a = ready()
            val ok = start(a)
            lastAuth().onSuccess("tok-secret-1", "7200")
            runCurrent()
            assertFalse("Token.toString 不带令牌", ok.token().toString().contains("tok-secret-1"))
            start(a)
            lastAuth().onError(10004, "msg-secret-2")
            runCurrent()
            start(a)
            val late = lastAuth()
            a.overlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
            runCurrent()
            late.onSuccess("tok-secret-3", "7200")
            runCurrent()
            assertTrue("初始化、调起、回调、超时、晚到都要记诊断", diagnostics.isNotEmpty())
            for (secret in listOf("tok-secret-1", "msg-secret-2", "tok-secret-3")) {
                assertTrue("诊断日志不含 $secret：$diagnostics", diagnostics.none { it.contains(secret) })
            }
        }

    private companion object {
        const val APP_KEY = "fixture-union-app-key"
    }
}
