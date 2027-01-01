package com.couli.app.shell

import android.annotation.SuppressLint
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.FlowWait
import com.couli.app.N22TestSigning
import com.couli.app.clientcore.AppConfig
import com.couli.app.login.AppLogin
import com.couli.app.me.AppMe
import com.couli.app.me.MeSystemPorts
import com.couli.app.privacy.AppPrivacy
import com.couli.app.privacy.CurrentLegalVersions
import com.couli.app.privacy.LegalCopies
import com.couli.app.routing.AppRouting
import com.couli.app.routing.ROUTE_PAGE_TAG_PREFIX
import com.couli.app.routing.RouteDestination
import com.couli.app.routing.RoutingPrivacyHooks
import com.couli.app.update.AppUpdate
import com.couli.app.update.FORCE_UPDATE_PRIVACY_TAG
import com.couli.app.update.StoreAccess
import com.couli.app.web.AppWeb
import com.couli.app.web.BridgeHostRegistry
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.me.MeLocalStore
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.HeaderNames
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.RequestSigner
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.AndroidPermissionRequester
import com.couli.core.privacy.AndroidPermissionSystem
import com.couli.core.privacy.PermissionPrompts
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.privacy.ShownPolicyVersions
import com.couli.core.push.NoPushTokenSource
import com.couli.core.router.DeepLinkConfig
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateGate
import com.couli.feature.login.LegalVersions
import com.couli.feature.login.LoginTags
import com.couli.feature.login.PendingInviteCode
import com.couli.feature.me.MeTags
import com.couli.feature.web.TRUSTED_WEB_TAG
import com.couli.generated.Routes
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 协议页显示包内副本还是线上页（BR-ID-11 细则「包内协议副本」、BR-ID-12，AC-S1-85 ⑪）：真外壳、真导航、真隐私闸门、真登录与「我的」、真 ApiClient，
 * 只有传输层是本机假服务，包内正文是导出工具生成的夹具（隐私政策 3、用户协议 2、共享清单 5、收集清单 4）。假服务缺省一律断开，等于没有网络。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@Suppress("TooManyFunctions", "LargeClass") // 每个入口、每种取数结果一个用例
class AgreementRouteTest {
    @get:Rule
    val rule = createComposeRule()

    private class MemoryPrivacyStore(
        override var decisionRaw: String,
        override var consentedVersion: String?,
    ) : PrivacyStore {
        override var consentedAgreementVersion: Int? = consentedVersion?.let { AGREEMENT }
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = decisionRaw == BASIC
    }

    private object Device : DeviceCredentials {
        override val deviceId: String = "device-fixture"
        override val installSecret: String = "install-fixture"
    }

    private object NoStores : StoreAccess {
        override val installSource: String? = null

        override fun canOpen(storeKey: String) = false

        override fun open(storeKey: String) = false
    }

    private object NoSystem : MeSystemPorts {
        override fun pushStatus(): String = "not_asked"

        override fun pushDeniedAt(): Long? = null

        override fun openNotificationSettings() = Unit

        override fun openAppSettings() = Unit

        override fun openExternal(url: String): Boolean = false

        override fun wechatInstalled(): String = "unknown"

        override fun cacheBytes(): Long = 0L

        override fun clearCache(): Boolean = true

        override fun clearWebCache(): Boolean = true

        override fun deviceId(): String = ""

        override fun osVersion(): String = "TEST_OS"

        override fun model(): String = "TEST_MODEL"
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val assetReads = AtomicInteger()
    private val inFlight = InFlightCalls()
    private var reply = ConfigReply(ConfigReply.FAILURE, null, null)
    private var openAsset: (String) -> InputStream = { checkNotNull(javaClass.getResourceAsStream("/legal/$it")) }

    /** 假服务对 getAgreementVersion 的回答；缺省断开。 */
    @Volatile
    private var answer: (String) -> MockResponse = { OFFLINE }
    private lateinit var server: MockWebServer
    private lateinit var store: MemoryPrivacyStore
    private lateinit var config: ConfigStore
    private lateinit var privacy: AppPrivacy
    private lateinit var update: AppUpdate
    private lateinit var routing: AppRouting
    private lateinit var login: AppLogin
    private lateinit var me: AppMe
    private lateinit var web: AppWeb
    private lateinit var navController: NavHostController
    private var host: View? = null

