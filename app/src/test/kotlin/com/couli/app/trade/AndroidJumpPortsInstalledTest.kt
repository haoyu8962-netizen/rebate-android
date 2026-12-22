package com.couli.app.trade

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.inbound.InboundSchemeActivity
import com.couli.app.routing.AppRouting
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.router.PrivacyState
import com.couli.core.tradejump.UnavailableBaichuan
import com.couli.feature.trade.JumpTypes
import com.couli.feature.trade.PurchaseEnv
import com.couli.feature.trade.TradeJumpExecutor
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.UnavailableWebCodeAuthorizer
import com.couli.generated.AndroidAppPackages
import com.couli.generated.BridgeAppTargets
import java.io.File
import java.util.Properties
import javax.inject.Provider
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.w3c.dom.Element

/**
 * FU-APP-PDD-INSTALLED：已装检测读生成的 [AndroidAppPackages]（apps.json 只收 status=verified 的平台）。
 * - 表里有包名：包在本机 → "true"，不在 → "false"；表里没有包名或没有这个平台 → "unknown"（BR-ATTR-27 ①，不臆造包名）；
 * - 购买 open 请求体的 installed 随之变化（OpenPurchaseController 取 ports.installed(platform)）；
 * - 默认表就是生成物：键与 apps.json 的外跳目标一致，空表的平台报 unknown、有包名的平台在没装时报 false；锁定的 apps.json 里只有拼多多
 *   已核实，淘宝、京东仍是 unknown；
 * - 合并清单里既有拼多多的 `<queries>`（Android 11+ 不声明就查不到包），又有原来的入站中转与 App 自己的两条查询；
 * - 没装拼多多时服务端只给网页步（BR-ATTR-27 拼多多行「未安装」），真实端口照样交给系统浏览器。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class AndroidJumpPortsInstalledTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val calls = mutableListOf<ApiCall>()

    private fun install(name: String) {
        val info =
            PackageInfo().apply {
                packageName = name
                applicationInfo = ApplicationInfo().apply { packageName = name }
            }
        shadowOf(context.packageManager).installPackage(info)
    }

    private fun ports(packages: Map<String, List<String>>) = AndroidJumpPorts(context, packages = packages)

    @Test
    fun installedIsTrueWhenAListedPackageIsOnTheDevice() {
        install(PDD_PACKAGE)
        assertEquals("true", ports(mapOf(PDD to listOf(PDD_PACKAGE))).installed(PDD))
        // 任一包名在即算已装
        assertEquals("true", ports(mapOf(PDD to listOf("com.example.absent", PDD_PACKAGE))).installed(PDD))
    }

    @Test
    fun installedIsFalseWhenNoListedPackageIsOnTheDevice() {
        assertEquals("false", ports(mapOf(PDD to listOf(PDD_PACKAGE))).installed(PDD))
    }

    @Test
    fun emptyOrMissingEntryIsUnknownEvenIfTheAppIsInstalled() {
        install(PDD_PACKAGE)
        assertEquals(AndroidJumpPorts.UNKNOWN, ports(mapOf(PDD to emptyList())).installed(PDD))
        assertEquals(AndroidJumpPorts.UNKNOWN, ports(emptyMap()).installed(PDD))
        assertEquals(AndroidJumpPorts.UNKNOWN, ports(mapOf(PDD to listOf(PDD_PACKAGE))).installed("taobao"))
    }

    @Test
    fun defaultTableIsTheGeneratedOneFromAppsJson() {
        assertEquals("包名表的平台就是 apps.json 的外跳目标", BridgeAppTargets.all, AndroidAppPackages.byPlatform.keys)
        val ports = AndroidJumpPorts(context)
        AndroidAppPackages.byPlatform.forEach { (platform, names) ->
            val expected = if (names.isEmpty()) AndroidJumpPorts.UNKNOWN else "false"
            assertEquals("默认表（本机什么都没装）：$platform", expected, ports.installed(platform))
        }
    }

    @Test
    fun lockedAppsJsonDetectsPinduoduoOnly() {
        val ports = AndroidJumpPorts(context)
        assertEquals("没装拼多多", "false", ports.installed(PDD))
        install(PDD_PACKAGE)
        install("com.taobao.taobao")
        install("com.jingdong.app.mall")
        assertEquals("装了拼多多", "true", ports.installed(PDD))
        assertEquals("淘宝未核实", AndroidJumpPorts.UNKNOWN, ports.installed("taobao"))
        assertEquals("京东未核实", AndroidJumpPorts.UNKNOWN, ports.installed("jd"))
    }

    @Test
    @Config(shadows = [BrokenPackageManager::class])
    fun aFailedLookupIsUnknownNotMissing() {
        assertEquals("查询出错不当没装", AndroidJumpPorts.UNKNOWN, AndroidJumpPorts(context).installed(PDD))
    }

    /** 合并清单（AGP 给 Robolectric 的 test_config.properties 里的 android_merged_manifest）。 */
    private fun mergedManifest(): Element {
        val props = Properties()
        checkNotNull(javaClass.classLoader?.getResourceAsStream("com/android/tools/test_config.properties")) { "缺 test_config.properties" }
            .use { props.load(it) }
        val file = File(checkNotNull(props.getProperty("android_merged_manifest")) { "缺 android_merged_manifest" })
        return DocumentBuilderFactory
            .newInstance()
            .newDocumentBuilder()
            .parse(file)
            .documentElement
    }

    private fun Element.elements(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun Element.names(tag: String): List<String> = elements(tag).map { it.getAttribute("android:name") }

    @Test
    fun mergedManifestQueriesPinduoduoAndKeepsTheInboundActivity() {
        val manifest = mergedManifest()
        val queries = manifest.elements("queries")
        val packages = queries.flatMap { it.names("package") }
        assertTrue("queries 要有 $PDD_PACKAGE：$packages", PDD_PACKAGE in packages)
        assertEquals(
            "包名表里的每个包都声明了 queries",
            emptyList<String>(),
            AndroidAppPackages.byPlatform.values
                .flatten()
                .filter { it !in packages },
        )
        val actions = queries.flatMap { it.names("action") }
        assertTrue("App 自己的浏览器查询还在：$actions", "android.intent.action.MAIN" in actions)
        assertTrue("App 自己的 Custom Tab 查询还在：$actions", "android.support.customtabs.action.CustomTabsService" in actions)
        assertEquals("入站中转还在，且只有一份", 1, manifest.names("activity").count { it == InboundSchemeActivity::class.java.name })
    }

    @Test
    fun notInstalledPlanOpensTheWebPageInTheBrowser() {
        val browser = ComponentName(BROWSER, "$BROWSER.Main")
        val packages = shadowOf(context.packageManager)
        packages.addActivityIfNotPresent(browser)
        packages.addIntentFilterForActivity(
            browser,
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_APP_BROWSER)
                addCategory(Intent.CATEGORY_DEFAULT)
            },
        )
        packages.addIntentFilterForActivity(
            browser,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addCategory(Intent.CATEGORY_BROWSABLE)
                addDataScheme("https")
            },
        )
        val ports = AndroidJumpPorts(context)
        val installed = ports.installed(PDD)
        assertEquals("false", installed)
        val plan =
            Json
                .parseToJsonElement(
                    """{"primary":{"type":"h5","value":"$WEB_PAGE"},"fallbacks":[],"expire_at":"2026-10-02T09:45:00+08:00"}""",
                ).jsonObject
        val executor = TradeJumpExecutor(ports, UnavailableBaichuan(), { }, now = { 0L })

        val outcome = runBlocking { executor.execute(plan, PDD, installed, identity = null) }

        assertEquals(JumpTypes.FINAL_BROWSER, outcome.run.final)
        val started = shadowOf(context as Application).nextStartedActivity
        assertEquals(WEB_PAGE, started.dataString)
        assertEquals(BROWSER, started.`package`)
    }

    @Test
    fun openRequestBodyCarriesTheInstalledState() {
        install(PDD_PACKAGE)
        assertEquals("true", openBodyInstalled(mapOf(PDD to listOf(PDD_PACKAGE))))
        assertEquals("false", openBodyInstalled(mapOf(PDD to listOf("com.example.absent"))))
        assertEquals(AndroidJumpPorts.UNKNOWN, openBodyInstalled(mapOf(PDD to emptyList())))
    }

    // ---------------------------------------------------------------- 购买 open 请求

    /** 记下每次调用、永不回答的假服务。 */
    private val api =
        object : PageApi {
            override suspend fun send(call: ApiCall): ApiResult {
                calls += call
                return CompletableDeferred<ApiResult>().await()
            }

            override fun cancelOwned(owner: CallOwnership) = Unit

            override fun epochs(): CallEpochs = CallEpochs(0, 0)
        }

    // 包内默认配置里 pdd 是 not_launched（不可购）：这里只给 pdd 开着
    private val store =
        ConfigStore(
            readFile = { null },
            writeFile = {},
            fetcher = { _, _ -> },
            clock = { 0L },
            bundled = """{"features":{"flags":{},"platform_status":{"pdd":"on"}}}""",
        )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** 用给定包名表的 AndroidJumpPorts 点一次拼多多购买，返回 open 请求体里的 installed。 */
    private fun openBodyInstalled(packages: Map<String, List<String>>): String {
        calls.clear()
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.CLEANED_AND_RECORDED }.also { it.settleAtStartup() }
        val routing = AppRouting(context, gate)
        routing.privacy.value = PrivacyState.CONSENTED
        idle()
        val trade =
            AppTrade(
                api = api,
                store = store,
                routing = routing,
                tracker = Provider { error("not used") },
                baichuan = UnavailableBaichuan(),
                webCode = UnavailableWebCodeAuthorizer,
                ports = ports(packages),
                consentPrompt = {},
            )
        val controller = trade.purchaseController(Env(trade), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        val card =
            Json
                .parseToJsonElement(
                    """{"card_id":"c1","product_key":"pdd:1","platform":"pdd","title":"milk","link_id":"link-1","availability":"ok"}""",
                ).jsonObject
        controller.buy(card, "product_detail.buy_bar.1")
        idle()
        val body = requireNotNull(calls.single { it.operationId == TradeOperations.OPEN_LINK }.body) { "open 没有请求体" }
        trade.release(controller)
        return Json
            .parseToJsonElement(body)
            .jsonObject
            .getValue("installed")
            .jsonPrimitive
            .content
    }

    private class Env(
        private val trade: AppTrade,
    ) : PurchaseEnv {
        override fun loggedIn(): Boolean = true

        override fun basicMode(): Boolean = false

        override fun requestConsent() = trade.requestConsent()

        override fun platformStatus(platform: String): String? = trade.platformStatus(platform)

        override fun updateCard(
            target: JsonObject,
            transform: (JsonObject) -> JsonObject,
        ) = Unit

        override fun open(
            route: String,
            params: JsonObject,
        ) = Unit

        override fun refetchCard(
            target: JsonObject,
            merge: (JsonObject, JsonObject) -> JsonObject,
        ) = Unit

        override fun helpLink(key: String): Pair<String, JsonObject>? = null
    }

    /** 查包就出错的系统包管理器（系统服务断开这类，不是「没有这个包」）。 */
    @Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
    class BrokenPackageManager : ShadowApplicationPackageManager() {
        @Implementation
        override fun getPackageInfo(
            packageName: String?,
            flags: Int,
        ): PackageInfo? = if (packageName == PDD_PACKAGE) error("package manager died") else super.getPackageInfo(packageName, flags)
    }

    private companion object {
        const val PDD = "pdd"
        const val PDD_PACKAGE = "com.xunmeng.pinduoduo"
        const val BROWSER = "com.example.browser"
        const val WEB_PAGE = "https://goods.example.test/item"
    }
}
