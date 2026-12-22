package com.couli.core.network

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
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

/**
 * [ApiCall.withoutSession]：以设备为主体的记录（首启同意的补报，BR-ID-12）。契约 POST /v1/consents 带令牌记用户级、不带记设备级，
 * 所以补报时即使已经登录也不带令牌；没有设备标识、身份未知都不发。
 */
class DeviceSubjectCallTest {
    private lateinit var server: MockWebServer
    private var deviceId: String? = "device-fixture"

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"code":0,"msg":"","data":{"consent_id":"c-1"},"trace_id":"0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a6b"}""")
            }
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private val device =
        object : DeviceCredentials {
            override val deviceId: String? get() = this@DeviceSubjectCallTest.deviceId
            override val installSecret: String? = "test-only.install.device-a"
        }

    private fun client(tokens: SessionTokens) =
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.2.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            context = { FULL },
            device = device,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            http = OkHttpClient(),
            sleeper = {},
            retryPolicy = { RetryPolicy.forOperation(it).copy(timeoutMillis = 2_000) },
        )

    private fun session(access: String? = "access-A") = MemorySessionTokens(access, "refresh-A", SessionScopeRaw.FULL, "account-A")

    private fun consent(withoutSession: Boolean) = ApiCall("recordConsent", body = BODY, withoutSession = withoutSession)

    @Test
    fun aDeviceRecordNeverCarriesTheSignedInUsersToken() {
        assertTrue(client(session()).execute(consent(withoutSession = true)) is ApiResult.Success)
        val sent = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertNull("带上就会被记成用户级", sent.getHeader(HeaderNames.AUTHORIZATION))
        assertEquals("device-fixture", sent.getHeader(HeaderNames.DEVICE_ID))
    }

    @Test
    fun otherCallsStillCarryTheToken() {
        assertTrue(client(session()).execute(consent(withoutSession = false)) is ApiResult.Success)
        assertEquals("Bearer access-A", server.takeRequest(1, TimeUnit.SECONDS)!!.getHeader(HeaderNames.AUTHORIZATION))
    }

    @Test
    fun withoutADeviceIdNothingIsSent() {
        deviceId = null
        val result = client(MemorySessionTokens()).execute(consent(withoutSession = true))
        assertEquals(ApiResult.LocalReject(LocalRejectReason.DEVICE_NOT_READY), result)
        assertEquals(0, server.requestCount)
    }

    /** 03 §4.2「身份未知也照发」的五类名单不扩大。 */
    @Test
    fun anUnknownIdentityIsStillHeldBack() {
        val result = client(session(access = null)).execute(consent(withoutSession = true))
        assertEquals(ApiResult.LocalReject(LocalRejectReason.SESSION_UNREADABLE), result)
        assertEquals(0, server.requestCount)
    }

    private companion object {
        val FULL = NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, update = UpdateRaw.SUPPORTED)
        const val BODY =
            """{"type":"privacy","version":1,"accepted":true,"channel":"first_launch","client_at":"2026-12-22T10:00:00+08:00"}"""
    }
}