    @Before
    fun setUp() {
        SharedPreferencesPendingBackend(context).delete()
        listOf(MeLocalStore.NAMESPACE, MeLocalStore.PENDING_NAMESPACE).forEach(context::deleteSharedPreferences)
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    if (!path.startsWith(VERSION_PATH)) return OFFLINE
                    requests += request
                    return answer(path.removePrefix(VERSION_PATH))
                }
            }
        server.start()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    // ---------------------------------------------------------------- 首启弹窗、二次说明

    @Test
    fun theFourFirstLaunchLinksOpenTheBundledTextOffline() {
        launch(decision = UNDECIDED)
        mapOf("隐私政策" to "privacy", "用户协议" to "agreement", "收集清单" to "collect_list", "共享清单" to "sdk_list").forEach { (link, type) ->
            rule.onNodeWithTag(LAUNCH_PRIVACY_TAG).assertExists()
            tapLink(link)
            assertBundled(type)
            back()
        }
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        assertEquals("记下的就是看到的那一版", "3" to 2, store.consentedVersion to store.consentedAgreementVersion)
        assertEquals("只有两份清单问过线上版本", setOf("collect_list", "sdk_list"), asked().toSet())
    }

    @Test
    fun theSecondNoticeLinksOpenTheBundledTextToo() {
        launch(decision = UNDECIDED)
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        settle()
        mapOf("隐私政策" to "privacy", "用户协议" to "agreement").forEach { (link, type) ->
            rule.onNodeWithTag(SECOND_NOTICE_TAG).assertExists()
            tapLink(link)
            assertBundled(type)
            back()
        }
    }

    /** 看包内第 3 版时线上配置升到第 4 版：这次仍看、仍记第 3 版；下次冷启动重弹，再点开就是线上第 4 版。 */
    @Test
    fun aVersionArrivingWhileReadingOnlyCountsFromTheNextColdStart() {
        launch(decision = UNDECIDED)
        tapLink("隐私政策")
        assertBundled("privacy")
        serve(privacyVersion = 4)
        assertBundled("privacy")
        back()
        tapLink("隐私政策")
        assertBundled("privacy")
        back()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        assertEquals("3", store.consentedVersion)

        rule.runOnUiThread { privacy.coldStart() }
        settle()
        assertTrue("线上更高，下次冷启动重弹", privacy.promptShowing)
        tapLink("隐私政策")
        assertOnline("https://h5.example.test/agreement?type=privacy&version=4")
        back()
        tapLink("用户协议")
        assertBundled("agreement")
        back()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        assertEquals("4" to 2, store.consentedVersion to store.consentedAgreementVersion)
    }

    /** 点开之前配置已经是第 4 版：弹窗要记第 4 版，就只能看线上第 4 版，不拿包内第 3 版顶替（这时打不开就是打不开）。 */
    @Test
    fun aHigherShownVersionIsNeverReplacedByTheBundledOne() {
        launch(decision = UNDECIDED)
        serve(privacyVersion = 4)
        tapLink("隐私政策")
        assertOnline("https://h5.example.test/agreement?type=privacy&version=4")
    }

    // ---------------------------------------------------------------- 其余入口

    @Test
    fun basicModeSettingsPrivacyCenterAndAboutOpenTheBundledText() {
        launch(decision = BASIC)
        assertSettingsSheet()
        assertPrivacyCenter()
        assertAbout()
    }

    @Test
    fun aConsentedGuestOpensTheBundledTextFromSettingsPrivacyCenterAndAbout() {
        launch()
        assertSettingsSheet()
        assertPrivacyCenter()
        assertAbout()
    }

    @Test
    fun theForceUpdatePageReachesTheBundledTextThroughPrivacyCenter() {
        launch(forced = true)
        tap(FORCE_UPDATE_PRIVACY_TAG)
        assertEquals("PrivacyCenter", stack().last())
        assertPrivacyRows()
    }

