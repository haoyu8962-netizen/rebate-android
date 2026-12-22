package com.couli.app.privacy

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.AppStartup
import com.couli.app.clientcore.AppConfig
import com.couli.app.clientcore.AppTracker
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.ClipboardReviewLogin0724Graph
import com.couli.app.clipboard.ClipboardReviewLogin0724Wire
import com.couli.app.update.AppUpdate
import com.couli.app.update.StoreAccess
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.CredentialReadBarrier
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryDeviceCredentialStore
import com.couli.core.privacy.CredentialCleanerRegistry
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.privacy.ShownPolicyVersions
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateGate
import com.couli.feature.login.LegalVersions
import com.couli.feature.login.LoginAgreementType
import com.couli.feature.login.LoginViewModel
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 协议版本「包内与线上取高」的装配：真实的 AppModule 工厂、ConfigStore 与启动流程。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class LegalVersionWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private object NoStores : StoreAccess {
        override val installSource: String? = null

        override fun canOpen(storeKey: String) = false

        override fun open(storeKey: String) = false
    }

    private fun legal(
        privacy: Int,
        agreement: Int,
    ) = """{"legal":{"privacy":{"version":$privacy},"agreement":{"version":$agreement}}}"""

    /** 冷启动先读回上次成功的配置、再判首启闸门：只有线上升级、这次断网，也要重弹。 */
    @Test
    fun theColdStartComparesAgainstTheLastSuccessfulConfig() {
        listOf(CouliPreferenceNamespaces.PRIVACY_DECISION, FirstLaunchConsentStore.NAME).forEach(context::deleteSharedPreferences)
        SharedPreferencesPrivacyStore(context).apply {
            consentedVersion = "1"
            consentedAgreementVersion = 1
            consentedAtMillis = 1L
            decisionRaw = PrivacyDecision.CONSENTED.raw
        }
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }
        val config =
            AppConfig(
                ConfigStore(
                    readFile = { """{"format":1,"saved_at":1,"data":${legal(1, 2)}}""" },
                    writeFile = {},
                    fetcher = { _, done -> done(ConfigReply(ConfigReply.FAILURE, null, null)) },
                    clock = { NOW },
                    bundled = "{}",
                ),
                environmentSettled = { environment.isSettled },
            )
        val bundled = LegalVersions(privacy = 1, agreement = 1)
        val device =
            DeviceRegistry(
                platform = ClientPlatformRaw.ANDROID,
                idReader = { null },
                store = MemoryDeviceCredentialStore(),
                privacy = { PrivacyStateRaw.NOT_DECIDED },
                client = { error("没有同意，不注册设备") },
                epochs = InFlightCalls()::epochs,
            )
        val gate =
            AppModule.privacyGate(
                context,
                CredentialCleanerRegistry(),
                Provider { device },
                Provider { error("没有同意，不初始化联盟") },
                Provider { error("没有同意，不初始化推送") },
                bundled,
                Provider { error("没有同意，不上报") },
                CredentialReadBarrier(),
                InFlightCalls(),
                AppModule.currentLegalVersions(bundled, Provider { config }),
            )
        val privacy = AppPrivacy(gate, environmentSettled = { environment.isSettled }, clock = { NOW })

        AppStartup(environment, config, privacy, update(), tracker(environment)).onApplicationCreate()

        assertTrue(privacy.promptShowing)
        assertEquals(ShownPolicyVersions(privacy = 1, agreement = 2), privacy.shownVersions)
    }

    @Test
    @Config(shadows = [ClipboardReviewLogin0724Wire::class, ClipboardReviewCipher0724::class])
    fun theLoginPageShowsAndOpensTheHigherVersions() {
        ClipboardReviewLogin0724Graph(legal(3, 1)).use { graph ->
            graph.config.store.onForeground()
            val page = graph.login.pageConfig(false)
            assertEquals(LegalVersions(privacy = 3, agreement = 1), page.legal)
            val model = LoginViewModel(page)
            try {
                model.openAgreement(LoginAgreementType.PRIVACY)
                graph.settle()
                val request = checkNotNull(graph.routing.router.lastOutcome.value).request
                assertEquals("Agreement", request.route)
                assertEquals("""{"type":"privacy","version":3}""", request.params.toString())
            } finally {
                model.viewModelScope.cancel()
            }
        }
    }

    private fun update(): AppUpdate {
        val store = MemoryUpdateStore()
        return AppUpdate(
            gate = UpdateGate(store, { NOW }, appVersion = "1.0.0", platform = "android", channel = "official", installSource = null),
            store = store,
            checker = { CompletableDeferred<Nothing>().await() },
            stores = NoStores,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            canCheck = { false },
            clock = { NOW },
        )
    }

    private fun tracker(environment: EnvironmentGate) =
        AppTracker(
            queue = {
                TrackerQueue(
                    readFile = { null },
                    writeFile = {},
                    sink = { false },
                    privacy = PrivacyStateRaw.NOT_DECIDED,
                    userId = { null },
                    deviceId = "device-fixture",
                    platform = ClientPlatformRaw.ANDROID,
                    appVersion = "1.0.0",
                    sessionId = "session-test",
                    clock = { NOW },
                    canUpload = { false },
                )
            },
            scheduler = { _, _ -> AutoCloseable {} },
            environmentSettled = { environment.isSettled },
        )

    private companion object {
        const val NOW = 1_000L
    }
}
