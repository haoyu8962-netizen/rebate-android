package com.couli.app.clientcore

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.CallSiteIdentityPin
import com.couli.app.CallSiteServer
import com.couli.app.privacy.AppPrivacy
import com.couli.app.trackerQueueFile
import com.couli.app.update.AppUpdate
import com.couli.app.update.StoreAccess
import com.couli.core.clientcore.ClientEvents
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.network.ApiClient
import com.couli.core.network.CallEpochs
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryDeviceCredentialStore
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.NetworkContext
import com.couli.core.network.NetworkHooks
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.StoredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.RetryScheduler
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.router.PrivacyState
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateCheckOutcome
import com.couli.core.update.UpdateCheckResult
import com.couli.core.update.UpdateGate
import com.couli.core.update.UpdateStoreListing
import java.util.Collections
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** AppModule.trackerQueue 的真实装配：已同意、有设备号、强更检查有了结果才真的发 POST /v1/events，而且不在主线程联网。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TrackerUploadWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dispatcher = CallSiteServer { """{"dropped_count":0}""" }
    private val server = MockWebServer()
    private val inFlight = InFlightCalls()
    private val check = CompletableDeferred<UpdateCheckOutcome>()

    /** 真正执行网络调用的线程（逻辑调用入口的钩子在执行线程上调）。 */
    private val callThreads: MutableList<Thread> = Collections.synchronizedList(mutableListOf())

    private object NoStores : StoreAccess {
        override val installSource: String? = null

        override fun canOpen(storeKey: String) = false

        override fun open(storeKey: String) = false
    }

    @Before
    fun start() {
        server.dispatcher = dispatcher
        server.start()
        trackerQueueFile(context).write(null)
        context
            .getSharedPreferences(CouliPreferenceNamespaces.PRIVACY_DECISION, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun stop() = server.shutdown()

    private val privacy by lazy {
        val gate =
            PrivacyGate(SharedPreferencesPrivacyStore(context), clock = { 1_000L }, bundledPolicyVersion = "1").apply {
                withdrawalCleanup = {}
                retryScheduler = RetryScheduler { _, _ -> }
            }
        AppPrivacy(gate, environmentSettled = { false }, clock = { 1_000L })
    }

    private val update by lazy {
        val store = MemoryUpdateStore()
        AppUpdate(
            gate =
                UpdateGate(
                    store,
                    clock = { 1_000L },
                    appVersion = "1.0.0",
                    platform = "android",
                    channel = "official",
                    installSource = null,
                ),
            store = store,
            checker = { check.await() },
            stores = NoStores,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            canCheck = { true },
            clock = { 1_000L },
        )
    }

    private val client by lazy {
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
            device = device,
            tokens = CallSiteIdentityPin.memberA(),
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            hooks =
                NetworkHooks(navigationTicket = {
                    callThreads += Thread.currentThread()
                    null
                }),
            inFlight = inFlight,
        )
    }

    private val device =
        DeviceRegistry(
            platform = ClientPlatformRaw.ANDROID,
            idReader = { null },
            store = MemoryDeviceCredentialStore().apply { stored = StoredDevice.Present("device-fixture", "test-only.install.device-a") },
            privacy = { PrivacyStateRaw.CONSENTED },
            client = { error("不注册设备") },
            epochs = { CallEpochs(0, 0) },
        )

    private fun queue() = AppModule.trackerQueue(context, privacy, update, device, Provider { client }, inFlight)

    private fun TrackerQueue.trackOnce() = track(ClientEvents.appLaunch(page = "Home"))

    private fun checkPasses() {
        check.complete(
            UpdateCheckOutcome.Success(
                UpdateCheckResult("1.0.0", "1.0.0", "1.0.0", "huawei", listOf(UpdateStoreListing("huawei", "1.0.0"))),
            ),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun nothingIsCollectedOrSentBeforeConsentAndInBasicMode() {
        update.coldStart()
        checkPasses()
        val queue = queue()
        repeat(12) { assertFalse("尚未决定不采集", queue.trackOnce()) }
        privacy.disagree()
        privacy.stillDisagree()
        repeat(12) { assertFalse("基本模式不采集", queue.trackOnce()) }
        queue.requestFlush()
        CallSiteIdentityPin.settle()

        assertEquals(0, server.requestCount)
    }

    @Test
    fun eventsWaitForTheUpdateCheckAndThenLeaveOnABackgroundThread() {
        privacy.agree()
        val queue = queue()
        update.coldStart()
        repeat(TrackerQueue.BATCH_SIZE) { assertTrue(queue.trackOnce()) }
        CallSiteIdentityPin.settle()
        assertEquals("强更检查中零请求", 0, server.requestCount)

        // 检查结果在主线程回来，由它触发
        checkPasses()
        CallSiteIdentityPin.idleUntil { queue.queueSize == 0 }
        assertEquals(1, dispatcher.to("/v1/events").size)

        // 满 10 条在主线程触发
        repeat(TrackerQueue.BATCH_SIZE) { assertTrue(queue.trackOnce()) }
        CallSiteIdentityPin.idleUntil { queue.queueSize == 0 }
        assertEquals(2, dispatcher.to("/v1/events").size)
        assertTrue("联网都不在主线程", callThreads.isNotEmpty() && callThreads.none { it === Looper.getMainLooper().thread })
    }

    /** 撤回一确认就停（那时撤回请求还在途、隐私结论还没变）：清空、不采、不报。 */
    @Test
    fun confirmingWithdrawalStopsCollectingBeforeTheConclusionChanges() {
        privacy.agree()
        val queue = queue()
        update.coldStart()
        assertTrue(queue.trackOnce())
        privacy.withdrawConfirmed()
        assertEquals("结论还没变", PrivacyState.CONSENTED, privacy.conclusion)
        assertFalse(queue.trackOnce())
        checkPasses()
        queue.requestFlush()
        CallSiteIdentityPin.settle()

        assertEquals(0, queue.queueSize)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun withdrawalStopsUploading() {
        privacy.agree()
        val queue = queue()
        update.coldStart()
        assertTrue(queue.trackOnce())
        privacy.withdraw()
        checkPasses()
        queue.requestFlush()
        CallSiteIdentityPin.settle()

        assertEquals(0, queue.queueSize)
        assertEquals(0, server.requestCount)
    }
}
