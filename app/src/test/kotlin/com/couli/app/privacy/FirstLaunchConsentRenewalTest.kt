package com.couli.app.privacy

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.login.AppLogin
import com.couli.app.routing.AppRouting
import com.couli.app.web.BridgeHostRegistry
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiClient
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
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.CredentialCleanerRegistry
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.router.PrivacyState
import com.couli.core.router.UpdateCheck
import com.couli.feature.login.PendingInviteCode
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 刚在首启弹窗里同意了新版、首启上报还没报完时收到 10004（BR-ID-11 细则「包内协议副本」②、BR-ID-12）：结论一变 AppLogin 就带令牌补查 getMe，早于上报。
 * 不能为同一版再弹一次。隐私闸门、首启上报、补同意协调器取自 AppModule，登录是真实的 [AppLogin]；假服务在收到这个账号的第 3 版隐私同意之前，对 getMe
 * 一律回 10004。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class FirstLaunchConsentRenewalTest {
    private class Sent(
        val path: String,
        val token: String?,
        val body: String,
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val main get() = shadowOf(Looper.getMainLooper())
    private val decision by lazy { SharedPreferencesPrivacyStore(context) }
    private val scope = MainScope()
    private val sent = CopyOnWriteArrayList<Sent>()

    /** 服务端已经记下第 3 版同意的令牌。 */
    private val renewed = CopyOnWriteArrayList<String>()

    /** 放行之前，隐私同意的上报一直在途。 */
    private val consentGate = CountDownLatch(1)

    /** 放行之前，getMe 的响应（判定已经做出）不送达。 */
    private val meGate = CountDownLatch(1)

    @Volatile
    private var consentCode = 0
    private lateinit var server: MockWebServer

    private val tokens = MemorySessionTokens("access-A", "refresh-A", SessionScopeRaw.FULL, "account-A")
    private val deviceStore = MemoryDeviceCredentialStore().apply { save("device-1", "test-only.install.device-a") }
    private val inFlight = InFlightCalls()
    private val barrier = CredentialReadBarrier()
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
        val legal = AppModule.legalVersions()
        val online = Json.parseToJsonElement("""{"legal":{"privacy":{"version":3},"agreement":{"version":1}}}""").jsonObject
        AppModule.privacyGate(
            context,
            CredentialCleanerRegistry(),
            Provider { device },
            Provider { error("本用例不初始化联盟") },
            Provider { error("本用例不初始化推送") },
            legal,
            Provider { report },
            barrier,
            inFlight,
            CurrentLegalVersions(legal) { online },
        )
    }
    private val privacy: AppPrivacy by lazy { AppPrivacy(gate, environmentSettled = { true }) }
    private lateinit var login: AppLogin
    private lateinit var renewal: ConsentRenewalCoordinator

    /** 弹窗依次出现过的状态。 */
    private val shown = mutableListOf<ConsentRenewalState>()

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
                    val one = Sent(path, request.getHeader(HeaderNames.AUTHORIZATION), request.body.readUtf8())
                    sent += one
                    return answer(one)
                }
            }
        server.start()
    }

    /** 冷启动到首屏：次序同 Application 与 AppModule（登录先于协调器订阅隐私结论）。 */
    private fun launchApp() {
        privacy.coldStart()
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val routing = AppRouting(context, environment, initialPrivacy = privacy.conclusion)
        privacy.onConclusionChanged { routing.privacy.value = it }
        val legal = AppModule.legalVersions()
        login = AppLogin(client, tokens, routing, { UpdateCheck.OK }, {}, legal, sessionScope = scope, pendingInvite = PendingInviteCode())
        privacy.onConclusionChanged { login.syncSession() }
        renewal = AppModule.consentRenewal(context, client, privacy, Provider { report }, BridgeHostRegistry())
        renewalGate = renewal
        renewal.enable()
        scope.launch(Dispatchers.Unconfined) { renewal.state.collect { shown += it } }
        privacy.initializeIfReady()
    }

    @After
    fun stop() {
        consentGate.countDown()
        meGate.countDown()
        renewal.disable()
        scope.cancel()
        main.idle()
        server.shutdown()
    }

    private fun answer(request: Sent): MockResponse =
        when (request.path) {
            ME -> {
                val blocked = request.token !in renewed
                meGate.await(WAIT_SECONDS, TimeUnit.SECONDS)
                if (blocked) envelope(10004, """{"consent_type":"privacy"}""") else envelope(0, """{"phone_bound":true}""")
            }

            CONSENTS -> {
                val body = Json.parseToJsonElement(request.body).jsonObject
                val privacy = body["type"] == JsonPrimitive("privacy")
                if (privacy) consentGate.await(WAIT_SECONDS, TimeUnit.SECONDS)
                if (privacy && consentCode == 0 && body["version"] == JsonPrimitive(3)) request.token?.let { renewed += it }
                envelope(consentCode)
            }

            POINTER -> {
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

    /** 基本模式里点【开启完整功能】并同意新版。 */
    private fun consentFromBasicMode() {
        decision.decisionRaw = PrivacyDecision.BASIC_MODE.raw
        decision.basicMode = true
        launchApp()
        privacy.requestFullFunction()
        privacy.agree()
        assertEquals(PrivacyState.CONSENTED, privacy.conclusion)
    }

    /** getMe 被拦、协调器已经接手，隐私同意的上报还在途。 */
    private fun untilMeIsBlocked() {
        meGate.countDown()
        until("getMe 被拦") { at(POINTER).isNotEmpty() && privacyReports().size == 1 }
        settle()
        assertEquals("还在等", listOf("Bearer access-A"), at(ME).map { it.token })
        assertNotAsked()
    }

    private fun assertNotAsked() = assertEquals("没有再弹一次", listOf<ConsentRenewalState>(ConsentRenewalState.Hidden), shown)

    private fun assertMeSucceededWithoutAsking() {
        until("getMe 有了结果") { login.phoneBound("account-A") == true || shown.size > 1 }
        settle()
        assertNotAsked()
        assertEquals("getMe 最终成功", true, login.phoneBound("account-A"))
        assertEquals("被拦 1 次、重放 1 次", listOf("Bearer access-A", "Bearer access-A"), at(ME).map { it.token })
        assertEquals("只有首启那一条，没有另报", 1, privacyReports().size)
        assertEquals("3", decision.consentedVersion)
    }

    @Test
    fun consentingFromBasicModeIsNotAskedAgain() {
        consentFromBasicMode()
        untilMeIsBlocked()
        consentGate.countDown()
        assertMeSucceededWithoutAsking()
    }

    @Test
    fun consentingAtAColdStartIsNotAskedAgain() {
        launchApp()
        assertTrue("线上已是第 3 版，冷启动先弹首启弹窗", privacy.promptShowing)
        privacy.agree()
        untilMeIsBlocked()
        consentGate.countDown()
        assertMeSucceededWithoutAsking()
    }

    /** 10004 送达之前上报已经报成：同样是同意之前发出的请求，不再问。 */
    @Test
    fun aRefusalDeliveredAfterTheReportSucceededIsNotAskedAgain() {
        consentFromBasicMode()
        until("getMe 已被判拦下") { at(ME).size == 1 }
        consentGate.countDown()
        until("首启那条报成了") { FirstLaunchConsentStore(context).read() == null }
        assertNull(login.phoneBound("account-A"))
        meGate.countDown()
        assertMeSucceededWithoutAsking()
    }

    /** 服务端明确拒绝了首启那条（本次进程不再试）：这时才弹，同意之后原请求照样重放。 */
    @Test
    fun aRejectedReportOpensTheDialog() {
        consentCode = 20001
        consentFromBasicMode()
        untilMeIsBlocked()
        consentGate.countDown()
        until("弹窗可同意") { renewal.state.value is ConsentRenewalState.Ready }
        assertEquals("没有当成已同意去重放", 1, at(ME).size)
        consentCode = 0
        renewal.agree()
        until("getMe 最终成功") { login.phoneBound("account-A") == true }
        assertEquals(2, privacyReports().size)
    }

    /** 等上报期间换成了 B：A 的等待结束；A 那条报没报成都与 B 无关，B 要自己看过才算。 */
    @Test
    fun theConsentOfAnotherAccountLetsNobodyElsePass() {
        consentFromBasicMode()
        untilMeIsBlocked()
        tokens.clear()
        tokens.save("access-B", "refresh-B", SessionScopeRaw.FULL, "account-B")
        login.syncSession()
        renewal.onSessionChanged()
        until("B 自己被问") { renewal.state.value is ConsentRenewalState.Ready }
        consentGate.countDown()
        until("服务端记下了 A 的同意") { "Bearer access-A" in renewed }
        settle()
        assertTrue("B 的弹窗还在", renewal.state.value is ConsentRenewalState.Ready)
        assertEquals("都没有重放", listOf("Bearer access-A", "Bearer access-B"), at(ME).map { it.token })
        assertNull(login.phoneBound("account-B"))
    }

    // ---------------------------------------------------------------- 工具

    private fun at(path: String) = sent.filter { it.path == path }

    private fun privacyReports() = at(CONSENTS).filter { "\"type\":\"privacy\"" in it.body }

    private fun settle() =
        repeat(20) {
            main.idleFor(Duration.ofMillis(1))
            Thread.sleep(5)
        }

    private fun until(
        label: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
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
        const val WAIT_SECONDS = 9L
        const val ME = "/v1/me"
        const val CONSENTS = "/v1/consents"
        const val POINTER = "/v1/agreements/privacy"
        const val TEXT = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"正文"}]}]}"""
    }
}
