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
                        .setBody("""{"code":0,"msg":"","data":{},"trace_id":"trace-1"}""")
                }
            }
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    private fun client(scope: String) =
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
            device =
                object : DeviceCredentials {
                    override val deviceId = "device-fixture"
                    override val installSecret = "test-only.install.device-a"
                },
            tokens = MemorySessionTokens("access-B", "refresh-B", scope, "account-B"),
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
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

    @Test
    fun theDefaultStillCarriesTheToken() {
        assertFalse(ApiCall("ingestEvents").withoutSession)
        assertTrue(send(withoutSession = false) is ApiResult.Success)
        assertEquals("Bearer access-B", requests.single().getHeader(HeaderNames.AUTHORIZATION))
    }
}
