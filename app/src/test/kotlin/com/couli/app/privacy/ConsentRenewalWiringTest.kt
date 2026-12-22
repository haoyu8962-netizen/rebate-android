@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.app.privacy

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.clientcore.AppConfig
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.ClipboardReviewLogin0724Graph
import com.couli.app.web.BridgeHostRegistry
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.AppEnvironment
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.config.EnvironmentSwitchCleanerRegistry
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryDeviceCredentialStore
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.RequestSigner
import com.couli.core.network.SecretCipher
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.router.PrivacyState
import com.couli.core.router.SessionState
import com.couli.feature.trade.webCodeAccountTag
import java.util.Collections
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** AppModule 的真实接线：真 ApiClient、真协调器、真会话通知，只替换网络出口。各条规则本身见 ConsentRenewalCoordinatorTest。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ConsentRenewalWire::class, ClipboardReviewCipher0724::class],
)
class ConsentRenewalWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val decision = SharedPreferencesPrivacyStore(context)
    private val report = FirstLaunchConsentStore(context)

    @Before
    fun start() {
        clear()
        decision.consentedVersion = "1"
        decision.consentedAtMillis = 5L
        decision.decisionRaw = PrivacyDecision.CONSENTED.raw
        ConsentRenewalWire.reset()
    }

    @After
    fun clear() {
        listOf(CouliPreferenceNamespaces.PRIVACY_DECISION, FirstLaunchConsentStore.NAME).forEach {
            context
                .getSharedPreferences(it, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
    }

    private fun signedIn(test: (ClipboardReviewLogin0724Graph, ConsentRenewalCoordinator) -> Unit) =
        ClipboardReviewLogin0724Graph().use { graph ->
            val consentReport = AppModule.firstLaunchConsentReport(context, Provider { graph.client }, Provider { graph.privacy })
            val renewal =
                AppModule.consentRenewal(context, graph.client, graph.privacy, Provider { consentReport }, BridgeHostRegistry())
            graph.loginAs(PHONE)
            test(graph, renewal)
        }

    private fun ClipboardReviewLogin0724Graph.orders(): Deferred<ApiResult> =
        CoroutineScope(Dispatchers.Main).async { client.send(ApiCall("listOrders")) }

    private fun ClipboardReviewLogin0724Graph.untilAsked(renewal: ConsentRenewalCoordinator) =
        until("弹窗可同意") { renewal.state.value is ConsentRenewalState.Ready }

    private fun orders() = ConsentRenewalWire.calls.filter { it.path == ORDERS }

    private fun reports() = ConsentRenewalWire.calls.filter { it.path == CONSENTS }

    @Test
    fun agreeingReportsForTheAccountRaisesTheLocalVersionAndReplaysTheCall() =
        signedIn { graph, renewal ->
            // 首启那次的隐私政策（第 1 版）还没报完：不能在这次同意之后再报上去
            report.record(atMillis = 5L, privacy = 1, agreement = 2)
            report.bind(report.read()!!.id, webCodeAccountTag("account-A"))
            renewal.enable()
            val before = graph.privacy.state.value
            val result = graph.orders()
            graph.untilAsked(renewal)
            renewal.agree()
            graph.until("重放成功") { result.isCompleted }

            assertTrue(result.getCompleted() is ApiResult.Success)
            assertEquals("原请求 1 次、重放 1 次", 2, orders().size)
            val sent = reports().single()
            assertTrue("用户级记录", sent.token.orEmpty().startsWith("Bearer "))
            assertEquals(JsonPrimitive(3), Json.parseToJsonElement(sent.body).jsonObject["version"])
            assertEquals("3", decision.consentedVersion)
            assertEquals(PrivacyDecision.CONSENTED.raw, decision.decisionRaw)
            assertEquals(5L, decision.consentedAtMillis)
            assertEquals("旧的隐私政策不再补报，用户协议照报", mapOf("agreement" to 2), report.read()!!.versions)
            assertEquals("隐私闸门的结论一点不动", before, graph.privacy.state.value)
            assertEquals(PrivacyState.CONSENTED, graph.privacy.conclusion)
        }

    @Test
    fun itIsWiredButOffUntilTheDialogExists() =
        signedIn { graph, renewal ->
            assertFalse(renewal.enabled)
            val result = graph.orders()
            graph.until("照旧交回错误") { result.isCompleted }
            assertEquals(10004, (result.getCompleted() as ApiResult.Failure).code)
            assertEquals(listOf(ORDERS), ConsentRenewalWire.calls.map { it.path }.filterNot { it.startsWith("/v1/auth/") })
        }

    /** 不替测试去通知协调器：退出、撤回都走各自的真实入口。 */
    @Test
    fun signingOutOrWithdrawingClosesTheDialog() {
        val changes =
            mapOf<String, (ClipboardReviewLogin0724Graph) -> Unit>(
                "退出" to { it.logout() },
                "确认撤回" to { it.privacy.withdrawConfirmed() },
                "进了基本模式" to { it.privacy.withdraw() },
            )
        changes.forEach { (label, change) ->
            ConsentRenewalWire.reset()
            signedIn { graph, renewal ->
                renewal.enable()
                val result = graph.orders()
                graph.untilAsked(renewal)
                change(graph)
                graph.until("$label：弹窗关闭") { renewal.state.value == ConsentRenewalState.Hidden }
                graph.until("$label：原调用结束") { result.isCompleted }
                assertFalse(label, result.getCompleted() is ApiResult.Success)
                assertEquals("$label：不重放", 1, orders().size)
                assertTrue("$label：不上报", reports().isEmpty())
                assertEquals("$label：本机版本不动", "1", decision.consentedVersion)
            }
        }
    }

    /** 两次拒绝：Router 的会话状态随结论变成游客；之后重新同意、令牌还有效，就恢复原来的登录状态，不用再登录。 */
    @Test
    fun decliningHidesTheSignInAndConsentingAgainBringsItBack() =
        signedIn { graph, renewal ->
            renewal.enable()
            val signedInState = graph.routing.session.value
            assertNotEquals(SessionState.GUEST, signedInState)
            val result = graph.orders()
            graph.untilAsked(renewal)
            renewal.decline()
            renewal.confirmDecline()
            graph.until("原调用结束") { result.isCompleted }
            assertEquals(10004, (result.getCompleted() as ApiResult.Failure).code)
            assertEquals(PrivacyState.BASIC_MODE, graph.privacy.conclusion)
            assertEquals(SessionState.GUEST, graph.routing.session.value)
            assertTrue(reports().isEmpty())

            graph.privacy.requestFullFunction()
            graph.privacy.agree()
            graph.settle()
            assertEquals(signedInState, graph.routing.session.value)
            assertEquals("只登录过一次", 1, ConsentRenewalWire.calls.count { it.path == "/v1/auth/login/sms" })
        }

    /** 真实的环境切换清理登记：清理用的会话与在途登记都不是弹窗那一套，弹窗关掉只能是因为登记了它自己那一项。 */
    @Test
    fun switchingTheEnvironmentClosesTheDialog() =
        signedIn { graph, renewal ->
            renewal.enable()
            val result = graph.orders()
            graph.untilAsked(renewal)
            environmentCleaners().switching(AppEnvironment.TEST, AppEnvironment.STAGING) {
                assertEquals("清理这一步就关了", ConsentRenewalState.Hidden, renewal.state.value)
            }
            graph.until("原调用结束") { result.isCompleted }
            assertEquals(10004, (result.getCompleted() as ApiResult.Failure).code)
            assertEquals("不重放", 1, orders().size)
            assertTrue("不上报", reports().isEmpty())
            assertEquals("不是用户拒绝", PrivacyState.CONSENTED, graph.privacy.conclusion)
        }

    private fun environmentCleaners(): EnvironmentSwitchCleanerRegistry {
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val device =
            DeviceRegistry(
                "android",
                { null },
                MemoryDeviceCredentialStore(),
                { "consented" },
                { error("不联网") },
                { CallEpochs(0, 0) },
            )
        val tracker =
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
        val config = AppConfig(ConfigStore({ null }, {}, { _, _ -> }, { 0L }, "{}"), { false })
        val otherPrivacy = PrivacyGate(SharedPreferencesPrivacyStore(context), { 0L }, "1")
        return AppModule.environmentSwitchCleaners(
            context,
            MemorySessionTokens(),
            PlainCipher,
            InFlightCalls(),
            Provider { device },
            Provider { config },
            Provider { tracker },
            Provider { gate },
            Provider { otherPrivacy },
            BridgeHostRegistry(),
        )
    }

    private object PlainCipher : SecretCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain

        override fun decrypt(sealed: ByteArray): ByteArray = sealed
    }

    private companion object {
        const val PHONE = "13800138000"
        const val ORDERS = "/v1/orders"
        const val CONSENTS = "/v1/consents"
    }
}

