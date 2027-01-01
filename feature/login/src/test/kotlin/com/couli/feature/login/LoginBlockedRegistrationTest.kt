package com.couli.feature.login

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 注册提交被安全校验拦下（44001）之后（BR-ID-05：校验成功立即作废；BR-TEXT-14 表 C `login.code.resend_needed`）：这个号码的验证码已经
 * 用掉，要重新获取；重发的冷却时间不变。发码被拦不影响已收到的码。
 */
class LoginBlockedRegistrationTest {
    private val Login17aFixture.state get() = model.state.value

    /** 之后误发的登录请求立即得到应答，由断言报出来，不会卡在等应答上。 */
    private fun Login17aFixture.blockRegistration() {
        enterCode()
        input("123456", true)
        respond(44001)
        model.onDismissDialog()
        loginAnswer = { Login17aFixture.envelope(20002) }
    }

    @Test
    fun aCodeEnteredAgainIsNotSubmitted() {
        listOf("123456", "654321").forEach { code ->
            Login17aFixture().use { f ->
                f.blockRegistration()
                val entries = f.entries.get()
                f.model.onCodeChange(code)
                f.settle()
                assertEquals("再输 $code 不发登录请求", 1, f.logins.size)
                assertEquals("再输 $code 不发任何请求", entries, f.entries.get())
                assertTrue("仍说明要重新获取", f.state.resendNeeded)
            }
        }
    }

    @Test
    fun aCodeBeingTypedWhenTheAnswerArrivesIsNotSubmittedEither() {
        Login17aFixture().use { f ->
            f.enterCode()
            f.input("123456", true)
            f.input("65432", false)
            f.respond(44001)
            f.model.onDismissDialog()
            assertEquals("新输入的几位保留", "65432", f.state.code)
            f.loginAnswer = { Login17aFixture.envelope(20002) }
            f.model.onCodeChange("654321")
            f.settle()
            assertEquals(1, f.logins.size)
        }
    }

    @Test
    fun thePhonePageOffersNoEntryToTheUsedCode() {
        Login17aFixture().use { f ->
            f.blockRegistration()
            f.model.onBackToPhone()
            f.model.onPageVisible()
            assertEquals("没有可以继续输入的码", 0, f.state.issuedCodeSec)
            f.model.onContinueCode()
            f.settle()
            assertEquals(LoginStep.PHONE, f.state.step)
        }
    }

    @Test
    fun theResendWaitIsKeptAndANewCodeLogsIn() {
        Login17aFixture().use { f ->
            f.blockRegistration()
            assertEquals("冷却时间照旧", 60, f.service.resendRemainingSec(Login17aFixture.PHONE))
            f.model.onBackToPhone()
            f.advance(10_000)
            assertEquals(50, f.state.resendSec)
            f.model.onGetCode()
            f.settle()
            assertEquals("冷却期内不能提前发码", 1, f.sends())
            f.advance(50_000)
            f.model.onResend()
            f.settle()
            assertEquals(2, f.sends())
            assertEquals(LoginStep.CODE, f.state.step)
            f.loginAnswer = { Login17aFixture.success() }
            f.model.onCodeChange("654321")
            f.settle()
            assertEquals(listOf(LoginOutcome.LOGGED_IN), f.completed)
        }
    }

    @Test
    fun theCodeOfAnotherNumberStaysUsable() {
        Login17aFixture().use { f ->
            f.model.onPhoneChange(OTHER)
            f.enterCode()
            f.model.onBackToPhone()
            f.model.onPhoneChange(Login17aFixture.PHONE)
            f.blockRegistration()
            f.model.onBackToPhone()
            f.model.onPhoneChange(OTHER)
            assertTrue("另一个号码的码还在", f.state.issuedCodeSec > 0)
            f.model.onContinueCode()
            f.settle()
            assertEquals(LoginStep.CODE, f.state.step)
            assertEquals("不重新发码", 2, f.sends())
        }
    }

    private companion object {
        const val OTHER = "13900139000"
    }
}
