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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND D10-3917（评审 r2 N1 的续）：拉起请求到达时没有前台（RESUMED）Activity，不立刻 NotLaunched，一次性等下一次 onResume 再拉起，
 * 最多 2000 ms。典型是 30104 恢复后自动起的第二轮：中转页 onPause 排在凑狸页面 onResume 之前。
 * - rw01–rw02：1999 ms 回来照常调起、恰一次，等待期间不碰 SDK、同页再点 busy；2000 ms 没回来 NotLaunched、单飞放开、之后 onResume 不再拉起；
 * - rw03–rw07：等待期间会话 reset、撤回同意、换账号、协程取消（页面离开）、发起页许可作废：结束，之后的 onResume 都不拉起；
 * - rw18–rw21（D10-3929）：许可与 2000 ms 的边界、logout 期间许可作废；
 * - rw08–rw09、rw15–rw17：reset、撤回、协程取消与 onResume 前后脚到（真正拉起之前），也不拉起、不 logout；
 * - rw10–rw12：先等、再换人先 logout；logout 回来时才没有前台 Activity 的也等，回来不再 logout 一遍；一次授权只等一次；
 * - rw13：onResume 到了、继续那一刻又没有前台 Activity：NotLaunched；rw14：没在等的 onResume 不拉起。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SdkBaichuanAdapterResumeWaitTest {
    private class Port : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
        val events = mutableListOf<String>()
        val heldLogouts = mutableListOf<(Boolean) -> Unit>()
        val successes = mutableListOf<(String, String?) -> Unit>()
        var holdLogout = false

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
            events += "showAuth"
            successes += onSuccess
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) {
            events += "logout"
            if (holdLogout) heldLogouts += onDone else onDone(true)
        }

        fun shows() = events.count { it == "showAuth" }
    }

    private val port = Port()
    private val front = Any()
    private var activity: Any? = front
    private var user: String? = "u-1001"

    private fun TestScope.ready(): SdkBaichuanAdapter {
        val a =
            SdkBaichuanAdapter(
                port = port,
                activity = { activity },
                currentUserId = { user },
                main = StandardTestDispatcher(testScheduler),
                nowMillis = { testScheduler.currentTime },
            )
        a.initialize()
        port.inits.last()()
        runCurrent()
        assertTrue(a.ready)
        return a
    }

    /** [permit] 非 null 时带在协程上下文里（同 TaobaoAuthFlow）。 */
    private fun TestScope.start(
        a: SdkBaichuanAdapter,
        permit: (() -> Boolean)? = null,
    ): Deferred<BaichuanAuthResult> {
        val job = backgroundScope.async(permit?.let { BaichuanLaunchPermit(it) } ?: EmptyCoroutineContext) { a.authorize(APP_KEY) }
        runCurrent()
        return job
    }

    /** 第一轮拿到令牌（同一用户之后不再 logout），然后凑狸页面还没 onResume、第二轮就到了。 */
    private fun TestScope.secondRound(
        a: SdkBaichuanAdapter,
        permit: (() -> Boolean)? = null,
    ): Deferred<BaichuanAuthResult> {
        start(a)
        a.onActivityPaused()
        port.successes.last()("tok-1", "7200")
        runCurrent()
        activity = null
        port.events.clear()
        return start(a, permit)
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

    private fun Deferred<BaichuanAuthResult>.assertNotLaunched(message: String) {
        assertTrue("$message：授权应已结束", isCompleted)
        assertEquals(message, BaichuanAuthResult.NotLaunched, getCompleted())
    }

    /** 之后回到前台、再等多久都不再碰 SDK 的授权。 */
    private fun TestScope.assertNeverLaunches(
        a: SdkBaichuanAdapter,
        message: String,
    ) {
        resume(a)
        pass(SdkBaichuanAdapter.RESUME_WAIT_MILLIS * 3)
        a.onActivityResumed()
        runCurrent()
        assertEquals("$message：之后的 onResume 不拉起", 0, port.shows())
    }

    @Test
    fun rw01_aResumeAt1999MillisLaunchesExactlyOnce() =
        runTest {
            val a = ready()
            val running = secondRound(a)
            pass(SdkBaichuanAdapter.RESUME_WAIT_MILLIS - 1)
            assertEquals("等待期间不碰 SDK", emptyList<String>(), port.events)
            assertFalse(running.isCompleted)
            start(a).assertNotLaunched("等待期间同页再点：busy")
            resume(a)
            assertEquals("第 1999 ms 回到前台：调起", listOf("showAuth"), port.events)
            a.onActivityPaused()
            a.onActivityResumed()
            pass(SdkBaichuanAdapter.RESUME_WAIT_MILLIS * 2)
            assertEquals("恰一次", listOf("showAuth"), port.events)
            assertFalse("等待的 2 秒不再生效，等 SDK 结果", running.isCompleted)
            port.successes.last()("tok-2", "7200")
            runCurrent()
            assertEquals("第二轮的令牌照常交回", "tok-2", (running.getCompleted() as? BaichuanAuthResult.Token)?.accessToken)
        }

    @Test
    fun rw02_noResumeIn2000MillisIsNotLaunchedAndFreesTheSingleFlight() =
        runTest {
            assertEquals("D10-3917：最多等 2000 ms", 2_000L, SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            val a = ready()
            val running = secondRound(a)
            pass(1_999L)
            assertFalse(running.isCompleted)
            pass(1)
            running.assertNotLaunched("2000 ms 没回前台")
            assertNeverLaunches(a, "超时")
            start(a)
            assertEquals("单飞已放开：再点照常调起", 1, port.shows())
        }

    @Test
    fun rw03_aSessionResetEndsTheWait() =
        runTest {
            val a = ready()
            val running = secondRound(a)
            a.onSessionReset()
            runCurrent()
            running.assertNotLaunched("会话结束")
            assertNeverLaunches(a, "会话结束")
        }

    @Test
    fun rw04_aWithdrawalEndsTheWait() =
        runTest {
            val a = ready()
            val running = secondRound(a)
            a.onConsentWithdrawn()
            runCurrent()
            running.assertNotLaunched("撤回同意")
            assertNeverLaunches(a, "撤回同意")
        }

    @Test
    fun rw05_anAccountSwitchWithoutAResetIsCaughtOnTheResume() =
        runTest {
            val a = ready()
            val running = secondRound(a)
            user = "u-2002"
            resume(a)
            running.assertNotLaunched("换了账号（没走 reset）")
            assertNeverLaunches(a, "换账号")
        }

    @Test
    fun rw06_leavingThePageEndsTheWait() =
        runTest {
            val a = ready()
            val running = secondRound(a)
            running.cancel()
            runCurrent()
            assertNeverLaunches(a, "协程取消（页面离开）")
            start(a)
            assertEquals("单飞已放开", 1, port.shows())
        }

    @Test
    fun rw07_aRevokedLaunchPermitIsCaughtOnTheResume() =
        runTest {
            val a = ready()
            var allowed = true
            val running = secondRound(a) { allowed }
            allowed = false
            resume(a)
            assertEquals("发起页的许可已作废：NotPermitted，不是 NotLaunched", BaichuanAuthResult.NotPermitted, running.getCompleted())
            assertNeverLaunches(a, "许可作废")
        }

    @Test
    fun rw08_aResetQueuedBeforeTheResumeWins() =
        runTest {
            val a = ready()
            val running = secondRound(a)
            activity = front
            a.onSessionReset()
            a.onActivityResumed()
            runCurrent()
            running.assertNotLaunched("reset 已排在前面")
            assertEquals("只有 reset 自己的 logout", listOf("logout"), port.events)
        }

    @Test
    fun rw09_aWithdrawalBetweenTheResumeAndTheLaunchIsCaught() =
        runTest {
            val a = ready()
            val running = secondRound(a)
            activity = front
            a.onActivityResumed()
            a.onConsentWithdrawn()
            runCurrent()
            running.assertNotLaunched("继续之前再核就绪")
            assertEquals(0, port.shows())
        }

    @Test
    fun rw10_aFirstAuthorizationWaitsBeforeTheLogout() =
        runTest {
            val a = ready()
            activity = null
            start(a)
            assertEquals("等待期间不 logout", emptyList<String>(), port.events)
            resume(a)
            assertEquals("回来后照原来的次序", listOf("logout", "showAuth"), port.events)
        }

    @Test
    fun rw11_losingTheForegroundDuringTheLogoutAlsoWaitsAndDoesNotLogOutTwice() =
        runTest {
            val a = ready()
            port.holdLogout = true
            val running = start(a)
            activity = null
            port.heldLogouts.single()(true)
            pass(1_999L)
            assertFalse(running.isCompleted)
            resume(a)
            assertEquals(listOf("logout", "showAuth"), port.events)
        }

    @Test
    fun rw12_oneAuthorizationWaitsOnlyOnce() =
        runTest {
            val a = ready()
            port.holdLogout = true
            activity = null
            val running = start(a)
            resume(a)
            assertEquals(listOf("logout"), port.events)
            activity = null
            port.heldLogouts.single()(true)
            runCurrent()
            running.assertNotLaunched("已等过一次：不再等")
            assertNeverLaunches(a, "只等一次")
        }

    @Test
    fun rw13_aResumeThatIsLostAgainBeforeTheLaunchIsNotLaunched() =
        runTest {
            val a = ready()
            val running = secondRound(a)
            // onResume 到了，但继续那一刻又进了 onPause
            a.onActivityResumed()
            runCurrent()
            running.assertNotLaunched("继续那一刻没有前台 Activity")
            assertNeverLaunches(a, "又离开")
        }

    @Test
    fun rw14_aResumeWithNobodyWaitingLaunchesNothing() =
        runTest {
            val a = ready()
            port.holdLogout = true
            start(a)
            a.onActivityResumed()
            runCurrent()
            assertEquals("在等 logout、不在等 onResume：不拉起", listOf("logout"), port.events)
        }

    @Test
    fun rw15_aWithdrawalBeforeTheFirstLogoutTouchesNothing() =
        runTest {
            val a = ready()
            activity = null
            val running = start(a)
            activity = front
            a.onActivityResumed()
            a.onConsentWithdrawn()
            runCurrent()
            running.assertNotLaunched("撤回同意：继续之前再核就绪")
            assertEquals("撤回之后不碰 SDK（连换人先 logout 也不做）", emptyList<String>(), port.events)
        }

    @Test
    fun rw16_aCancellationQueuedBeforeTheResumeWins() =
        runTest {
            val a = ready()
            val running = secondRound(a)
            running.cancel()
            activity = front
            a.onActivityResumed()
            runCurrent()
            assertEquals("页面离开已排在前面：不拉起", 0, port.shows())
        }

    @Test
    fun rw17_aResetBetweenTheResumeAndTheLaunchIsCaughtEvenAfterTheLogout() =
        runTest {
            val a = ready()
            port.holdLogout = true
            val running = start(a)
            activity = null
            port.heldLogouts.single()(true)
            runCurrent()
            activity = front
            a.onActivityResumed()
            a.onSessionReset()
            runCurrent()
            running.assertNotLaunched("继续之前会话已 reset")
            assertEquals("不拉起，也不再 logout（没调起过 TopAuth）", listOf("logout"), port.events)
        }

    @Test
    fun rw18_aPermitRevokedDuringTheLogoutIsCaughtEvenWhenBackInTheForeground() =
        runTest {
            val a = ready()
            port.holdLogout = true
            var allowed = true
            val running = start(a) { allowed }
            // logout 期间进过后台（许可撤销），logout 回来之前已回到前台：current 有值、不用等
            allowed = false
            port.heldLogouts.single()(true)
            runCurrent()
            assertEquals(BaichuanAuthResult.NotPermitted, running.getCompleted())
            assertNeverLaunches(a, "许可已作废")
            port.holdLogout = false
            start(a) { true }
            assertEquals("单飞已放开，用户再点照常调起", 1, port.shows())
        }

    @Test
    fun rw19_aRevokedPermitStillWaitsTheFull2000MillisAndTimesOutAsNotLaunched() =
        runTest {
            val a = ready()
            val running = secondRound(a) { false }
            pass(1_999L)
            assertFalse("许可作废也等满 2000 ms（没 RESUMED 一律等）", running.isCompleted)
            pass(1)
            running.assertNotLaunched("没等到前台：超时是 NotLaunched，不是 NotPermitted")
        }

    @Test
    fun rw20_aRevokedPermitBackAt1999MillisIsNotPermitted() =
        runTest {
            val a = ready()
            val running = secondRound(a) { false }
            pass(1_999L)
            resume(a)
            assertEquals("等到了前台、许可不在：NotPermitted", BaichuanAuthResult.NotPermitted, running.getCompleted())
            assertEquals(0, port.shows())
        }

    @Test
    fun rw21_aRevokedPermitOnTheFirstAuthorizationDoesNotEvenLogOut() =
        runTest {
            val a = ready()
            activity = null
            val running = start(a) { false }
            resume(a)
            assertEquals(BaichuanAuthResult.NotPermitted, running.getCompleted())
            assertEquals("不碰 SDK", emptyList<String>(), port.events)
        }

    private companion object {
        const val APP_KEY = "fixture-sdk-app-key"
    }
}
