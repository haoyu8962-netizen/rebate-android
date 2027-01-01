package com.couli.feature.login

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 登录页出错时的表现（BR-ID-04、BR-TEXT-14 表 C）：真实 ViewModel、执行器与 ApiClient，只有服务端是本机假的。 */
class LoginFailureFeedbackTest {
    private val Login17aFixture.state get() = model.state.value

    private fun limited(seconds: Int): MockResponse =
        Login17aFixture.envelope(42901).setResponseCode(429).setHeader("Retry-After", seconds.toString())

    private fun disconnect() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

    /** 网关的错误页：有响应，但不是统一外壳。 */
    private fun gatewayPage() =
        MockResponse().setResponseCode(502).setHeader("Content-Type", "text/html").setBody("<html>Bad Gateway</html>")

    /** 文案替身返回「键 + 变量」，只比键。 */
    private fun Login17aFixture.assertToast(key: String) = assertTrue("$key：${state.toast}", checkNotNull(state.toast).startsWith(key))

    private fun Login17aFixture.requestFirstCode() {
        model.onGetCode()
        model.onConfirmAgree()
        settle()
    }

    private fun Login17aFixture.resendAfterCountdown() {
        advance(61_000)
        model.onResend()
        settle()
    }

    // ---- 发码限流

    @Test
    fun aLimitedNumberStaysLimitedAcrossNumberChangesAndEndsWithOneAnnouncement() {
        Login17aFixture().use { f ->
            f.sendAnswer = { limited(90) }
            f.requestFirstCode()
            assertEquals(LoginStep.PHONE, f.state.step)
            assertEquals(90, f.state.sendLimitedSec)
            assertNull("不弹轻提示", f.state.toast)
            assertEquals("收到时播报", "error.42901", f.state.announce)
            val announced = f.state.announceId

            f.model.onPhoneChange("13900139000")
            assertEquals("另一个号码没有限流", 0, f.state.sendLimitedSec)
            f.model.onPhoneChange("138 0013 8000")
            assertEquals("换回来限流还在", 90, f.state.sendLimitedSec)
            f.advance(60_000)
            assertEquals(30, f.state.sendLimitedSec)
            assertEquals("换号与等待途中都不播报", announced, f.state.announceId)

            f.advance(30_000)
            assertEquals(0, f.state.sendLimitedSec)
            assertEquals("手机号页等待走完也播报", "login.code.can_resend", f.state.announce)
            assertEquals(announced + 1, f.state.announceId)
            f.advance(1_000)
            assertEquals("只播一次", announced + 1, f.state.announceId)
            f.sendAnswer = { Login17aFixture.sent() }
            f.model.onGetCode()
            f.settle()
            assertEquals(LoginStep.CODE, f.state.step)
        }
    }

    @Test
    fun aLimitedResendKeepsTheTypedDigitsAndAnnouncesOnceWhenItEnds() {
        Login17aFixture().use { f ->
            f.enterCode()
            f.input("123", false)
            f.sendAnswer = { limited(40) }
            f.resendAfterCountdown()
            assertEquals(LoginStep.CODE, f.state.step)
            assertEquals("123", f.state.code)
            assertEquals(40, f.state.sendLimitedSec)
            assertNull(f.state.toast)
            assertEquals("error.42901", f.state.announce)
            val announced = f.state.announceId
            f.advance(40_000)
            assertEquals(0, f.state.sendLimitedSec)
            assertEquals("login.code.can_resend", f.state.announce)
            assertEquals(announced + 1, f.state.announceId)
        }
    }

    /** 发码成功后的 60 秒倒计时只在验证码页显示，回到手机号页走完不播报。 */
    @Test
    fun theOrdinaryCountdownIsNotAnnouncedOnThePhonePage() {
        Login17aFixture().use { f ->
            f.enterCode()
            f.model.onBackToPhone()
            val announced = f.state.announceId
            f.advance(61_000)
            assertEquals(0, f.state.resendSec)
            assertEquals(announced, f.state.announceId)
        }
    }

    // ---- 登录提交限流

    @Test
    fun aLimitedLoginKeepsTheCellsAndShowsTheWaitWithoutAToast() {
        Login17aFixture().use { f ->
            f.enterCode()
            f.input("123456", true)
            f.respond(42901, retryAfter = "30")
            assertEquals("123456", f.state.code)
            assertEquals(30, f.state.loginLimitedSec)
            assertNull(f.state.toast)
            assertEquals("error.42901", f.state.announce)
            f.advance(30_000)
            assertEquals(0, f.state.loginLimitedSec)
            f.input("654321", true)
            f.respond(0)
        }
    }

    // ---- 断网与服务端出错

    @Test
    fun aFailedLoginEmptiesTheCellsAndTheSameCodeCanBeSubmittedAgain() {
        listOf(
            { disconnect() } to "login.network_retry",
            { gatewayPage() } to "error.50001",
            { Login17aFixture.envelope(50001) } to "error.50001",
            { Login17aFixture.envelope(50401) } to "error.50401",
        ).forEach { (answer, key) ->
            Login17aFixture().use { f ->
                f.enterCode()
                f.loginAnswer = answer
                f.model.onCodeChange("123456")
                f.until("第一次提交") { f.logins.size == 1 }
                f.settle()
                assertEquals(key, LoginStep.CODE, f.state.step)
                assertEquals(key, "", f.state.code)
                assertFalse(key, f.state.loggingIn)
                f.assertToast(key)
                if (key == "error.50401") assertTrue("带追踪号", checkNotNull(f.state.toast).contains("123456"))
                f.model.onCodeChange("123456")
                f.until("重新输满再次提交") { f.logins.size == 2 }
                f.settle()
            }
        }
    }

