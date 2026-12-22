package com.couli.app.routing

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.login.AppLogin
import com.couli.app.privacy.AppPrivacy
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
import com.couli.core.router.DeepLinkConfig
import com.couli.core.router.GuardKind
import com.couli.core.router.GuardReason
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteNames
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SessionState
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.core.router.UpdateCheck
import com.couli.feature.login.LegalVersions
import com.couli.feature.login.PendingInviteCode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 邀请链接拉起 App（BR-INV-04 细则「邀请链接拉起 App」、BR-ID-10 路由入口矩阵、AC-S1-182 ⑩）：链接从 [AppRouting.onLaunchIntent] 进来，经真实的
 * 启动意图排队、统一入口守卫、Router、AppShell + NavHost 与 AppLogin 分流；只有传输层是本机假服务。「填写邀请码」页的预填见 AppMeIntegrationTest。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@Suppress("TooManyFunctions") // 分流的每个分支一个用例
class InviteLinkRoutingTest {
    @get:Rule
    val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = 5_000_000L
    private lateinit var server: MockWebServer
    private lateinit var privacy: AppPrivacy
    private lateinit var routing: AppRouting
    private lateinit var login: AppLogin
    private lateinit var navController: NavHostController
    private lateinit var tokens: MemorySessionTokens
    private val pending = PendingInviteCode()
    private val meReads = AtomicInteger(0)
    private val writes = AtomicInteger(0)

    @Volatile
    private var meAnswer: (Int) -> MockResponse = { me() }

    private class MemoryStore(
        override var decisionRaw: String,
        override var consentedVersion: String?,
    ) : PrivacyStore {
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = decisionRaw == "basic_mode"
        override var withdrawalCleanupPending: Boolean = false
    }

    private object Device : DeviceCredentials {
        override val deviceId: String = "device-fixture"
        override val installSecret: String = "install-fixture"
    }

