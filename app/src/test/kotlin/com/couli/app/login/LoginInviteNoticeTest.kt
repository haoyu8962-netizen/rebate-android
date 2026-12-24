package com.couli.app.login

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.routing.RoutingPrivacyHooks
import com.couli.app.shell.AppShell
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.router.RouteNames
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.core.router.UpdateCheck
import com.couli.feature.login.LegalVersions
import com.couli.feature.login.LoginOutcome
import com.couli.feature.login.PendingInviteCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 登录带上的邀请码的结果提示（BR-INV-06 细则、BR-TEXT-14 表 C；AC-S1-182 ①⑤⑦⑨）：真实 AppShell + AppLogin，本地假服务。
 * 失败只轻提示原因，不弹窗、不给走不通的【去补填】、不导航；登录前的待办照常恢复。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LoginInviteNoticeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = 5_000_000L
    private lateinit var server: MockWebServer
    private lateinit var routing: AppRouting
    private lateinit var login: AppLogin
    private lateinit var navController: NavHostController
    private var updateCheck = UpdateCheck.OK

    @Volatile
    private var response = loggedIn("full", null)

    private class MemoryStore : PrivacyStore {
        override var decisionRaw: String = "consented"
        override var consentedVersion: String? = "1"
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = false
    }

    private object FixtureDevice : DeviceCredentials {
        override val deviceId: String = "device-fixture"
        override val installSecret: String = "install-fixture"
    }

    @Before
    fun setUp() {
        SharedPreferencesPendingBackend(context).delete()
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = response
            }
        server.start()
        val gate =
            PrivacyGate(MemoryStore(), clock = { now }, bundledPolicyVersion = "1").apply {
                withdrawalCleanup = {}
                retryScheduler = RetryScheduler { _, _ -> }
            }
        val privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { now }).also { it.coldStart() }
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        routing =
            AppRouting(
                context,
                environment,
                clock = { now },
                initialPrivacy = privacy.conclusion,
                privacyHooks = RoutingPrivacyHooks(promptShowing = { privacy.promptShowing }),
            )
        val tokens = MemorySessionTokens()
        val api =
            ApiClient(
                identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
                baseUrl = { server.url("/").toString() },
                context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
                device = FixtureDevice,
                tokens = tokens,
                pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            )
        composeRule.runOnUiThread {
            login =
                AppLogin(
                    api,
                    tokens,
                    routing,
                    updateCheck = { updateCheck },
                    markBelow = {},
                    legal = LegalVersions(1, 1),
                    pendingInvite = PendingInviteCode(),
                )
        }
        composeRule.setContent {
            navController = rememberNavController()
            AppShell(
                routing = routing,
                privacy = privacy,
                homeContent = { Box(Modifier.fillMaxSize()) },
                navController = navController,
                login = login,
            )
        }
        composeRule.waitForIdle()
    }

    @After
    fun tearDown() = server.shutdown()

    @SuppressLint("RestrictedApi")
    private fun routes(): List<String> =
        navController.currentBackStack.value
            .filter { it.destination.hasRoute(RouteDestination::class) }
            .map { it.toRoute<RouteDestination>().name }

    private fun shown(text: String): Boolean =
        composeRule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** 登录页把结果交给外壳（与 LoginViewModel 同一个出口）；停住自动推进，轻提示不会在核对前自己收起。 */
    private fun hand(
        outcome: LoginOutcome,
        restricted: Boolean = false,
    ) {
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { login.pageConfig(restricted).actions.onLoggedIn(outcome) }
        repeat(FRAMES) { composeRule.mainClock.advanceTimeByFrame() }
    }

    /** 走一次真实的登录请求，结果照生产交给外壳。 */
    private fun loginNow(restricted: Boolean = false) {
        lateinit var outcome: LoginOutcome
        composeRule.runOnUiThread { outcome = runBlocking { login.service.login("13800138000", "123456", now, restricted) } }
        composeRule.waitForIdle()
        assertEquals(LoginOutcome.LOGGED_IN, outcome.stateRaw)
        hand(outcome, restricted)
    }

    private fun assertOnlyToast() {
        listOf("去补填", "知道了", "7 天内").forEach { assertFalse("不出现「$it」", shown(it)) }
    }

    @Test
    fun eachFailureCodeShowsItsOwnReasonWithoutADialog() {
        val reasons =
            mapOf(
                30401 to "邀请码无效",
                30403 to "不能绑定该邀请人",
                30408 to "邀请活动暂停",
                42901 to "操作太频繁，请稍后再试",
                50001 to "出了点问题，请稍后再试",
                // 码缺失或不认识：用通用句，不留空原因
                null to "出了点问题，请稍后再试",
                39999 to "出了点问题，请稍后再试",
            )
        reasons.forEach { (code, reason) ->
            hand(LoginOutcome(LoginOutcome.LOGGED_IN, inviteResult = "failed", inviteCode = code))
            assertTrue("$code：$reason", shown("刚才的邀请码未生效：$reason"))
            assertFalse("$code 不露占位", shown("trace6"))
            assertOnlyToast()
        }
    }

    @Test
    fun failedBindKeepsTheResumedPageAndTheToastLeavesByItself() {
        composeRule.runOnUiThread { routing.router.open(RouteRequest("OrderList", JsonObject(emptyMap()), RouteSource.IN_APP)) }
        composeRule.waitForIdle()
        assertTrue(routing.router.hasPendingAction)
        response = loggedIn("full", """{"result":"failed","code":30403}""")

        loginNow()

        assertTrue(shown("刚才的邀请码未生效：不能绑定该邀请人"))
        assertOnlyToast()
        assertFalse(RouteNames.LOGIN in routes())
        val last = checkNotNull(routing.router.lastOutcome.value)
        assertEquals("登录前的待办照常恢复，之后没有再打开别的页", "OrderList", last.request.route)
        assertEquals(RouteSource.PENDING_ACTION.raw, last.request.source)
        assertFalse(routing.router.hasPendingAction)

        composeRule.mainClock.advanceTimeBy(TOAST_GONE_MS)
        repeat(FRAMES) { composeRule.mainClock.advanceTimeByFrame() }
        assertNull(login.notice.value)
        assertFalse("自动消失", shown("刚才的邀请码未生效"))
    }

    @Test
    fun boundShowsTheContractSentence() {
        response = loggedIn("full", """{"result":"bound","code":null}""")
        loginNow()
        composeRule.onAllNodesWithText("已绑定邀请人", useUnmergedTree = true).fetchSemanticsNodes().let {
            assertEquals("整句就是「已绑定邀请人」", 1, it.size)
        }
    }

    @Test
    fun ignoredForAnExistingUserSaysNothing() {
        response = loggedIn("full", """{"result":"ignored_existing_user","code":null}""")
        loginNow()
        assertNull(login.notice.value)
        assertFalse(shown("邀请"))
    }

    @Test
    fun restrictedLoginNeverMentionsTheInvite() {
        updateCheck = UpdateCheck.BELOW_MIN
        response = loggedIn("deletion_only", """{"result":"failed","code":30401}""")
        loginNow(restricted = true)
        assertNull(login.notice.value)
        assertFalse(shown("邀请码"))
    }

    private fun loggedIn(
        scope: String,
        invite: String?,
    ) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(
            """{"code":0,"msg":"","data":{"user_id":"user-one","is_new_user":true,"tokens":{"access_token":"access-one",""" +
                """"access_expires_at":"2099-01-01T00:00:00+08:00","refresh_token":"refresh-one",""" +
                """"refresh_expires_at":"2099-01-01T00:00:00+08:00","session_scope":"$scope"}""" +
                (invite?.let { ""","invite_bind":$it""" } ?: "") + """},"trace_id":"trace-000001"}""",
        )

    private companion object {
        const val FRAMES = 5
        const val TOAST_GONE_MS = 2_100L
    }
}
