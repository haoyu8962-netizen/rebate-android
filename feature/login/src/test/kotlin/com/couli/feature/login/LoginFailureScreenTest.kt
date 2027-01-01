package com.couli.feature.login

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.AGREEMENT_CIRCLE_TAG
import com.couli.core.designsystem.CouliTheme
import com.couli.generated.DefaultTexts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 真实登录页：按钮什么时候能点、限流和安全校验没通过时屏幕上看得到什么。文案取契约字典。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class LoginFailureScreenTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var f: Login17aFixture
    private var appeals = 0
    private val owner =
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }

    @Before
    fun show() {
        f = Login17aFixture(useTestMain = false, pumpMain = { shadowOf(Looper.getMainLooper()).idle() })
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = f.model as T
            }
        ViewModelProvider(owner, factory)[LoginViewModel::class.java]
        val actions = LoginPageActions(onCustomerService = { appeals += 1 })
        val config = LoginPageConfig(f.service, Texts, restricted = false, clock = { f.now }, actions = actions)
        rule.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { CouliTheme { LoginScreen(config) } }
        }
    }

    @After
    fun close() {
        owner.viewModelStore.clear()
        f.close()
    }

    private fun getCode() = rule.onNodeWithTag(LoginTags.GET_CODE)

    private fun typePhone(text: String) = rule.onNodeWithTag(LoginTags.PHONE).performTextReplacement(text)

    private fun tapGetCode() {
        rule.onNodeWithTag(AGREEMENT_CIRCLE_TAG, useUnmergedTree = true).performClick()
        getCode().performClick()
        f.settle()
        rule.waitForIdle()
    }

    private fun advance(millis: Long) {
        rule.runOnIdle { f.advance(millis) }
        rule.waitForIdle()
    }

    @Test
    fun theCodeButtonNeedsElevenDigitsAndAWrongRangeIsExplainedWithoutSending() {
        typePhone("1380013800")
        getCode().assertIsNotEnabled()
        typePhone("+86 138 0013 8000")
        getCode().assertIsEnabled()
        typePhone("12000000000")
        getCode().assertIsEnabled().performClick()
        f.settle()
        rule.onNodeWithText("请输入 11 位中国大陆手机号").assertIsDisplayed()
        rule.onNodeWithText(text("login.agree_confirm.title")).assertDoesNotExist()
        assertEquals(0, f.sends())
    }

    @Test
    fun aLimitedSendShowsTheReasonAndTheWaitUntilItEnds() {
        f.sendAnswer = { Login17aFixture.envelope(42901).setResponseCode(429).setHeader("Retry-After", "90") }
        tapGetCode()
        rule.onNodeWithTag(LoginTags.RATE_LIMITED).assertIsDisplayed().assertTextEquals("操作太频繁，请稍后再试")
        rule.onNodeWithText("2 分钟后可获取验证码").assertIsDisplayed()
        getCode().assertIsNotEnabled()
        advance(50_000)
        rule.onNodeWithText("40 秒后可获取验证码").assertIsDisplayed()
        advance(40_000)
        rule.onNodeWithTag(LoginTags.RATE_LIMITED).assertDoesNotExist()
        getCode().assertIsEnabled()
    }

    @Test
    fun aLimitedResendShowsTheReasonUnderTheCells() {
        tapGetCode()
        advance(61_000)
        f.sendAnswer = { Login17aFixture.envelope(42901).setResponseCode(429).setHeader("Retry-After", "3700") }
        rule.onNodeWithTag(LoginTags.RESEND).performClick()
        f.settle()
        rule.onNodeWithTag(LoginTags.RATE_LIMITED).assertIsDisplayed()
        rule.onNodeWithText("2 小时后可重新获取").assertIsDisplayed()
        // 回手机号页再继续输入：等待文字不能先闪回【重新获取】
        rule.onNodeWithTag(LoginTags.BACK).performClick()
        rule.onNodeWithTag(LoginTags.CONTINUE_CODE).performClick()
        rule.onNodeWithText("2 小时后可重新获取").assertIsDisplayed()
    }

    @Test
    fun aFailedLoginLeavesAnEmptyFocusedField() {
        tapGetCode()
        f.loginAnswer = { Login17aFixture.envelope(50001) }
        rule.onNodeWithTag(LoginTags.CODE).performTextInput("123456")
        f.until("登录请求") { f.logins.size == 1 }
        f.settle()
        rule.waitForIdle()
        rule
            .onNodeWithTag(LoginTags.CODE)
            .assertTextEquals("")
            .assertIsFocused()
            .assertIsEnabled()
    }

    @Test
    fun anOverlongPasteLeavesTheCellsAloneAndTypingContinues() {
        tapGetCode()
        val field = rule.onNodeWithTag(LoginTags.CODE)
        field.performTextInput("1")
        field.performTextInput("2")
        field.performTextInput("12345678")
        rule.waitForIdle()
        assertEquals("12", f.model.state.value.code)
        field.assertTextEquals("12")
        field.performTextInput("3")
        assertEquals("123", f.model.state.value.code)
        assertEquals(0, f.logins.size)
    }

    @Test
    fun aBlockedSendExplainsAndOffersAnAppeal() {
        f.sendAnswer = { Login17aFixture.envelope(44001) }
        tapGetCode()
        rule.onNodeWithText("操作未通过安全校验").assertIsDisplayed()
        rule.onNodeWithText(text("login.risk_blocked.desc_send")).assertIsDisplayed()
        rule.onNodeWithText("联系客服申诉").performClick()
        rule.onNodeWithText("操作未通过安全校验").assertDoesNotExist()
        assertEquals(1, appeals)
        rule.onNodeWithTag(LoginTags.PHONE).assertTextEquals(Login17aFixture.PHONE)
    }

    @Test
    fun aBlockedRegistrationLeavesTheHintAfterTheDialogCloses() {
        tapGetCode()
        f.loginAnswer = { Login17aFixture.envelope(44001) }
        rule.onNodeWithTag(LoginTags.CODE).performTextInput("123456")
        f.until("登录请求") { f.logins.size == 1 }
        f.settle()
        rule.onNodeWithText(text("login.risk_blocked.desc")).assertIsDisplayed()
        rule.onNodeWithText("login.risk_blocked.ok").performClick()
        rule.onNodeWithText("验证码需要重新获取").assertIsDisplayed()
        advance(61_000)
        rule.onNodeWithText("验证码需要重新获取").assertIsDisplayed()
        rule.onNodeWithTag(LoginTags.RESEND).performClick()
        f.settle()
        rule.waitForIdle()
        rule.onNodeWithTag(LoginTags.RESEND_NEEDED).assertDoesNotExist()
    }

    @Test
    fun aBlockedRegistrationLeavesNoWayBackToTheUsedCode() {
        tapGetCode()
        f.loginAnswer = { Login17aFixture.envelope(44001) }
        rule.onNodeWithTag(LoginTags.CODE).performTextInput("123456")
        f.until("登录请求") { f.logins.size == 1 }
        f.settle()
        rule.onNodeWithText("login.risk_blocked.ok").performClick()
        rule.onNodeWithTag(LoginTags.BACK).performClick()
        advance(1_000)
        rule.onNodeWithTag(LoginTags.PHONE).assertTextEquals(Login17aFixture.PHONE)
        rule.onNodeWithTag(LoginTags.CONTINUE_CODE).assertDoesNotExist()
    }

    @Test
    fun aBlockedResendKeepsTheEntryToTheEarlierCode() {
        tapGetCode()
        advance(61_000)
        f.sendAnswer = { Login17aFixture.envelope(44001) }
        rule.onNodeWithTag(LoginTags.RESEND).performClick()
        f.settle()
        rule.onNodeWithText("login.risk_blocked.ok").performClick()
        rule.onNodeWithTag(LoginTags.BACK).performClick()
        rule.onNodeWithTag(LoginTags.CONTINUE_CODE).assertIsDisplayed().performClick()
        rule.onNodeWithTag(LoginTags.CODE).assertIsDisplayed()
        assertEquals(LoginStep.CODE, f.model.state.value.step)
    }

    private fun text(key: String) = Texts.text(key)

    private object Texts : LoginTexts {
        override fun text(key: String): String = DefaultTexts.text(key) ?: key

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String = vars.entries.fold(text(key)) { value, (name, replacement) -> value.replace("{$name}", replacement) }
    }
}