    @Before
    fun setUp() {
        SharedPreferencesPendingBackend(context).delete()
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method != "GET") writes.incrementAndGet()
                    return if (request.path == "/v1/me") meAnswer(meReads.incrementAndGet()) else envelope("{}")
                }
            }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    /** 接线与 AppModule 相同：隐私结论先写 Router，再同步登录侧的会话状态。[coldLinks]：外壳就绪之前冷启动带来的链接。 */
    private fun launch(
        user: String? = null,
        decision: String = "consented",
        consentedVersion: String? = "2",
        backfillOpen: Boolean = false,
        coldLinks: List<String> = emptyList(),
    ) {
        val gate =
            PrivacyGate(MemoryStore(decision, consentedVersion), clock = { now }, bundledPolicyVersion = "2").apply {
                withdrawalCleanup = { tokens.clear() }
                retryScheduler = RetryScheduler { _, _ -> }
            }
        tokens = if (user == null) MemorySessionTokens() else MemorySessionTokens("access-$user", "refresh-$user", "full", user)
        privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { now }).also { it.coldStart() }
        routing =
            AppRouting(
                context,
                EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
                deepLinkConfig = DeepLinkConfig(schemes = listOf("couli-dev"), hosts = emptyList()),
                clock = { now },
                initialPrivacy = privacy.conclusion,
                privacyHooks =
                    RoutingPrivacyHooks(
                        promptShowing = { privacy.promptShowing },
                        credentialsReadable = { privacy.credentialAccess.readable() },
                    ),
                initialUpdate = UpdateCheck.OK,
            ).also { it.availabilityOverrides = { if (backfillOpen) setOf(BACKFILL) else emptySet() } }
        privacy.onConclusionChanged { routing.privacy.value = it }
        privacy.onConsentEvent(routing::onConsentEvent)
        val api = client()
        rule.runOnUiThread {
            login =
                AppLogin(
                    api,
                    tokens,
                    routing,
                    updateCheck = { UpdateCheck.OK },
                    markBelow = {},
                    legal = LegalVersions(2, 1),
                    pendingInvite = pending,
                )
            privacy.onConclusionChanged { login.syncSession() }
            coldLinks.forEach { routing.onLaunchIntent(it, coldStart = true) }
        }
        rule.setContent {
            navController = rememberNavController()
            AppShell(
                routing = routing,
                privacy = privacy,
                homeContent = { Box(Modifier.fillMaxSize()) },
                navController = navController,
                login = login,
            )
        }
        // 生产由 AppMe 接上（AppShell 的 me.attach），这里没有「我的」
        rule.runOnIdle { routing.navTickets.attach(navController) }
        settle()
    }

    private fun client(): ApiClient =
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            context = {
                val state =
                    when (privacy.conclusion) {
                        PrivacyState.CONSENTED -> PrivacyRaw.FULL
                        PrivacyState.BASIC_MODE -> PrivacyRaw.BASIC
                        PrivacyState.NOT_DECIDED -> PrivacyRaw.UNDECIDED
                    }
                NetworkContext(state, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED)
            },
            device = Device,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
        )

    // ---------------------------------------------------------------- 游客

    @Test
    fun guestGetsThePendingCodeAndTheLoginPage() {
        launch()
        pending.set("AB23CD")
        tap(" k7m2qx ")
        assertEquals("打开登录页", listOf(RouteNames.LOGIN), stack())
        assertEquals("替换旧的待绑定码", CODE, pending.peek())
        assertEquals("游客不取本人资料", 0, meReads.get())
        assertNoUpgradePage()
    }

    /** 登录成功时只移除一个登录页：已经在登录页（或登录页上面的页面）时再点链接，回到那一页、换上新码，不叠第二个。 */
    @Test
    fun aSecondLinkReplacesTheCodeOnTheSameLoginPage() {
        launch()
        tap(CODE)
        openInApp("Help")
        assertEquals(listOf(RouteNames.LOGIN, "Help"), stack())
        tap(OTHER)
        assertEquals(listOf(RouteNames.LOGIN), stack())
        assertEquals(OTHER, pending.peek())
        tap(CODE)
        assertEquals(listOf(RouteNames.LOGIN), stack())
        assertEquals(CODE, pending.peek())
    }

    @Test
    fun coldStartLinksWaitForTheShellAndTheLastOneWins() {
        launch(coldLinks = listOf(link(OTHER), link(CODE)))
        assertEquals(listOf(RouteNames.LOGIN), stack())
        assertEquals(CODE, pending.peek())
    }

    // ---------------------------------------------------------------- 丢弃

    @Test
    fun basicModeDropsTheLinkWithoutLoginOrConsentPrompt() {
        launch(decision = "basic_mode")
        openInApp("Help")
        tap(CODE)
        assertEquals("停在原页面", listOf("Help"), stack())
        assertNull(pending.peek())
        assertFalse("不弹隐私弹窗", privacy.promptShowing)
        assertNoUpgradePage()
    }

    /** 首次安装、隐私弹窗还没有结论：冷启动的链接排队，运行中再点的直接丢弃；拒绝后排着的也丢弃。 */
    @Test
    fun undecidedPrivacyHoldsTheColdLinkAndDecliningDropsIt() {
        launch(decision = "undecided", consentedVersion = null, coldLinks = listOf(link(CODE)))
        assertEquals("没有结论之前不分流", emptyList<String>(), stack())
        assertNull(pending.peek())
        tap(OTHER)
        rule.runOnUiThread {
            privacy.disagree()
            privacy.stillDisagree()
        }
        settle()
        assertEquals(PrivacyState.BASIC_MODE, privacy.conclusion)
        assertEquals(emptyList<String>(), stack())
        assertNull(pending.peek())
        assertNoUpgradePage()
    }

    @Test
    fun agreeingReleasesTheColdLinkToTheLoginPage() {
        launch(decision = "undecided", consentedVersion = null, coldLinks = listOf(link(CODE)))
        rule.runOnUiThread { privacy.agree() }
        settle()
        assertEquals(listOf(RouteNames.LOGIN), stack())
        assertEquals(CODE, pending.peek())
    }

    @Test
    fun malformedCodesAndOwnCodeAreDropped() {
        launch(user = "one")
        idleUntil { login.phoneChecksSettled() }
        openInApp("Help")
        val before = meReads.get()
        listOf("K7M2Q", "K7M2Q0", "K7M2QXX").forEach { tap(it) }
        assertEquals("格式不符：不取本人资料", before, meReads.get())
        tap(OWN)
        waitForReads(before + 1)
        assertEquals("都停在原页面", listOf("Help"), stack())
        assertNull(pending.peek())
        assertNoUpgradePage()
    }

    // ---------------------------------------------------------------- 已登录

    /** 「填写邀请码」页还没有放行：可补填的账号改为打开首页，不落到升级提示页。 */
    @Test
    fun anEligibleAccountGoesHomeWhileTheBackfillPageIsClosed() {
        launch(user = "one")
        openInApp("Help")
        pending.set("AB23CD")
        tap(CODE)
        idleUntil { stack().isEmpty() }
        assertEquals("Home", opened())
        assertEquals("已登录不动待绑定码", "AB23CD", pending.peek())
        assertNoUpgradePage()
    }

    @Test
    fun anEligibleAccountOpensTheBackfillPageOnceItIsReleased() {
        launch(user = "one", backfillOpen = true)
        idleUntil { login.phoneChecksSettled() }
        val before = meReads.get()
        tap(CODE)
        idleUntil { stack() == listOf(BACKFILL) }
        assertEquals("预填码不进路由参数", "{}", destinations().last().paramsJson)
        assertNull(pending.peek())
        tap(OTHER)
        waitForReads(before + 2)
        assertEquals("再点一次仍只有一页", listOf(BACKFILL), stack())
        assertEquals("不自动提交", 0, writes.get())
    }

    @Test
    fun ineligibleOrUnreadableAccountsGoHome() {
        launch(user = "one", backfillOpen = true)
        val answers = listOf(me(eligible = false), MockResponse().setResponseCode(500), envelope("[]"))
        answers.forEach { answer ->
            meAnswer = { answer }
            openInApp("Help")
            tap(CODE)
            idleUntil { stack().isEmpty() }
            assertEquals("Home", opened())
        }
        assertNull(pending.peek())
        assertNoUpgradePage()
    }

    @Test
    fun aColdStartLinkOfASignedInAccountOpensTheBackfillPage() {
        launch(user = "one", backfillOpen = true, coldLinks = listOf(link(CODE)))
        idleUntil { stack().isNotEmpty() }
        assertEquals(listOf(BACKFILL), stack())
        assertNull(pending.peek())
    }

    /** 启动时没查到手机号是否已绑：以这次取回的本人资料为准，不把已绑手机的账号带去绑手机页。 */
    @Test
    fun aBoundAccountWhoseStartupCheckFailedDoesNotDetourToBindPhone() {
        meAnswer = { MockResponse().setResponseCode(500) }
        launch(user = "one", backfillOpen = true)
        idleUntil { meReads.get() >= 1 && login.phoneChecksSettled() }
        assertEquals("前提：守卫还不知道已绑手机", SessionState.LOGGED_IN, routing.session.value)
        // 只有链接自己那一次取到资料，之后补查的都失败
        val linkRead = meReads.get() + 1
        meAnswer = { number -> if (number == linkRead) me() else MockResponse().setResponseCode(500) }
        tap(CODE)
        idleUntil { stack().isNotEmpty() }
        assertEquals(listOf(BACKFILL), stack())
    }

    /** 隐私政策更新后重新同意：Router 先收到结论、登录侧随后才同步会话，这时不能把已登录的账号当成游客。 */
    @Test
    fun reconsentOnColdStartKeepsASignedInAccountSignedIn() {
        launch(user = "one", consentedVersion = "1", backfillOpen = true, coldLinks = listOf(link(CODE)))
        assertEquals(PrivacyState.NOT_DECIDED, privacy.conclusion)
        rule.runOnUiThread { privacy.agree() }
        idleUntil { stack().isNotEmpty() }
        assertEquals(listOf(BACKFILL), stack())
        assertNull("不写待绑定码", pending.peek())
    }

    @Test
    fun aLateProfileDoesNotNavigateAfterSignOut() = lateProfile { tokens.clear() }

    @Test
    fun aLateProfileDoesNotNavigateAfterAccountSwitch() = lateProfile { tokens.save("access-two", "refresh-two", "full", "two") }

    /** 等本人资料时用户自己打开了别的页面：迟到的结果不能把它关掉或盖住。 */
    @Test
    fun aLateProfileDoesNotReplaceThePageTheUserOpenedMeanwhile() = lateProfile(stack = listOf("Help", "About")) { open("About") }

    private fun lateProfile(
        stack: List<String> = listOf("Help"),
        change: () -> Unit,
    ) {
        launch(user = "one")
        idleUntil { login.phoneChecksSettled() }
        openInApp("Help")
        val release = CountDownLatch(1)
        val first = meReads.get() + 1
        meAnswer = { number ->
            if (number == first) release.await(WAIT_S, TimeUnit.SECONDS)
            me()
        }
        tap(CODE)
        waitForReads(first)
        rule.runOnUiThread {
            change()
            login.syncSession()
        }
        release.countDown()
        settle()
        idleUntil { login.phoneChecksSettled() }
        settle()
        assertEquals("迟到的结果不导航", stack, stack())
        assertNull(pending.peek())
    }

    /** 第一次点击的本人资料晚到：以最后一次点击为准，不再把用户带走。 */
    @Test
    fun theSlowerFirstLinkDoesNotOverrideTheLastOne() {
        launch(user = "one")
        idleUntil { login.phoneChecksSettled() }
        openInApp("Help")
        val base = meReads.get()
        val release = CountDownLatch(1)
        meAnswer = { number ->
            if (number == base + 1) release.await(WAIT_S, TimeUnit.SECONDS)
            me()
        }
        tap(CODE)
        waitForReads(base + 1)
        tap(OWN)
        waitForReads(base + 2)
        release.countDown()
        repeat(LATE_ROUNDS) { settle() }
        assertEquals("最后一次是本人码：丢弃", listOf("Help"), stack())
    }

    // ---------------------------------------------------------------- 其他入口

    /** 只能从深链进入：网页桥、App 内、待办恢复、Agent 卡片都不打开；推送改开消息中心。它也不算 App 里可以打开的页面。 */
    @Test
    fun onlyDeepLinksReachTheInviteLink() {
        launch()
        val params = JsonObject(mapOf("code" to JsonPrimitive(CODE)))
        listOf(RouteSource.BRIDGE, RouteSource.IN_APP, RouteSource.PENDING_ACTION).forEach { source ->
            rule.runOnUiThread {
                val decision = routing.router.open(RouteRequest(INVITE_LINK, params, source))
                assertEquals("$source", GuardKind.REJECT, decision.kind)
                assertEquals("$source", GuardReason.ENTRY_NOT_ALLOWED, decision.reason)
            }
            settle()
        }
        rule.runOnUiThread { routing.router.open(RouteRequest(INVITE_LINK, params, RouteSource.AGENT_CARD)) }
        settle()
        assertEquals(emptyList<String>(), stack())
        rule.runOnUiThread { routing.router.open(RouteRequest(INVITE_LINK, params, RouteSource.PUSH)) }
        settle()
        assertEquals("推送落到消息中心（游客先登录）", listOf(RouteNames.LOGIN), stack())
        assertNull("都没有写待绑定码", pending.peek())
        assertFalse(INVITE_LINK in routing.availableRoutes())
        assertNoUpgradePage()
    }

    // ---------------------------------------------------------------- 工具

    private fun link(code: String): String = "couli-dev://r/InviteLink?code=" + code.replace(" ", "%20")

    private fun tap(code: String) {
        rule.runOnUiThread { routing.onLaunchIntent(link(code), coldStart = false) }
        settle()
    }

    private fun openInApp(route: String) {
        rule.runOnUiThread { open(route) }
        settle()
    }

    private fun open(route: String) {
        routing.router.open(RouteRequest(route, JsonObject(emptyMap()), RouteSource.IN_APP))
    }

    @SuppressLint("RestrictedApi")
    private fun destinations(): List<RouteDestination> =
        navController.currentBackStack.value
            .filter { it.destination.hasRoute(RouteDestination::class) }
            .map { it.toRoute<RouteDestination>() }

    private fun stack(): List<String> = destinations().map { it.name }

    /** Router 最近一次真正打开的路由。 */
    private fun opened(): String? =
        routing.router.lastOutcome.value
            ?.decision
            ?.route

    @SuppressLint("RestrictedApi")
    private fun assertNoUpgradePage() =
        assertTrue("不得落到升级提示页", navController.currentBackStack.value.none { it.destination.hasRoute(UpgradeDestination::class) })

    private fun waitForReads(count: Int) {
        idleUntil { meReads.get() >= count }
        settle()
    }

    private fun me(eligible: Boolean = true): MockResponse =
        envelope(
            """{"user_id":"one","phone_bound":true,"invite_code":"$OWN","inviter_bound":false,""" +
                """"invite_backfill":{"eligible":$eligible,"deadline_at":null}}""",
        )

    private fun envelope(data: String): MockResponse =
        MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody("""{"code":0,"msg":"","data":$data,"trace_id":"trace-000001"}""")

    private fun settle() {
        repeat(SETTLE_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
            Thread.sleep(POLL_MS)
        }
    }

    private fun idleUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (!condition() && System.nanoTime() < deadline) settle()
        assertTrue("栈 ${stack()}，getMe ${meReads.get()} 次，结论 ${routing.router.lastOutcome.value}", condition())
    }

    private companion object {
        const val INVITE_LINK = "InviteLink"
        const val BACKFILL = "InviteBackfill"
        const val CODE = "K7M2QX"
        const val OTHER = "P8N3RY"
        const val OWN = "K7M3QX"
        const val WAIT_S = 10L
        const val SETTLE_ROUNDS = 5
        const val LATE_ROUNDS = 4
        const val POLL_MS = 10L
    }
}