    /** 强更后的受限会话发不出 getAgreementVersion（契约没有给它放行受限会话）：清单停在包内，页面照常。 */
    @Test
    fun aRestrictedSessionKeepsTheBundledList() {
        answer = { version(it, 9) }
        launch(user = USER, sessionScope = "deletion_only", forced = true)
        tap(FORCE_UPDATE_PRIVACY_TAG)
        tap(MeTags.PRIVACY_LIST_PREFIX + "share")
        assertBundled("sdk_list")
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    fun theLoginPageLinksOpenTheBundledText() {
        launch()
        open("Login")
        mapOf("《隐私政策》" to "privacy", "《用户协议》" to "agreement").forEach { (name, type) ->
            tapLoginLink(name)
            assertEquals(listOf("Login", "Agreement"), stack())
            assertBundled(type)
            back()
        }
    }

    @Test
    fun deepLinksOpenTheBundledTextToo() {
        launch()
        link("type=privacy")
        assertBundled("privacy")
        link("type=collect_list")
        assertBundled("collect_list")
    }

    // ---------------------------------------------------------------- 指定了版本

    @Test
    fun onlyTheBundledVersionItselfIsShownFromThePackage() {
        launch()
        openAgreement("privacy", version = 3)
        assertBundled("privacy")
        back()
        listOf(2, 4).forEach { version ->
            openAgreement("privacy", version)
            assertOnline("https://h5.example.test/agreement?type=privacy&version=$version")
            back()
        }
        openAgreement("sdk_list", version = 5)
        assertBundled("sdk_list")
        assertEquals("指定了版本的清单不问线上", emptyList<String>(), asked())
    }

    // ---------------------------------------------------------------- 不带版本的查看入口

    @Test
    fun withoutAVersionAHigherConfigGoesOnlineAndAnEqualOneStaysBundled() {
        launch()
        serve(privacyVersion = 3)
        openAgreement("privacy")
        assertBundled("privacy")
        back()
        serve(privacyVersion = 4)
        openAgreement("privacy")
        assertOnline("https://h5.example.test/agreement?type=privacy")
        back()
        openAgreement("agreement")
        assertBundled("agreement")
    }

    /** 屏幕旋转、进程恢复：正在看的那一份不变，哪怕这时配置已经更高。 */
    @Test
    fun theSourceSurvivesRecreation() {
        wire(CONSENTED, null, "full", forced = false)
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Shell() }
        settle()
        openAgreement("privacy")
        assertBundled("privacy")
        serve(privacyVersion = 4)
        restoration.emulateSavedInstanceStateRestore()
        assertBundled("privacy")
    }

    // ---------------------------------------------------------------- 两份清单

    @Test
    fun aHigherOnlineListReplacesTheBundledOne() {
        answer = { version(it, 6) }
        launch()
        openAgreement("sdk_list")
        assertOnline("https://h5.example.test/agreement?type=sdk_list")
        assertEquals(listOf("sdk_list"), asked())
    }

    @Test
    fun anythingElseKeepsTheBundledListAndAsksOnce() {
        val answers =
            mapOf<String, (String) -> MockResponse>(
                "相同" to { version(it, 5) },
                "更低" to { version(it, 4) },
                "没有发布过" to { envelope("null", code = 30701) },
                "空的" to { envelope("{}") },
                "版本是文字" to { envelope("""{"type":"$it","version":"9"}""") },
                "答的是别的类型" to { version("collect_list", 9) },
                "没有外壳" to { MockResponse().setResponseCode(502).setBody("bad gateway") },
            )
        launch()
        answers.forEach { (name, one) ->
            requests.clear()
            answer = one
            openAgreement("sdk_list")
            FlowWait.until(::settle, { name }) { requests.isNotEmpty() }
            repeat(SETTLE_ROUNDS) { settle() }
            assertBundled("sdk_list", name)
            assertEquals(name, listOf("sdk_list"), asked())
            back()
        }
        requests.clear()
        answer = { OFFLINE }
        openAgreement("sdk_list")
        assertBundled("sdk_list", "断网")
    }

    /** 同意之前（本机还留着上一次的登录与设备号）和基本模式下：请求发得出，但不带登录信息、设备号与签名（BR-ID-11）。 */
    @Test
    fun beforeConsentTheVersionRequestCarriesNoIdentity() {
        listOf(UNDECIDED, BASIC).forEach { decision ->
            requests.clear()
            wire(decision, USER, "full", forced = false)
            val version = CompletableDeferred<Int?>()
            answer = { version(it, 6) }
            scope.launch { version.complete(web.currentAgreementVersion("sdk_list")) }
            FlowWait.until(::idle) { version.isCompleted }
            assertEquals(decision, 6, version.getCompleted())
            val sent = requests.single()
            assertEquals("GET $VERSION_PATH" + "sdk_list", "${sent.method} ${sent.path}")
            val identity = HeaderNames.SIGNATURE + listOf(HeaderNames.AUTHORIZATION, HeaderNames.DEVICE_ID, HeaderNames.PERSONALIZATION)
            identity.forEach { assertNull("$decision 不带 $it", sent.getHeader(it)) }
        }
    }

