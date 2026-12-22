package com.couli.core.network

import java.util.Collections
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

/** [ApiCall.withoutSession]：登录之后补报游客时的埋点，不带当前账号的令牌（03 §4.7）；缺省不变。 */
class ApiClientWithoutSessionTest {
    private lateinit var server: MockWebServer
    private val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    return MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"code":$code,"msg":"","data":{},"trace_id":"trace-1"}""")
                }
            }
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    private var code = 0
    private var riskNotices = 0
    private val effects = mutableListOf<ErrorEffect>()
    private val tokens = MemorySessionTokens("access-B", "refresh-B", SessionScopeRaw.FULL, "account-B")

    private fun client(
        scope: String,
        tokens: SessionTokens = MemorySessionTokens("access-B", "refresh-B", scope, "account-B"),
    ) = ApiClient(
        identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
        baseUrl = { server.url("/").toString() },
        context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
        device =
            object : DeviceCredentials {
                override val deviceId = "device-fixture"
                override val installSecret = "test-only.install.device-a"
            },
        tokens = tokens,
        pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
        hooks = NetworkHooks(onEffect = { effects += it }, onRiskNotice = { _, _ -> riskNotices += 1 }),
    )

    private fun send(
        withoutSession: Boolean,
        scope: String = SessionScopeRaw.FULL,
    ) = client(scope).execute(
        ApiCall("ingestEvents", body = """{"events":[]}""", singleShot = true, withoutSession = withoutSession),
    )

    @Test
    fun theTokenOfTheCurrentSessionIsLeftOut() {
        assertTrue(send(withoutSession = true) is ApiResult.Success)
        assertNull(requests.single().getHeader(HeaderNames.AUTHORIZATION))
        assertEquals("设备号照带", "device-fixture", requests.single().getHeader(HeaderNames.DEVICE_ID))
    }

    @Test
    fun aRestrictedSessionDoesNotBlockTheAnonymousCall() {
        assertTrue(send(withoutSession = true, scope = SessionScopeRaw.DELETION_ONLY) is ApiResult.Success)
        assertNull(requests.single().getHeader(HeaderNames.AUTHORIZATION))
    }

    /** 首启同意的补报不是单次发送：服务端回会话类错误，也不动此刻登录的 B（不刷新、不清会话、不跳转、不进风险页）。 */
    @Test
    fun aSessionErrorLeavesTheSignedInUserAlone() {
        listOf(10001, 10002, 10004, 10006, 10404).forEach { answer ->
            code = answer
            requests.clear()
            effects.clear()
            val call = ApiCall("recordConsent", body = """{"type":"privacy"}""", withoutSession = true)
            val result = client(SessionScopeRaw.FULL, tokens).execute(call)
            assertEquals("$answer", answer, (result as ApiResult.Failure).code)
            assertEquals("$answer 只发一次，也不刷新", listOf("/v1/consents"), requests.map { it.path })
            assertEquals("$answer", listOf(ErrorEffectKind.GENERIC_ERROR), effects.map { it.kind })
            assertNull("$answer 不跳转", effects.single().route)
            assertEquals("$answer 会话还在", "access-B", tokens.accessToken)
        }
        assertEquals(0, riskNotices)
    }

    @Test
    fun theDefaultStillCarriesTheToken() {
        assertFalse(ApiCall("ingestEvents").withoutSession)
        assertTrue(send(withoutSession = false) is ApiResult.Success)
        assertEquals("Bearer access-B", requests.single().getHeader(HeaderNames.AUTHORIZATION))
    }
}
