package com.couli.app.shell

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.AppModule
import com.couli.app.clientcore.AppConfig
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.ClipboardPreferences
import com.couli.app.clipboard.SampleCipher
import com.couli.app.clipboard.regressionImportPreferences
import com.couli.app.home.AppHome
import com.couli.app.home.HomeRoute
import com.couli.app.home.HomeVisualClipboard
import com.couli.app.home.HomeVisualPrivacyStore
import com.couli.app.me.AndroidMeSystem
import com.couli.app.me.AppMe
import com.couli.app.me.MeVisualFixtures
import com.couli.app.orders.AppOrders
import com.couli.app.privacy.AppPrivacy
import com.couli.app.privacy.ConsentRenewalCoordinator
import com.couli.app.purchase.PurchaseVisualPorts
import com.couli.app.purchase.pageTexts
import com.couli.app.purchase.settle
import com.couli.app.routing.AppRouting
import com.couli.app.search.AppSearch
import com.couli.app.search.BuyRulesApi
import com.couli.app.search.BuyRulesHost
import com.couli.app.trade.AppProductImages
import com.couli.app.trade.AppTrade
import com.couli.app.update.AppUpdate
import com.couli.app.update.StoreAccess
import com.couli.core.clientcore.AmountMaskStore
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PageApi
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UnregisteredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.AndroidPermissionRequester
import com.couli.core.privacy.AndroidPermissionSystem
import com.couli.core.privacy.PermissionPrompts
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.RetryScheduler
import com.couli.core.push.NoPushTokenSource
import com.couli.core.router.PrivacyState
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateCheck
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateCheckOutcome
import com.couli.core.update.UpdateGate
import com.couli.feature.home.HomeTags
import com.couli.feature.login.PendingInviteCode
import com.couli.feature.me.MeTags
import com.couli.feature.orders.OrderTags
import com.couli.feature.product.ProductTags
import com.couli.feature.trade.TradeOperations
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 从外壳的底栏和首页点进去，一路走到结果：首页由 [AppModule.appHome] 装配，导航、详情页、购买执行器、订单列表都是真的，只替换网络与系统端口。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class TabWiringTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val goods = KEYS.map { BuyRulesHost.item(it) }
    private val buy = BuyRulesApi().also { it.items = goods }
    private val ports = PurchaseVisualPorts()
    private val orderCalls = mutableListOf<ApiCall>()
    private val meCalls = mutableListOf<ApiCall>()

    /** 详情、购买、订单的接口；首页的走 [client]。 */
    private val api =
        object : PageApi by buy {
            override suspend fun send(call: ApiCall): ApiResult =
                when (call.operationId) {
                    GET_ME -> {
                        meCalls += call
                        BuyRulesApi.ok(MeVisualFixtures.profile().toString())
                    }

                    LIST_ORDERS -> {
                        orderCalls += call
                        BuyRulesApi.ok("""{"items":[${(0 until ORDERS).joinToString(",", transform = ::order)}],"next_cursor":null}""")
                    }

                    else -> {
                        buy.send(call)
                    }
                }
        }
    private val tokens = MemorySessionTokens("access-one", "refresh-one", "full", "user-one")
    private val privacy =
        AppPrivacy(
            PrivacyGate(HomeVisualPrivacyStore("consented"), System::currentTimeMillis, bundledPolicyVersion = "3").apply {
                retryScheduler = RetryScheduler { _, _ -> }
            },
            environmentSettled = { true },
        ).also { it.coldStart() }
    private val routing =
        AppRouting(
            context,
            EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
            initialPrivacy = PrivacyState.CONSENTED,
            initialUpdate = UpdateCheck.OK,
        )
    private val store = ConfigStore({ null }, {}, { _, _ -> }, { 0L }, CONFIG)
    private val client =
        ApiClient(
            identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
            baseUrl = { "https://api.example.test/" },
            context = { NetworkContext(PrivacyRaw.FULL, true, true, UpdateRaw.SUPPORTED) },
            device = Device,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            http = OkHttpClient.Builder().addInterceptor { homeAnswer(it.request()) }.build(),
            sleeper = {},
        )
    private lateinit var trade: AppTrade
    private lateinit var home: AppHome
    private lateinit var orders: AppOrders
    private lateinit var me: AppMe
    private lateinit var nav: NavHostController

    @After fun close() {
        if (::home.isInitialized) rule.runOnUiThread { home.onConsentWithdrawing() }
        work.cancel()
    }

    // ---------------------------------------------------------------- 首页 → 详情 → 首页

    /** 在详情页点购买才知道下架（30141）：回到首页它不再出现，别的商品照常。 */
    @Test fun aProductFoundOffShelfInItsDetailLeavesTheHomePage() {
        launch()
        openDetailFromHome("jd:2")
        buy.open = { BuyRulesApi.fail(OFF_SHELF) }
        buyInDetail()
        rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).assertExists()
        backToHome()
        assertFalse("${rule.pageTexts()}", shows("jd:2"))
        assertTrue("别的商品还在：${rule.pageTexts()}", shows("jd:1") && shows("jd:3"))
    }

    /** 点购买时返利算出来是 0（BR-PRICE-13）：照常外跳，不记成买不了，回到首页它还在。 */
    @Test fun aProductWhoseRebateComesOutAsZeroStaysOnTheHomePage() {
        launch()
        openDetailFromHome("jd:2")
        buy.open = { BuyRulesApi.jump("scheme", "fixture-shop://item", rebate = 0) }
        buyInDetail()
        assertEquals("照常外跳", listOf("scheme:fixture-shop://item"), ports.jumps)
        assertNull("没有记下", rule.runOnIdle { trade.unbuyable.code("jd", "jd:2") })
        backToHome()
        assertTrue("${rule.pageTexts()}", KEYS.all(::shows))
    }

    // ---------------------------------------------------------------- 订单 Tab 再点一次

    @Test fun tappingOrdersAgainOnTheTabBarScrollsTheListToTheTop() {
        launch()
        rule.onNodeWithText(ShellDraftTexts.TAB_ORDERS).performClick()
        until("订单列表出来") { exists(OrderTags.CARD_PREFIX + "ord-0") }
        val loaded = orderCalls.size
        rule.onNodeWithTag(OrderTags.LIST).performScrollToIndex(ORDERS - 1)
        rule.waitForIdle()
        assertTrue("前提：已经滚下去", offset(OrderTags.LIST) > 0f && !exists(OrderTags.CARD_PREFIX + "ord-0"))
        // 列表页的页签里也有「订单」两个字，底栏的是整段相等的那一个
        rule.onNodeWithText(ShellDraftTexts.TAB_ORDERS).performClick()
        rule.settle(SHORT)
        assertEquals("回到顶部", 0f, offset(OrderTags.LIST), 0f)
        assertTrue(exists(OrderTags.CARD_PREFIX + "ord-0"))
        assertEquals("只滚动，不重新请求", loaded, orderCalls.size)
    }

    // ---------------------------------------------------------------- 「我的」Tab 再点一次

    @Test
    @Config(qualifiers = "w390dp-h500dp-xhdpi")
    fun tappingMeAgainOnTheTabBarScrollsThePageToTheTop() {
        launch()
        meTab().performClick()
        until("「我的」出来") { exists(MeTags.ME_BALANCE) }
        val loaded = meCalls.size
        rule.onNodeWithTag(MeTags.ME_SCROLL).performTouchInput { swipeUp() }
        rule.settle(SHORT)
        assertTrue("前提：已经滚下去", offset(MeTags.ME_SCROLL) > 0f)
        meTab().performClick()
        rule.settle(SHORT)
        assertEquals("回到顶部", 0f, offset(MeTags.ME_SCROLL), 0f)
        assertEquals("只滚动，不重新请求", loaded, meCalls.size)
    }

    /** 底栏上的那一个（页面标题也是「我的」，不能点）。 */
    private fun meTab() = rule.onNode(hasText(ShellDraftTexts.TAB_ME) and hasClickAction())

    // ---------------------------------------------------------------- 操作

    private fun offset(tag: String): Float =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
            .value()

    private fun openDetailFromHome(key: String) {
        until("首页商品出来") { shows(key) }
        rule.onNodeWithTag(HomeTags.tap("grid", KEYS.indexOf(key) + 1)).performClick()
        until("进了详情") { exists(ProductTags.BUY) }
    }

    private fun buyInDetail() {
        rule.onNodeWithTag(ProductTags.BUY).performClick()
        rule.settle()
        assertEquals("前提：发了 open", 1, buy.count(TradeOperations.OPEN_LINK))
    }

    private fun backToHome() {
        rule.runOnUiThread { nav.popBackStack() }
        until("回到首页") { shows("jd:1") && !exists(ProductTags.PAGE) }
        rule.settle(SHORT)
    }

    private fun shows(key: String) = rule.pageTexts().any { "商品 $key" in it }

    private fun exists(tag: String) = rule.onAllNodes(hasTestTag(tag), true).fetchSemanticsNodes().isNotEmpty()

    /** 首页的接口经真实网络层的 IO 线程回来：边等边推进主线程。 */
    private fun until(
        what: String,
        ready: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + WAIT_NANOS
        while (!ready() && System.nanoTime() < deadline) {
            rule.settle(STEP)
            Thread.sleep(POLL)
        }
        assertTrue("$what：${rule.pageTexts()}", ready())
    }

    // ---------------------------------------------------------------- 装配

    private fun launch() {
        rule.runOnUiThread {
            routing.updateSession(SessionState.PHONE_BOUND, resumePending = false)
            connect()
        }
        val search =
            AppSearch(
                client,
                store,
                routing,
                { PrivacyState.CONSENTED },
                api = api,
                trade = trade,
                orders = orders,
                loginEpoch = { tokens.loginEpoch },
            )
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides null) {
                CouliTheme {
                    nav = rememberNavController()
                    AppShell(
                        routing = routing,
                        privacy = privacy,
                        homeContent = { HomeRoute(home) },
                        navController = nav,
                        search = search,
                        orders = orders,
                        me = me,
                        home = home,
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private fun connect() {
        trade =
            AppTrade(
                api = api,
                store = store,
                routing = routing,
                tracker = Provider { tracker() },
                baichuan = ports,
                webCode = ports,
                ports = ports,
                sessionAccount = { client.activeUserId() },
                sessionIdentity = client::sessionIdentity,
            )
        orders =
            AppOrders(
                api = api,
                store = store,
                routing = routing,
                sessionEpoch = { tokens.loginEpoch },
                account = { client.activeUserId() },
                writer = { true },
                permissions = null,
                notificationsEnabled = { true },
                forceUpdate = {},
                cache = null,
                mask = null,
                identity = client::sessionIdentity,
            )
        val images = AppProductImages(OkHttpClient())
        me = appMe(images)
        val permissionPrefs = context.getSharedPreferences("couli_permission", Context.MODE_PRIVATE)
        home =
            AppModule.appHome(
                context,
                client,
                tokens,
                routing,
                privacy,
                AppConfig(store) { true },
                Provider { tracker() },
                update(),
                images,
                trade,
                clipboard(),
                me,
                AndroidPermissionRequester(AndroidPermissionSystem(context, permissionPrefs), PermissionPrompts(), permissionPrefs),
                ConsentRenewalCoordinator(
                    api = { api },
                    identity = client::sessionIdentity,
                    consented = { true },
                    onAccepted = { _, _ -> },
                    scope = work,
                    onDeclined = {},
                ),
            )
    }

    private fun appMe(images: AppProductImages): AppMe =
        AppMe(
            client = client,
            tokens = tokens,
            routing = routing,
            privacy = privacy,
            store = null,
            login = { null },
            updateCheck = { UpdateCheck.OK },
            serverForced = {},
            writer = { false },
            local = null,
            mask = AmountMaskStore(context),
            system = AndroidMeSystem(context, permissions = null, device = UnregisteredDevice, images = images),
            pushSource = NoPushTokenSource(),
            nickname = null,
            notify = null,
            api = api,
        )

    private fun clipboard(): AppClipboard =
        AppClipboard(
            system = HomeVisualClipboard(),
            api = api,
            routing = routing,
            privacy = { privacy.conclusion },
            promptShowing = { false },
            configData = { store.snapshots.value.data },
            prefs = ClipboardPreferences(context, SampleCipher),
            pendingInvite = PendingInviteCode(),
            importPreferences = regressionImportPreferences(context, System::currentTimeMillis, enabled = false),
            workScope = work,
        )

    private fun update(): AppUpdate {
        val updates = MemoryUpdateStore()
        return AppUpdate(
            UpdateGate(updates, System::currentTimeMillis, "1.0.0", "android", "official", null),
            updates,
            { UpdateCheckOutcome.Failure },
            object : StoreAccess {
                override val installSource: String? = null

                override fun canOpen(storeKey: String) = false

                override fun open(storeKey: String) = false
            },
            work,
            { false },
        )
    }

    private fun tracker() =
        TrackerQueue(
            readFile = { null },
            writeFile = {},
            sink = { _: List<String> -> false },
            privacy = PrivacyStateRaw.CONSENTED,
            userId = { null },
            deviceId = "fixture-device",
            platform = ClientPlatformRaw.ANDROID,
            appVersion = "1.0.0",
            sessionId = "fixture-session",
            clock = { 0L },
            canUpload = { false },
        )

    private fun homeAnswer(request: okhttp3.Request): Response {
        val data =
            when {
                request.url.encodedPath.endsWith("/items") -> """{"items":$goods,"next_cursor":null}"""
                request.url.encodedPath == "/v1/pages/home" -> HOME_PAGE
                else -> "{}"
            }
        return Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("""{"code":0,"msg":"ok","data":$data,"trace_id":"trace-000001"}""".toResponseBody("application/json".toMediaType()))
            .build()
    }

    private object Device : DeviceCredentials {
        override val deviceId = "fixture-device"
        override val installSecret = "fixture-install"
    }

    private companion object {
        val KEYS = listOf("jd:1", "jd:2", "jd:3")
        const val OFF_SHELF = 30141
        const val LIST_ORDERS = "listOrders"
        const val GET_ME = "getMe"
        const val ORDERS = 15
        const val SHORT = 600L
        const val STEP = 50L
        const val POLL = 5L
        const val WAIT_NANOS = 10_000_000_000L
        const val CONFIG =
            """{"features":{"flags":{},"search_status":{"jd":"on"},"platform_status":{"jd":"on"}}}"""
        const val HOME_PAGE =
            """{"page_key":"home","version":31,"sections":[{"id":"grid","type":"product_grid","version":1,"props":{"columns":2},""" +
                """"data_source":{"kind":"product_pool"}}]}"""

        fun order(index: Int) =
            """{"order_id":"ord-$index","platform":"jd","title":"样例商品 $index","image_url":null,"pay_amount_fen":4560,"quantity":1,""" +
                """"order_no":"37412345678901$index","display_status":"PAID","reason":null,"est_rebate_fen":234,""" +
                """"paid_at":"2026-10-08T09:05:00+08:00","is_other_product":false}"""
    }
}
