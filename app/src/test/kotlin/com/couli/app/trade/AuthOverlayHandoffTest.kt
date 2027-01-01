package com.couli.app.trade

import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanSdkPort
import com.couli.core.tradejump.SdkBaichuanAdapter
import kotlinx.coroutines.CoroutineDispatcher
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
 * TB-APP-AUTH-AND 评审 r2 N1 / N4：透明中转页的请求交接、看门狗与「浮层已消失」（[AuthOverlayHandoff]，中转页 companion 照它做；接线由
 * AuthOverlayTimelineTest s04–s06 按源码钉住）。
 * - w01–w05（N1）：看门狗从拉起时开始计；中转页一直没来取请求，10 秒后丢掉请求、交回「本端没调起」，之后才建起来的中转页取不到请求；
 *   取走了的交给中转页自己判；中转页结束、拉起抛异常都摘掉看门狗；新一次拉起作废上一次没被取走的；
 * - g01–g02（N4）：「浮层已消失」每次拉起只交回一次（onPause 时已 finishing 报过，onDestroy 兜底不再报）；各次拉起互不影响；
 * - i01（N1）：真实适配层 + 交接：中转页没建起来，10 秒后 NotLaunched，单飞放开，同页再点照常调起；
 * - i02（D10-3917）：等 onResume 之后才拉起的，看门狗从真正拉起那一刻算。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthOverlayHandoffTest {
    private class Req(
        val name: String,
    )

    /** 手动推进的主线程延时。 */
    private class Clock {
        private class Task(
            val at: Long,
            val action: () -> Unit,
        )

        var now = 0L
        private val tasks = mutableListOf<Task>()

        fun post(
            delayMillis: Long,
            action: () -> Unit,
        ): () -> Unit {
            val task = Task(now + delayMillis, action)
            tasks += task
            return { tasks.remove(task) }
        }

        fun advance(millis: Long) {
            val target = now + millis
            while (true) {
                val next = tasks.filter { it.at <= target }.minByOrNull { it.at } ?: break
                tasks.remove(next)
                now = next.at
                next.action()
            }
            now = target
        }

        fun pending() = tasks.size
    }

    private val clock = Clock()
    private val events = mutableListOf<String>()
    private val handoff =
        AuthOverlayHandoff<Req>(
            postDelayed = clock::post,
            notLaunched = { events += "notLaunched ${it.name}" },
            gone = { events += "gone ${it.name}" },
        )

    // ---------------------------------------------------------------- N1：看门狗从拉起时开始计

    @Test
    fun w01_aTrampolineThatNeverStartsIsGivenUpTenSecondsAfterTheLaunch() {
        handoff.launch(Req("a"))
        clock.advance(AuthOverlayTimeline.WATCHDOG_MILLIS - 1)
        assertEquals("不到 10 秒不动作", emptyList<String>(), events)
        clock.advance(1)
        assertEquals("拉起 10 秒后中转页还没来取：交回本端没调起", listOf("notLaunched a"), events)
        assertNull("请求已丢掉：之后才建起来的中转页取不到，直接结束", handoff.take { events += "trampoline watchdog" })
        clock.advance(AuthOverlayTimeline.WATCHDOG_MILLIS * 3)
        assertEquals("只交回一次", listOf("notLaunched a"), events)
    }

    @Test
    fun w02_aTakenRequestLeavesTheWatchdogDecisionToTheTrampoline() {
        handoff.launch(Req("a"))
        clock.advance(4_000L)
        val taken = handoff.take { events += "trampoline watchdog" }
        assertEquals("a", taken?.request?.name)
        assertNull("只取一次", handoff.take { events += "second" })
        clock.advance(AuthOverlayTimeline.WATCHDOG_MILLIS - 4_000L - 1)
        assertEquals(emptyList<String>(), events)
        clock.advance(1)
        assertEquals("仍从拉起时算 10 秒（不从中转页 onCreate 重新算），由中转页照时序表判", listOf("trampoline watchdog"), events)
    }

    @Test
    fun w03_theEndOfTheTrampolineRemovesItsWatchdog() {
        handoff.launch(Req("a"))
        val taken = checkNotNull(handoff.take { events += "trampoline watchdog" })
        taken.release()
        assertEquals("看门狗已摘掉", 0, clock.pending())
        clock.advance(AuthOverlayTimeline.WATCHDOG_MILLIS * 2)
        assertEquals("中转页已结束：到时什么都不做", emptyList<String>(), events)
    }

    @Test
    fun w04_aLaunchThatThrowsDropsTheRequestAndItsWatchdog() {
        val a = Req("a")
        handoff.launch(a)
        handoff.abort(Req("other"))
        assertEquals("别的请求不动这一次", 1, clock.pending())
        handoff.abort(a)
        assertEquals(0, clock.pending())
        assertNull("请求已丢掉", handoff.take { events += "trampoline watchdog" })
        clock.advance(AuthOverlayTimeline.WATCHDOG_MILLIS * 2)
        assertEquals("startActivity 抛了异常已按 Failed 交回：看门狗不再报", emptyList<String>(), events)
    }

    @Test
    fun w05_aNewLaunchVoidsTheStaleUntakenOneAndGetsItsOwnTenSeconds() {
        handoff.launch(Req("a"))
        clock.advance(6_000L)
        handoff.launch(Req("b"))
        clock.advance(AuthOverlayTimeline.WATCHDOG_MILLIS - 1)
        assertEquals("上一次的看门狗已作废；新的一次从它自己拉起时算", emptyList<String>(), events)
        clock.advance(1)
        assertEquals(listOf("notLaunched b"), events)
    }

    // ---------------------------------------------------------------- N4：「浮层已消失」只报一次

    @Test
    fun g01_overlayGoneIsHandedBackOncePerLaunch() {
        handoff.launch(Req("a"))
        val taken = checkNotNull(handoff.take { })
        taken.overlayGone()
        assertEquals("中转页决定结束（onPause 时已 finishing）就报", listOf("gone a"), events)
        taken.overlayGone()
        taken.release()
        assertEquals("onDestroy 兜底：同一次拉起已报过的不再报（不把计时往后推）", listOf("gone a"), events)
    }

    @Test
    fun g02_aLateEndOfTheEarlierTrampolineOnlyTouchesItsOwnLaunch() {
        handoff.launch(Req("a"))
        val first = checkNotNull(handoff.take { events += "watchdog a" })
        handoff.launch(Req("b"))
        val second = checkNotNull(handoff.take { events += "watchdog b" })
        // 上一个中转页的 onDestroy 晚到（没经过 finishing 的 onPause）
        first.overlayGone()
        first.release()
        assertEquals("只报它自己那次", listOf("gone a"), events)
        clock.advance(AuthOverlayTimeline.WATCHDOG_MILLIS)
        assertEquals("新拉起那次的看门狗没被摘掉", listOf("gone a", "watchdog b"), events)
        second.overlayGone()
        assertEquals(listOf("gone a", "watchdog b", "gone b"), events)
    }

    // ---------------------------------------------------------------- N1：真实适配层

    /** 照 AlibcSdkPort.showAuth 的写法：拉起中转页前登记请求；看门狗放弃时按 CODE_NOT_LAUNCHED 交回。中转页从不建起来（后台启动被拦）。 */
    private class LaunchOnlyPort(
        private val handoff: () -> AuthOverlayHandoff<Req>,
    ) : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
        val notLaunched = mutableMapOf<String, () -> Unit>()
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
            val request = Req("show-$shows")
            notLaunched[request.name] = { onError(BaichuanSdkPort.CODE_NOT_LAUNCHED, null) }
            handoff().launch(request)
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) = onDone(true)
    }

    @Test
    fun i01_aTrampolineBlockedInTheBackgroundEndsAsNotLaunchedAndFreesTheSingleFlight() =
        runTest {
            val main = StandardTestDispatcher(testScheduler)
            val port = launchOnlyPort(main)
            val adapter = SdkBaichuanAdapter(port, activity = { FRONT }, currentUserId = { "u-1001" }, main = main)
            adapter.initialize()
            port.inits.single()()
            runCurrent()
            assertTrue(adapter.ready)

            val first = start(adapter)
            assertEquals("调起了（拉起中转页）", 1, port.shows)
            assertEquals("等结果期间同页再点：单飞忙碌", BaichuanAuthResult.NotLaunched, start(adapter).completed())
            assertEquals(1, port.shows)
            advanceTimeBy(AuthOverlayTimeline.WATCHDOG_MILLIS - 1)
            runCurrent()
            assertFalse("不到 10 秒：还在等", first.isCompleted)
            advanceTimeBy(1)
            runCurrent()
            assertEquals("中转页没建起来：10 秒后按本端没调起结束（不排除 sdk_token）", BaichuanAuthResult.NotLaunched, first.completed())
            start(adapter)
            assertEquals("单飞已放开：同页再点照常调起", 2, port.shows)
        }

    @Test
    fun i02_theWatchdogStartsAtTheRealLaunchNotWhileWaitingForTheResume() =
        runTest {
            val main = StandardTestDispatcher(testScheduler)
            val port = launchOnlyPort(main)
            var front: Any? = null
            val adapter = SdkBaichuanAdapter(port, activity = { front }, currentUserId = { "u-1001" }, main = main)
            adapter.initialize()
            port.inits.single()()
            runCurrent()
            val running = start(adapter)
            advanceTimeBy(1_500L)
            front = FRONT
            adapter.onActivityResumed()
            runCurrent()
            assertEquals("等到 onResume 才拉起", 1, port.shows)
            advanceTimeBy(AuthOverlayTimeline.WATCHDOG_MILLIS - 1)
            runCurrent()
            assertFalse("看门狗从真正拉起那一刻算，等待的 1.5 秒不算在内", running.isCompleted)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(BaichuanAuthResult.NotLaunched, running.completed())
        }

    /** 真实交接（主线程延时用虚拟时间）接在 [LaunchOnlyPort] 上。 */
    private fun TestScope.launchOnlyPort(main: CoroutineDispatcher): LaunchOnlyPort {
        lateinit var real: AuthOverlayHandoff<Req>
        val port = LaunchOnlyPort { real }
        real =
            AuthOverlayHandoff(
                postDelayed = { delayMillis, action ->
                    val job =
                        backgroundScope.launch(main) {
                            delay(delayMillis)
                            action()
                        }
                    val cancel: () -> Unit = { job.cancel() }
                    cancel
                },
                notLaunched = { port.notLaunched.getValue(it.name)() },
                gone = { },
            )
        return port
    }

    private fun TestScope.start(adapter: SdkBaichuanAdapter): Deferred<BaichuanAuthResult> {
        val job = backgroundScope.async { adapter.authorize(APP_KEY) }
        runCurrent()
        return job
    }

    private fun Deferred<BaichuanAuthResult>.completed(): BaichuanAuthResult {
        assertTrue("授权应已结束", isCompleted)
        return getCompleted()
    }

    private companion object {
        const val APP_KEY = "fixture-sdk-app-key"
        val FRONT = Any()
    }
}