/** 替换 debug 的本机网络出口：没有上报过新版同意之前，订单一律 10004。 */
@Implements(className = "com.couli.app.DebugFakeLoginServer", isInAndroidSdk = false)
class ConsentRenewalWire {
    class Call(
        val path: String,
        val token: String?,
        val body: String,
    )

    @Implementation
    fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
        val path = request.url.encodedPath
        calls += Call(path, request.header("Authorization"), body)
        val reply =
            when (path) {
                "/v1/auth/login/sms" -> success(LOGIN)
                "/v1/orders" -> if (calls.any { it.path == "/v1/consents" }) success("{}") else BLOCKED
                "/v1/agreements/privacy" -> success(pointer())
                "/v1/articles/article-3" -> success(article())
                else -> success("{}")
            }
        return Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(reply.toResponseBody(null))
            .build()
    }

    companion object {
        val calls: MutableList<Call> = Collections.synchronizedList(mutableListOf())

        fun reset() = calls.clear()

        private const val BLOCKED = """{"code":10004,"msg":"","data":{"consent_type":"privacy"},"trace_id":"fixture-consent"}"""
        private const val TEXT = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"正文"}]}]}"""
        private const val LOGIN =
            """{"user_id":"account-A","is_new_user":false,"tokens":{"access_token":"sample-access-A",""" +
                """"access_expires_at":"2099-01-01T00:00:00Z","refresh_token":"sample-refresh-A",""" +
                """"refresh_expires_at":"2099-01-01T00:00:00Z","session_scope":"full"}}"""

        private fun success(data: String) = """{"code":0,"msg":"","data":$data,"trace_id":"fixture-consent"}"""

        private fun pointer() =
            """{"type":"privacy","version":3,"min_version":3,"article_id":"article-3","article_version":13,""" +
                """"text_sha256":"${RequestSigner.sha256Hex(TEXT.encodeToByteArray())}","url":"https://cdn.example.test/p.html",""" +
                """"published_at":"2026-12-01T09:00:00+08:00"}"""

        private fun article() =
            """{"article_id":"article-3","category":"agreement","title":"隐私政策","version":13,""" +
                """"published_at":"2026-12-01T09:00:00+08:00","body":${JsonPrimitive(TEXT)}}"""
    }
}
