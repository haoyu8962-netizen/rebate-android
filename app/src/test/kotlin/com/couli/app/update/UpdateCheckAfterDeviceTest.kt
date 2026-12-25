package com.couli.app.update

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.clientcore.AppConfig
import com.couli.app.privacy.AppPrivacy
import com.couli.app.privacy.FirstLaunchConsentStore
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiUpdateChecker
import com.couli.core.network.ClientIdentity
import com.couli.core.network.CredentialReadBarrier
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.HeaderNames
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryDeviceCredentialStore
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.CredentialCleanerRegistry
import com.couli.core.router.PrivacyState
import com.couli.core.router.UpdateCheck
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateCheckOutcome
import com.couli.core.update.UpdateChecker
import com.couli.core.update.UpdateGate
import com.couli.core.update.UpdateStatus
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
 * 版本检查等设备注册成功后才发（BR-ID-09、BR-ID-11）：X-Device-Id 必带，点【同意】时检查与设备注册同时开始，检查抢先发出会被 400 拒收，
 * 首次启动的强更就不生效。本机假服务收请求，没有设备号的检查同样回 400。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class UpdateCheckAfterDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val main get() = shadowOf(Looper.getMainLooper())
    private lateinit var server: MockWebServer

    /** 到达服务端的请求：路径 → X-Device-Id。 */
    private val received = CopyOnWriteArrayList<Pair<String, String?>>()
    private val checks get() = received.filter { it.first == CHECK }.map { it.second }
    private val failedRegistrations = AtomicInteger(0)

    @Volatile
    private var registrationDelayMillis = 0L

    @Volatile
    private var consented = true

    @Volatile
    private var registeredId: String? = null

    private object NoStores : StoreAccess {
        override val installSource: String? = null

        override fun canOpen(storeKey: String) = false

        override fun open(storeKey: String) = false
    }

    @Before
    fun start() {
        listOf(CouliPreferenceNamespaces.PRIVACY_DECISION, CouliPreferenceNamespaces.UPDATE_DEBUG, FirstLaunchConsentStore.NAME)
            .forEach(context::deleteSharedPreferences)
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = checkNotNull(request.requestUrl).encodedPath
                    val deviceId = request.getHeader(HeaderNames.DEVICE_ID)
                    received += path to deviceId
                    return when {
                        path == "/v1/devices" && failedRegistrations.getAndDecrement() > 0 -> {
                            envelope(SERVER_ERROR)
                        }

                        path == "/v1/devices" -> {
                            Thread.sleep(registrationDelayMillis)
                            envelope(0, """{"device_id":"$DEVICE","install_secret":"test-only.install.device-a"}""")
                        }

                        path == CHECK && deviceId == null -> {
                            envelope(INVALID_PARAMETER).setResponseCode(BAD_REQUEST)
                        }

                        path == CHECK -> {
                            envelope(0, FORCED)
                        }

                        else -> {
                            envelope(0)
                        }
                    }
                }
            }
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    // ---------------------------------------------------------------- 真实装配（AppModule 的隐私闸门、设备注册与强更）

    private inner class FirstLaunch {
        private val inFlight = InFlightCalls()
        private val barrier = CredentialReadBarrier()
        private val environment =
            EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        private val agreed get() = privacy.conclusion == PrivacyState.CONSENTED
        private val device: DeviceRegistry =
            DeviceRegistry(
                platform = ClientPlatformRaw.ANDROID,
                idReader = { "0123456789abcdef" },
                store = MemoryDeviceCredentialStore(),
                privacy = { if (agreed) PrivacyStateRaw.CONSENTED else PrivacyStateRaw.NOT_DECIDED },
                client = { client },
                epochs = inFlight::epochs,
                readBarrier = barrier,
            )
        private val client: ApiClient = client(device, inFlight, barrier) { if (agreed) PrivacyRaw.FULL else PrivacyRaw.UNDECIDED }
        private val report = AppModule.firstLaunchConsentReport(context, Provider { client }, Provider { privacy })
        val privacy: AppPrivacy =
            AppPrivacy(
                AppModule.privacyGate(
                    context,
                    CredentialCleanerRegistry(),
                    Provider { device },
                    Provider { error("本用例不初始化联盟") },
                    Provider { error("本用例不初始化推送") },
                    AppModule.legalVersions(),
                    Provider { report },
                    barrier,
                    inFlight,
                ),
                environmentSettled = { environment.isSettled },
            )
        private val config =
            AppConfig(
                ConfigStore(
                    readFile = { null },
                    writeFile = {},
                    fetcher = { _, done -> done(ConfigReply(ConfigReply.FAILURE, null, null)) },
                    clock = { 0L },
                    bundled = "{}",
                ),
                environmentSettled = { environment.isSettled },
            )
        val update = AppModule.appUpdate(context, environment, privacy, Provider { client }, Provider { config }, device)

        init {
            privacy.coldStart()
            update.coldStart()
        }
    }

    @Test
    fun agreeingRegistersTheDeviceBeforeTheOnlyVersionCheck() {
        registrationDelayMillis = SLOW_REGISTRATION
        val app = FirstLaunch()
        assertTrue("同意前不发", received.isEmpty())
        app.privacy.agree()
        assertEquals("等注册期间按检查中（入口照常等这次结果）", UpdateCheck.CHECKING, app.update.routerUpdate)
        until("强更生效") { app.update.ui.value.status == UpdateStatus.BELOW_MIN }
        assertEquals("只发一次，带上刚注册的设备号", listOf(DEVICE), checks)
    }

    @Test
    fun aCheckNeverSentGoesOutWhenALaterRegistrationSucceeds() {
        failedRegistrations.set(Int.MAX_VALUE)
        val app = FirstLaunch()
        app.privacy.agree()
        until("等不到设备：按未知，不拦用户") { app.update.routerUpdate == UpdateCheck.UNKNOWN }
        assertTrue("没有设备号就不发", checks.isEmpty())
        failedRegistrations.set(0)
        until("退避重试注册成功后补查") { app.update.ui.value.status == UpdateStatus.BELOW_MIN }
        assertEquals(listOf(DEVICE), checks)
    }

    // ---------------------------------------------------------------- 检查器

    private fun checker(waitMillis: Long): ApiUpdateChecker {
        val device =
            object : DeviceCredentials {
                override val deviceId: String? get() = registeredId
                override val installSecret: String? = null
            }
        val inFlight = InFlightCalls()
        val client = client(device, inFlight, CredentialReadBarrier()) { PrivacyRaw.FULL }
        return ApiUpdateChecker({ client }, { consented }, deviceWaitMillis = waitMillis) { registeredId != null }
    }

    private fun update(checker: UpdateChecker): AppUpdate {
        val store = MemoryUpdateStore()
        return AppUpdate(
            gate = UpdateGate(store, { 0L }, appVersion = "1.0.0", platform = "android", channel = "official", installSource = null),
            store = store,
            checker = checker,
            stores = NoStores,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            canCheck = { consented },
            clock = { 0L },
        )
    }

    @Test
    fun withdrawingWhileWaitingSendsNothing() {
        val checker = checker(LONG_WAIT)
        val update = update(checker)
        update.coldStart()
        consented = false
        until("等待随撤回结束") { !checker.isRunning && update.routerUpdate == UpdateCheck.UNKNOWN }
        registeredId = DEVICE
        update.onDeviceRegistered()
        main.idle()
        assertTrue(received.isEmpty())
        assertEquals(0, checker.requests)
    }

    @Test
    fun theNextForegroundRetriesACheckThatWasNeverSent() {
        val checker = checker(SHORT_WAIT)
        val update = update(checker)
        update.coldStart()
        until("等过了") { !checker.isRunning && update.routerUpdate == UpdateCheck.UNKNOWN }
        assertEquals(0, checker.requests)
        registeredId = DEVICE
        update.onForeground()
        until("回前台补查") { update.ui.value.status == UpdateStatus.BELOW_MIN }
        assertEquals(listOf(DEVICE), checks)
    }

    // ---------------------------------------------------------------- 补查只补没发出的

    /** 逐次回答的检查器。 */
    private class Scripted : UpdateChecker {
        val pending = mutableListOf<CompletableDeferred<UpdateCheckOutcome>>()

        override suspend fun check(): UpdateCheckOutcome = CompletableDeferred<UpdateCheckOutcome>().also { pending += it }.await()

        fun answer(outcome: UpdateCheckOutcome) {
            pending.last().complete(outcome)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun registeringJustBeforeTheWaitEndsStillReissuesTheCheck() {
        val scripted = Scripted()
        val update = update(scripted)
        update.coldStart()
        update.onDeviceRegistered()
        assertEquals("在途时不另发", 1, scripted.pending.size)
        scripted.answer(UpdateCheckOutcome.DeviceMissing)
        assertEquals("退出后立即补发", 2, scripted.pending.size)
        scripted.answer(UpdateCheckOutcome.DeviceMissing)
        assertEquals("没有新的注册成功：不循环补发", 2, scripted.pending.size)
        assertEquals(UpdateCheck.UNKNOWN, update.routerUpdate)
    }

    @Test
    fun registeringAfterAnOrdinaryFailureDoesNotSendAgain() {
        val scripted = Scripted()
        val update = update(scripted)
        update.coldStart()
        update.onDeviceRegistered()
        scripted.answer(UpdateCheckOutcome.Failure)
        update.onDeviceRegistered()
        main.idle()
        assertEquals("发出过、失败了的照旧等回前台", 1, scripted.pending.size)
        assertNull(update.ui.value.result)
    }

    // ---------------------------------------------------------------- 公用

    private fun client(
        device: DeviceCredentials,
        inFlight: InFlightCalls,
        barrier: CredentialReadBarrier,
        privacy: () -> String,
    ) = ApiClient(
        identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
        baseUrl = { server.url("/").toString() },
        context = { NetworkContext(privacy(), environmentSettled = true, credentialsReadable = true, UpdateRaw.UNKNOWN) },
        device = device,
        tokens = MemorySessionTokens(),
        pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
        inFlight = inFlight,
        readBarrier = barrier,
    )

    /** 推进主线程的虚拟时间（注册退避在主线程上等）并等真实 IO，直到成立。 */
    private fun until(
        label: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (!condition() && System.nanoTime() < deadline) {
            main.idleFor(Duration.ofMillis(200))
            Thread.sleep(10)
        }
        assertTrue(label, condition())
    }

    private fun envelope(
        code: Int,
        data: String = "{}",
    ) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"trace-0123456789"}""")

    private companion object {
        const val CHECK = "/v1/app-versions/check"
        const val DEVICE = "device-1"
        const val SERVER_ERROR = 50000
        const val INVALID_PARAMETER = 20001
        const val BAD_REQUEST = 400
        const val SLOW_REGISTRATION = 300L
        const val SHORT_WAIT = 100L
        const val LONG_WAIT = 60_000L
        const val WAIT_SECONDS = 20L

        /** 最低版本高于任何本机版本：检查一生效就是强更。 */
        const val FORCED =
            """{"latest_version":"99.0.0","min_supported_version":"99.0.0","recommended_version":"99.0.0","update_title":"t",""" +
                """"update_notes":"n","store_url":"https://store.example.test/app/couli","default_store":"huawei",""" +
                """"stores":[{"store":"huawei","listed_version":"99.0.0"}]}"""
    }
}
