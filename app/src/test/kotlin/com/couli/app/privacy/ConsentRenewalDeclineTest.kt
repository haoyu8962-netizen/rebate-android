package com.couli.app.privacy

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.web.BridgeHostRegistry
import com.couli.core.bridge.BridgeCallerState
import com.couli.core.bridge.BridgeHost
import com.couli.core.bridge.BridgePrivacy
import com.couli.core.bridge.BridgeProtocol
import com.couli.core.bridge.BridgeServices
import com.couli.core.bridge.BridgeUi
import com.couli.core.bridge.BridgeUpdateState
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.ClientIdentity
import com.couli.core.network.CredentialReadBarrier
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.HeaderNames
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryDeviceCredentialStore
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.NetworkHooks
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.RequestSigner
import com.couli.core.network.SessionScopeRaw
import com.couli.core.network.StoredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.router.PrivacyState
import java.io.File
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlin.concurrent.thread
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 运行中收到 10004、两次拒绝补同意之后（BR-ID-11 细则「包内协议副本」②，负责人 2026-12-22）：进基本模式、不带任何凭据、什么都不清、不写同意记录；
 * 以后重新同意恢复登录态。隐私闸门、凭据屏障、撤回清理名单、首启上报、补同意协调器都取自真实的 AppModule，网络核心对本机假服务。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ConsentRenewalDeclineTest {
    private class Sent(
        val path: String,
        val token: String?,
        val deviceId: String?,
        val body: String,
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val main get() = shadowOf(Looper.getMainLooper())
    private val decision by lazy { SharedPreferencesPrivacyStore(context) }
    private val scope = MainScope()
    private val sent = CopyOnWriteArrayList<Sent>()
    private val releaseSlow = CountDownLatch(1)
    private lateinit var server: MockWebServer

    private val tokens = MemorySessionTokens("access-A", "refresh-A", SessionScopeRaw.FULL, "account-A")
    private val deviceStore = MemoryDeviceCredentialStore().apply { save("device-1", "test-only.install.device-a") }
    private val inFlight = InFlightCalls()
    private val barrier = CredentialReadBarrier()
    private val bridges = BridgeHostRegistry()
    private var cleanups = 0
    private var renewalGate: ConsentRenewalCoordinator? = null

    private val device =
        DeviceRegistry(
            platform = ClientPlatformRaw.ANDROID,
            idReader = { error("已有设备凭据，不读标识") },
            store = deviceStore,
            privacy = {
                if (privacy.conclusion == PrivacyState.CONSENTED) PrivacyStateRaw.CONSENTED else PrivacyStateRaw.BASIC_MODE
            },
            client = { client },
            epochs = inFlight::epochs,
            readBarrier = barrier,
        )
    private val client: ApiClient by lazy {
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.2.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            // 与 AppModule.apiClient 同一份换算：网络层看的是 AppPrivacy 的结论
            context = {
                val conclusion =
                    when (privacy.conclusion) {
                        PrivacyState.CONSENTED -> PrivacyRaw.FULL
                        PrivacyState.BASIC_MODE -> PrivacyRaw.BASIC
                        PrivacyState.NOT_DECIDED -> PrivacyRaw.UNDECIDED
                    }
                NetworkContext(conclusion, true, !privacy.credentialAccess.cleanupPending, UpdateRaw.SUPPORTED)
            },
            device = device,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            hooks = NetworkHooks(consentRenewal = { renewalGate }),
            sleeper = {},
            inFlight = inFlight,
            readBarrier = barrier,
        )
    }
    private val report by lazy { AppModule.firstLaunchConsentReport(context, Provider { client }, Provider { privacy }) }
    private val gate by lazy {
        val cleaners = AppModule.credentialCleaners(context, tokens, inFlight, Provider { device }, Provider { tracker }, bridges)
        cleaners.register("counted") { cleanups += 1 }
        val legal = AppModule.legalVersions()
        val online = { Json.parseToJsonElement("""{"legal":{"privacy":{"version":3},"agreement":{"version":1}}}""").jsonObject }
        AppModule.privacyGate(
            context,
            cleaners,
            Provider { device },
            Provider { error("本用例不初始化联盟") },
            Provider { error("本用例不初始化推送") },
            legal,
            Provider { report },
            barrier,
            inFlight,
            CurrentLegalVersions(legal) { if (onlineKnown) online() else null },
        )
    }

    /** 冷启动时还没拉到线上的第 3 版，否则会先重弹首启弹窗。 */
    private var onlineKnown = false
    private val privacy: AppPrivacy by lazy { AppPrivacy(gate, environmentSettled = { true }).also { it.coldStart() } }
    private val tracker =
        TrackerQueue(
            readFile = { null },
            writeFile = {},
            sink = { false },
            privacy = "consented",
            userId = { null },
            deviceId = "device-1",
            platform = "android",
            appVersion = "1.0.0",
            sessionId = "session",
            clock = { 0L },
            canUpload = { false },
        )
    private val renewal by lazy {
        AppModule.consentRenewal(context, client, privacy, Provider { report }, bridges).also {
            renewalGate = it
            it.enable()
        }
    }

    @Before
    fun start() {
        listOf(CouliPreferenceNamespaces.PRIVACY_DECISION, FirstLaunchConsentStore.NAME).forEach { context.deleteSharedPreferences(it) }
        decision.consentedVersion = "1"
        decision.consentedAgreementVersion = 1
        decision.consentedAtMillis = 5L
        decision.decisionRaw = PrivacyDecision.CONSENTED.raw
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty().substringBefore('?')
                    sent +=
                        Sent(
                            path,
                            request.getHeader(HeaderNames.AUTHORIZATION),
                            request.getHeader(HeaderNames.DEVICE_ID),
                            request.body.readUtf8(),
                        )
                    return answer(path)
                }
            }
        server.start()
        privacy.initializeIfReady()
        renewal
        onlineKnown = true
    }

    @After
    fun stop() {
        releaseSlow.countDown()
        renewal.close()
        scope.cancel()
        main.idle()
        server.shutdown()
    }

    private fun answer(path: String): MockResponse =
        when (path) {
            ORDERS -> {
                if (reports().any { it.token != null && "\"version\":3" in it.body }) envelope(0) else envelope(10004, BLOCKED)
            }

            ME -> {
                releaseSlow.await(20, TimeUnit.SECONDS)
                envelope(0)
            }

            "/v1/agreements/privacy" -> {
                envelope(
                    0,
                    """{"type":"privacy","version":3,"min_version":3,"article_id":"article-3","article_version":13,""" +
                        """"text_sha256":"${RequestSigner.sha256Hex(TEXT.encodeToByteArray())}"}""",
                )
            }

            "/v1/articles/article-3" -> {
                envelope(
                    0,
                    """{"article_id":"article-3","category":"agreement","title":"隐私政策","version":13,"body":${JsonPrimitive(TEXT)}}""",
                )
            }

            else -> {
                envelope(0)
            }
        }

    // ---------------------------------------------------------------- 拒绝

    @Test
    fun decliningTwiceEntersBasicModeAndKeepsEverything() {
        val order = mutableListOf<String>()
        privacy.onConclusionChanged { order += "router $it ${renewal.state.value == ConsentRenewalState.Hidden}" }
        privacy.onConclusionChanged(beforeRouting = true) { order += "shell $it" }
        privacy.onConsentEvent { order += "event $it" }
        val waiting = List(3) { send("listOrders") }
        val slow = send("getMe")
        until("弹窗可同意") { renewal.state.value is ConsentRenewalState.Ready && at(ORDERS).size == 3 && at(ME).size == 1 }

        renewal.decline()
        main.idle()
        assertEquals("第一次只给二次说明", PrivacyState.CONSENTED, privacy.conclusion)
        assertFalse(waiting.any { it.isCompleted } || slow.isCompleted)

        renewal.confirmDecline()
        assertEquals("同步生效", PrivacyState.BASIC_MODE, privacy.conclusion)
        assertEquals(listOf("shell BASIC_MODE", "router BASIC_MODE true", "event DECLINED"), order)
        until("等待的与在途的都结束") { waiting.all { it.isCompleted } && slow.isCompleted }
        waiting.forEach { assertEquals("按原来的 10004 结束", 10004, (it.getCompleted() as ApiResult.Failure).code) }
        assertFalse("在途的被取消，不等响应", slow.getCompleted() is ApiResult.Success)
        assertEquals(1L, releaseSlow.count)

        assertEquals("已保存", PrivacyDecision.BASIC_MODE.raw to true, decision.decisionRaw to decision.basicMode)
        assertEquals("同意版本留着", "1", decision.consentedVersion)
        assertEquals("令牌留着", "access-A" to "account-A", tokens.accessToken to tokens.userId)
        assertEquals("设备凭据留着", StoredDevice.Present("device-1", "test-only.install.device-a"), deviceStore.stored)
        assertEquals("撤回清理一项都不跑", 0, cleanups)
        assertFalse(privacy.credentialAccess.cleanupPending)

        val before = sent.size
        val blocked = send("listOrders")
        val open = send("searchProducts", "keyword=a")
        until("拒绝之后的请求") { blocked.isCompleted && open.isCompleted }
        assertTrue("要登录的不发", blocked.getCompleted() is ApiResult.LocalReject)
        assertTrue("匿名浏览照常：${open.getCompleted()}", open.getCompleted() is ApiResult.Success)
        val later = sent.drop(before)
        assertEquals(listOf("/v1/products/search"), later.map { it.path })
        assertEquals("不带令牌与设备标识", listOf(null to null), later.map { it.token to it.deviceId })
        assertEquals("重放 0 次", 3, at(ORDERS).size)
        assertTrue("没有同意记录，也没有撤回记录", reports().isEmpty())
        assertEquals("不再问", ConsentRenewalState.Hidden, renewal.state.value)
    }

    /**
     * 屏障打开到动作结束之间：后台线程此刻发请求，不能还按「已同意」读到令牌。探针卡在屏障刚打开、[AppPrivacy] 的动作还没收尾的那一刻。
     */
    @Test
    fun aRequestRightAfterTheBarrierOpensCarriesNoCredential() {
        val raise = gate.credentialBarrier
        var probed: ApiResult? = null
        gate.credentialBarrier = { publish ->
            raise(publish)
            thread { probed = client.execute(ApiCall("searchProducts", query = "keyword=probe")) }.join(TimeUnit.SECONDS.toMillis(20))
        }
        privacy.declineRenewal()
        assertTrue("$probed", probed is ApiResult.Success)
        val probe = at("/v1/products/search").single()
        assertNull(probe.token)
        assertNull(probe.deviceId)
    }

    /** 在途的桥调用当场结束，不等它自己的结果。 */
    @Test
    fun bridgeCallsInFlightAreEnded() {
        val replies = mutableListOf<String>()
        val host =
            BridgeHost(
                { BridgeProtocol(setOf(ORIGIN), JsonObject(emptyMap()), emptySet()) },
                { BridgeCallerState(BridgePrivacy.CONSENTED, accountKey = "account-A", update = BridgeUpdateState.CHECKING) },
                unused<BridgeServices>(),
                unused<BridgeUi>(),
                { awaitCancellation() },
                scope,
            )
        bridges.add(host)
        send("listOrders")
        until("弹窗可同意") { renewal.state.value is ConsentRenewalState.Ready }
        host.handle("""{"v":1,"id":"u-1","method":"auth.getUser","params":{}}""", ORIGIN, true, false) { replies += it }
        main.idle()
        assertTrue("还在途", replies.isEmpty())
        renewal.decline()
        renewal.confirmDecline()
        main.idle()
        val reply = Json.parseToJsonElement(replies.single()).jsonObject
        assertEquals(CANCELLED, reply.getValue("code").jsonPrimitive.int)
    }

    /** 「我的」要停的那几样由 AppModule 在拒绝之后调（按源码核对装配；各停什么见 StopAfterRenewalDeclinedTest）。 */
    @Test
    fun theAppStopsTheMePageThereToo() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val module = File(root, "app/src/main/kotlin/com/couli/app/AppModule.kt").readText().filterNot(Char::isWhitespace)
        assertTrue(module.contains("bridges.invalidateAll()meInstance?.stopAfterRenewalDeclined()}"))
    }

    // ---------------------------------------------------------------- 重新同意

    @Test
    fun consentingLaterRestoresTheSignInAndReportsToTheAccount() {
        send("listOrders")
        until("弹窗可同意") { renewal.state.value is ConsentRenewalState.Ready }
        renewal.decline()
        renewal.confirmDecline()
        assertNull("基本模式里认不出是谁", client.sessionIdentity().account)

        privacy.requestFullFunction()
        privacy.agree()
        assertEquals(PrivacyState.CONSENTED, privacy.conclusion)
        assertEquals("令牌还有效：登录态恢复", "account-A", client.sessionIdentity().account)
        until("同意记录报完") { FirstLaunchConsentStore(context).read() == null }
        assertEquals("记到这个账号", setOf("Bearer access-A"), reports().map { it.token }.toSet())
        val versions = reports().map { Json.parseToJsonElement(it.body).jsonObject }.associate { it["type"] to it["version"] }
        assertEquals(mapOf(JsonPrimitive("privacy") to JsonPrimitive(3), JsonPrimitive("agreement") to JsonPrimitive(1)), versions)

        val again = send("listOrders")
        until("订单") { again.isCompleted }
        assertTrue("${again.getCompleted()}", again.getCompleted() is ApiResult.Success)
        assertEquals("Bearer access-A" to "device-1", at(ORDERS).last().let { it.token to it.deviceId })
        assertTrue("没有重新登录、没有重新注册设备", sent.none { it.path.startsWith("/v1/auth/") || it.path == "/v1/devices" })
    }

    // ---------------------------------------------------------------- 工具

    private fun send(
        operation: String,
        query: String? = null,
    ): Deferred<ApiResult> = scope.async { client.send(ApiCall(operation, query = query)) }

    private fun at(path: String) = sent.filter { it.path == path }

    private fun reports() = at("/v1/consents")

    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("不该用到 ${method.name}") } as T

    private fun until(
        label: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition() && System.nanoTime() < deadline) {
            main.idleFor(Duration.ofMillis(1))
            Thread.sleep(2)
        }
        assertTrue(label, condition())
    }

    private fun envelope(
        code: Int,
        data: String = "{}",
    ) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"trace-000777"}""")

    private companion object {
        const val ORDERS = "/v1/orders"
        const val ME = "/v1/me"
        const val ORIGIN = "https://h5.couli.example"
        const val CANCELLED = 90500
        const val BLOCKED = """{"consent_type":"privacy"}"""
        const val TEXT = """{"type":"doc","content":[]}"""
    }
}
