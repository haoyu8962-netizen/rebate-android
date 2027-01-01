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
 * SDK 回调排队到主线程、清理（会话结束、撤回同意、协程取消）排在它后面的那一瞬间：
 * 不拉起浮层、不交出令牌、不留晚到候选；没经过会话 reset 就换了账号也一样（Q5、F5、D10-3946 Z3）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SdkBaichuanAdapterEndedTest {
    private class Port : BaichuanSdkPort {
        lateinit var initialized: () -> Unit
        val logouts = mutableListOf<(Boolean) -> Unit>()
        val permits = mutableListOf<() -> Boolean>()
        val successes = mutableListOf<(String, String?) -> Unit>()
        val errors = mutableListOf<(Int, String?) -> Unit>()

        override fun init(
            onSuccess: () -> Unit,
            onFailure: (code: Int, msg: String?) -> Unit,
        ) {
            initialized = onSuccess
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
        ) {
            permits += permitted
            successes += onSuccess
            errors += onError
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) {
            logouts += onDone
        }
    }

    private val port = Port()
    private var user: String? = USER_A
    private val late = mutableListOf<BaichuanAuthResult.Token>()

    private fun TestScope.ready(): SdkBaichuanAdapter {
        val a =
            SdkBaichuanAdapter(
                port = port,
                activity = { this },
                currentUserId = { user },
                lateToken = { late.add(it) },
                main = StandardTestDispatcher(testScheduler),
                nowMillis = { testScheduler.currentTime },
            )
        a.initialize()
        port.initialized()
        runCurrent()
        return a
    }

    /** 点了授权，正等换人前的 logout。 */
    private fun TestScope.waitingForLogout(a: SdkBaichuanAdapter): Deferred<BaichuanAuthResult> {
        val running = backgroundScope.async { a.authorize("fixture-app-key") }
        runCurrent()
        assertEquals(1, port.logouts.size)
        return running
    }

    private fun TestScope.shown(a: SdkBaichuanAdapter): Deferred<BaichuanAuthResult> {
        val running = waitingForLogout(a)
        port.logouts.removeAt(0)(true)
        runCurrent()
        assertEquals(1, port.permits.size)
        assertTrue("前提都在：中转页可以弹", port.permits.single()())
        return running
    }

    private fun TestScope.cancelledBySilence(a: SdkBaichuanAdapter): Deferred<BaichuanAuthResult> {
        val running = shown(a)
        a.onOverlayGone()
        advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
        runCurrent()
        assertEquals(BaichuanAuthResult.Cancelled, running.getCompleted())
        return running
    }

    private fun success() = port.successes.single()("fixture-token", "7200")

    @Test
    fun aLogoutThatReturnsJustBeforeTheSessionEndsOpensNothing() =
        runTest {
            val a = ready()
            val running = waitingForLogout(a)
            port.logouts.single()(true)
            a.onSessionReset()
            runCurrent()
            assertEquals("不拉起", 0, port.permits.size)
            assertEquals(BaichuanAuthResult.NotLaunched, running.getCompleted())
        }

    @Test
    fun aLogoutThatReturnsAfterTheAccountChangedOpensNothing() =
        runTest {
            val a = ready()
            val running = waitingForLogout(a)
            user = USER_B
            port.logouts.single()(true)
            runCurrent()
            assertEquals("不替新账号拉起上一个人的授权", 0, port.permits.size)
            assertEquals(BaichuanAuthResult.NotLaunched, running.getCompleted())
        }

    @Test
    fun aLogoutThatReturnsJustBeforeTheCallerIsCancelledOpensNothing() =
        runTest {
            val a = ready()
            val running = waitingForLogout(a)
            port.logouts.single()(true)
            running.cancel()
            runCurrent()
            assertEquals(0, port.permits.size)
        }

    @Test
    fun theOverlayIsNotAllowedOnceTheAuthorizationIsOver() =
        runTest {
            val changed = ready()
            shown(changed)
            user = USER_B
            assertFalse("换了账号", port.permits.single()())
            user = USER_A
            assertTrue(port.permits.single()())
            changed.onSessionReset()
            assertFalse("会话已结束，清理还在排队", port.permits.single()())
        }

    @Test
    fun theOverlayIsNotAllowedOnceConsentIsWithdrawn() =
        runTest {
            val a = ready()
            shown(a)
            a.onConsentWithdrawn()
            assertFalse(port.permits.single()())
        }

    @Test
    fun aTokenQueuedJustBeforeTheSessionEndsIsNotHandedOver() =
        runTest {
            val a = ready()
            val running = shown(a)
            success()
            a.onSessionReset()
            runCurrent()
            assertEquals(BaichuanAuthResult.NotLaunched, running.getCompleted())
        }

    @Test
    fun aTokenQueuedJustBeforeConsentIsWithdrawnIsNotHandedOver() =
        runTest {
            val a = ready()
            val running = shown(a)
            success()
            a.onConsentWithdrawn()
            runCurrent()
            assertEquals(BaichuanAuthResult.NotLaunched, running.getCompleted())
        }

    @Test
    fun aLateTokenQueuedJustBeforeConsentIsWithdrawnIsDropped() =
        runTest {
            val a = ready()
            cancelledBySilence(a)
            success()
            a.onConsentWithdrawn()
            runCurrent()
            assertEquals(emptyList<BaichuanAuthResult.Token>(), late)
        }

    @Test
    fun aLateTokenForAnotherAccountIsDropped() =
        runTest {
            val a = ready()
            cancelledBySilence(a)
            user = USER_B
            success()
            runCurrent()
            assertEquals(emptyList<BaichuanAuthResult.Token>(), late)
        }

    @Test
    fun aCallerCancelledAtTheTimeoutLeavesNoLateCandidate() =
        runTest {
            val a = ready()
            val running = shown(a)
            a.onOverlayGone()
            runCurrent()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
            // 倒计时已到期、排在前面；此刻调用方取消，abandoned 排在它后面
            running.cancel()
            runCurrent()
            success()
            runCurrent()
            assertEquals("取消了的授权不再交出令牌", emptyList<BaichuanAuthResult.Token>(), late)
        }

    @Test
    fun anErrorQueuedJustBeforeTheSessionEndsIsNotAnSdkFailure() =
        runTest {
            val a = ready()
            val running = shown(a)
            port.errors.single()(-1, "fixture")
            a.onSessionReset()
            runCurrent()
            assertEquals("不算 SDK 报错，新会话不排除 sdk_token", BaichuanAuthResult.NotLaunched, running.getCompleted())
        }

    @Test
    fun afterConsentIsWithdrawnTheSdkIsCalledOnceMoreAndNeverAgain() =
        runTest {
            val a = ready()
            shown(a)
            a.onConsentWithdrawn()
            runCurrent()
            assertEquals("撤回时清掉 SDK 里的登录态", 1, port.logouts.size)
            // 清理重试、随后会话转成游客
            a.onConsentWithdrawn()
            a.onSessionReset()
            runCurrent()
            assertEquals("之后本进程不再碰 SDK", 1, port.logouts.size)
        }

    private companion object {
        const val USER_A = "fixture-user-a"
        const val USER_B = "fixture-user-b"
    }
}
