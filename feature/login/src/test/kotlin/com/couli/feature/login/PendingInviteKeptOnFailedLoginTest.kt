package com.couli.feature.login

import com.couli.core.network.PrivacyRaw
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 登录没成功时待绑定码放回还是清掉（BR-INV-04 细则「游客的待绑定码」，负责人 2026-12-23）：整次调用没写出过、验证码错误或过期的放回，
 * 其余不放回。真实 ApiClient 与 LoginService，服务端是本机假服务。
 */
class PendingInviteKeptOnFailedLoginTest {
    @Test
    fun wrongOrExpiredSmsCodeKeepsTheInviteAndTheNextLoginCarriesIt() =
        runTest {
            listOf(20002, 20003).forEach { code ->
                withInvite(backgroundScope) { f ->
                    f.answer = { PendingInvite17cFixture.envelope(code) }
                    repeat(2) { index ->
                        f.submit()
                        assertEquals("$code 第 ${index + 1} 次带码", INVITE, f.code(index))
                        assertEquals("$code 放回", INVITE, f.pending.peek())
                    }
                    f.answer = { PendingInvite17cFixture.success() }
                    assertEquals(LoginOutcome.LOGGED_IN, f.submit().stateRaw)
                    assertEquals(INVITE, f.code(2))
                    assertNull("登录成功后清掉", f.pending.peek())
                }
            }
        }

    @Test
    fun loginStoppedOnThePhoneKeepsTheInviteAndTheNextLoginCarriesIt() =
        runTest {
            withInvite(backgroundScope) { f ->
                f.deviceId = null
                assertEquals("service_error", f.submit().stateRaw)
                assertEquals("没有写出", 0, f.bodies.size)
                assertEquals(INVITE, f.pending.peek())
                f.deviceId = "fixture-device"
                f.answer = { PendingInvite17cFixture.success() }
                assertEquals(LoginOutcome.LOGGED_IN, f.submit().stateRaw)
                assertEquals(INVITE, f.code(0))
            }
        }

