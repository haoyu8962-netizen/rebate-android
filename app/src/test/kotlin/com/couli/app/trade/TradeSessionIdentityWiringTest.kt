package com.couli.app.trade

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.CallSiteIdentityPin
import com.couli.app.CallSiteIdentityPin.ACCOUNT_A
import com.couli.app.CallSitePageApi
import com.couli.app.CallSiteServer
import com.couli.app.CallSiteTokens
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.search.AppSearch
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiClientPageApi
import com.couli.core.network.HeaderNames
import com.couli.core.router.PrivacyState
import com.couli.core.tradejump.UnavailableBaichuan
import com.couli.feature.trade.JumpPorts
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.UnavailableWebCodeAuthorizer
import java.io.File
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 会话身份「确认游客 / 确认会员 / 暂时不知道」从真实 ApiClient 一路接到购买页与授权管理页（03 §4.2「身份未知」「固定账号的核对」）：
 * - i01、i02：会话此刻读不出时，购买页不把 open 交给网络层、授权管理页不取授权地址；读得到之后同一个人再点，请求固定这个会员并带他的令牌；
 * - i03：确认游客点购买照常匿名发出；
 * - i04、i05：AppModule 把 ApiClient.sessionIdentity 接给 AppTrade，每个购买页环境（搜索 / 详情、Agent）都交出身份。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class TradeSessionIdentityWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var server: MockWebServer
    private val service =
        CallSiteServer { request ->
            when {
                request.path.orEmpty().startsWith(OPEN_PREFIX) -> OPEN_RESULT
                request.path.orEmpty().contains("/auth-url") -> """{"auth_methods":[]}"""
                else -> """{"items":[{"platform":"taobao","status":"unbound"}]}"""
            }
        }

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher = service
        server.start()
    }

    @After
    fun stop() {
        scope.cancel()
        server.shutdown()
    }

    @Test
    fun i01_thePurchasePageWaitsForAReadableSessionAndThenPinsTheMember() {
        val tokens = CallSiteIdentityPin.memberA()
        val app = App(tokens)
        val page = app.productPage()
        tokens.unreadable = true
        page.actions.onBuyIntent(card(), false)
        CallSiteIdentityPin.settle()
        assertNull("不知道是谁：不发 open", app.api.callOf(TradeOperations.OPEN_LINK))
        tokens.unreadable = false
        page.actions.onBuyIntent(card(), false)
        CallSiteIdentityPin.idleUntil { app.api.resultOf(TradeOperations.OPEN_LINK) != null }
        assertEquals(ACCOUNT_A, app.api.callOf(TradeOperations.OPEN_LINK)?.expectedAccount)
        assertEquals(BEARER_A, service.to(OPEN_PREFIX).single().getHeader(HeaderNames.AUTHORIZATION))
    }

    @Test
    fun i02_theAuthManagePageWaitsForAReadableSessionAndThenPinsTheMember() {
        val tokens = CallSiteIdentityPin.memberA()
        val app = App(tokens)
        val page = app.trade.authManageController(scope)
        page.load()
        CallSiteIdentityPin.idleUntil {
            page.state.value.rows
                .isNotEmpty()
        }
        tokens.unreadable = true
        page.authorize("taobao")
        CallSiteIdentityPin.settle()
        assertNull("不知道是谁：不取授权地址", app.api.callOf(TradeOperations.GET_UNION_AUTH_URL))
        assertNull("【去授权】复原", page.state.value.busyPlatform)
        assertNotNull("给出可以再试的提示", page.state.value.toast)
        tokens.unreadable = false
        page.authorize("taobao")
        CallSiteIdentityPin.idleUntil { app.api.resultOf(TradeOperations.GET_UNION_AUTH_URL) != null }
        assertEquals(ACCOUNT_A, app.api.callOf(TradeOperations.GET_UNION_AUTH_URL)?.expectedAccount)
    }

    @Test
    fun i03_aConfirmedGuestStillOpensTheLinkAnonymously() {
        val app = App(CallSiteIdentityPin.guest())
        app.productPage().actions.onBuyIntent(card(), false)
        CallSiteIdentityPin.idleUntil { app.api.resultOf(TradeOperations.OPEN_LINK) != null }
        assertNull("游客不固定账号", app.api.callOf(TradeOperations.OPEN_LINK)?.expectedAccount)
        assertNull("不带令牌", service.to(OPEN_PREFIX).single().getHeader(HeaderNames.AUTHORIZATION))
    }

    @Test
    fun i04_appModuleGivesTheClientsSessionIdentityToAppTrade() {
        val module = code("app/src/main/kotlin/com/couli/app/AppModule.kt")
        val provider = module.substringAfter("funappTrade(", missingDelimiterValue = "").substringBefore("@Provides")
        assertTrue("AppModule 仍有 appTrade", provider.isNotEmpty())
        assertTrue(
            "AppTrade 接上 ApiClient.sessionIdentity",
            provider.contains("sessionIdentity=client::sessionIdentity") || provider.contains("sessionIdentity={client.sessionIdentity()}"),
        )
    }

    @Test
    fun i05_everyPurchasePageEnvironmentHandsOverTheIdentity() {
        val hosts =
            File(root, "app/src/main")
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .map { it.relativeTo(root).invariantSeparatorsPath }
                .filter { code(it).contains("):PurchaseEnv{") }
                .toList()
        assertTrue("至少有搜索 / 详情与 Agent 两处：$hosts", hosts.size >= 2)
        val missing = hosts.filterNot { code(it).contains("overridefunidentity()") }
        assertEquals("每个购买页环境都交出会话身份", emptyList<String>(), missing)
    }

    // ---------------------------------------------------------------- 装配

    /** 与 AppModule 同一套：真实 ApiClient → AppTrade → AppSearch 的发起页。 */
    private inner class App(
        tokens: CallSiteTokens,
    ) {
        private val client: ApiClient = CallSiteIdentityPin.client(server, tokens)
        val api = CallSitePageApi(ApiClientPageApi(client))
        private val routing =
            AppRouting(context, EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() })
        private val store =
            ConfigStore(
                readFile = { null },
                writeFile = {},
                fetcher = { _, done -> done(ConfigReply(ConfigReply.OK, CONFIG, null)) },
                clock = { 0L },
                bundled = CONFIG,
            )
        val trade =
            AppTrade(
                api = api,
                store = store,
                routing = routing,
                tracker = Provider { error("not used") },
                baichuan = UnavailableBaichuan(),
                webCode = UnavailableWebCodeAuthorizer,
                ports = ports,
                browserNoticeMillis = 0L,
                sessionAccount = { client.activeUserId() },
                sessionIdentity = client::sessionIdentity,
            )
        private val search = AppSearch(client, store, routing, privacy = { PrivacyState.CONSENTED }, api = api, trade = trade)

        init {
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun productPage() =
            checkNotNull(
                search.productConfig(
                    RouteDestination("ProductDetail", """{"platform":"taobao","product_key":"tb:c1"}""", readonly = false),
                    entryId = "entry-product",
                    onBack = {},
                ),
            )
    }

    private val ports =
        object : JumpPorts {
            override fun installed(platform: String): String = "true"

            override fun launchApp(
                type: String,
                value: String,
            ): Boolean = true

            override fun openBrowser(url: String): Boolean = true

            override fun copy(text: String): Boolean = false
        }

    private fun card(): JsonObject =
        Json
            .parseToJsonElement(
                """{"card_id":"c1","product_key":"tb:c1","item_ref":"v1.r","platform":"taobao","title":"milk","price_fen":5678,""" +
                    """"coupon_fen":1000,"final_price_fen":4678,"est_net_price_fen":4555,"rebate_min_fen":123,"rebate_max_fen":234,""" +
                    """"rebate_basis":"normal","link_id":"link-1","cta":{"text_key":"btn.buy.coupon"},"benefit_tags":[],""" +
                    """"disclaimer_keys":["price_basis","rebate_estimate"],"availability":"ok"}""",
            ).jsonObject

    private val root: File by lazy {
        val start = File(checkNotNull(System.getProperty("user.dir"))).canonicalFile
        generateSequence(start) { it.parentFile }.first { File(it, "contract.lock").isFile }
    }

    /** 去掉块注释、行注释与全部空白的源码。 */
    private fun code(path: String): String =
        File(root, path)
            .readText()
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//[^\n]*"""), "")
            .replace(Regex("""\s//[^\n]*"""), "")
            .replace(Regex("""\s+"""), "")

    private companion object {
        const val OPEN_PREFIX = "/v1/links/"
        const val BEARER_A = "Bearer ${CallSiteIdentityPin.ACCESS_A}"
        const val CONFIG = """{"features":{"flags":{},"platform_status":{"taobao":"on"}}}"""
        const val OPEN_RESULT =
            """{"attempt_id":"attempt-1","jump":{"primary":{"type":"scheme","value":"demo-app://item"},"fallbacks":[],""" +
                """"expire_at":"2099-01-01T00:00:00+08:00"},"price_changed":true,"old_final_price_fen":4678,"new_final_price_fen":9678,""" +
                """"new_link_id":null,"requote_failed":false,"new_rebate_min_fen":123,"new_rebate_max_fen":234,"no_rebate_cause":null,""" +
                """"availability":"ok","quoted_at":"2026-10-02T09:30:05+08:00"}"""
    }
}
