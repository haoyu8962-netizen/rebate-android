package com.couli.feature.login

import android.app.Application
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.AGREEMENT_CIRCLE_TAG
import com.couli.core.designsystem.CouliTheme
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class LoginPendingInviteScreenTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var fixture: Login17aFixture
    private val owner =
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }

    private fun show(
        restricted: Boolean = false,
        dark: Boolean = false,
    ) {
        fixture = Login17aFixture(restricted = restricted, useTestMain = false, pumpMain = { shadowOf(Looper.getMainLooper()).idle() })
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = fixture.model as T
            }
        ViewModelProvider(owner, factory)[LoginViewModel::class.java]
        val config =
            LoginPageConfig(
                fixture.service,
                Texts,
                restricted,
                oauth = fixture.oauth,
                thirdParty = fixture.config.thirdParty,
                clock = { fixture.now },
            )
        rule.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                CouliTheme(darkTheme = dark) { LoginScreen(config) }
            }
        }
    }

    @After
    fun close() {
        owner.viewModelStore.clear()
        fixture.close()
    }

    private fun setInvite(code: String) = rule.runOnIdle { fixture.service.pendingInvite.set(code) }

    private fun enterCode() {
        rule.onNodeWithTag(AGREEMENT_CIRCLE_TAG, useUnmergedTree = true).performClick()
        rule.onNodeWithTag(LoginTags.GET_CODE).performClick()
        fixture.until("验证码步") { fixture.model.state.value.step == LoginStep.CODE }
        rule.waitForIdle()
    }

    @Test
    fun noticeTracksSharedCodeAndRemovingItExcludesTheCodeFromSmsLogin() {
        show()
        rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertDoesNotExist()
        setInvite("K7M2QX")
        rule.onNodeWithText("已识别好友邀请码 K7M2QX").assertIsDisplayed()
        setInvite("P8N3RY")
        rule.onNodeWithText("已识别好友邀请码 K7M2QX").assertDoesNotExist()
        rule.onNodeWithText("已识别好友邀请码 P8N3RY").assertIsDisplayed()
        rule.onNodeWithTag(LoginTags.REMOVE_PENDING_INVITE).performClick()
        rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertDoesNotExist()
        assertNull(fixture.service.pendingInvite.peek())
        enterCode()
        rule.onNodeWithTag(LoginTags.CODE).performTextReplacement("123456")
        fixture.until("登录请求") { fixture.logins.isNotEmpty() }
        assertFalse("invite_code" in fixture.logins.single().body)
        fixture.respond(20002)
    }

    @Test
    fun removingTheNoticeReturnsFocusToThePhoneWithTouchExploration() {
        show()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val accessibility = shadowOf(application.getSystemService(AccessibilityManager::class.java))
        rule.runOnIdle { accessibility.setTouchExplorationEnabled(true) }
        try {
            setInvite("K7M2QX")
            rule.onNodeWithTag(LoginTags.REMOVE_PENDING_INVITE).performClick()
            rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertDoesNotExist()
            rule.onNodeWithTag(LoginTags.PHONE).assertIsFocused()
        } finally {
            rule.runOnIdle { accessibility.setTouchExplorationEnabled(false) }
        }
    }

    /** 对照：不移除时短信登录带上当前这一枚（BR-INV-04、BR-INV-06），上面「移除后不带」才说明移除真的起作用。 */
    @Test
    fun keepingTheNoticeSendsTheCodeWithSmsLogin() {
        show()
        setInvite("K7M2QX")
        enterCode()
        rule.onNodeWithTag(LoginTags.CODE).performTextReplacement("123456")
        fixture.until("登录请求") { fixture.logins.isNotEmpty() }
        assertEquals(JsonPrimitive("K7M2QX"), fixture.logins.single().body["invite_code"])
        fixture.respond(20002)
    }

    /** 移除后走第三方登录：授权准备与登录两个请求都不带邀请码，本机也不再留着。 */
    @Test
    fun removingTheNoticeExcludesTheCodeFromThirdPartyLogin() {
        show()
        setInvite("K7M2QX")
        rule.onNodeWithTag(LoginTags.REMOVE_PENDING_INVITE).performClick()
        rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertDoesNotExist()
        thirdPartyLogin()
        assertNull(fixture.service.pendingInvite.peek())
    }

    /** 没移除就走第三方登录：接口不收邀请码，请求里没有，码留在本机等绑定手机号之后用（BR-INV-03）。 */
    @Test
    fun thirdPartyLoginNeverCarriesTheCodeAndKeepsItForLater() {
        show()
        setInvite("K7M2QX")
        thirdPartyLogin()
        assertEquals("K7M2QX", fixture.service.pendingInvite.peek())
    }

    private fun thirdPartyLogin() {
        rule.onNodeWithTag(AGREEMENT_CIRCLE_TAG, useUnmergedTree = true).performScrollTo().performClick()
        rule.onNodeWithTag(LoginTags.OAUTH_PREFIX + "wechat").performScrollTo().performClick()
        fixture.until("拉起授权") { fixture.adapter.launches.get() == 1 }
        fixture.adapter.succeed()
        fixture.until("第三方登录请求") { fixture.requests.any { it.path == Login17aFixture.WECHAT } }
        fixture.settle()
        val sent = fixture.requests.filter { it.path == Login17aFixture.ATTEMPTS || it.path == Login17aFixture.WECHAT }
        assertEquals(listOf(Login17aFixture.ATTEMPTS, Login17aFixture.WECHAT), sent.map { it.path })
        sent.forEach { request ->
            val body = Json.parseToJsonElement(request.body.clone().readUtf8()).jsonObject
            assertFalse("${request.path} 不带邀请码", "invite_code" in body)
        }
    }

    @Test
    fun codeStepHidesNoticeAndReturningToPhoneShowsItAgain() {
        show()
        setInvite("K7M2QX")
        enterCode()
        rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertDoesNotExist()
        assertEquals("K7M2QX", fixture.service.pendingInvite.peek())
        rule.onNodeWithTag(LoginTags.BACK).performClick()
        rule.onNodeWithText("已识别好友邀请码 K7M2QX").assertIsDisplayed()
    }

    /** 输错验证码后邀请码放回：这一步不冒出提示（进来之前已提示过），再输一次照常带上，回手机号步看得到（BR-INV-04 细则）。 */
    @Test
    fun aWrongCodeKeepsTheInviteForTheNextLogin() {
        show()
        setInvite("K7M2QX")
        enterCode()
        rule.onNodeWithTag(LoginTags.CODE).performTextReplacement("123456")
        fixture.until("登录请求") { fixture.logins.isNotEmpty() }
        fixture.respond(20002)
        fixture.until("验证码错误") { fixture.model.state.value.codeError != null }
        rule.waitForIdle()
        assertEquals("K7M2QX", fixture.service.pendingInvite.peek())
        rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertDoesNotExist()
        rule.onNodeWithTag(LoginTags.CODE).performTextReplacement("654321")
        fixture.until("第二次登录请求") { fixture.logins.size == 2 }
        assertEquals(JsonPrimitive("K7M2QX"), fixture.logins.last().body["invite_code"])
        fixture.respond(20002)
        fixture.until("再次验证码错误") { fixture.model.state.value.codeError != null }
        rule.waitForIdle()
        rule.onNodeWithTag(LoginTags.BACK).performClick()
        rule.onNodeWithText("已识别好友邀请码 K7M2QX").assertIsDisplayed()
    }

    /** 停在验证码步时点了新的邀请链接：输满 6 位就会带着它登录，要当场看得到、能移除。 */
    @Test
    fun aNewCodeArrivingOnTheCodeStepIsShownAndCanBeRemoved() {
        show()
        setInvite("K7M2QX")
        enterCode()
        setInvite("P8N3RY")
        rule.onNodeWithText("已识别好友邀请码 P8N3RY").assertIsDisplayed()
        rule.onNodeWithTag(LoginTags.REMOVE_PENDING_INVITE).performClick()
        rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertDoesNotExist()
        assertEquals(null, fixture.service.pendingInvite.peek())
        assertEquals("还在验证码步", LoginStep.CODE, fixture.model.state.value.step)
    }

    @Test
    fun restrictedLoginKeepsTheCodeWithoutShowingIt() {
        show(restricted = true)
        setInvite("K7M2QX")
        rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertDoesNotExist()
        assertEquals("K7M2QX", fixture.service.pendingInvite.peek())
    }

    @Test
    @Config(qualifiers = "w320dp-h2400dp-xxhdpi", fontScale = 2f)
    fun narrowDarkPageKeepsTheCodeAndRemoveTargetReadable() {
        show(dark = true)
        setInvite("K7M2QX")
        val message = rule.onNodeWithText("已识别好友邀请码 K7M2QX", useUnmergedTree = true)
        val remove = rule.onNodeWithTag(LoginTags.REMOVE_PENDING_INVITE)
        val layout = mutableListOf<TextLayoutResult>()
        message.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        assertFalse(layout.single().hasVisualOverflow)
        val messageBounds = message.fetchSemanticsNode().boundsInRoot
        val removeNode = remove.fetchSemanticsNode()
        val target = removeNode.boundsInRoot
        val density = removeNode.layoutInfo.density.density
        assertTrue(target.width >= 48 * density && target.height >= 48 * density)
        assertFalse(messageBounds.overlaps(target))
        remove.assertContentDescriptionEquals("移除 已识别好友邀请码 K7M2QX").assertIsEnabled().performClick()
        rule.onNodeWithTag(LoginTags.PENDING_INVITE).assertDoesNotExist()
    }

    private object Texts : LoginTexts {
        override fun text(key: String): String = DefaultTexts.text(key) ?: Login17aFixture.Keys.text(key)

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String = vars.entries.fold(text(key)) { value, (name, replacement) -> value.replace("{$name}", replacement) }
    }
}
