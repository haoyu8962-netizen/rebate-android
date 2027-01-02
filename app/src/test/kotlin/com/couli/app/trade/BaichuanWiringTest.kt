package com.couli.app.trade

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.privacy.FirstLaunchConsentReport
import com.couli.app.privacy.FirstLaunchConsentStore
import com.couli.app.routing.AppRouting
import com.couli.app.web.BridgeHostRegistry
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.DeviceRegistry
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryDeviceCredentialStore
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.PageApi
import com.couli.core.network.SessionIdentity
import com.couli.core.network.StoredDevice
import com.couli.core.push.NoPushTokenSource
import com.couli.core.push.PushTokenSource
import com.couli.core.router.SessionState
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanOpenResult
import com.couli.core.tradejump.BaichuanOpenTarget
import com.couli.feature.trade.JumpPorts
import com.couli.feature.trade.UnavailableWebCodeAuthorizer
import java.io.File
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * TB-APP-AUTH-AND 计划 §4.2「初始化时机」、§4.5、§4.10、§7 第 4 行；D10-3717 Q2（接线测试：initialize() 只在隐私同意之后才可达）、Q5。
 *
 * 行为（与 AppModule 同一套装配）：
 * - w01：AppModule.privacyGate 装上 AppTrade 之后，构造、未同意时调 onConsented 都不会走到 baichuan.initialize()；同意之后恰好一次，
 *   再调 onConsented 也不重复；
 * - w02：会话由已登录变为游客（以及直接调 AppTrade.onSessionEnded）时调 baichuan.onSessionReset()（Q5：logout）。
 * 源码（CI 编不到 baichuanSdk，App 装配按源码核对，同 WebCodeAssemblySourceTest）：
 * - w03：产品源码里 `baichuan.initialize()` 只在 AppTrade.initializeUnionSdk 一处，`initializeUnionSdk()` 只由 AppModule 的
 *   registerProductionInitSteps(union = …) 调；`AlibcTradeSDK.init(` 全仓只有 baichuanSdk/AlibcSdkPort.kt 的 init 里一处（Q2 甲的放行面）；
 * - w04：撤回同意的清理表（AppModule.credentialCleaners）登记了调 onConsentWithdrawn() 的一项（Q5：撤回之后本进程不再用 SDK）；
 * - w05：AppModule 装的是 variantBaichuanAdapter(…)（debug / release / 无包 staging 是桩），不再直接 new UnavailableBaichuan()，
 *   并把当前凑狸用户 { client.activeUserId() } 交给它（Q5 兜底：换人先 logout）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class BaichuanWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 记下适配层的生命周期调用。 */
    private class RecordingBaichuan : BaichuanAdapter {
        var initializations = 0
        var resets = 0
        var withdrawals = 0

        override val ready: Boolean get() = false

        override fun initialize(): Boolean {
            initializations += 1
            return true
        }

        override fun retryInitIfFailed(): Boolean = false

        override suspend fun open(target: BaichuanOpenTarget): BaichuanOpenResult = BaichuanOpenResult.INIT_FAILED

        override val supportsSdkToken: Boolean get() = false

        override suspend fun authorize(appKey: String): BaichuanAuthResult = BaichuanAuthResult.Failed

        override fun onSessionReset() {
            resets += 1
        }

        override fun onConsentWithdrawn() {
            withdrawals += 1
        }
    }

    private val api =
        object : PageApi {
            override suspend fun send(call: ApiCall): ApiResult = CompletableDeferred<ApiResult>().await()

            override fun cancelOwned(owner: CallOwnership) = Unit

            override fun epochs(): CallEpochs = CallEpochs(0, 0)
        }

    private val ports =
        object : JumpPorts {
            override fun installed(platform: String): String = "unknown"

            override fun launchApp(
                type: String,
                value: String,
            ): Boolean = false

            override fun openBrowser(url: String): Boolean = false

            override fun copy(text: String): Boolean = false
        }

    private val device =
        DeviceRegistry(
            platform = ClientPlatformRaw.ANDROID,
            idReader = { null },
            store = MemoryDeviceCredentialStore().apply { stored = StoredDevice.Present("device-fixture", "test-only.install.device-a") },
            privacy = { PrivacyStateRaw.CONSENTED },
            client = { error("no network in this test") },
            epochs = { CallEpochs(0, 0) },
        )

    private val tracker =
        TrackerQueue(
            readFile = { null },
            writeFile = { },
            sink = { false },
            privacy = PrivacyStateRaw.CONSENTED,
            userId = { null },
            deviceId = "device-fixture",
            platform = ClientPlatformRaw.ANDROID,
            appVersion = "1.0.0",
            sessionId = "session-test",
            clock = { 0L },
            canUpload = { false },
        )

    private val reportScope = CoroutineScope(Dispatchers.Main)

    @After
    fun cancelReports() = reportScope.cancel()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun routing(): AppRouting {
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.CLEANED_AND_RECORDED }.also { it.settleAtStartup() }
        return AppRouting(context, gate).also {
            it.session.value = SessionState.LOGGED_IN
            idle()
        }
    }

    private fun trade(
        routing: AppRouting,
        baichuan: BaichuanAdapter,
    ): AppTrade =
        AppTrade(
            api = api,
            store = null,
            routing = routing,
            tracker = Provider { error("not used") },
            baichuan = baichuan,
            webCode = UnavailableWebCodeAuthorizer,
            ports = ports,
        )

    /** 首启同意的上报：身份还没读到时只等待，不会发出去；[api] 一被取用就报错。 */
    private fun consentReport() =
        FirstLaunchConsentReport(
            store = FirstLaunchConsentStore(context),
            api = { error("no network in this test") },
            identity = { SessionIdentity(known = false, account = null, loginEpoch = 0, partition = null) },
            accountTag = { it },
            consented = { true },
            withdrawing = { false },
            scope = reportScope,
        )

    // ---------------------------------------------------------------- 行为

    @Test
    fun w01_initializeIsReachableOnlyAfterPrivacyConsent() {
        context
            .getSharedPreferences(CouliPreferenceNamespaces.PRIVACY_DECISION, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context.deleteSharedPreferences(FirstLaunchConsentStore.NAME)
        val baichuan = RecordingBaichuan()
        val trade = trade(routing(), baichuan)
        val cleaners =
            AppModule.credentialCleaners(
                context,
                MemorySessionTokens(),
                InFlightCalls(),
                Provider { device },
                Provider { tracker },
                BridgeHostRegistry(),
            )
        val gate =
            AppModule.privacyGate(
                context,
                cleaners,
                Provider { device },
                Provider { trade },
                Provider<PushTokenSource> { NoPushTokenSource() },
                AppModule.legalVersions(),
                Provider { consentReport() },
            )
        idle()
        assertEquals("装配完成、还没同意：不初始化百川", 0, baichuan.initializations)
        gate.onConsented()
        idle()
        assertEquals("没同意时调 onConsented：不初始化", 0, baichuan.initializations)
        gate.agree()
        gate.onConsented()
        idle()
        assertEquals("同意之后经「联盟」步骤初始化一次", 1, baichuan.initializations)
        gate.onConsented()
        idle()
        assertEquals("同一同意周期不重复", 1, baichuan.initializations)
    }

    @Test
    fun w02_sessionEndCallsOnSessionReset() {
        val routing = routing()
        val baichuan = RecordingBaichuan()
        val trade = trade(routing, baichuan)
        assertEquals("登录状态下不清", 0, baichuan.resets)
        routing.session.value = SessionState.GUEST
        idle()
        assertEquals("会话变为游客（退出登录）：清 SDK 登录态", 1, baichuan.resets)
        trade.onSessionEnded()
        assertEquals("切换账号由 App 直接调 onSessionEnded：同样清", 2, baichuan.resets)
        assertEquals("退出登录不是撤回同意", 0, baichuan.withdrawals)
    }

    // ---------------------------------------------------------------- 源码

    private val root: File by lazy {
        val start = File(checkNotNull(System.getProperty("user.dir"))).canonicalFile
        generateSequence(start) { it.parentFile }.first { File(it, "contract.lock").isFile }
    }

    /** 去掉块注释、行注释与全部空白。 */
    private fun code(text: String) =
        text
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//[^\n]*"""), "")
            .replace(Regex("""\s//[^\n]*"""), "")
            .replace(Regex("""\s+"""), "")

    private fun rel(file: File) = file.relativeTo(root).invariantSeparatorsPath

    /** 全部产品源码（app 各源码集与 core / feature 模块的非测试源码集）→ 去注释去空白后的代码。 */
    private val products: Map<String, String> by lazy {
        val app =
            File(root, "app/src")
                .listFiles()
                .orEmpty()
                .filter { it.isDirectory && !it.name.startsWith("test") && it.name != "androidTest" }
        val modules =
            listOf("core", "feature")
                .flatMap { File(root, it).listFiles().orEmpty().toList() }
                .flatMap { File(it, "src").listFiles().orEmpty().toList() }
                .filter { it.isDirectory && !it.name.startsWith("test") && it.name != "androidTest" }
        (app + modules)
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
            .associate { rel(it) to code(it.readText()) }
    }

    private fun occurrences(needle: String): Map<String, Int> =
        products
            .mapValues { (_, c) -> count(c, needle) }
            .filterValues { it > 0 }

    private fun count(
        text: String,
        needle: String,
    ): Int {
        var n = 0
        var at = text.indexOf(needle)
        while (at >= 0) {
            n += 1
            at = text.indexOf(needle, at + needle.length)
        }
        return n
    }

    /** [text] 里从 [start] 起到 [end]（不含）之间的一段；没有 [end] 就到末尾。 */
    private fun section(
        text: String,
        start: String,
        end: String,
    ): String {
        val from = text.indexOf(start)
        assertTrue("找不到 $start", from >= 0)
        val to = text.indexOf(end, from + start.length)
        return if (to < 0) text.substring(from) else text.substring(from, to)
    }

    @Test
    fun w03_initializeHasOneCallerChainFromTheUnionStep() {
        assertEquals(
            "baichuan.initialize() 只在 AppTrade 一处",
            mapOf(APP_TRADE to 1),
            occurrences("baichuan.initialize()"),
        )
        val trade = products.getValue(APP_TRADE)
        assertTrue("那一处在 initializeUnionSdk 里", section(trade, "funinitializeUnionSdk()", "fun").contains("baichuan.initialize()"))
        assertEquals(
            "initializeUnionSdk() 只由 AppModule 的「联盟」步骤调（另一处是定义本身）",
            mapOf(APP_MODULE to 1, APP_TRADE to 1),
            occurrences("initializeUnionSdk()"),
        )
        assertTrue(
            "AppModule：registerProductionInitSteps(union = { trade.get().initializeUnionSdk() }, …)",
            products.getValue(APP_MODULE).contains("registerProductionInitSteps(union={trade.get().initializeUnionSdk()}"),
        )
        assertEquals(
            "AlibcTradeSDK.init( 全仓只有 SDK 绑定一处",
            mapOf(ALIBC_PORT to 1),
            occurrences("AlibcTradeSDK.init("),
        )
        assertTrue(
            "那一处在 BaichuanSdkPort.init 的实现里",
            section(products.getValue(ALIBC_PORT), "overridefuninit(", "overridefun").contains("AlibcTradeSDK.init("),
        )
    }

    @Test
    fun w04_consentWithdrawalCleanupStopsTheSdk() {
        val cleaners = section(products.getValue(APP_MODULE), "funcredentialCleaners(", "@Provides")
        assertTrue("撤回同意的清理表里登记调 onConsentWithdrawn() 的一项", cleaners.contains(".onConsentWithdrawn()"))
        assertTrue(
            "onConsentWithdrawn 登记在 register(…) 里",
            Regex("""register\([^)]*\)\{[^}]*\.onConsentWithdrawn\(\)""").containsMatchIn(cleaners),
        )
    }

    @Test
    fun w05_appModuleInstallsTheVariantAdapterWithTheCurrentCouliUser() {
        val module = products.getValue(APP_MODULE)
        assertTrue("AppModule 不再直接 new UnavailableBaichuan()", !module.contains("UnavailableBaichuan("))
        val appTrade = section(module, "funappTrade(", "@Provides")
        assertTrue("appTrade 装 baichuan = variantBaichuanAdapter(…)", appTrade.contains("baichuan=variantBaichuanAdapter("))
        val call = section(appTrade, "variantBaichuanAdapter(", "webCode=")
        assertTrue("把当前凑狸用户交给适配层（Q5 兜底）：$call", call.contains("currentUserId={client.activeUserId()}"))
    }

    private companion object {
        const val APP_MODULE = "app/src/main/kotlin/com/couli/app/AppModule.kt"
        const val APP_TRADE = "app/src/main/kotlin/com/couli/app/trade/AppTrade.kt"
        const val ALIBC_PORT = "app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan/AlibcSdkPort.kt"
    }
}
