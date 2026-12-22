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
import com.couli.feature.me.NicknameBackend
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 改昵称的真实实现（契约 updateMe：PATCH /v1/me；F-ACC-13、BR-ID-39）：经 ApiClient 发出的请求形状、发送前闸门、账号归属与错误原样交回；
 * 以及各构建接到的是哪一个实现——Release 恒为真实接口，debug / staging 只在统一闸门打开时换成本机假数据。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ContractNicknameBackendTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private lateinit var backend: NicknameBackend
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
        backend = ContractNicknameBackend(ApiClientPageApi(client))
    }

    @After
    fun tearDown() {
        setSwitch(false)
        DebugMockGate.environmentReady = ready
        server.shutdown()
    }

    @OptIn(RawFakeServerSwitch::class)
    private fun setSwitch(on: Boolean) = DebugMockGate.setSwitch(context, on)

    private fun answer(body: String) = server.enqueue(MockResponse().setBody(body))

    private fun save(
        nickname: String = "小狸爱买买",
        account: String = ACCOUNT,
        allowed: () -> Boolean = { true },
    ): ApiResult = runBlocking { backend.save(account, nickname, allowed) }

    @Test
    fun savesWithOnePatchCarryingOnlyTheNickname() {
        answer("""{"code":0,"msg":"","data":{},"trace_id":"trace-nick"}""")

        assertTrue(save() is ApiResult.Success)

        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/v1/me", request.path)
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("只带昵称，不带其他字段", setOf("nickname"), body.keys)
        assertEquals("小狸爱买买", body.getValue("nickname").jsonPrimitive.content)
        assertTrue(request.getHeader("Authorization").orEmpty().contains("access-one"))
    }

    @Test
    fun contractErrorsComeBackUnchangedForTheFormToMap() {
        answer("""{"code":20001,"msg":"","data":{"reason":"nickname_sensitive"},"trace_id":"t1"}""")
        val sensitive = save("违规昵称") as ApiResult.Failure
        assertEquals(20001, sensitive.code)
        assertTrue("原因原样带回：${sensitive.data}", sensitive.data.toString().contains("nickname_sensitive"))

        answer("""{"code":30415,"msg":"","data":{},"trace_id":"t2"}""")
        assertEquals(30415, (save() as ApiResult.Failure).code)
        assertEquals("写请求不自动重发", 2, server.requestCount)
    }

    @Test
    fun closedSendGateRejectsLocallyWithoutARequest() {
        val result = save(allowed = { false })
        assertEquals(LocalRejectReason.CALL_CANCELLED, (result as ApiResult.LocalReject).reason)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun anotherAccountsFormIsNeverSentWithThisSession() {
        answer("""{"code":0,"msg":"","data":{},"trace_id":"trace-nick"}""")
        assertFalse("表单固定的账号已不是当前会话", save(account = "user-other") is ApiResult.Success)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun debugBuildsUseTheFakeOnlyWhileTheMockGateIsOpen() {
        DebugMockGate.environmentReady = { true }
        val wired = checkNotNull(variantNicknameBackend(context, backend))
        setSwitch(true)
        assertTrue(runBlocking { wired.save(ACCOUNT, "小狸爱买买") { true } } is ApiResult.Success)
        assertEquals("假数据开关开着：不连任何地址", 0, server.requestCount)

        setSwitch(false)
        answer("""{"code":0,"msg":"","data":{},"trace_id":"trace-nick"}""")
        assertTrue("开关关着：走真实接口", runBlocking { wired.save(ACCOUNT, "小狸爱买买") { true } } is ApiResult.Success)
        assertEquals(1, server.requestCount)
    }

    /** Release 源码集不进单元测试的编译：按源码核对接线（返回交进来的真实实现，不再是 null），编译由 compileReleaseKotlin 把关。 */
    @Test
    fun releaseBuildReturnsTheRealBackend() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val release = File(root, "app/src/release/kotlin/com/couli/app/me/VariantMe.kt").readText()
        val body = release.substringAfter("fun variantNicknameBackend(").substringBefore("\n\n").filterNot(Char::isWhitespace)
        assertEquals("context:Context,real:NicknameBackend,):NicknameBackend=real", body)
        val module = File(root, "app/src/main/kotlin/com/couli/app/AppModule.kt").readText().filterNot(Char::isWhitespace)
        assertTrue(
            "AppModule 把契约实现交给各构建",
            "nickname=variantNicknameBackend(context,ContractNicknameBackend(ApiClientPageApi(client)))" in module,
        )
    }

    private companion object {
        const val ACCOUNT = "user-one"
    }
}
