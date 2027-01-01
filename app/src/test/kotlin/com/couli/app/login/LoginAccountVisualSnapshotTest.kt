@file:Suppress("MagicNumber")

package com.couli.app.login

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.SessionScopeRaw
import com.couli.core.network.UpdateRaw
import com.couli.feature.login.AfterLoginUpdate
import com.couli.feature.login.BindPhoneHost
import com.couli.feature.login.BindPhoneOwner
import com.couli.feature.login.BindPhonePageConfig
import com.couli.feature.login.BindPhoneScreen
import com.couli.feature.login.BindPhoneService
import com.couli.feature.login.BindPhoneTags
import com.couli.feature.login.InviteReward
import com.couli.feature.login.LegalVersions
import com.couli.feature.login.LoginHost
import com.couli.feature.login.LoginPageConfig
import com.couli.feature.login.LoginScreen
import com.couli.feature.login.LoginService
import com.couli.feature.login.LoginTags
import com.couli.feature.login.PendingInviteCode
import com.couli.feature.login.PhoneBindingState
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 登录页各状态、绑手机页限流的截图（app/src/test/snapshots/login-v/）。真实页面、执行器与文案，只有服务端是本机假的，每张都经真实
 * 点击和输入到达。类名以 AccountVisualSnapshotTest 结尾，落进 verify.sh 已有的一步。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoginAccountVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var server: MockWebServer
    private var now = 1_790_000_000_000L

    private val release = CountDownLatch(1)

    @Volatile private var sendAnswer: () -> MockResponse = { envelope(0, """{"resend_after_sec":60,"expires_in_sec":300}""") }

    @Volatile private var loginAnswer: () -> MockResponse = { envelope(50001) }

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = if (request.path == SMS) sendAnswer() else loginAnswer()
            }
        server.start()
    }

    @After
    fun stop() {
        release.countDown()
        server.shutdown()
    }

    // ---- 手机号页

    @Test
    fun phoneStart() {
        show()
        shot("Login-start-light")
    }

    @Test
    fun phoneStartDark() {
        show(dark = true)
        shot("Login-start-dark")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun phoneStartNarrow() {
        show()
        shot("Login-start-w320-light")
    }

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi", fontScale = 2f)
    fun phoneStartLargeNarrow() {
        show()
        shot("Login-start-font200-w320-light")
    }

    @Test
    @Config(fontScale = 2f)
    fun phoneStartLarge() {
        show()
        shot("Login-start-font200-light")
    }

    @Test
    fun phoneAgreed() {
        show()
        node(LoginTags.PHONE).performTextReplacement(PHONE)
        agree()
        shot("Login-agreed-light")
    }

    @Test
    fun phoneAgreedDark() {
        show(dark = true)
        node(LoginTags.PHONE).performTextReplacement(PHONE)
        agree()
        shot("Login-agreed-dark")
    }

    @Test
    fun phoneInvalid() {
        show()
        node(LoginTags.PHONE).performTextReplacement("12000000000")
        node(LoginTags.GET_CODE).performClick()
        shot("Login-invalid-light")
    }

    @Test
    fun phoneRestricted() {
        show(restricted = true)
        shot("Login-restricted-light")
    }

    @Test
    fun sessionExpired() {
        show(sessionExpired = true)
        shot("Login-session-expired-light")
    }

    @Test
    fun sessionExpiredDark() {
        show(dark = true, sessionExpired = true)
        shot("Login-session-expired-dark")
    }

    @Test
    fun pendingInvite() {
        show(invite = "K7M2QX")
        shot("Login-invite-light")
    }

    @Test
    fun pendingInviteReward() {
        show(invite = "K7M2QX", reward = InviteReward("¥10") {})
        shot("Login-invite-reward-light")
    }

    @Test
    fun pendingInviteRewardDark() {
        show(dark = true, invite = "K7M2QX", reward = InviteReward("¥10") {})
        shot("Login-invite-reward-dark")
    }

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi", fontScale = 2f)
    fun pendingInviteRewardLargeNarrow() {
        show(invite = "K7M2QX", reward = InviteReward("¥10") {})
        shot("Login-invite-reward-font200-w320-light")
    }

    @Test
    fun confirm() {
        confirmOnPhonePage()
        shot("Login-confirm-light")
    }

    @Test
    fun confirmDark() {
        confirmOnPhonePage(dark = true)
        shot("Login-confirm-dark")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi", fontScale = 2f)
    fun confirmLargeNarrow() {
        confirmOnPhonePage()
        shot("Login-confirm-font200-w320-light")
    }

    @Test
    fun phoneIncomplete() {
        show()
        node(LoginTags.PHONE).performTextReplacement("1380013800")
        shot("Login-incomplete-light")
    }

    @Test
    fun phoneLimited() {
        limitedOnPhonePage()
        shot("Login-limited-light")
    }

    @Test
    fun phoneLimitedDark() {
        limitedOnPhonePage(dark = true)
        shot("Login-limited-dark")
    }

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi", fontScale = 2f)
    fun phoneLimitedLargeNarrow() {
        limitedOnPhonePage()
        shot("Login-limited-font200-w320-light")
    }

    @Test
    fun sendBlocked() {
        sendAnswer = { envelope(44001) }
        show()
        getCode()
        waitForText("操作未通过安全校验")
        shot("Login-send-blocked-light")
    }

    // ---- 验证码页

    @Test
    fun codeEmpty() {
        toCodePage()
        shot("LoginCode-empty-light")
    }

    @Test
    fun codeEmptyDark() {
        toCodePage(dark = true)
        shot("LoginCode-empty-dark")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun codeEmptyNarrow() {
        toCodePage()
        shot("LoginCode-empty-w320-light")
    }

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi", fontScale = 2f)
    fun codeEmptyLargeNarrow() {
        toCodePage()
        shot("LoginCode-empty-font200-w320-light")
    }

    @Test
    fun codeSubmitting() {
        submitting()
        shot("LoginCode-submitting-light")
        release.countDown()
    }

    @Test
    fun codeSubmittingDark() {
        submitting(dark = true)
        shot("LoginCode-submitting-dark")
        release.countDown()
    }

    @Test
    fun codeWrong() {
        answered(20002, "验证码错误，请重新输入")
        shot("LoginCode-wrong-light")
    }

    @Test
    fun codeWrongDark() {
        answered(20002, "验证码错误，请重新输入", dark = true)
        shot("LoginCode-wrong-dark")
    }

    @Test
    fun codeExpired() {
        answered(20003, "验证码已失效，请重新获取")
        shot("LoginCode-expired-light")
    }

    @Test
    fun codeExpiredDark() {
        answered(20003, "验证码已失效，请重新获取", dark = true)
        shot("LoginCode-expired-dark")
    }

    @Test
    fun codeReadyToResend() {
        toCodePage()
        now += 61_000
        waitForText("重新获取")
        shot("LoginCode-ready-light")
    }

    @Test
    fun resendLimited() {
        limitedOnCodePage()
        shot("LoginCode-resend-limited-light")
    }

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi", fontScale = 2f)
    fun resendLimitedLargeNarrow() {
        limitedOnCodePage()
        shot("LoginCode-resend-limited-font200-w320-light")
    }

    @Test
    fun loginLimitedKeepsCells() {
        loginAnswer = { limited(30) }
        toCodePage()
        typeCode()
        waitForTag(LoginTags.RATE_LIMITED)
        shot("LoginCode-login-limited-light")
    }

    @Test
    fun networkFailed() {
        loginAnswer = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        toCodePage()
        typeCode()
        waitForText("网络不稳定，请重试")
        shot("LoginCode-network-failed-light")
    }

    @Test
    fun registrationBlocked() {
        blockRegistration()
        shot("LoginCodeBlocked-light")
    }

    @Test
    fun resendNeeded() {
        blockRegistration(dismiss = true)
        shot("LoginCode-resend-needed-light")
    }

    @Test
    fun resendNeededDark() {
        blockRegistration(dark = true, dismiss = true)
        shot("LoginCode-resend-needed-dark")
    }

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi", fontScale = 2f)
    fun resendNeededLargeNarrow() {
        blockRegistration(dismiss = true)
        shot("LoginCode-resend-needed-font200-w320-light")
    }

    // ---- 绑手机页

    @Test
    fun bindLimited() {
        limitedOnBindPage()
        shot("BindPhone-limited-light")
    }

    @Test
    fun bindLimitedDark() {
        limitedOnBindPage(dark = true)
        shot("BindPhone-limited-dark")
    }

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi", fontScale = 2f)
    fun bindLimitedLargeNarrow() {
        limitedOnBindPage()
        shot("BindPhone-limited-font200-w320-light")
    }

    // ---- 到达各状态

    private fun show(
        dark: Boolean = false,
        restricted: Boolean = false,
        sessionExpired: Boolean = false,
        invite: String? = null,
        reward: InviteReward? = null,
    ) = show(dark, MemorySessionTokens()) { _, login ->
        val config =
            remember {
                invite?.let(login.service.pendingInvite::set)
                LoginPageConfig(
                    login.service,
                    login.texts,
                    restricted,
                    sessionExpired = sessionExpired,
                    clock = login.clock,
                    inviteReward = { reward },
                )
            }
        LoginScreen(config)
    }

    private fun show(
        dark: Boolean,
        tokens: MemorySessionTokens,
        page: @Composable (ApiClient, LoginPageConfig) -> Unit,
    ) {
        val api =
            ApiClient(
                identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
                baseUrl = { server.url("/").toString() },
                context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
                device = Device,
                tokens = tokens,
                pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { now },
                sleeper = {},
            )
        val service = LoginService(api, tokens, Host, LegalVersions(1, 1), pendingInvite = PendingInviteCode(), clock = { now })
        val config = LoginPageConfig(service, LoginDraftTexts, restricted = false, clock = { now })
        rule.setContent { CouliTheme(darkTheme = dark) { page(api, config) } }
        rule.waitForIdle()
    }

    private fun getCode() {
        node(LoginTags.PHONE).performTextReplacement(PHONE)
        agree()
        node(LoginTags.GET_CODE).performScrollTo().performClick()
    }

    /** 点整行的语义点击：协议行中间可能正好是链接。 */
    private fun agree() = node(LoginTags.AGREE).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

    private fun confirmOnPhonePage(dark: Boolean = false) {
        show(dark)
        node(LoginTags.PHONE).performTextReplacement(PHONE)
        node(LoginTags.GET_CODE).performScrollTo().performClick()
        waitForTag(LoginTags.CONFIRM_PRIMARY)
    }

    private fun submitting(dark: Boolean = false) {
        loginAnswer = {
            release.await(20, TimeUnit.SECONDS)
            envelope(50001)
        }
        toCodePage(dark)
        typeCode()
        waitForTag(LoginTags.CHECKING)
    }

    private fun answered(
        code: Int,
        text: String,
        dark: Boolean = false,
    ) {
        loginAnswer = { envelope(code) }
        toCodePage(dark)
        typeCode()
        waitForText(text)
    }

    private fun toCodePage(dark: Boolean = false) {
        show(dark)
        getCode()
        waitForTag(LoginTags.CODE)
    }

    private fun typeCode() = rule.onNode(hasTestTag(LoginTags.CODE) and hasSetTextAction()).performTextReplacement("123456")

    private fun limitedOnPhonePage(dark: Boolean = false) {
        sendAnswer = { limited(90) }
        show(dark)
        getCode()
        waitForTag(LoginTags.RATE_LIMITED)
        node(LoginTags.PHONE).performScrollTo()
    }

    private fun limitedOnBindPage(dark: Boolean = false) {
        sendAnswer = { limited(3_700) }
        val tokens = MemorySessionTokens("access-visual", "refresh-visual", SessionScopeRaw.FULL, "user-visual")
        show(dark, tokens) { api, login ->
            val service = remember { BindPhoneService(api, tokens, login.service, PhoneBindingState(), BindHost) { now } }
            BindPhoneScreen(remember { BindPhonePageConfig(service, LoginDraftTexts, "wechat", clock = { now }) })
        }
        node(BindPhoneTags.PHONE).performTextReplacement(PHONE)
        node(BindPhoneTags.GET_CODE).performScrollTo().performClick()
        waitForTag(LoginTags.RATE_LIMITED)
    }

    private fun limitedOnCodePage() {
        toCodePage()
        now += 61_000
        waitForText("重新获取")
        sendAnswer = { limited(3_700) }
        node(LoginTags.RESEND).performScrollTo().performClick()
        waitForTag(LoginTags.RATE_LIMITED)
    }

    private fun blockRegistration(
        dark: Boolean = false,
        dismiss: Boolean = false,
    ) {
        loginAnswer = { envelope(44001) }
        toCodePage(dark)
        typeCode()
        waitForText("操作未通过安全校验")
        if (dismiss) {
            rule.onNodeWithText("知道了").performClick()
            waitForTag(LoginTags.RESEND_NEEDED)
        }
    }

    private fun node(tag: String) = rule.onNodeWithTag(tag)

    private fun waitForTag(tag: String) = waitUntil { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForText(text: String) = waitUntil { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** 页面每秒按 [now] 重算等待时间，推进主线程让它走到。 */
    private fun waitUntil(condition: () -> Boolean) {
        rule.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            condition()
        }
        rule.waitForIdle()
    }

    /** 截图不等界面更新，先等最后一次输入画出来。 */
    private fun shot(name: String) {
        rule.waitForIdle()
        captureScreenRoboImage("src/test/snapshots/login-v/$name.png")
    }

    private fun limited(seconds: Int) = envelope(42901).setResponseCode(429).setHeader("Retry-After", seconds.toString())

    private fun envelope(
        code: Int,
        data: String = "null",
    ) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"trace-000001"}""")

    private object Device : DeviceCredentials {
        override val deviceId = "device-login-visual"
        override val installSecret = "fixture-login-visual"
    }

    private object BindHost : BindPhoneHost {
        override fun phoneBound(owner: BindPhoneOwner) = Unit
    }

    private object Host : LoginHost {
        override fun updateState() = AfterLoginUpdate.SUPPORTED

        override fun hasPendingAction() = false

        override fun closeLogin() = Unit

        override fun resumePending() = Unit

        override fun discardPending() = Unit

        override fun enterForceUpdate() = Unit

        override fun sessionChanged() = Unit

        override fun sessionSynced() = Unit

        override fun sessionEnded() = Unit
    }

    private companion object {
        const val PHONE = "13800138000"
        const val SMS = "/v1/auth/sms-codes"
    }
}