    @Test
    fun aLateAnswerAfterLeavingChangesNothing() {
        val gate = CountDownLatch(1)
        answer = {
            gate.await(FlowWait.CEILING_MS, TimeUnit.MILLISECONDS)
            version(it, 6)
        }
        launch()
        openAgreement("sdk_list")
        assertBundled("sdk_list")
        FlowWait.until(::settle) { requests.isNotEmpty() }
        back()
        gate.countDown()
        repeat(SETTLE_ROUNDS) { settle() }
        assertEquals(emptyList<String>(), stack())
        assertEquals("没有换出网页", emptyList<String?>(), loadedUrls())
    }

    // ---------------------------------------------------------------- 没有副本：与原来一样

    @Test
    fun aBuildWithoutTheAssetOpensEveryAgreementOnline() {
        openAsset = { throw FileNotFoundException(it) }
        launch()
        listOf("privacy", "agreement", "sdk_list", "collect_list").forEach { type ->
            openAgreement(type)
            assertOnline("https://h5.example.test/agreement?type=$type")
            back()
        }
        assertEquals("不多发请求", emptyList<String>(), asked())
        assertEquals("读过一次就不再读", 1, assetReads.get())
    }

    @Test
    fun aCopyWithNothingToShowIsTreatedAsMissing() {
        val broken = withEmptyBody("privacy")
        assertNotNull("前提：文件本身是完整的", LegalCopies.parse(broken))
        openAsset = { broken.byteInputStream() }
        launch()
        openAgreement("privacy")
        assertOnline("https://h5.example.test/agreement?type=privacy")
        back()
        openAgreement("agreement")
        assertBundled("agreement")
    }

