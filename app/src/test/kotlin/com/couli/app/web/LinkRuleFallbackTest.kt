package com.couli.app.web

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.clientcore.AppConfig
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.update.AppUpdate
import com.couli.app.update.StoreAccess
import com.couli.core.bridge.BridgeProtocol
import com.couli.core.bridge.ExternalNavAction
import com.couli.core.clientcore.BundledConfig
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UnregisteredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.AndroidPermissionRequester
import com.couli.core.privacy.AndroidPermissionSystem
import com.couli.core.privacy.PermissionPrompts
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateGate
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 链接规则表的取用顺序（BR-ATTR-29 细则「平台链接形态表」、规划/03 §4.3）：当前有效的 → 上一份有效的 → 包里自带的，整张取用、不逐条合并。
 * 配置走 [AppModule.appConfig] 的正式接线与真实落盘，判定走 [AppWeb]；第三方页与网页桥（能不能交给系统浏览器）用的是同一张表。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class LinkRuleFallbackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val requests = AtomicInteger()
    private val serial = AtomicInteger()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }

    /** 配置接口给的 data；null 为接口答不上来。 */
    @Volatile private var served: String? = null

    @Before
    fun setUp() {
        forget()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests.incrementAndGet()
                    val data = served ?: return MockResponse().setResponseCode(503)
                    return MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"code":0,"msg":"","data":$data,"trace_id":"t"}""")
                }
            }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        forget()
    }

    @Test
    fun aNewInstallThatNeverGotAConfigUsesTheBundledTable() {
        val app = App()
        app.failToFetch()
        assertEquals(BUNDLED_IN_USE, app.judge())
    }

    @Test
    fun aBrokenOrEmptyTableIsReplacedByTheLastGoodOneNowAndAfterReopening() = assertFallsBackToTheLastGoodTable(UNUSABLE)

    @Test
    fun aMissingTableIsReplacedByTheLastGoodOneNowAndAfterReopening() = assertFallsBackToTheLastGoodTable(ABSENT)

    @Test
    fun withoutAnyGoodTableBeforeTheBundledOneIsUsed() {
        val seen =
            (UNUSABLE + ABSENT).mapValues { (_, table) ->
                forget()
                App().run {
                    deliver(table)
                    judge()
                }
            }
        assertEquals(seen.mapValues { BUNDLED_IN_USE }, seen)
    }

    @Test
    fun aValidTableIsTheOnlyOneInUseEvenAfterABrokenOne() {
        val app = App()
        app.deliver(GOOD)
        assertEquals(GOOD_IN_USE, app.judge())
        app.deliver(UNUSABLE.values.first())
        app.deliver(NEWER)
        assertEquals("新的有效表整张换上，旧表和包内表都不再起作用", NEWER_IN_USE, app.judge())
        assertEquals("重开后也是", NEWER_IN_USE, App().also { it.config.store.loadLocal() }.judge())
    }

    @Test
    fun switchingTheEnvironmentDropsTheFormerTable() {
        val app = App()
        app.deliver(GOOD)
        app.config.store.clearForEnvironmentSwitch()
        assertEquals(BUNDLED_IN_USE, app.judge())
    }

    /** 先拿到过一份有效的，再下发 [tables] 里的每一种；之后没有网络重开一次。 */
    private fun assertFallsBackToTheLastGoodTable(tables: Map<String, String?>) {
        val now = mutableMapOf<String, List<String>>()
        val reopened = mutableMapOf<String, List<String>>()
        for ((name, table) in tables) {
            forget()
            val app = App()
            app.deliver(GOOD)
            app.deliver(table)
            now[name] = app.judge()
            reopened[name] = App().also { it.config.store.loadLocal() }.judge()
        }
        assertEquals("当时", tables.mapValues { GOOD_IN_USE }, now)
        assertEquals("重开后", tables.mapValues { GOOD_IN_USE }, reopened)
    }

    // ---------------------------------------------------------------- 装配

    private fun forget() {
        File(context.filesDir, "couli_config").deleteRecursively()
    }

    /** 打开一次 App；存下的配置沿用上一次的。 */
    private inner class App {
        private val privacy =
            AppPrivacy(
                PrivacyGate(ConsentedStore(), clock = { NOW }, bundledPolicyVersion = "1").apply {
                    withdrawalCleanup = {}
                    retryScheduler = RetryScheduler { _, _ -> }
                },
                environmentSettled = { true },
                clock = { NOW },
            ).also { it.coldStart() }
        private val client = client()
        val config: AppConfig = AppModule.appConfig(context, gate, Provider { client }, Provider { privacy })
        private val web =
            AppWeb(
                context,
                config,
                Provider { client },
                AppRouting(context, gate, clock = { NOW }, initialPrivacy = privacy.conclusion),
                privacy,
                update(),
                Provider { error("不上报") },
                permissions(),
                BridgeHostRegistry(),
                MemorySessionTokens(),
                InFlightCalls(),
                Provider { error("不打开登录页") },
                Provider { error("不碰剪贴板") },
            )

        /** 配置接口给出新的一份；[table] 是其中的 link_patterns，null 为没有这一项。 */
        fun deliver(table: String?) {
            val version = "delivered-${serial.incrementAndGet()}"
            val base =
                Json.parseToJsonElement(BundledConfig.dataJson).jsonObject - "link_patterns" + ("dict_version" to JsonPrimitive(version))
            val data = if (table == null) base else base + ("link_patterns" to Json.parseToJsonElement(table))
            served = JsonObject(data).toString()
            config.store.onForeground()
            await("配置已生效") {
                config.store.snapshots.value.data["dict_version"]
                    ?.jsonPrimitive
                    ?.content == version
            }
        }

        /** 配置接口答不上来，等这一次拉取（含重试）结束。 */
        fun failToFetch() {
            served = null
            config.store.onColdStart()
            var seen = 0
            await("请求停下来") {
                val before = seen
                seen = requests.get()
                Thread.sleep(QUIET_MILLIS)
                seen > 0 && seen == before
            }
        }

        /** [LINKS] 里每个地址的去向，以及网页桥肯不肯交给系统浏览器。 */
        fun judge(): List<String> {
            val bridge = BridgeProtocol(emptySet(), web.linkPatterns() ?: JsonObject(emptyMap()), emptySet())
            return LINKS.map { url ->
                val action =
                    web.externalPolicy
                        .decide(
                            url,
                            isMainFrame = true,
                            isNewWindow = false,
                            linkPatterns = web.linkPatterns(),
                        ).actionRaw
                line(url, action, bridge.linkAllowedForBrowser(url))
            }
        }
    }

    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (!condition() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(POLL_MILLIS)
        }
        assertTrue(what, condition())
    }

    private fun client() =
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { server.url("/").toString() },
            context = { NetworkContext(PrivacyRaw.FULL, environmentSettled = true, credentialsReadable = true, UpdateRaw.SUPPORTED) },
            device = UnregisteredDevice,
            tokens = MemorySessionTokens(),
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            sleeper = {},
        )

    private fun update(): AppUpdate {
        val store = MemoryUpdateStore()
        return AppUpdate(
            gate = UpdateGate(store, { NOW }, appVersion = "1.0.0", platform = "android", channel = "official", installSource = null),
            store = store,
            checker = { CompletableDeferred<Nothing>().await() },
            stores = NoStores,
            scope = scope,
            canCheck = { false },
            clock = { NOW },
        )
    }

    private fun permissions(): AndroidPermissionRequester {
        val prefs = context.getSharedPreferences("couli_permission", Context.MODE_PRIVATE)
        val system = AndroidPermissionSystem(context, prefs, sdkInt = 33, declared = { true }, granted = { false })
        return AndroidPermissionRequester(system, PermissionPrompts(), prefs)
    }

    private class ConsentedStore : PrivacyStore {
        override var decisionRaw: String = "consented"
        override var consentedVersion: String? = "1"
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = false
    }

    private object NoStores : StoreAccess {
        override val installSource: String? = null

        override fun canOpen(storeKey: String) = false

        override fun open(storeKey: String) = false
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val WAIT_SECONDS = 10L
        const val POLL_MILLIS = 5L
        const val QUIET_MILLIS = 200L

        const val ORDINARY = "https://www.example.com/a"
        const val TAOBAO_PRODUCT = "https://item.taobao.com/item.htm?id=1"
        const val JD_PRODUCT = "https://item.jd.com/100012043978.html"
        const val PDD_PRODUCT = "https://mobile.yangkeduo.com/goods.html?goods_id=1"
        const val UNION_REDIRECT = "https://u.jd.com/abc123"
        const val PLAIN_HTTP = "http://www.example.com/a"

        /** 只在 [GOOD] 里的平台。 */
        const val GOOD_ONLY = "https://www.good.test/sale"

        /** 只在之后下发的表（坏的或新的）里的平台。 */
        const val LATER_ONLY = "https://www.later.test/sale"

        val LINKS = listOf(ORDINARY, TAOBAO_PRODUCT, JD_PRODUCT, PDD_PRODUCT, UNION_REDIRECT, GOOD_ONLY, LATER_ONLY, PLAIN_HTTP)

        fun line(
            url: String,
            action: String,
            browser: Boolean,
        ) = "$url → $action，${if (browser) "可以" else "不可以"}交给浏览器"

        /** [blocked] 拦下、[products] 交原生识别、非 https 取消，其余照常打开。 */
        fun inUse(
            blocked: Set<String>,
            products: Set<String> = emptySet(),
        ): List<String> =
            LINKS.map { url ->
                when (url) {
                    in products -> line(url, ExternalNavAction.TO_NATIVE_PRODUCT, browser = false)
                    in blocked -> line(url, ExternalNavAction.BLOCK, browser = false)
                    PLAIN_HTTP -> line(url, ExternalNavAction.CANCEL_REPORT, browser = false)
                    else -> line(url, ExternalNavAction.LOAD, browser = true)
                }
            }

        val BUNDLED_IN_USE = inUse(setOf(UNION_REDIRECT), setOf(TAOBAO_PRODUCT, JD_PRODUCT, PDD_PRODUCT))
        val GOOD_IN_USE = inUse(setOf(GOOD_ONLY))
        val NEWER_IN_USE = inUse(setOf(LATER_ONLY))

        fun rule(host: String) = """{"platform":"taobao","category":"union_host","hosts":["$host"],"path_patterns":[]}"""

        fun table(vararg rules: String) = """{"version":"t","rules":[${rules.joinToString(",")}]}"""

        val GOOD = table(rule("good.test"))
        val NEWER = table(rule("later.test"))

        /** 有这张表，但整张不能用：空的，或其中一条不合格。 */
        val UNUSABLE: Map<String, String?> =
            mapOf(
                "一条主机带协议" to table(rule("later.test"), rule("https://bad.test")),
                "一条类别不认识" to table(rule("later.test"), rule("bad.test").replace("union_host", "brand_new")),
                "一条路径写法不对" to table(rule("later.test"), rule("bad.test").replace("\"path_patterns\":[]", "\"path_patterns\":[\"a?b\"]")),
                "一条缺主机" to table(rule("later.test"), """{"platform":"taobao","category":"union_host","path_patterns":[]}"""),
                "一条不是对象" to table(rule("later.test"), "1"),
                "一条主机只有一段" to table(rule("later.test"), rule("bad")),
                "一条主机是数字地址" to table(rule("later.test"), rule("0x7f.0x1")),
                "空表" to table(),
            )

        /** 没有这张表，或连表的样子都没有。 */
        val ABSENT: Map<String, String?> =
            mapOf(
                "没有这一项" to null,
                "值为 null" to "null",
                "没有版本" to """{"rules":[${rule("later.test")}]}""",
                "版本为空" to table(rule("later.test")).replace("\"t\"", "\"\""),
                "规则不是列表" to """{"version":"t","rules":{}}""",
            )
    }
}
