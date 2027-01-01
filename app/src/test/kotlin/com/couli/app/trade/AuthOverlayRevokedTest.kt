package com.couli.app.trade

import com.couli.app.trade.AuthOverlayTimeline.Step
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanLaunchPermit
import com.couli.core.tradejump.BaichuanSdkPort
import com.couli.core.tradejump.SdkBaichuanAdapter
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
 * TB-APP-AUTH-AND Z1（D10-3946，共性第 31 条）：中转页已拉起、浮层还没弹出就进了后台，回来不弹，按许可作废交回。
 * - t06–t08：[AuthOverlayTimeline] 的 onStop（只在没拿到过焦点时作废；浮层已调起、已盖上、已结束都不动）与 beforeShow（弹之前许可已不在）；
 * - h01：许可作废时当场摘看门狗、报一次「浮层已消失」，onDestroy 的兜底不重复（[AuthOverlayHandoff]）；
 * - i03–i07：真实适配层 + 交接 + 时序表，中转页用照 BaichuanAuthActivity 写的替身（真身的接线由 AuthOverlaySourcePinTest 按源码整段钉）：
 *   还没拿到焦点就 onStop；中转页还没建起来就进后台、10 秒内回来才建起来；浮层已弹出后的 onStop 不动；配置变化重建照现状。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthOverlayRevokedTest {
    // ---------------------------------------------------------------- 时序表

    @Test
    fun t06_stoppingBeforeTheFirstFocusRevokesOnce() {
        val t = AuthOverlayTimeline()
        assertEquals("还没拿到焦点（浮层没弹）就进了后台：许可作废", Step.REVOKED, t.onStop())
        assertEquals("回来拿到焦点：不弹", Step.NONE, t.onFocus(true))
        assertEquals("看门狗到时：不重复交回", Step.NONE, t.onWatchdog())
        assertEquals("只作废一次", Step.NONE, t.onStop())
        val blurred = AuthOverlayTimeline()
        blurred.onFocus(false)
        assertEquals("失焦不算拿到过焦点", Step.REVOKED, blurred.onStop())
    }

    @Test
    fun t07_stoppingOnceTheOverlayWasShownOrEverythingEndedChangesNothing() {
        val shown = AuthOverlayTimeline()
        shown.onFocus(true)
        assertEquals("已调起浮层（还没盖上）：不动", Step.NONE, shown.onStop())
        assertEquals("看门狗照旧", Step.GIVE_UP, shown.onWatchdog())
        assertEquals("看门狗已放弃：不重复交回", Step.NONE, shown.onStop())
        val covered = AuthOverlayTimeline()
        covered.onFocus(true)
        covered.onFocus(false)
        assertEquals("浮层已盖上（跳淘宝、登录页）：不动", Step.NONE, covered.onStop())
        assertEquals("回来照常结束", Step.FINISH, covered.onFocus(true))
        assertEquals("已结束：不动", Step.NONE, covered.onStop())
        val failed = AuthOverlayTimeline()
        failed.onFocus(true)
        failed.onShowFailed()
        assertEquals("调起抛了异常（已交回）：不动", Step.NONE, failed.onStop())
    }

    @Test
    fun t08_thePermitIsAskedRightBeforeTheOverlayIsShown() {
        val permitted = AuthOverlayTimeline()
        assertEquals(Step.SHOW, permitted.onFocus(true))
        assertEquals("许可还在：弹", Step.SHOW, permitted.beforeShow(permitted = true))
        assertEquals("之后照常", Step.NONE, permitted.onFocus(false))
        assertEquals(Step.FINISH, permitted.onFocus(true))
        val revoked = AuthOverlayTimeline()
        assertEquals(Step.SHOW, revoked.onFocus(true))
        assertEquals("许可已作废：不弹", Step.REVOKED, revoked.beforeShow(permitted = false))
        assertEquals("之后不再动作", Step.NONE, revoked.onFocus(false))
        assertEquals(Step.NONE, revoked.onFocus(true))
        assertEquals("看门狗不重复交回", Step.NONE, revoked.onWatchdog())
        assertEquals("onStop 不重复交回", Step.NONE, revoked.onStop())
    }

    // ---------------------------------------------------------------- 交接

    @Test
    fun h01_releasingEarlyRemovesTheWatchdogAndTheFallbackReportsNothingMore() {
        val events = mutableListOf<String>()
        val timers = mutableListOf<() -> Unit>()
        val handoff =
            AuthOverlayHandoff<String>(
                postDelayed = { _, action ->
                    timers += action
                    { timers -= action }
                },
                notLaunched = { events += "notLaunched $it" },
                gone = { events += "gone $it" },
            )
        handoff.launch("a")
        val taken = checkNotNull(handoff.take { events += "watchdog" })
        val expire = timers.single()
        taken.overlayGone()
        taken.release()
        assertEquals("看门狗当场摘掉", 0, timers.size)
        expire()
        taken.overlayGone()
        taken.release()
        assertEquals("浮层已消失只报一次；看门狗已出队的那一下也什么都不做", listOf("gone a"), events)
        assertNull("没有留下请求", handoff.take { })
    }

    // ---------------------------------------------------------------- 真实适配层

    private class Request(
        val permitted: () -> Boolean,
        val onError: (Int, String?) -> Unit,
    )

    /** 照 AlibcSdkPort.showAuth：拉起中转页之前登记请求，带上许可。 */
    private class Port(
        private val launch: (Request) -> Unit,
    ) : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()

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
        ): Unit = error("适配层要带许可调起")

        override fun showAuth(
            activity: Any,
            appKey: String,
            permitted: () -> Boolean,
            onSuccess: (token: String, expire: String?) -> Unit,
            onError: (code: Int, msg: String?) -> Unit,
        ) = launch(Request(permitted, onError))

        override fun logout(onDone: (succeeded: Boolean) -> Unit) = onDone(true)
    }

    /** 照 BaichuanAuthActivity 的替身。 */
    private inner class Trampoline {
        private val timeline = AuthOverlayTimeline()
        private val taken = handoff.take(onWatchdog = ::onWatchdog)
        var finished = taken == null
            private set

        fun focus(has: Boolean) {
            val pending = taken?.request ?: return
            when (timeline.onFocus(has)) {
                Step.SHOW -> if (timeline.beforeShow(pending.permitted()) == Step.REVOKED) revoked(pending) else overlays += 1
                Step.FINISH -> finished = true
                else -> Unit
            }
        }

        fun stop(changingConfigurations: Boolean = false) {
            val pending = taken?.request ?: return
            if (!changingConfigurations && timeline.onStop() == Step.REVOKED) revoked(pending)
        }

        fun destroy() {
            taken?.overlayGone()
            taken?.release()
        }

        private fun revoked(pending: Request) {
            pending.onError(BaichuanSdkPort.CODE_NOT_PERMITTED, null)
            taken?.overlayGone()
            taken?.release()
            finished = true
        }

        private fun onWatchdog() {
            val pending = taken?.request ?: return
            if (timeline.onWatchdog() == Step.GIVE_UP) {
                pending.onError(BaichuanSdkPort.CODE_NOT_LAUNCHED, null)
                finished = true
            }
        }
    }

    private lateinit var handoff: AuthOverlayHandoff<Request>
    private lateinit var adapter: SdkBaichuanAdapter
    private var launches = 0
    private var overlays = 0
    private var gones = 0
    private var permitted = true
    private var watchdogs = 0

    private fun TestScope.ready() {
        val main = StandardTestDispatcher(testScheduler)
        handoff =
            AuthOverlayHandoff(
                postDelayed = { delayMillis, action ->
                    watchdogs += 1
                    val job =
                        backgroundScope.launch(main) {
                            delay(delayMillis)
                            action()
                        }
                    val cancel: () -> Unit = {
                        if (job.isActive) watchdogs -= 1
                        job.cancel()
                    }
                    cancel
                },
                notLaunched = { it.onError(BaichuanSdkPort.CODE_NOT_LAUNCHED, null) },
                gone = {
                    gones += 1
                    adapter.onOverlayGone()
                },
            )
        val port =
            Port {
                launches += 1
                handoff.launch(it)
            }
        adapter = SdkBaichuanAdapter(port, activity = { FRONT }, currentUserId = { "u-1001" }, main = main)
        adapter.initialize()
        port.inits.single()()
        runCurrent()
        assertTrue(adapter.ready)
    }

    /** 点【去授权】：许可带在协程上下文里；凑狸页面随后 onPause。 */
    private fun TestScope.tap(): Deferred<BaichuanAuthResult> {
        permitted = true
        val job = backgroundScope.async(BaichuanLaunchPermit { permitted }) { adapter.authorize("fixture-sdk-app-key") }
        runCurrent()
        adapter.onActivityPaused()
        return job
    }

    private fun Deferred<BaichuanAuthResult>.assertResult(
        expected: BaichuanAuthResult,
        message: String,
    ) {
        assertTrue("$message：授权应已结束", isCompleted)
        assertEquals(message, expected, getCompleted())
    }

    @Test
    fun i03_homeBeforeTheFirstFocusIsNotPermittedReportedOnceAndLeavesNoWatchdog() =
        runTest {
            ready()
            val running = tap()
            val page = Trampoline()
            advanceTimeBy(300L)
            page.stop()
            permitted = false
            runCurrent()
            running.assertResult(BaichuanAuthResult.NotPermitted, "浮层还没弹就进了后台：许可作废，不是 NotLaunched")
            assertTrue("中转页结束", page.finished)
            assertEquals("看门狗当场摘掉", 0, watchdogs)
            page.focus(true)
            assertEquals("马上回来：不弹浮层", 0, overlays)
            adapter.onActivityResumed()
            val next = tap()
            assertEquals("单飞已放开：再点照常拉起", 2, launches)
            // 上一个中转页的 onDestroy 晚到
            page.destroy()
            assertEquals("浮层已消失只报一次", 1, gones)
            val second = Trampoline()
            second.focus(true)
            second.focus(false)
            assertEquals("这一次照常弹浮层", 1, overlays)
            advanceTimeBy(AuthOverlayTimeline.WATCHDOG_MILLIS * 3)
            runCurrent()
            assertFalse("上一次的看门狗、重复交回都不动这一次", next.isCompleted)
        }

    @Test
    fun i04_aTrampolineBuiltOnlyAfterComingBackDoesNotShowTheOverlay() =
        runTest {
            ready()
            val running = tap()
            // 中转页还没 onCreate 就按 Home：凑狸页面 ON_STOP，许可作废；10 秒内回来中转页才建起来，onStop 拦不到
            permitted = false
            advanceTimeBy(AuthOverlayTimeline.WATCHDOG_MILLIS - 2_000L)
            val page = Trampoline()
            assertFalse("取到了请求", page.finished)
            page.focus(true)
            runCurrent()
            assertEquals("弹之前核许可：不弹", 0, overlays)
            running.assertResult(BaichuanAuthResult.NotPermitted, "与 onStop 同口径")
            assertTrue(page.finished)
            assertEquals("看门狗当场摘掉", 0, watchdogs)
            page.destroy()
            assertEquals(1, gones)
        }

    @Test
    fun i05_aTrampolineNeverBuiltIsStillNotLaunchedAfterTenSeconds() =
        runTest {
            ready()
            val running = tap()
            permitted = false
            advanceTimeBy(AuthOverlayTimeline.WATCHDOG_MILLIS)
            runCurrent()
            running.assertResult(BaichuanAuthResult.NotLaunched, "10 秒没建起来：照 D10-3905 是本端没调起，不变")
            val late = Trampoline()
            assertTrue("之后才建起来：取不到请求，直接结束", late.finished)
            assertEquals(0, overlays)
        }

    @Test
    fun i06_stoppingAfterTheOverlayIsUpChangesNothing() =
        runTest {
            ready()
            val running = tap()
            val page = Trampoline()
            page.focus(true)
            page.focus(false)
            permitted = false
            page.stop()
            runCurrent()
            assertEquals("浮层已弹出（跳淘宝、登录页）", 1, overlays)
            assertFalse("不动：继续等 SDK 回调", running.isCompleted)
            assertFalse(page.finished)
            assertEquals(0, gones)
        }

    @Test
    fun i07_aConfigurationChangeIsNotARevocation() =
        runTest {
            ready()
            val running = tap()
            val page = Trampoline()
            page.stop(changingConfigurations = true)
            runCurrent()
            assertFalse("配置变化重建照现状：不按许可作废交回", running.isCompleted)
            page.destroy()
            assertEquals("onDestroy 兜底报浮层已消失", 1, gones)
        }

    private companion object {
        val FRONT = Any()
    }
}