    @Test
    fun theLaborAgreementAlwaysOpensOnlineWithoutReadingTheAsset() {
        launch()
        openAgreement("labor_agreement")
        assertOnline("https://h5.example.test/agreement?type=labor_agreement")
        assertEquals(0, assetReads.get())
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    fun theAssetIsReadOnceForAllPages() {
        launch()
        listOf("privacy", "agreement", "sdk_list", "collect_list").forEach { type ->
            openAgreement(type)
            assertBundled(type)
            back()
        }
        assertEquals(1, assetReads.get())
    }

    // ---------------------------------------------------------------- 正文里的链接

    @Test
    fun articleLinksGoToTheBrowserOnlyAfterTheLinkTable() {
        wire(CONSENTED, null, "full", forced = false)
        registerBrowser()
        val app = shadowOf(context as Application)
        openArticleLink(context, web, "https://item.jd.example.test/a/../item/1")
        assertNull("链接形态表不放行", app.nextStartedActivity)
        openArticleLink(context, web, "https://docs.example.test/x")
        val opened = checkNotNull(app.nextStartedActivity)
        assertEquals(BROWSER to "https://docs.example.test/x", opened.`package` to opened.dataString)
    }

    // ---------------------------------------------------------------- 搭建

    private fun launch(
        decision: String = CONSENTED,
        user: String? = null,
        sessionScope: String = "full",
        forced: Boolean = false,
    ) {
        wire(decision, user, sessionScope, forced)
        rule.setContent { Shell() }
        settle()
    }

    @Composable
    private fun Shell() {
        host = LocalView.current
        navController = rememberNavController()
        AppShell(
            routing = routing,
            privacy = privacy,
            homeContent = { Box(Modifier.fillMaxSize()) },
            navController = navController,
            update = update,
            web = web,
            login = login,
            me = me,
        )
    }

    /** 接线同 AppModule。 */
    @Suppress("LongMethod")
    private fun wire(
        decision: String,
        user: String?,
        sessionScope: String,
        forced: Boolean,
    ) {
        reply = ConfigReply(ConfigReply.OK, configJson(null), null)
        config =
            ConfigStore(
                readFile = { null },
                writeFile = {},
                fetcher = { _, done -> done(reply) },
                clock = { NOW },
                bundled = configJson(null),
                verifyBridgeOrigins = N22TestSigning.verifier(),
            ).also { it.onColdStart() }
        val bundled = LegalVersions(PRIVACY, AGREEMENT)
        val current = CurrentLegalVersions(bundled) { config.snapshots.value.data }
        store = MemoryPrivacyStore(decision, consentedVersion = if (decision == CONSENTED) "$PRIVACY" else null)
        val gate =
            PrivacyGate(store, clock = { NOW }, bundledPolicyVersion = "$PRIVACY") {
                current.read().let { ShownPolicyVersions(it.privacy, it.agreement) }
            }.apply {
                withdrawalCleanup = {}
                retryScheduler = RetryScheduler { _, _ -> }
            }
        privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { NOW }).also { it.coldStart() }
        val tokens = if (user == null) MemorySessionTokens() else MemorySessionTokens("access-$user", "refresh-$user", sessionScope, user)
        val updateStore = MemoryUpdateStore()
        update =
            AppUpdate(
                gate = UpdateGate(updateStore, { NOW }, "1.0.0", "android", "official", installSource = null),
                store = updateStore,
                checker = { CompletableDeferred<Nothing>().await() },
                stores = NoStores,
                scope = scope,
                canCheck = { false },
                clock = { NOW },
            )
        if (forced) update.onServerForced()
        routing =
            AppRouting(
                context,
                EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
                deepLinkConfig = DeepLinkConfig(schemes = listOf("couli-dev"), hosts = emptyList()),
                clock = { NOW },
                initialPrivacy = privacy.conclusion,
                privacyHooks = RoutingPrivacyHooks(promptShowing = { privacy.promptShowing }, credentialsReadable = { true }),
                initialUpdate = update.routerUpdate,
            )
        privacy.onConclusionChanged { routing.privacy.value = it }
        privacy.onConsentEvent(routing::onConsentEvent)
        update.onRouterUpdate { routing.update.value = it }
        val api = client(tokens, if (forced) UpdateRaw.BELOW else UpdateRaw.SUPPORTED)
        rule.runOnUiThread {
            login =
                AppLogin(
                    api,
                    tokens,
                    routing,
                    updateCheck = { update.routerUpdate },
                    markBelow = { update.onServerForced() },
                    legal = bundled,
                    pendingInvite = PendingInviteCode(),
                )
            me = appMe(api, tokens)
        }
        web = appWeb(api, tokens)
    }

    private fun client(
        tokens: MemorySessionTokens,
        updateState: String,
    ) = ApiClient(
        identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
        baseUrl = { server.url("/").toString() },
        context = {
            val state =
                when (privacy.conclusion) {
                    PrivacyState.CONSENTED -> PrivacyRaw.FULL
                    PrivacyState.BASIC_MODE -> PrivacyRaw.BASIC
                    PrivacyState.NOT_DECIDED -> PrivacyRaw.UNDECIDED
                }
            NetworkContext(state, environmentSettled = true, credentialsReadable = true, updateState, personalizationOff = true)
        },
        device = Device,
        tokens = tokens,
        pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
        inFlight = inFlight,
        sleeper = {},
    )

    private fun appMe(
        api: ApiClient,
        tokens: MemorySessionTokens,
    ) = AppMe(
        client = api,
        tokens = tokens,
        routing = routing,
        privacy = privacy,
        store = config,
        login = { login },
        updateCheck = { update.routerUpdate },
        serverForced = { update.onServerForced() },
        writer = { false },
        local = MeLocalStore(context),
        mask = null,
        system = NoSystem,
        pushSource = NoPushTokenSource(),
        nickname = null,
        notify = null,
        clock = { NOW },
    ).also { it.connect { listener -> update.onRouterUpdate(listener) } }

    private fun appWeb(
        api: ApiClient,
        tokens: MemorySessionTokens,
    ): AppWeb {
        val prefs = context.getSharedPreferences("couli_permission", Context.MODE_PRIVATE)
        val system = AndroidPermissionSystem(context, prefs, sdkInt = 33, declared = { true }, granted = { false })
        assetReads.set(0)
        return AppWeb(
            context,
            AppConfig(config) { true },
            Provider { api },
            routing,
            privacy,
            update,
            Provider { error("本用例不埋点") },
            AndroidPermissionRequester(system, PermissionPrompts(), prefs),
            BridgeHostRegistry(),
            tokens,
            inFlight,
            Provider { login },
            Provider { error("本用例不碰剪贴板") },
            openAsset = {
                assetReads.incrementAndGet()
                openAsset(it)
            },
        )
    }

