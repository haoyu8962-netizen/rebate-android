package com.couli.app.web

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.N22TestSigning
import com.couli.app.clientcore.AppConfig
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.share.SystemShareSheet
import com.couli.app.trade.AppProductImages
import com.couli.app.trade.CustomTabAuthBrowserLauncher
import com.couli.app.update.AppUpdate
import com.couli.app.update.StoreAccess
import com.couli.core.bridge.BridgeHost
import com.couli.core.bridge.BridgeUi
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.AndroidPermissionRequester
import com.couli.core.privacy.AndroidPermissionSystem
import com.couli.core.privacy.PermissionPrompts
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.router.UpdateCheck
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateCheckOutcome
import com.couli.core.update.UpdateCheckResult
import com.couli.core.update.UpdateGate
import com.couli.core.update.UpdateStoreListing
import com.couli.generated.Routes
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * 网页桥的正式接线：[AppWeb] 与系统分享都由 [AppModule] 装配，页面经 [H5RoutePage]、[WebPageRoute] 打开。网页能分享、面板从当前主页面弹出；网页报的事件
 * 记的是它所在的路由名（规划/03 §4.7）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class WebProductionWiringTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val tokens = MemorySessionTokens("access-one", "refresh-one", "full", "user-one")
    private val inFlight = InFlightCalls()
    private val registry = BridgeHostRegistry()
    private val browser = CustomTabAuthBrowserLauncher(context)
    private var trackerDisk: String? = null
    private lateinit var web: AppWeb

    @Before
    fun assemble() {
        val privacy = privacy()
        val update = update()
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val images = AppProductImages(OkHttpClient())
        val prefs = context.getSharedPreferences("couli_permission", Context.MODE_PRIVATE)
        val system = AndroidPermissionSystem(context, prefs, sdkInt = 33, declared = { true }, granted = { false })
        web =
            AppModule.appWeb(
                context = context,
                config = AppConfig(configStore()) { true }.also { it.startIfReady() },
                client = client().let { client -> Provider { client } },
                routing = AppRouting(context, environment, clock = { NOW }, initialPrivacy = privacy.conclusion),
                privacy = privacy,
                update = update,
                tracker = tracker().let { tracker -> Provider { tracker } },
                permissions = AndroidPermissionRequester(system, PermissionPrompts(), prefs),
                bridges = registry,
                tokens = tokens,
                inFlight = inFlight,
                login = Provider { error("不打开登录页") },
                clipboard = Provider { error("不碰剪贴板") },
                webAuth = TrustedWebAuth.NONE,
                me = Provider { error("不打开客服") },
                gallery = AppModule.gallerySaver(context, images),
                share = AppModule.bridgeShare(context, images, browser),
            )
        browser.attach(composeRule.activity)
        idle()
        assertEquals("前提：版本检查通过", UpdateCheck.OK, update.routerUpdate)
    }

    @After
    fun close() = scope.cancel()

    @Test
    fun aPageSharesThroughThePanelOfTheCurrentMainPage() {
        val host = web.newHost(NoUi, scope)
        assertTrue("告诉网页可以分享", SHARE in host.declaredMethods)
        val replies = host.call(SHARE, link("wechat_session"))
        assertEquals("还没选应用，先不回", emptyList<JsonObject>(), replies)
        val sheet = openedSheet()
        assertEquals("apps.json 没有登记微信，判断不了装没装：不说没装", 0, ShadowToast.shownToastCount())
        sheet.choose()
        idle()
        val reply = replies.single()
        assertEquals(0, reply.code())
        assertEquals("""{"shared":true}""", reply.getValue("data").toString())
    }

    /** 系统悄悄拦下面板：网页收到一次失败，之后不再有第二次回复。 */
    @Test
    fun aBlockedPanelAnswersThePageOnceWithAFailure() {
        val replies = web.newHost(NoUi, scope).call(SHARE, link("system"))
        val sheet = openedSheet()
        idleFor(PANEL_SECONDS - 1)
        assertTrue("没到时限，还在等", replies.isEmpty())
        idleFor(2)
        assertEquals(listOf(NATIVE_ERROR), replies.map { it.code() })
        sheet.choose()
        idleFor(PANEL_SECONDS)
        assertEquals("只回一次", 1, replies.size)
    }

    /** 主页面不在前台：不弹面板、不提示，网页收到一次失败；回到前台再点可以分享。 */
    @Test
    fun aMainPageThatIsNotInFrontAnswersOnceWithAFailure() {
        val host = web.newHost(NoUi, scope)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        val replies = host.call(SHARE, link("wechat_session"))
        assertNull("不弹面板", shadowOf(composeRule.activity).nextStartedActivity)
        assertEquals(listOf(NATIVE_ERROR), replies.map { it.code() })
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        idleFor(PANEL_SECONDS * 2)
        assertEquals("只回一次", 1, replies.size)
        assertEquals("不提示", 0, ShadowToast.shownToastCount())
        val again = host.call(SHARE, link("system"))
        openedSheet().choose()
        idle()
        assertEquals(listOf(0), again.map { it.code() })
    }

    @Test
    fun eventsFromAnH5PageCarryItsRouteName() =
        assertEventPage("Help") {
            H5RoutePage(RouteDestination("Help", "{}", false), Routes.all.getValue("Help"), web, web.routing) {}
        }

    @Test
    fun eventsFromAnyOtherTrustedPageCarryTheContainerName() =
        assertEventPage("WebPage") {
            WebPageRoute(RouteDestination("WebPage", """{"url":"$ORIGIN/any"}""", false), web, web.routing) {}
        }

    private fun assertEventPage(
        route: String,
        page: @Composable () -> Unit,
    ) {
        composeRule.setContent { page() }
        idle()
        composeRule.waitForIdle()
        val host = openedHost()
        val accepted = host.call("track.event", """{"name":"click","props":{}}""")
        assertEquals("前提：事件收下了", 0, accepted.single().code())
        host.call("track.event", """{"name":"not_in_the_table","props":{}}""")
        val pages = trackedEvents().associate { it.text("name") to it.text("page") }
        assertEquals("事件和被拒的诊断都记所在页面", mapOf("click" to route, "bridge_call" to route), pages)
    }

    /** 页面打开时由容器建的那个桥宿主。 */
    private fun openedHost(): BridgeHost {
        val field = BridgeHostRegistry::class.java.getDeclaredField("hosts").apply { isAccessible = true }
        return (field.get(registry) as Set<*>).single() as BridgeHost
    }

    private fun BridgeHost.call(
        method: String,
        params: String,
    ): List<JsonObject> {
        val replies = mutableListOf<JsonObject>()
        handle("""{"v":1,"id":"1","method":"$method","params":$params}""", ORIGIN, isMainFrame = true, userGesture = true) {
            replies += json(it)
        }
        idle()
        return replies
    }

    private fun openedSheet(): SystemShareSheet {
        val started = shadowOf(composeRule.activity).nextStartedActivityForResult
        assertNotNull("从主页面弹出系统分享面板", started)
        assertEquals(Intent.ACTION_CHOOSER, started.intent.action)
        return SystemShareSheet(context, started.intent)
    }

    private fun link(channel: String) =
        """{"channel":"$channel","content":{"type":"link","url":"https://example.com/about","title":"invite-title"}}"""

    private fun trackedEvents(): List<JsonObject> =
        json(checkNotNull(trackerDisk)).getValue("events").jsonArray.map { json(it.jsonObject.text("event").orEmpty()) }

    private fun configStore(): ConfigStore {
        val config =
            """{"bridge_origins":${N22TestSigning.h5BridgeOrigins},"h5_base_url":"$ORIGIN/","share_domains":["share.example.test"],
            "link_patterns":{"version":"t","rules":[{"platform":"taobao","category":"union_host","hosts":["taobao.example.test"],
            "path_patterns":[]}]},"features":{"flags":{}}}"""
        return ConfigStore(
            readFile = { null },
            writeFile = {},
            fetcher = { _, done -> done(ConfigReply(ConfigReply.OK, config, null)) },
            clock = { NOW },
            bundled = config,
            verifyBridgeOrigins = N22TestSigning.verifier(),
        )
    }

    private fun privacy(): AppPrivacy {
        val gate =
            PrivacyGate(ConsentedStore(), clock = { NOW }, bundledPolicyVersion = "1").apply {
                retryScheduler = RetryScheduler { _, _ -> }
                withdrawalCleanup = {}
            }
        return AppPrivacy(gate, environmentSettled = { true }, clock = { NOW }).also { it.coldStart() }
    }

    private fun update(): AppUpdate {
        val store = MemoryUpdateStore()
        val passed = UpdateCheckResult("1.0.0", "1.0.0", "1.0.0", "huawei", listOf(UpdateStoreListing("huawei", "1.0.0")))
        return AppUpdate(
            gate = UpdateGate(store, { NOW }, appVersion = "1.0.0", platform = "android", channel = "official", installSource = null),
            store = store,
            checker = { UpdateCheckOutcome.Success(passed) },
            stores = NoStores,
            scope = scope,
            canCheck = { true },
            clock = { NOW },
        ).also { it.coldStart() }
    }

    private fun client() =
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { error("不联网") },
            context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
            device = FixtureDevice,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            inFlight = inFlight,
        )

    private fun tracker() =
        TrackerQueue(
            readFile = { null },
            writeFile = { trackerDisk = it },
            sink = { false },
            privacy = PrivacyStateRaw.CONSENTED,
            userId = { null },
            deviceId = "device-fixture",
            platform = ClientPlatformRaw.ANDROID,
            appVersion = "1.0.0",
            sessionId = "session-test",
            clock = { NOW },
            canUpload = { false },
        )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun idleFor(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS)

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.code(): Int = getValue("code").jsonPrimitive.int

    private fun JsonObject.text(key: String): String? = get(key)?.jsonPrimitive?.content

    private class ConsentedStore : PrivacyStore {
        override var decisionRaw: String = "consented"
        override var consentedVersion: String? = "1"
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = false
    }

    private object FixtureDevice : DeviceCredentials {
        override val deviceId: String = "device-fixture"
        override val installSecret: String = "install-fixture"
    }

    private object NoStores : StoreAccess {
        override val installSource: String? = null

        override fun canOpen(storeKey: String) = false

        override fun open(storeKey: String) = false
    }

    private object NoUi : BridgeUi {
        override fun toast(
            text: String,
            long: Boolean,
        ) = Unit

        override fun showLoading(text: String?) = Unit

        override fun hideLoading() = Unit

        override fun setNavBar(params: JsonObject) = true

        override fun close() = Unit
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val ORIGIN = "https://h5.example.test"
        const val SHARE = "share.open"
        const val NATIVE_ERROR = 90500

        /** 面板一直没盖上来时最多等多久。 */
        const val PANEL_SECONDS = 10L
    }
}