    @Test
    fun answeredWithAnotherErrorOrUnknownResultDoesNotPutTheInviteBack() =
        runTest {
            val answers =
                listOf(50001, 50401, 44001, 42901, 20001, 20004, 10007).map { "$it" to PendingInvite17cFixture.envelope(it) } +
                    listOf(
                        "登录成功但没有令牌" to PendingInvite17cFixture.envelope(0, "{}"),
                        "断连" to MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST),
                        "没有外壳" to MockResponse().setResponseCode(502).setBody("bad gateway"),
                    )
            answers.forEach { (label, answer) ->
                withInvite(backgroundScope) { f ->
                    f.answer = { answer }
                    assertNotEquals(label, LoginOutcome.LOGGED_IN, f.submit().stateRaw)
                    assertEquals(label, INVITE, f.code(0))
                    assertNull(label, f.pending.peek())
                }
            }
        }

    @Test
    fun timeoutDoesNotPutTheInviteBack() =
        runTest {
            withInvite(backgroundScope, timeoutMillis = 2_000L) { f ->
                f.answer = { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
                assertEquals("network_error", f.submit().stateRaw)
                assertEquals(INVITE, f.code(0))
                assertNull(f.pending.peek())
            }
        }

    /** 规则把断网归为结果未知，连接没建立起来的也一样（BR-INV-04 细则）。 */
    @Test
    fun noConnectionDoesNotPutTheInviteBack() =
        runTest {
            withInvite(backgroundScope) { f ->
                f.offline()
                assertEquals("network_error", f.submit().stateRaw)
                assertEquals(0, f.bodies.size)
                assertNull(f.pending.peek())
            }
        }

    @Test
    fun leavingThePageAfterTheRequestWentOutDoesNotPutTheInviteBack() =
        runTest {
            withInvite(backgroundScope) { f ->
                val (arrived, release) = f.hold(PendingInvite17cFixture.envelope(20002))
                val login = async { f.submit() }
                arrived.await()
                f.service.invalidateAttempt()
                assertEquals(LoginOutcome.STALE, login.await().stateRaw)
                release.countDown()
                assertEquals(INVITE, f.code(0))
                assertNull("作废尝试", f.pending.peek())
            }
            withInvite(backgroundScope) { f ->
                val (arrived, release) = f.hold(PendingInvite17cFixture.envelope(20002))
                val login = launch { f.submit() }
                arrived.await()
                login.cancel()
                release.countDown()
                login.join()
                assertEquals(INVITE, f.code(0))
                assertNull("协程被取消，拿不到结果", f.pending.peek())
            }
        }

    @Test
    fun leavingThePageBeforeTheRequestWentOutKeepsTheInvite() =
        runTest {
            withInvite(backgroundScope) { f ->
                val (arrived, release) = f.holdBeforeSending()
                val login = async { f.submit() }
                arrived.await()
                assertNull("码已取走", f.pending.peek())
                f.service.invalidateAttempt()
                release.countDown()
                assertEquals(LoginOutcome.STALE, login.await().stateRaw)
                assertEquals(0, f.bodies.size)
                assertEquals("作废尝试", INVITE, f.pending.peek())
            }
            withInvite(backgroundScope) { f ->
                lateinit var login: Job
                f.atEntry = { login.cancel() }
                login = launch { f.submit() }
                login.join()
                assertTrue(login.isCancelled)
                assertEquals("确实进了 ApiClient", 1, f.entries.size)
                assertEquals(0, f.bodies.size)
                assertEquals("协程被取消", INVITE, f.pending.peek())
            }
        }

    /** 第一次已写出、收到 10402；重新注册后设备标识又没了，重放没写出：整次调用仍算发出过。 */
    @Test
    fun aReplayStoppedOnThePhoneCountsAsSent() =
        runTest {
            withInvite(backgroundScope) { f ->
                var registrations = 0
                f.answer = { PendingInvite17cFixture.envelope(10402) }
                f.reRegister = {
                    registrations += 1
                    f.deviceId = null
                    true
                }
                val outcome = f.submit()
                assertEquals(1, registrations)
                assertEquals("最后一次是本机拦下，不是 10402 的结果", "", outcome.trace6)
                assertEquals(1, f.bodies.size)
                assertNull(f.pending.peek())
            }
        }

    /** 第一次已写出、收到 10401 校时重签；第二次发出前被本机拦下：仍算发出过。 */
    @Test
    fun aResendStoppedOnThePhoneCountsAsSent() =
        runTest {
            withInvite(backgroundScope) { f ->
                val serverTime = Instant.ofEpochMilli(System.currentTimeMillis() + 3_600_000L).atOffset(ZoneOffset.UTC)
                f.answer = {
                    f.privacy = PrivacyRaw.UNDECIDED
                    PendingInvite17cFixture.envelope(10401).setHeader("Date", DateTimeFormatter.RFC_1123_DATE_TIME.format(serverTime))
                }
                val outcome = f.submit()
                assertEquals("最后一次是本机拦下，不是 10401 的结果", "", outcome.trace6)
                assertEquals(1, f.bodies.size)
                assertNull(f.pending.peek())
            }
        }

    @Test
    fun changesMadeWhileTheRequestIsOutWinOverPuttingBack() =
        runTest {
            val changes =
                listOf<Triple<String, String?, (PendingInviteCode) -> Unit>>(
                    Triple("撤回同意 / 切换环境", null) { it.clear() },
                    Triple("点移除", null) { it.remove() },
                    Triple("新码", OTHER) { it.set(OTHER) },
                    Triple("新码后又移除", null) {
                        it.set(OTHER)
                        it.remove()
                    },
                    Triple("退出登录", null) { it.forfeitTaken() },
                )
            changes.forEach { (label, kept, change) ->
                withInvite(backgroundScope) { f ->
                    val (arrived, release) = f.hold(PendingInvite17cFixture.envelope(20002))
                    val login = async { f.submit() }
                    arrived.await()
                    change(f.pending)
                    release.countDown()
                    assertEquals(label, "code_error", login.await().stateRaw)
                    assertEquals(label, kept, f.pending.peek())
                }
            }
        }

    /** 撤回同意、切换环境先由网络层作废在途请求（没写出的会放回），再清容器：清理先到、后到，最终都是空的。 */
    @Test
    fun withdrawingConsentOrSwitchingEnvironmentBeforeTheRequestWentOutLeavesNoInvite() =
        runTest {
            val invalidations =
                listOf<Pair<String, (PendingInvite17cFixture) -> Unit>>(
                    "撤回同意" to { it.api.onPrivacyRevoked() },
                    "切换环境" to { it.api.onEnvironmentSwitching() },
                )
            invalidations.forEach { (label, invalidate) ->
                listOf(true, false).forEach { clearedFirst ->
                    withInvite(backgroundScope) { f ->
                        val (arrived, release) = f.holdBeforeSending()
                        val login = async { f.submit() }
                        arrived.await()
                        invalidate(f)
                        if (clearedFirst) f.pending.clear()
                        release.countDown()
                        assertEquals(label, LoginOutcome.STALE, login.await().stateRaw)
                        assertEquals(label, 0, f.bodies.size)
                        if (!clearedFirst) f.pending.clear()
                        assertNull("$label，清理先到 = $clearedFirst", f.pending.peek())
                    }
                }
            }
        }

    /** 对照 [leavingThePageBeforeTheRequestWentOutKeepsTheInvite]：同样没写出，只因是退出登录才不放回。 */
    @Test
    fun loggingOutBeforeTheRequestWentOutDoesNotPutTheInviteBack() =
        runTest {
            withInvite(backgroundScope) { f ->
                val (arrived, release) = f.holdBeforeSending()
                val login = async { f.submit() }
                arrived.await()
                f.service.logout()
                release.countDown()
                assertEquals(LoginOutcome.STALE, login.await().stateRaw)
                assertEquals(0, f.bodies.size)
                assertNull(f.pending.peek())
            }
        }

    @Test
    fun loggingOutLeavesAnUntakenCodeAlone() =
        runTest {
            withInvite(backgroundScope) { f ->
                f.service.logout()
                assertEquals(INVITE, f.pending.peek())
            }
        }

    @Test
    fun aRejectedNewCodeDoesNotBlockPuttingBackAndOneTakeIsPutBackOnlyOnce() {
        val pending = PendingInviteCode()
        assertNull("没有码可取", pending.takeForRequest())
        pending.set(INVITE)
        val taken = checkNotNull(pending.takeForRequest())
        assertNull(pending.takeForRequest())
        pending.set("bad")
        pending.putBack(taken)
        assertEquals(INVITE, pending.peek())
        pending.clear()
        pending.putBack(taken)
        assertNull(pending.peek())
    }

    private suspend fun withInvite(
        scope: CoroutineScope,
        timeoutMillis: Long = 30_000L,
        block: suspend (PendingInvite17cFixture) -> Unit,
    ) = PendingInvite17cFixture(scope, timeoutMillis).use { f ->
        f.pending.set(INVITE)
        block(f)
    }

    private companion object {
        const val INVITE = "K7M2QX"
        const val OTHER = "P8N3RY"
    }
}