    private fun configJson(privacyVersion: Int?): String {
        val legal = privacyVersion?.let { ""","legal":{"privacy":{"version":$it},"agreement":{"version":$AGREEMENT}}""" }.orEmpty()
        return """{"h5_base_url":"https://h5.example.test/","link_patterns":$LINKS,""" +
            """"bridge_origins":${N22TestSigning.h5BridgeOrigins}$legal}"""
    }

    /** 夹具里把 [type] 的正文换成一篇没有文字的，哈希照样对得上。 */
    private fun withEmptyBody(type: String): String {
        val root = Json.parseToJsonElement(openAsset(LegalCopies.ASSET).use { it.readBytes().decodeToString() }).jsonObject
        val body = """{"type":"doc","content":[{"type":"paragraph"}]}"""
        val empty = mapOf("body" to JsonPrimitive(body), "text_sha256" to JsonPrimitive(RequestSigner.sha256Hex(body.encodeToByteArray())))
        val pages =
            root.getValue("pages").jsonArray.map { page ->
                page.jsonObject.takeIf { it.getValue("type").jsonPrimitive.content != type } ?: JsonObject(page.jsonObject + empty)
            }
        return JsonObject(root + ("pages" to JsonArray(pages))).toString()
    }

    /** 线上配置到达（隐私政策是 [privacyVersion]）。 */
    private fun serve(privacyVersion: Int) {
        reply = ConfigReply(ConfigReply.OK, configJson(privacyVersion), "\"etag-$privacyVersion\"")
        rule.runOnUiThread { config.onColdStart() }
        settle()
        assertEquals("前提：配置已生效", privacyVersion, web.legalVersion("privacy"))
    }

    // ---------------------------------------------------------------- 操作与断言

    private fun assertSettingsSheet() {
        open("Settings")
        mapOf(MeTags.AGREEMENT_USER to "agreement", MeTags.AGREEMENT_PRIVACY to "privacy").forEach { (tag, type) ->
            tap(MeTags.SETTINGS_ROW_PREFIX + "settings.agreement")
            tap(tag)
            assertBundled(type)
            back()
        }
        back()
    }

    private fun assertAbout() {
        open("About")
        mapOf(MeTags.ABOUT_AGREEMENT to "agreement", MeTags.ABOUT_PRIVACY to "privacy").forEach { (tag, type) ->
            tap(tag)
            assertBundled(type)
            back()
            assertEquals("返回后回到关于页", "About", stack().last())
        }
        back()
    }

    private fun assertPrivacyCenter() {
        open("PrivacyCenter")
        assertPrivacyRows()
    }

    private fun assertPrivacyRows() {
        mapOf(
            MeTags.PRIVACY_LIST_PREFIX + "collect" to "collect_list",
            MeTags.PRIVACY_LIST_PREFIX + "share" to "sdk_list",
            MeTags.PRIVACY_POLICY to "privacy",
            MeTags.PRIVACY_AGREEMENT to "agreement",
        ).forEach { (tag, type) ->
            tap(tag)
            assertBundled(type)
            back()
        }
    }

    private fun assertBundled(
        type: String,
        message: String = type,
    ) {
        FlowWait.until(::settle, { "$message：包内正文没有出来，栈 ${stack()}" }) { hasText("测试正文 $type") }
        rule.onNodeWithTag(ROUTE_PAGE_TAG_PREFIX + "Agreement").assertExists()
        assertTrue("$message 显示版本号", hasText("版本 ${VERSIONS.getValue(type)}"))
        assertFalse("$message 没有网页容器", has(TRUSTED_WEB_TAG))
    }

    private fun assertOnline(url: String) {
        FlowWait.until(::settle, { "没有打开 $url：${loadedUrls()}，栈 ${stack()}" }) { loadedUrls() == listOf(url) }
        assertTrue(has(TRUSTED_WEB_TAG))
        assertFalse("没有包内正文", hasText("测试正文"))
    }

    private fun asked(): List<String> = requests.map { it.path.orEmpty().removePrefix(VERSION_PATH) }