    /** 没有等到响应与断连同一句。 */
    @Test
    fun aTimedOutLoginAsksToRetry() =
        kotlinx.coroutines.test.runTest {
            PendingInvite17cFixture(backgroundScope, timeoutMillis = 1_000L).use { f ->
                f.answer = { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
                assertEquals("login.network_retry", f.submit().textKey)
            }
        }

    @Test
    fun aLateFailureDoesNotEmptyTheCodeTypedMeanwhile() {
        Login17aFixture().use { f ->
            f.enterCode()
            f.input("111111", true)
            f.input("22222", false)
            f.respond(50001)
            assertEquals("22222", f.state.code)
        }
    }

    @Test
    fun aFailedSendStaysOnThePhonePageAndCanBeRetriedAtOnce() {
        listOf({ disconnect() } to "login.network_retry", { gatewayPage() } to "error.50001").forEach { (answer, key) ->
            Login17aFixture().use { f ->
                f.sendAnswer = answer
                f.requestFirstCode()
                f.assertToast(key)
                assertEquals(LoginStep.PHONE, f.state.step)
                assertEquals(Login17aFixture.PHONE, f.state.phone)
                assertFalse(f.state.sending)
                assertEquals(0, f.state.sendLimitedSec)
            }
        }
    }

    @Test
    fun aFailedThirdPartyLoginTellsNetworkFromServerErrors() {
        listOf({ disconnect() } to "login.network_retry", { gatewayPage() } to "error.50001").forEach { (answer, key) ->
            Login17aFixture().use { f ->
                f.oauthAnswer = answer
                f.model.onThirdParty("wechat")
                f.model.onConfirmAgree()
                f.until("拉起授权") { f.adapter.launches.get() == 1 }
                f.adapter.succeed()
                f.settle()
                f.assertToast(key)
            }
        }
    }

    // ---- 安全校验

    @Test
    fun aBlockedFirstSendOpensTheDialogAndKeepsTheNumber() {
        Login17aFixture().use { f ->
            f.sendAnswer = { Login17aFixture.envelope(44001) }
            f.requestFirstCode()
            assertEquals(LoginDialog.SEND_BLOCKED, f.state.dialog)
            assertEquals("error.44001", f.state.riskTitleKey)
            assertNull(f.state.toast)
            f.model.onDismissDialog()
            assertNull(f.state.dialog)
            assertEquals(LoginStep.PHONE, f.state.step)
            assertEquals(Login17aFixture.PHONE, f.state.phone)
            assertFalse(f.state.resendNeeded)
        }
    }

    @Test
    fun aBlockedResendLeavesTheEarlierCodeUsable() {
        Login17aFixture().use { f ->
            f.enterCode()
            f.input("123", false)
            f.sendAnswer = { Login17aFixture.envelope(44001) }
            f.resendAfterCountdown()
            assertEquals(LoginDialog.SEND_BLOCKED, f.state.dialog)
            f.model.onDismissDialog()
            assertEquals(LoginStep.CODE, f.state.step)
            assertEquals("123", f.state.code)
            assertFalse("旧码还有效，不说要重新获取", f.state.resendNeeded)
            f.input("123456", true)
            f.respond(0)
            assertEquals(listOf(LoginOutcome.LOGGED_IN), f.completed)
        }
    }

    @Test
    fun aBlockedRegistrationKeepsSayingTheCodeMustBeRequestedAgainUntilANewOneIsSent() {
        Login17aFixture().use { f ->
            f.enterCode()
            f.input("123456", true)
            f.respond(44001)
            assertEquals(LoginDialog.BLOCKED, f.state.dialog)
            assertEquals("", f.state.code)
            f.model.onDismissDialog()
            assertTrue(f.state.resendNeeded)
            assertTrue("倒计时继续", f.state.resendSec > 0)
            f.input("12", false)
            assertTrue("输入时说明还在", f.state.resendNeeded)
            f.sendAnswer = { limited(5) }
            f.resendAfterCountdown()
            assertTrue("没有发出新码，说明还在", f.state.resendNeeded)
            f.advance(5_000)
            f.sendAnswer = { Login17aFixture.sent() }
            f.model.onResend()
            f.settle()
            assertFalse(f.state.resendNeeded)
        }
    }

    // ---- 验证码在本机过期与超长粘贴

    @Test
    fun aLocallyExpiredCodeIsClearedAndSaysExpired() {
        Login17aFixture().use { f ->
            f.enterCode()
            f.advance(300_000)
            f.input("123456", false)
            assertEquals("", f.state.code)
            assertEquals("error.20003", f.state.codeError)
        }
    }

    @Test
    fun pastingSubmitsOnlyACompleteCode() {
        Login17aFixture().use { f ->
            f.enterCode()
            f.input("12", false)
            f.input("1212345678", false)
            assertEquals("放不下的粘贴不改格子", "12", f.state.code)
            f.input("12验证码 654321", true)
            assertEquals("654321", f.state.code)
            f.respond(20002)
            f.input("87654321", false)
            assertEquals("", f.state.code)
            assertEquals("没有新内容，错误说明还在", "error.20002", f.state.codeError)
            assertEquals(
                "654321",
                f.logins
                    .single()
                    .body["code"]
                    .toString()
                    .trim('"'),
            )
        }
    }
}
