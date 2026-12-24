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
import com.couli.app.shell.AgreementLink
import com.couli.app.shell.openAgreement
import com.couli.app.update.AppUpdate
import com.couli.app.update.StoreAccess
import com.couli.app.web.AppWeb
import com.couli.app.web.BridgeHostRegistry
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
import com.couli.core.privacy.AndroidPermissionRequester
import com.couli.core.privacy.AndroidPermissionSystem
import com.couli.core.privacy.CredentialCleanerRegistry
import com.couli.core.privacy.PermissionPrompts
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.privacy.ShownPolicyVersions
import com.couli.core.router.PrivacyState
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateGate
import com.couli.feature.login.LegalVersions
import com.couli.feature.login.LoginAgreementType
import com.couli.feature.login.LoginViewModel
import com.couli.generated.Routes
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
    ) = """{"h5_base_url":"https://h5.example.test/","legal":{"privacy":{"version":$privacy},"agreement":{"version":$agreement}}}"""

    /** 冷启动先读回上次成功的配置、再判首启闸门、最后才联网：只有线上升级、这次断网，也要重弹；拉配置时已不是「已同意」，不带令牌与设备号。 */
    @Test
    fun theColdStartComparesAgainstTheLastSuccessfulConfig() {
        listOf(CouliPreferenceNamespaces.PRIVACY_DECISION, FirstLaunchConsentStore.NAME).forEach(context::deleteSharedPreferences)
        SharedPreferencesPrivacyStore(context).apply {
            consentedVersion = "1"
            consentedAgreementVersion = 1
            consentedAtMillis = 1L
            decisionRaw = PrivacyDecision.CONSENTED.raw
        }
        val privacyAtFetch = mutableListOf<PrivacyState>()
        lateinit var privacy: AppPrivacy
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }
        val config =
            AppConfig(
                ConfigStore(
                    readFile = { """{"format":1,"saved_at":1,"data":${legal(1, 2)}}""" },
                    writeFile = {},
                    fetcher = { _, done ->
                        privacyAtFetch += privacy.conclusion
                        done(ConfigReply(ConfigReply.FAILURE, null, null))
                    },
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
        privacy = AppPrivacy(gate, environmentSettled = { environment.isSettled }, clock = { NOW })

        AppStartup(environment, config, privacy, update(), tracker(environment)).onApplicationCreate()

        assertTrue(privacy.promptShowing)
        assertEquals("恰好拉一次，且在隐私结论定下之后", listOf(PrivacyState.NOT_DECIDED), privacyAtFetch)
        assertEquals(ShownPolicyVersions(privacy = 1, agreement = 2), privacy.fixShownVersions())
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
                assertOpened(graph, """{"type":"privacy","version":3}""", "https://h5.example.test/agreement?type=privacy&version=3")
            } finally {
                model.viewModelScope.cancel()
            }
        }
    }

    /** 首启弹窗的四个链接：两份协议带上各自展示的版本、一直带到最终网址；两份清单不带，也不取版本（取了就固定住）。 */
    @Test
    @Config(shadows = [ClipboardReviewLogin0724Wire::class, ClipboardReviewCipher0724::class])
    fun thePromptLinksOpenTheShownVersions() {
        ClipboardReviewLogin0724Graph(legal(1, 1)).use { graph ->
            val expected =
                mapOf(
                    AgreementLink.PRIVACY to ("""{"type":"privacy","version":4}""" to "type=privacy&version=4"),
                    AgreementLink.AGREEMENT to ("""{"type":"agreement","version":6}""" to "type=agreement&version=6"),
                    AgreementLink.COLLECT_LIST to ("""{"type":"collect_list"}""" to "type=collect_list"),
                    AgreementLink.SDK_LIST to ("""{"type":"sdk_list"}""" to "type=sdk_list"),
                )
            assertEquals(AgreementLink.entries.toSet(), expected.keys)
            expected.forEach { (link, opened) ->
                var taken = 0
                openAgreement(graph.routing, link) {
                    taken++
                    ShownPolicyVersions(privacy = 4, agreement = 6)
                }
                graph.settle()
                assertEquals("$link", if ("version" in opened.first) 1 else 0, taken)
                assertOpened(graph, opened.first, "https://h5.example.test/agreement?${opened.second}")
            }
        }
    }

    /** 最近一次打开的是协议页，路由参数与 H5 容器最终加载的网址都对。 */
    private fun assertOpened(
        graph: ClipboardReviewLogin0724Graph,
        params: String,
        url: String,
    ) {
        val request = checkNotNull(graph.routing.router.lastOutcome.value).request
        assertEquals("Agreement", request.route)
        assertEquals(params, request.params.toString())
        assertEquals(url, web(graph).h5Url(checkNotNull(Routes.spec(request.route)), request.params.toString()))
    }

    private fun web(graph: ClipboardReviewLogin0724Graph): AppWeb {
        val prefs = context.getSharedPreferences("couli_permission", Context.MODE_PRIVATE)
        val system = AndroidPermissionSystem(context, prefs, sdkInt = 33, declared = { true }, granted = { false })
        return AppWeb(
            context,
            graph.config,
            Provider { graph.client },
            graph.routing,
            graph.privacy,
            update(),
            Provider { error("本用例不埋点") },
            AndroidPermissionRequester(system, PermissionPrompts(), prefs),
            BridgeHostRegistry(),
            graph.tokens,
            InFlightCalls(),
            Provider { graph.login },
            Provider { graph.board },
        )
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
