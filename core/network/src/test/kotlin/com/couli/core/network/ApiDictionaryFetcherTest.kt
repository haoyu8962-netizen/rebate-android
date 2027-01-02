package com.couli.core.network

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** `GET /v1/dict` 经网络核心（BR-TEXT-12；契约 getDict：x-auth=none，version 只是提示）。 */
class ApiDictionaryFetcherTest {
    private lateinit var server: MockWebServer
    private var privacy = PrivacyRaw.FULL

    @Before
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    private val fetcher by lazy {
        val api =
            ApiClient(
                identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.2.0", build = "1", channel = "official"),
                baseUrl = { server.url("/").toString() },
                context = {
                    NetworkContext(privacy, environmentSettled = true, credentialsReadable = true, update = UpdateRaw.SUPPORTED)
                },
                device = UnregisteredDevice,
                tokens = MemorySessionTokens(),
                pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
                sleeper = {},
            )
        ApiDictionaryFetcher({ api }, executor = { it.run() })
    }

    private fun answer(body: String) = server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))

    @Test
    fun theWholeDictionaryComesBackWithoutSendingCredentials() {
        answer("""{"code":0,"msg":"","data":{"version":"3","items":{}},"trace_id":"t"}""")
        assertEquals("""{"version":"3","items":{}}""", fetcher.fetchNow("2"))
        val request = server.takeRequest()
        assertEquals("/v1/dict?version=2", request.path)
        assertNull(request.getHeader("Authorization"))
        assertNull(request.getHeader("X-Device-Id"))
        answer("""{"code":0,"msg":"","data":{"version":"3","items":{}},"trace_id":"t"}""")
        fetcher.fetchNow(null)
        assertEquals("/v1/dict", server.takeRequest().path)
    }

    @Test
    fun anythingElseCountsAsNotFetched() {
        answer("""{"code":50001,"msg":"","data":null,"trace_id":"t"}""")
        assertNull(fetcher.fetchNow(null))
        answer("""{"code":0,"msg":"","data":[],"trace_id":"t"}""")
        assertNull(fetcher.fetchNow(null))
    }

    @Test
    fun nothingIsSentInBasicModeOrBeforeConsent() {
        listOf(PrivacyRaw.BASIC, PrivacyRaw.UNDECIDED).forEach {
            privacy = it
            assertNull(fetcher.fetchNow(null))
        }
        assertEquals(0, server.requestCount)
    }
}
