package com.couli.app.clientcore

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.ConnectivityManager.NetworkCallback
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.privacy.FirstLaunchConsentReport
import com.couli.app.privacy.FirstLaunchConsentStore
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.network.CallEpochs
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.MemoryDeviceCredentialStore
import com.couli.core.network.SessionIdentity
import com.couli.core.privacy.CredentialCleanerRegistry
import com.couli.core.privacy.DeviceRetryTrigger
import java.time.Duration
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/** BR-ID-11：断网首次打开 → 网络恢复 → 立即补一次设备注册，走 AppModule 的真实组合（系统网络回调 → 主线程 → 隐私闸门 → 设备注册）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class DeviceEarlyRetryWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val connectivity = shadowOf(context.getSystemService(ConnectivityManager::class.java))
    private val main = shadowOf(Looper.getMainLooper())
    private val network: Network = ShadowNetwork.newInstance(1)

    /** 每次设备注册都会读一次标识；读不到即这次失败（不连网络）。 */
    private var attempts = 0
    private val device =
        DeviceRegistry(
            platform = ClientPlatformRaw.ANDROID,
            idReader = {
                attempts += 1
                null
            },
            store = MemoryDeviceCredentialStore(),
            privacy = { PrivacyStateRaw.CONSENTED },
            client = { error("no network in this test") },
            epochs = { CallEpochs(0, 0) },
            executor = { it.run() },
        )

    /** 注册一直不成功，首启同意只会定归属，不会发出上报。 */
    private val consentReport =
        FirstLaunchConsentReport(
            store = FirstLaunchConsentStore(context),
            api = { error("no network in this test") },
            identity = { SessionIdentity(known = true, account = null, loginEpoch = 0, partition = null) },
            accountTag = { it },
            consented = { true },
            withdrawing = { false },
            scope = CoroutineScope(Dispatchers.Main),
        )
    private val gate by lazy {
        AppModule.privacyGate(
            context = context,
            credentialCleaners = CredentialCleanerRegistry(),
            device = Provider { device },
            trade = Provider { error("not used") },
            push = Provider { error("not used") },
            legal = AppModule.legalVersions(),
            consentReport = Provider { consentReport },
        )
    }

    @Before
    fun offline() {
        context
            .getSharedPreferences(CouliPreferenceNamespaces.PRIVACY_DECISION, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context.deleteSharedPreferences(FirstLaunchConsentStore.NAME)
        connectivity.setDefaultNetworkActive(false)
        connectivity.setActiveNetworkInfo(null)
    }

    private fun callbacks(): List<NetworkCallback> = connectivity.networkCallbacks.toList()

    @Test
    fun recoveredNetworkRetriesTheFailedRegistrationAtOnce() {
        gate
        assertTrue("同意前不监听网络", callbacks().isEmpty())
        gate.agree()
        gate.onConsented()
        assertEquals("断网：第一次失败", 1, attempts)
        main.idle()
        val callback = callbacks().single()

        callback.onAvailable(network)
        main.idle()
        assertEquals("网络恢复：不等退避，立即补一次", 2, attempts)
        callback.onAvailable(network)
        callback.onLost(network)
        callback.onAvailable(network)
        main.idle()
        assertEquals("同一段等待里再次恢复不再补", 2, attempts)

        main.idleFor(Duration.ofSeconds(1))
        assertEquals("原来的退避照常到点", 3, attempts)
        assertEquals("只监听一次", 1, callbacks().size)
        gate.retryDeviceRegistrationEarly(DeviceRetryTrigger.LOGIN_TAP)
        assertEquals(4, attempts)

        // 又一次失败刚排上「开始监听」就撤回：不再监听
        main.idleFor(Duration.ofSeconds(2))
        runCatching { gate.withdraw() }
        main.idle()
        assertTrue("撤回同意后停止监听", callbacks().isEmpty())
    }

    @Test
    fun onlyAChangeFromOfflineToOnlineCounts() {
        var recovered = 0
        NetworkRecoveryMonitor(context) { recovered += 1 }.start()
        val callback = callbacks().single()
        callback.onAvailable(network)
        assertEquals(1, recovered)
        callback.onAvailable(ShadowNetwork.newInstance(2))
        assertEquals("换了一个可用网络不算恢复", 1, recovered)
        callback.onLost(network)
        callback.onAvailable(network)
        assertEquals(2, recovered)
    }

    @Test
    fun wifiThatStartsReachingTheInternetCounts() {
        var recovered = 0
        val monitor = NetworkRecoveryMonitor(context) { recovered += 1 }
        monitor.start()
        val callback = callbacks().single()
        callback.onAvailable(network)
        callback.onCapabilitiesChanged(network, capabilities(validated = false))
        assertEquals("连上了但还上不了网", 1, recovered)
        callback.onCapabilitiesChanged(network, capabilities(validated = true))
        callback.onCapabilitiesChanged(network, capabilities(validated = true))
        assertEquals("认证完成、能上网了", 2, recovered)

        monitor.stop()
        monitor.stop()
        assertTrue(callbacks().isEmpty())
        monitor.start()
        assertEquals("停止后可以再开始", 1, callbacks().size)
    }

    private fun capabilities(validated: Boolean): NetworkCapabilities =
        ShadowNetworkCapabilities.newInstance().also {
            if (validated) shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
}
