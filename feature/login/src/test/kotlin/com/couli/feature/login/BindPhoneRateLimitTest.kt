package com.couli.feature.login

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.generated.DefaultTexts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 绑手机页获取验证码得到 42901（BR-TEXT-14 细则「获取验证码被限流时的等待显示」，与登录页同一口径）。文案取契约字典。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class BindPhoneRateLimitTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var f: Login17aFixture
    private lateinit var page: BindPhone17aPage
    private val store = PageStore17a()
    private val state get() = page.model.state.value

    @Before
    fun show() {
        f = Login17aFixture(useTestMain = false, pumpMain = { shadowOf(Looper.getMainLooper()).idle() })
        page = BindPhone17aPage(f, Texts)
        store.own(page.model)
        rule.showPage(store) { BindPhoneScreen(page.config) }
    }

    @After
    fun close() {
        store.viewModelStore.clear()
        f.close()
    }

    private fun getCode() = rule.onNodeWithTag(BindPhoneTags.GET_CODE)

    private fun enterPhone(phone: String) {
        rule.onNodeWithTag(BindPhoneTags.PHONE).performTextReplacement(phone)
        rule.waitForIdle()
    }

    /** 点【获取验证码】并等到应答落到页面上。 */
    private fun tapGetCode() {
        val sent = f.sends()
        val settled = state.resultSeq
        getCode().performClick()
        f.until("发码应答已落地") { f.sends() == sent + 1 && state.resultSeq > settled }
        rule.waitForIdle()
    }

    private fun limitFor(
        seconds: Int,
        phone: String = PHONE,
    ) {
        f.sendAnswer = { Login17aFixture.envelope(42901).setResponseCode(429).setHeader("Retry-After", seconds.toString()) }
        enterPhone(phone)
        tapGetCode()
    }

    private fun advance(millis: Long) {
        rule.runOnIdle {
            f.now += millis
            page.model.onPageVisible()
        }
        rule.waitForIdle()
    }

    private fun assertReason(shown: Boolean) = rule.onAllNodesWithText("操作太频繁，请稍后再试").assertCountEquals(if (shown) 1 else 0)

    @Test
    fun theReasonStaysInsteadOfAToastUntilTheWaitEnds() {
        "123".forEach { rule.onNodeWithTag(BindPhoneTags.CODE).performTextInput(it.toString()) }
        limitFor(90)
        assertNull("不弹轻提示", state.toast)
        rule.mainClock.advanceTimeBy(3_000)
        assertReason(shown = true)
        getCode().assertIsNotEnabled()
        advance(89_000)
        assertReason(shown = true)
        advance(1_000)
        assertReason(shown = false)
        getCode().assertIsEnabled().assertTextEquals("获取验证码")
        assertEquals("号码保留", PHONE, textOf(BindPhoneTags.PHONE))
        assertEquals("已输入的几位保留", "123", textOf(BindPhoneTags.CODE))
        f.sendAnswer = { Login17aFixture.sent() }
        tapGetCode()
        assertEquals(2, f.sends())
    }

    @Test
    fun theWaitIsShownInSecondsThenMinutesThenHours() {
        val labels =
            listOf(40 to "40 秒后", 60 to "60 秒后", 61 to "2 分钟后", 3_599 to "60 分钟后", 3_600 to "1 小时后", 3_700 to "2 小时后")
        val shown =
            labels.mapIndexed { index, (seconds, _) ->
                limitFor(seconds, "1380013800$index")
                getCode().assertIsNotEnabled()
                textIn(getCode().fetchSemanticsNode().config)
            }
        assertEquals(labels.map { "${it.second}可重新获取" }, shown)
        enterPhone("13800138005")
        advance(3_660_000)
        getCode().assertTextEquals("40 秒后可重新获取")
    }

    @Test
    fun theLimitIsReadOutOnceWhenItStartsAndOnceWhenItEnds() {
        limitFor(90)
        assertEquals("操作太频繁，请稍后再试", state.announce)
        assertEquals(1, state.announceId)
        rule.runOnIdle { page.model.onGetCode() }
        rule.waitForIdle()
        advance(30_000)
        advance(30_000)
        assertEquals("等待途中不再播报", 1, state.announceId)
        assertEquals("等待途中不发请求", 1, f.sends())
        advance(30_000)
        assertEquals("可以重新获取验证码", state.announce)
        assertEquals(2, state.announceId)
        advance(1_000)
        assertEquals("只播一次", 2, state.announceId)
    }

    @Test
    fun theLimitFollowsTheNumberAndSwitchingNumbersReadsNothingOut() {
        limitFor(90)
        val announced = state.announceId
        enterPhone(OTHER)
        assertReason(shown = false)
        getCode().assertIsEnabled()
        enterPhone(PHONE)
        assertReason(shown = true)
        getCode().assertIsNotEnabled()
        enterPhone(OTHER)
        advance(90_000)
        enterPhone(PHONE)
        assertReason(shown = false)
        getCode().assertIsEnabled()
        assertEquals("换号与别的号码的等待走完都不播报", announced, state.announceId)
    }

    private fun textOf(tag: String): String =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text

    private fun textIn(config: androidx.compose.ui.semantics.SemanticsConfiguration): String =
        config[SemanticsProperties.Text].joinToString { it.text }

    private object Texts : LoginTexts {
        override fun text(key: String): String = DefaultTexts.text(key) ?: DRAFTS[key] ?: key

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String = vars.entries.fold(text(key)) { value, (name, replacement) -> value.replace("{$name}", replacement) }
    }

    private companion object {
        const val PHONE = "13800138000"
        const val OTHER = "13900139000"

        /** 契约字典里还没有的按钮文字。 */
        val DRAFTS = mapOf("login.get_code" to "获取验证码")
    }
}
