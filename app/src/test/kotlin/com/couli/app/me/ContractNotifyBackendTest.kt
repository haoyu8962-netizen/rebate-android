package com.couli.app.me

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.DebugMockGate
import com.couli.app.RawFakeServerSwitch
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiClientPageApi
import com.couli.core.network.ApiResult
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.InFlightCalls
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UpdateRaw
import com.couli.feature.me.NotifyBackend
import com.couli.feature.me.NotifySwitches
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 通知设置的真实实现（契约 getNotificationSettings / updateNotificationSettings；F-MSG-04、BR-WATCH-19 ③）：经 ApiClient 发出的请求形状、发送前闸门、
 * 账号归属、错误原样交回、写入在途时读取排队；以及各构建接到的是哪一个实现——Release 恒为真实接口，debug / staging 只在统一闸门打开时换成本机假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ContractNotifyBackendTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private lateinit var backend: NotifyBackend
    private val ready = DebugMockGate.environmentReady

    private object Device : DeviceCredentials {
        override val deviceId: String = "device-fixture"
        override val installSecret: String = "install-fixture"
    }

    @Before
    fun setUp() {
        server.start()
        val client =
            ApiClient(
                identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
                baseUrl = { server.url("/").toString() },
                context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
                device = Device,
                tokens = MemorySessionTokens("access-one", "refresh-one", "full", ACCOUNT),
                pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
                inFlight = InFlightCalls(),
                sleeper = {},
            )
        backend = ContractNotifyBackend(ApiClientPageApi(client))
    }

    @After
    fun tearDown() {
        setSwitch(false)
        DebugMockGate.environmentReady = ready
        server.shutdown()
    }

    @OptIn(RawFakeServerSwitch::class)
    private fun setSwitch(on: Boolean) = DebugMockGate.setSwitch(context, on)

    private fun envelope(data: String) = MockResponse().setBody("""{"code":0,"msg":"","data":$data,"trace_id":"trace-notify"}""")

    private fun get(
        account: String = ACCOUNT,
        allowed: () -> Boolean = { true },
    ): ApiResult = runBlocking { backend.get(account, allowed) }

    private fun put(
        account: String = ACCOUNT,
        allowed: () -> Boolean = { true },
    ): ApiResult = runBlocking { backend.put(account, SWITCHES, allowed) }

    @Test
    fun readsTheThreeSwitches() {
        server.enqueue(envelope("""{"service_push":true,"subscription_push":false,"marketing_push":true}"""))

        val data = (get() as ApiResult.Success).data

        assertEquals(NotifySwitches(service = true, subscription = false, marketing = true), NotifySwitches.of(data))
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals(PATH, request.path)
        assertTrue(request.getHeader("Authorization").orEmpty().contains("access-one"))
    }

    @Test
    fun savesTheWholeResourceWithExactlyTheContractFields() {
        server.enqueue(envelope("""{"service_push":false,"subscription_push":false,"marketing_push":true}"""))

        assertTrue(put() is ApiResult.Success)

        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals(PATH, request.path)
        assertEquals(
            "整体替换：三项都带、不多不少",
            mapOf("service_push" to false, "subscription_push" to false, "marketing_push" to true).mapValues { JsonPrimitive(it.value) },
            Json.parseToJsonElement(request.body.readUtf8()).jsonObject.toMap(),
        )
    }

    /** 契约三项都必填、都是布尔：缺一项或类型不对就当没读到（不补默认值，否则写回时会改掉没有界面的那两项）；多出来的字段不认、也不带回（多带是 20001）。 */
    @Test
    fun onlyACompleteAnswerCountsAsRead() {
        fun parse(data: String) = NotifySwitches.of(Json.parseToJsonElement(data))
        assertNotNull(parse("""{"service_push":true,"subscription_push":true,"marketing_push":true}"""))
        assertNull(parse("""{"service_push":true,"subscription_push":true}"""))
        assertNull(parse("""{"service_push":true,"subscription_push":"true","marketing_push":true}"""))
        assertNull(parse("""{"service_push":true,"subscription_push":null,"marketing_push":true}"""))
        assertNull(parse("""{"service":true}"""))
        assertNull(parse("null"))
        assertNull(NotifySwitches.of(null))
        val extra = parse("""{"service_push":true,"subscription_push":false,"marketing_push":true,"future_push":false}""")
        assertEquals(setOf("service_push", "subscription_push", "marketing_push"), extra?.toJson()?.keys)
    }

    @Test
    fun errorsComeBackUnchangedAndWritesAreNotResent() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"code":20001,"msg":"","data":{},"trace_id":"t1"}"""))
        assertEquals(20001, (put() as ApiResult.Failure).code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun closedSendGateRejectsLocallyWithoutARequest() {
        assertEquals(LocalRejectReason.CALL_CANCELLED, (put(allowed = { false }) as ApiResult.LocalReject).reason)
        assertEquals(LocalRejectReason.CALL_CANCELLED, (get(allowed = { false }) as ApiResult.LocalReject).reason)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun anotherAccountsPageIsNeverSentWithThisSession() {
        assertFalse(get(account = "user-other") is ApiResult.Success)
        assertFalse("页面固定的账号已不是当前会话", put(account = "user-other") is ApiResult.Success)
        assertEquals(0, server.requestCount)
    }

    /** 切换后马上离开再进来：新页面的读取等上一次写入结束再发，不会读到写入之前的旧值。 */
    @Test
    fun aReadWaitsForTheWriteInFlight() {
        val saved = """{"service_push":false,"subscription_push":false,"marketing_push":true}"""
        server.enqueue(envelope(saved).setHeadersDelay(HOLD_MS, TimeUnit.MILLISECONDS))
        server.enqueue(envelope(saved))
        runBlocking {
            val write = async(Dispatchers.IO) { backend.put(ACCOUNT, SWITCHES) { true } }
            assertEquals("PUT", server.takeRequest(WAIT_S, TimeUnit.SECONDS)?.method)
            val read = async(Dispatchers.IO) { backend.get(ACCOUNT) { true } }
            assertNull("写入没结束，读取没发出", server.takeRequest(HOLD_MS / 2, TimeUnit.MILLISECONDS))
            assertTrue(write.await() is ApiResult.Success)
            assertTrue(read.await() is ApiResult.Success)
            assertEquals("GET", server.takeRequest(WAIT_S, TimeUnit.SECONDS)?.method)
        }
    }

    @Test
    fun debugBuildsUseTheFakeOnlyWhileTheMockGateIsOpen() {
        DebugMockGate.environmentReady = { true }
        val wired = checkNotNull(variantNotifyBackend(context, backend))
        setSwitch(true)
        val fake = runBlocking { wired.put(ACCOUNT, SWITCHES) { true } } as ApiResult.Success
        assertEquals("假服务同样按契约字段整体保存", SWITCHES, NotifySwitches.of(fake.data))
        assertEquals(SWITCHES, NotifySwitches.of((runBlocking { wired.get(ACCOUNT) { true } } as ApiResult.Success).data))
        assertEquals("假数据开关开着：不连任何地址", 0, server.requestCount)

        setSwitch(false)
        server.enqueue(envelope("""{"service_push":true,"subscription_push":true,"marketing_push":true}"""))
        assertTrue("开关关着：走真实接口", runBlocking { wired.get(ACCOUNT) { true } } is ApiResult.Success)
        assertEquals(1, server.requestCount)
    }

    /** Release 源码集不进单元测试的编译：按源码核对接线（返回交进来的真实实现，不再是 null），编译由 compileReleaseKotlin 把关。 */
    @Test
    fun releaseBuildReturnsTheRealBackend() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val release = File(root, "app/src/release/kotlin/com/couli/app/me/VariantMe.kt").readText()
        val body = release.substringAfter("fun variantNotifyBackend(").substringBefore("\n\n").filterNot(Char::isWhitespace)
        assertEquals("context:Context,real:NotifyBackend,):NotifyBackend=real", body)
        val module = File(root, "app/src/main/kotlin/com/couli/app/AppModule.kt").readText().filterNot(Char::isWhitespace)
        assertTrue(
            "AppModule 把契约实现交给各构建",
            "notify=variantNotifyBackend(context,ContractNotifyBackend(ApiClientPageApi(client)))" in module,
        )
    }

    private companion object {
        const val ACCOUNT = "user-one"
        const val PATH = "/v1/me/notification-settings"
        const val HOLD_MS = 600L
        const val WAIT_S = 5L
        val SWITCHES = NotifySwitches(service = false, subscription = false, marketing = true)
    }
}
