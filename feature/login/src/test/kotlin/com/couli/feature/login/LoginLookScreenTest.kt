package com.couli.feature.login

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.generated.DefaultTexts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 登录页新版外观里用户看得见的行为（design/specs/app-login.md）：输入框、协议句、提交中与失效、常驻提示、邀请奖励一句。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoginLookScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var f: Login17aFixture
    private lateinit var model: LoginViewModel
    private var opened = 0
    private var errorColor = 0
    private val rewards = MutableStateFlow<InviteReward?>(null)
    private val owner =
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }

    private fun show(
        phone: String = Login17aFixture.PHONE,
        restricted: Boolean = false,
        sessionExpired: Boolean = false,
        reward: InviteReward? = null,
    ) {
        rewards.value = reward
        f = Login17aFixture(restricted = restricted, useTestMain = false, pumpMain = { shadowOf(Looper.getMainLooper()).idle() })
        val config =
            LoginPageConfig(
                f.service,
                Texts,
                restricted,
                sessionExpired = sessionExpired,
                clock = { f.now },
                inviteReward = { rewards.value },
                inviteRewardChanges = rewards.map { it ?: Unit },
            )
        model = if (sessionExpired) LoginViewModel(config) else f.model
        model.onPhoneChange(phone)
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = model as T
            }
        ViewModelProvider(owner, factory)[LoginViewModel::class.java]
        rule.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                CouliTheme {
                    errorColor = CouliColors.statusErrorText.toArgb()
                    LoginScreen(config)
                }
            }
        }
        rule.waitForIdle()
    }

    @After
    fun close() {
        owner.viewModelStore.clear()
        f.close()
    }

    private fun phone() = rule.onNodeWithTag(LoginTags.PHONE)

    private fun code() = rule.onNodeWithTag(LoginTags.CODE)

    private fun toCodeStep() {
        rule.onNodeWithTag(LoginTags.AGREE).performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithTag(LoginTags.GET_CODE).performClick()
        f.until("验证码步") { f.model.state.value.step == LoginStep.CODE }
        rule.waitForIdle()
    }

    private fun submit(digits: String = "123456") {
        val before = f.logins.size
        code().performTextInput(digits)
        f.until("登录请求") { f.logins.size == before + 1 }
        rule.waitForIdle()
    }

    private fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun layoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    // ---- 手机号框

    @Test
    fun aPastedNumberKeepsOnlyTheElevenLocalDigits() {
        show(phone = "")
        listOf("+86 138 0013 8000", "8613800138000", "１３８００１３８０００", "138-0013-8000").forEach { raw ->
            phone().performTextReplacement(raw)
            rule.waitForIdle()
            phone().assertTextEquals(Login17aFixture.PHONE)
        }
        rule.onNodeWithText("+86").assertDoesNotExist()
    }

    @Test
    fun anUnfinishedOrInvalidNumberStaysAsTyped() {
        show(phone = "")
        listOf("138001380001", "+86 138", "12000000000", "1380013800a").forEach { raw ->
            phone().performTextReplacement(raw)
            rule.waitForIdle()
            phone().assertTextEquals(raw)
        }
    }

    @Test
    fun bothFieldsTellTheSystemWhatToFillIn() {
        show()
        phone().assertContentDescriptionEquals("login.phone.label").assert(fills(ContentType.PhoneNumber))
        toCodeStep()
        code().assert(fills(ContentType.SmsOtpCode))
    }

    private fun fills(type: ContentType) = SemanticsMatcher.expectValue(SemanticsProperties.ContentType, type)

    @Test
    fun anEmptyPhoneFieldIsFocusedOnceOnEntry() {
        show(phone = "")
        phone().assertIsFocused().performTextInput(Login17aFixture.PHONE)
        toCodeStep()
        rule.onNodeWithTag(LoginTags.BACK).performClick()
        phone().assertIsNotFocused()
    }

    @Test
    fun comingBackToAnEmptyPhoneFieldDoesNotFocusItAgain() {
        show(phone = "")
        phone().assertIsFocused().performTextInput(Login17aFixture.PHONE)
        toCodeStep()
        rule.runOnIdle { model.onPhoneChange("") }
        rule.onNodeWithTag(LoginTags.BACK).performClick()
        phone().assertIsNotFocused()
    }

    @Test
    fun aFilledPhoneFieldIsNotFocusedOnEntry() {
        show()
        phone().assertIsNotFocused()
    }

    @Test
    fun theScreenReaderKeepsItsPlaceOnEntry() {
        val manager = shadowOf(rule.activity.getSystemService(AccessibilityManager::class.java))
        manager.setTouchExplorationEnabled(true)
        try {
            show(phone = "")
            phone().assertIsNotFocused()
        } finally {
            manager.setTouchExplorationEnabled(false)
        }
    }

    // ---- 标题、常驻提示、系统返回

    @Test
    fun restrictedLoginOnlyOffersToLogIn() {
        show(restricted = true)
        rule.onNodeWithText("login.title.restricted").assertIsDisplayed()
        rule.onNodeWithText("login.title").assertDoesNotExist()
        rule.onNodeWithText("login.subtitle").assertDoesNotExist()
    }

    @Test
    fun anExpiredSessionStaysExplainedWithoutAToast() {
        show(sessionExpired = true)
        val notice = Texts.text(LoginService.SESSION_EXPIRED_KEY)
        rule.onNodeWithTag(LoginTags.SESSION_EXPIRED).assertIsDisplayed()
        rule.onNodeWithText(notice).assertIsDisplayed()
        assertNull(model.state.value.toast)
        assertEquals("读屏播报一次", notice to 1, model.state.value.let { it.announce to it.announceId })
        rule.mainClock.advanceTimeBy(10_000)
        rule.onNodeWithText(notice).assertIsDisplayed()
        assertTrue("提示在标题上面", bounds(LoginTags.SESSION_EXPIRED).bottom <= titleTop())
    }

    private fun titleTop() =
        rule
            .onNodeWithText("login.title")
            .fetchSemanticsNode()
            .boundsInRoot.top

    @Test
    fun openingLoginYourselfShowsNoExpiredNotice() {
        show()
        rule.onNodeWithTag(LoginTags.SESSION_EXPIRED).assertDoesNotExist()
    }

    @Test
    fun systemBackIsOnlyTakenOverOnTheCodeStep() {
        show()
        val dispatcher = rule.activity.onBackPressedDispatcher
        assertFalse("手机号页交给系统", dispatcher.hasEnabledCallbacks())
        toCodeStep()
        assertTrue(dispatcher.hasEnabledCallbacks())
        rule.runOnUiThread { dispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(LoginStep.PHONE, f.model.state.value.step)
        assertFalse(rule.activity.isFinishing)
    }

    // ---- 协议句

    @Test
    fun theAgreementNeverStartsALineWithPunctuation() = assertLineStarts()

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi")
    fun theAgreementNeverStartsALineWithPunctuationWhenNarrow() = assertLineStarts()

    @Test
    @Config(qualifiers = "w320dp-h2400dp-xxhdpi", fontScale = 2f)
    fun theAgreementNeverStartsALineWithPunctuationWhenNarrowAndLarge() = assertLineStarts()

    @Test
    @Config(qualifiers = "w390dp-h2400dp-xxhdpi", fontScale = 2f)
    fun theAgreementNeverStartsALineWithPunctuationWhenLarge() = assertLineStarts()

    private fun assertLineStarts() {
        show()
        val sentence = Texts.text("login.agree.text")
        val layout = layoutOf(sentence)
        assertFalse(layout.hasVisualOverflow)
        assertTrue("确实折行了", layout.lineCount > 1)
        (0 until layout.lineCount).forEach { line ->
            val first = sentence[layout.getLineStart(line)]
            assertFalse("第 ${line + 1} 行以「$first」开头", first in "，。、》")
        }
    }

    // ---- 验证码页

    @Test
    fun submittingReplacesTheRowAndLocksTheCellsWithoutMovingAnything() {
        show()
        toCodeStep()
        val before = bounds(LoginTags.HELP)
        submit()
        rule.onNodeWithText("login.code.checking").assertIsDisplayed()
        rule.onNodeWithTag(LoginTags.HELP).assertDoesNotExist()
        rule.onNodeWithTag(LoginTags.RESEND).assertDoesNotExist()
        val during = bounds(LoginTags.CHECKING)
        assertEquals(before.top, during.top, 1f)
        assertEquals("高度不跳", before.height, during.height, 1f)
        code().performTextReplacement("654321")
        code().assertTextEquals("123456").assertIsFocused()
        assertEquals(1, f.logins.size)
        f.respond(20002)
        rule.waitForIdle()
        rule.onNodeWithTag(LoginTags.HELP).assertIsDisplayed()
        code().assertTextEquals("").assertIsFocused().performTextInput("6")
        code().assertTextEquals("6")
    }

    @Test
    fun youCanStillGoBackWhileSubmitting() {
        show()
        toCodeStep()
        submit()
        rule.onNodeWithTag(LoginTags.BACK).performClick()
        assertEquals(LoginStep.PHONE, f.model.state.value.step)
    }

    @Test
    fun aWrongCodeIsAnErrorButAnExpiredOneIsNot() {
        show()
        toCodeStep()
        submit()
        f.respond(20002)
        rule.waitForIdle()
        rule.onNodeWithText(Texts.text("error.20002")).assertIsDisplayed()
        assertFalse(f.model.state.value.codeExpired)
        assertTrue("输错时格子标红", cellHasErrorBorder())
        submit("654321")
        f.respond(20003)
        rule.waitForIdle()
        rule.onNodeWithText(Texts.text("error.20003")).assertIsDisplayed()
        assertTrue(f.model.state.value.codeExpired)
        assertFalse("只是失效时格子不标红", cellHasErrorBorder())
    }

    /** Robolectric 里 captureToImage 等不到画面，直接让 View 画一遍再取这一格中线上的颜色。 */
    private fun cellHasErrorBorder(): Boolean {
        val node = rule.onNodeWithTag(LoginTags.CODE_CELL + 3, useUnmergedTree = true).fetchSemanticsNode()
        val view = (node.root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        val cell = node.boundsInRoot
        val y = cell.center.y.toInt()
        return (cell.left.toInt() until cell.right.toInt()).any { bitmap.getPixel(it, y) == errorColor }
    }

    @Test
    fun helpIsOnTheLeftOfTheCountdown() {
        show()
        toCodeStep()
        val help = bounds(LoginTags.HELP)
        val resend = bounds(LoginTags.RESEND)
        assertEquals("同一行", help.center.y, resend.center.y, 1f)
        assertTrue(help.right < resend.left)
    }

    @Test
    @Config(qualifiers = "w320dp-h2400dp-xxhdpi", fontScale = 2f)
    fun helpAndCountdownStackWhenTheyDoNotFit() {
        show()
        toCodeStep()
        assertTrue(bounds(LoginTags.HELP).bottom <= bounds(LoginTags.RESEND).top)
    }

    // ---- 邀请奖励

    @Test
    fun noRewardTextWithoutAnActiveReward() {
        show()
        invite()
        rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertIsDisplayed()
        rule.onNodeWithText("首单", substring = true).assertDoesNotExist()
        rule.onNodeWithTag(LoginTags.INVITE_REWARD_RULES).assertDoesNotExist()
    }

    @Test
    fun anActiveRewardIsExplainedNextToTheInvite() {
        show(reward = InviteReward("¥10") { opened += 1 })
        rule.onNodeWithText("首单", substring = true).assertDoesNotExist()
        invite()
        rule.onNodeWithText("首单结算后，你和好友各得 ¥10").assertIsDisplayed()
        rule.onNodeWithTag(LoginTags.INVITE_REWARD_RULES).performClick()
        assertEquals(1, opened)
    }

    @Test
    fun anOpenPageFollowsTheRewardWhenItChangesOrEnds() {
        show(reward = InviteReward("¥10", null))
        invite()
        rewardFollowsTheConfig()
    }

    /** 验证码步只给进来之后才收到的邀请显示卡片。 */
    @Test
    fun theCodeStepAlsoFollowsTheReward() {
        show(reward = InviteReward("¥10", null))
        toCodeStep()
        invite()
        rewardFollowsTheConfig()
    }

    private fun rewardFollowsTheConfig() {
        rule.onNodeWithText("首单结算后，你和好友各得 ¥10").assertIsDisplayed()
        rewards.value = InviteReward("¥5", null)
        rule.waitForIdle()
        rule.onNodeWithText("首单结算后，你和好友各得 ¥5").assertIsDisplayed()
        rewards.value = null
        rule.waitForIdle()
        rule.onNodeWithText("首单", substring = true).assertDoesNotExist()
        rewards.value = InviteReward("¥10", null)
        rule.waitForIdle()
        rule.onNodeWithText("首单结算后，你和好友各得 ¥10").assertIsDisplayed()
    }

    @Test
    fun aRewardWithoutARulesArticleHasNoButton() {
        show(reward = InviteReward("¥10", null))
        invite()
        rule.onNodeWithText("首单结算后，你和好友各得 ¥10").assertIsDisplayed()
        rule.onNodeWithTag(LoginTags.INVITE_REWARD_RULES).assertDoesNotExist()
    }

    @Test
    fun restrictedLoginNeverShowsTheReward() {
        show(restricted = true, reward = InviteReward("¥10", null))
        invite()
        rule.onNodeWithText("首单", substring = true).assertDoesNotExist()
    }

    private fun invite() {
        rule.runOnIdle { f.service.pendingInvite.set("K7M2QX") }
        rule.waitForIdle()
    }

    private object Texts : LoginTexts {
        private val links = mapOf("login.agree.agreement" to "《用户协议》", "login.agree.privacy" to "《隐私政策》")

        override fun text(key: String): String = DefaultTexts.text(key) ?: links[key] ?: key

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String = vars.entries.fold(text(key)) { value, (name, replacement) -> value.replace("{$name}", replacement) }
    }
}
