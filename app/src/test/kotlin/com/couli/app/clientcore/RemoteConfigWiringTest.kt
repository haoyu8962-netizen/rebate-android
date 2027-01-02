package com.couli.app.clientcore

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.AppStartup
import com.couli.app.agent.AgentEntryConfirmation
import com.couli.app.agent.AgentEntryOwner
import com.couli.app.privacy.AppPrivacy
import com.couli.app.search.SearchDraftTexts
import com.couli.app.trade.AppTrade
import com.couli.app.update.AppUpdate
import com.couli.app.update.StoreAccess
import com.couli.app.web.BridgeHostRegistry
import com.couli.core.clientcore.BundledConfig
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.AppEnvironment
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.SecretCipher
import com.couli.core.network.UnregisteredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.RetryScheduler
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.router.PrivacyState
import com.couli.core.router.SessionState
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateGate
import com.couli.generated.DefaultTexts
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 远端配置的正式接线（[AppModule.appConfig] 与 [AppStartup]，真网络核心对本机假服务）：第一次打开时购买按维护中、AI 入口不显示，拉到配置后
 * 不重启就恢复；后台改的文字在同意隐私政策之后才取，取到后用在下一次取字上，下次打开不联网也还在。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class RemoteConfigWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val paths = ConcurrentLinkedQueue<String>()
    private val release = CountDownLatch(1)

    /** 配置接口此刻答不上来。 */
    @Volatile private var configDown = false
    private val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }

    @Before
    fun setUp() {
        cleanUp()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    paths += request.requestUrl!!.encodedPath
                    if (configDown && request.requestUrl!!.encodedPath == "/v1/config") return MockResponse().setResponseCode(503)
                    val data =
                        if (request.requestUrl!!.encodedPath == "/v1/config") {
                            release.await(WAIT_SECONDS, TimeUnit.SECONDS)
                            BundledConfig.dataJson.replace("\"2026100201\"", "\"5\"")
                        } else {
                            """{"version":"5","items":{"state":{"retry":"再来一次"}}}"""
                        }
                    return MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"code":0,"msg":"","data":$data,"trace_id":"t"}""")
                }
            }
        server.start()
    }

    @After
    fun tearDown() {
        release.countDown()
        server.shutdown()
        DefaultTexts.deliver(null)
        cleanUp()
    }

    private fun cleanUp() {
        File(context.filesDir, "couli_config").deleteRecursively()
        context
            .getSharedPreferences(CouliPreferenceNamespaces.PRIVACY_DECISION, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private val privacy by lazy {
        AppPrivacy(
            PrivacyGate(SharedPreferencesPrivacyStore(context), clock = { 1L }, bundledPolicyVersion = "1").apply {
                withdrawalCleanup = {}
                retryScheduler = RetryScheduler { _, _ -> }
            },
            environmentSettled = { gate.isSettled },
            clock = { 1L },
        )
    }

    /** 网络层按已同意放行，用来单看字典自己认不认隐私结论。 */
    private var networkAlwaysOpen = false

    private val client by lazy {
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            context = {
                val consented = networkAlwaysOpen || privacy.conclusion == PrivacyState.CONSENTED
                NetworkContext(
                    if (consented) PrivacyRaw.FULL else PrivacyRaw.UNDECIDED,
                    environmentSettled = true,
                    credentialsReadable = true,
                    update = UpdateRaw.SUPPORTED,
                )
            },
            device = UnregisteredDevice,
            tokens = MemorySessionTokens(),
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            sleeper = {},
        )
    }

    private fun appConfig() = AppModule.appConfig(context, gate, Provider { client }, Provider { privacy })

    private fun start(config: AppConfig) {
        val updates = MemoryUpdateStore()
        val update =
            AppUpdate(
                gate = UpdateGate(updates, clock = { 1L }, "1.0.0", platform = "android", channel = "official", installSource = null),
                store = updates,
                checker = { CompletableDeferred<Nothing>().await() },
                stores = NoStores,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                canCheck = { false },
                clock = { 1L },
            )
        val tracker = AppTracker({ error("本用例不上报") }, scheduler = { _, _ -> AutoCloseable {} }, environmentSettled = { false })
        AppStartup(gate, config, privacy, update, tracker).onApplicationCreate()
    }

    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (!condition() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(POLL_MILLIS)
        }
        assertTrue(what, condition())
    }

    /** 等到请求不再增加：这一次拉取（含网络层自己的重试）已经结算。 */
    private fun awaitQuiet() {
        var seen = -1
        await("请求停下来") {
            val before = seen
            seen = paths.size
            Thread.sleep(QUIET_MILLIS)
            seen > 0 && seen == before
        }
    }

    private fun AppConfig.buyState(): BuyButtonState {
        val card = Json.parseToJsonElement(CARD).jsonObject
        return ProductCardMapper
            .map(card, SearchDraftTexts, nowMillis = 0L, purchaseStatus = AppTrade.platformStatusIn(store, "taobao"))
            .buyState
    }

    @Test
    fun buyingAndTheAiEntryOpenOnlyAfterTheFirstFetch() {
        val config = appConfig()
        val entry = AgentEntryConfirmation(config.store)
        val owner = AgentEntryOwner("test", 1, SessionState.GUEST, "consented").also(entry::sync)
        start(config)
        assertEquals("maintenance", AppTrade.platformStatusIn(config.store, "taobao"))
        assertEquals("卡片照常出，只是按钮先不能买", BuyButtonState.RETRY_LATER, config.buyState())
        assertFalse(entry.visible(owner))
        release.countDown()
        await("拉到配置就恢复") { !config.store.expired }
        assertEquals("on", AppTrade.platformStatusIn(config.store, "taobao"))
        assertEquals(BuyButtonState.NORMAL, config.buyState())
        assertTrue(entry.visible(owner))
    }

    /** 第一次没拉到：停在前台不用操作，主线程过了 5 秒自己再拉，拉到就恢复；时间没到不提前问。 */
    @Test
    fun aFailedFirstFetchIsRetriedOnTheMainThreadAfterFiveSeconds() {
        configDown = true
        release.countDown()
        val config = appConfig()
        start(config)
        awaitQuiet()
        assertTrue(config.store.expired)
        configDown = false
        val asked = paths.size
        shadowOf(Looper.getMainLooper()).idleFor(RETRY_MILLIS - 1, TimeUnit.MILLISECONDS)
        awaitQuiet()
        assertEquals("时间没到不问", asked, paths.size)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS)
        await("自己拉到就恢复") { !config.store.expired }
        assertEquals("on", AppTrade.platformStatusIn(config.store, "taobao"))
    }

    @Test
    fun textsChangedInTheConsoleArriveAfterConsentAndStayForTheNextOpening() {
        val bundled = DefaultTexts.bundled(RETRY)
        val config = appConfig()
        start(config)
        release.countDown()
        await("配置已生效") { config.store.dictVersion == "5" }
        assertEquals("同意之前不请求字典", listOf("/v1/config"), paths.toList())
        assertEquals(bundled, SearchDraftTexts.text(RETRY))

        privacy.agree()
        await("同意后补取") { SearchDraftTexts.text(RETRY) == "再来一次" }
        await("存到本机") { File(context.filesDir, "couli_config/dict.json").isFile }

        DefaultTexts.deliver(null)
        val reopened = appConfig()
        reopened.loadLocalIfReady()
        assertEquals("再来一次", SearchDraftTexts.text(RETRY))
        assertEquals("版本没变不再取", 1, paths.count { it == "/v1/dict" })
        reopened.clearDictionary()
        assertEquals("切换环境后回到包内", bundled, SearchDraftTexts.text(RETRY))
    }

    @Test
    fun theDictionaryItselfWaitsForConsent() {
        networkAlwaysOpen = true
        val config = appConfig()
        start(config)
        release.countDown()
        await("配置已生效") { config.store.dictVersion == "5" }
        // 真去取的话在后台线程上：留一会儿再看
        Thread.sleep(QUIET_MILLIS)
        assertEquals("没同意，网络层放行也不取", listOf("/v1/config"), paths.toList())
        privacy.agree()
        await("同意后才取") { "/v1/dict" in paths }
    }

    @Test
    fun theEnvironmentSwitchCleanupDropsTheDictionary() {
        val bundled = DefaultTexts.bundled(RETRY)
        val config = appConfig()
        start(config)
        release.countDown()
        privacy.agree()
        await("字典已取到") { SearchDraftTexts.text(RETRY) == "再来一次" }
        val saved = File(context.filesDir, "couli_config/dict.json")
        await("存到本机") { saved.isFile }

        // 只看字典那一项；别的清理项在这里没有接对象，失败不管
        AppModule
            .environmentSwitchCleaners(
                context,
                MemorySessionTokens(),
                NoCipher,
                InFlightCalls(),
                Provider<DeviceRegistry> { error("本用例没有设备") },
                Provider { config },
                Provider<TrackerQueue> { error("本用例没有埋点队列") },
                Provider { gate },
                Provider<PrivacyGate> { error("本用例不重新注册设备") },
                BridgeHostRegistry(),
            ).registered()
            .forEach { runCatching { it.clean(AppEnvironment.TEST, AppEnvironment.STAGING) } }

        assertEquals(bundled, SearchDraftTexts.text(RETRY))
        assertFalse(saved.exists())
    }

    private object NoCipher : SecretCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain

        override fun decrypt(sealed: ByteArray): ByteArray = sealed
    }

    private object NoStores : StoreAccess {
        override val installSource: String? = null

        override fun canOpen(storeKey: String) = false

        override fun open(storeKey: String) = false
    }

    private companion object {
        const val WAIT_SECONDS = 10L
        const val POLL_MILLIS = 10L
        const val RETRY_MILLIS = 5_000L
        const val QUIET_MILLIS = 300L
        const val RETRY = "state.retry"
        const val CARD =
            """{"product_key":"tb:1","platform":"taobao","title":"商品","availability":"ok","price_fen":1200,""" +
                """"coupon_fen":200,"final_price_fen":1000,""" +
                """"rebate_basis":"normal","rebate_min_fen":100,"rebate_max_fen":100,"cta":{"text_key":"btn.buy"}}"""
    }
}