    private fun openAgreement(
        type: String,
        version: Int? = null,
    ) = open("Agreement", agreementParams(type, version).toString())

    private fun open(
        route: String,
        params: String = "{}",
    ) {
        checkNotNull(Routes.spec(route))
        val request = RouteRequest(route, Json.parseToJsonElement(params).jsonObject, RouteSource.IN_APP)
        rule.runOnUiThread { routing.router.open(request) }
        settle()
        assertEquals(route, stack().last())
    }

    private fun link(query: String) {
        rule.runOnUiThread {
            while (stack().isNotEmpty()) navController.popBackStack()
            routing.onLaunchIntent("couli-dev://r/Agreement?$query", coldStart = false)
        }
        settle()
        assertEquals(listOf("Agreement"), stack())
    }

    private fun back() {
        rule.runOnUiThread { navController.popBackStack() }
        settle()
    }

    private fun tap(tag: String) {
        FlowWait.until(::settle, { "没有 $tag，栈 ${stack()}" }) { has(tag) }
        val node = rule.onNodeWithTag(tag, useUnmergedTree = true)
        runCatching { node.performScrollTo() }
        node.performClick()
        settle()
    }

    /** 登录页协议行里的链接（读屏的自定义操作与点句中链接走同一个回调）。 */
    private fun tapLoginLink(name: String) {
        FlowWait.until(::settle, { "没有登录页，栈 ${stack()}" }) { has(LoginTags.AGREE) }
        val actions = rule.onNodeWithTag(LoginTags.AGREE).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        rule.runOnUiThread { actions.single { it.label == name }.action() }
        settle()
    }

    private fun tapLink(text: String) {
        val node = rule.onNode(hasText(text, substring = true) and hasClickAction())
        runCatching { node.performScrollTo() }
        node.performClick()
        settle()
        assertEquals("Agreement", stack().last())
    }

    private fun has(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun hasText(text: String): Boolean {
        val nodes = rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true)
        return nodes.fetchSemanticsNodes().isNotEmpty()
    }

    private fun settle() {
        repeat(2) {
            idle()
            rule.waitForIdle()
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @SuppressLint("RestrictedApi")
    private fun stack(): List<String> =
        navController.currentBackStack.value
            .filter { it.destination.hasRoute(RouteDestination::class) }
            .map { it.toRoute<RouteDestination>().name }

    private fun loadedUrls(): List<String?> {
        val out = mutableListOf<String?>()

        fun walk(view: View) {
            if (view is WebView) out += shadowOf(view).lastLoadedUrl
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        rule.runOnUiThread { host?.rootView?.let(::walk) }
        return out
    }

    private fun registerBrowser() {
        val packages = shadowOf(context.packageManager)
        val component = ComponentName(BROWSER, "$BROWSER.Main")
        packages.addActivityIfNotPresent(component)
        val launcher = IntentFilter(Intent.ACTION_MAIN)
        val view = IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https") }
        launcher.addCategory(Intent.CATEGORY_APP_BROWSER)
        view.addCategory(Intent.CATEGORY_BROWSABLE)
        listOf(launcher, view).forEach {
            it.addCategory(Intent.CATEGORY_DEFAULT)
            packages.addIntentFilterForActivity(component, it)
        }
    }

    private companion object {
        const val NOW = 5_000_000L
        const val PRIVACY = 3
        const val AGREEMENT = 2
        const val UNDECIDED = "undecided"
        const val BASIC = "basic_mode"
        const val CONSENTED = "consented"
        const val USER = "user-one"
        const val BROWSER = "com.example.browser"
        const val VERSION_PATH = "/v1/agreements/"
        const val SETTLE_ROUNDS = 10
        val VERSIONS = mapOf("privacy" to PRIVACY, "agreement" to AGREEMENT, "sdk_list" to 5, "collect_list" to 4)
        const val LINKS =
            """{"version":"t","rules":[{"platform":"jd","category":"product",""" +
                """"hosts":["item.jd.example.test"],"path_patterns":["/item/**"]}]}"""
        val OFFLINE get() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

        fun envelope(
            data: String,
            code: Int = 0,
        ) = MockResponse().setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"t"}""")

        fun version(
            type: String,
            version: Int,
        ) = envelope("""{"type":"$type","version":$version,"min_version":$version}""")
    }
}
