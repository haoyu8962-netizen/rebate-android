package com.couli.app.search

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import com.couli.app.orders.AppOrders
import com.couli.app.purchase.PurchaseVisualPorts
import com.couli.app.purchase.eventually
import com.couli.app.purchase.pageTexts
import com.couli.app.purchase.settle
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.trade.AppTrade
import com.couli.app.trade.TaggedWebCodeAttempts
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
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ClientIdentity
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PageApi
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.ReplayMode
import com.couli.core.network.SessionIdentity
import com.couli.core.network.UnregisteredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.router.GuardDecision
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteNavigator
import com.couli.core.router.RouteRequest
import com.couli.core.router.SessionState
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.feature.product.ProductTags
import com.couli.feature.search.SearchTags
import com.couli.feature.trade.PurchasePendingOwner
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.WebCodeCallback
import com.couli.feature.trade.WebCodeOrphanGate
import com.couli.feature.trade.WebCodeOrphanStartup
import com.couli.feature.trade.webCodeAccountTag
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 搜索与详情两页连同真实的导航、购买执行器、待跟单卡；只替换网络、系统端口与会话读取。 */
internal class BuyRulesHost(
    private val rule: ComposeContentTestRule,
    privacy: PrivacyState = PrivacyState.CONSENTED,
) : AutoCloseable {
    val api = BuyRulesApi()
    val ports = PurchaseVisualPorts()
    val opened = mutableListOf<Pair<String, JsonObject>>()

    /** 此刻的会员；null 为游客。 */
    var member: String? = "member-a"

    /** 此刻读不读得出是谁登录着。 */
    var identityKnown = true
    private var loginEpoch = 0L
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.CLEANED_AND_RECORDED }.also { it.settleAtStartup() }
    private val routing =
        AppRouting(context, gate).also {
            SharedPreferencesPendingBackend(context).delete()
            it.privacy.value = privacy
            it.session.value = SessionState.PHONE_BOUND
        }
    private val store = ConfigStore({ null }, {}, { _, _ -> }, { 0L }, CONFIG)
    private val client =
        ApiClient(
            identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
            baseUrl = { "https://api.example.test/" },
            context = { NetworkContext(PrivacyRaw.FULL, true, true, UpdateRaw.SUPPORTED) },
            device = UnregisteredDevice,
            tokens = MemorySessionTokens(),
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
            sleeper = {},
        )
    private val sent = mutableListOf<String>()
    private val queue =
        TrackerQueue(
            readFile = { null },
            writeFile = {},
            sink = { sent.addAll(it) },
            privacy = PrivacyStateRaw.CONSENTED,
            userId = { null },
            deviceId = "fixture-device",
            platform = ClientPlatformRaw.ANDROID,
            appVersion = "1.0.0",
            sessionId = "fixture-session",
            clock = { 0L },
            canUpload = { true },
        )
    private val attempts = TaggedWebCodeAttempts()
    val trade =
        AppTrade(
            api = api,
            store = store,
            routing = routing,
            tracker = Provider { queue },
            baichuan = ports,
            webCode = ports,
            ports = ports,
            sessionAccount = { member },
            sessionIdentity = ::identity,
            webCodeAttempts = attempts,
            webCodeGate = WebCodeOrphanGate { WebCodeOrphanStartup.READY },
            processStartedAtMillis = PROCESS_START,
        )
    private val orders =
        AppOrders(
            api = api,
            store = store,
            routing = routing,
            sessionEpoch = { loginEpoch },
            account = { member },
            writer = { true },
            permissions = null,
            notificationsEnabled = { true },
            forceUpdate = {},
            cache = null,
            mask = null,
            identity = ::identity,
        )
    private val search =
        AppSearch(
            client,
            store,
            routing,
            { routing.privacy.value },
            api = api,
            trade = trade,
            orders = orders,
            loginEpoch = { loginEpoch },
        )

    private fun identity() =
        if (identityKnown) {
            SessionIdentity(known = true, account = member, loginEpoch = loginEpoch, partition = null)
        } else {
            SessionIdentity.unknown(loginEpoch)
        }

    /** 之前买 [item] 去淘宝授权、App 被系统回收；现在授权回来、绑定成功，等详情页接着买。 */
    fun authorisedAfterRestart(item: JsonObject) {
        val fields = listOf("link_id", "platform", "product_key").associateWith(item::getValue)
        val purchase = JsonObject(json("""{"kind":"auth","client_owner":"page-before#1"}""") + fields)
        rule.runOnUiThread {
            check(trade.pending.register(PurchasePendingOwner.stamp(purchase, identity())))
            val started = trade.pending.peek()?.let(PurchasePendingOwner::purchaseOf)
            attempts.record(AUTH_STATE, PROCESS_START - 1, webCodeAccountTag(checkNotNull(member)), started)
            api.bind = { BuyRulesApi.ok("""{"platform":"taobao","status":"active"}""") }
            trade.onUnclaimedWebCode(WebCodeCallback.Code("fixture-code", AUTH_STATE))
        }
    }

    private val window =
        object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
    private lateinit var nav: NavHostController

    private val navigator =
        object : RouteNavigator {
            override fun open(
                route: String,
                params: JsonObject,
                readonly: Boolean,
            ) {
                opened += route to params
                nav.navigate(RouteDestination(route, params.toString(), readonly))
            }

            override fun showUpgradePrompt(request: RouteRequest) = Unit

            override fun requestConsent(request: RouteRequest) = Unit

            override fun blocked(
                request: RouteRequest,
                decision: GuardDecision,
            ) = Unit
        }

    /** 上报过的外跳，各记在哪一页。 */
    fun jumpPages(): List<String> {
        rule.runOnIdle { queue.flush() }
        return sent.map(::json).filter { it.string("name") == "link_jump" }.map { it.string("page") }
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    /** 补同意。 */
    fun consent() {
        rule.runOnIdle { routing.privacy.value = PrivacyState.CONSENTED }
        rule.settle(SHORT)
    }

    /** 撤回同意，回到基本模式。 */
    fun withdraw() {
        rule.runOnIdle { routing.privacy.value = PrivacyState.BASIC_MODE }
        rule.settle(SHORT)
    }

    /** 隐私政策重新等用户决定。 */
    fun undecide() {
        rule.runOnIdle { routing.privacy.value = PrivacyState.NOT_DECIDED }
        rule.settle(SHORT)
    }

    /** 打开搜索结果页。 */
    fun search(platform: String = "jd") = start(RouteDestination(SEARCH, """{"q":"样例","platform":"$platform"}""", false))

    /** 直接打开一件商品的详情页。 */
    fun detail(item: JsonObject) = start(detailOf(item))

    private fun detailOf(item: JsonObject) =
        RouteDestination(DETAIL, JsonObject(item.filterKeys { it in setOf("platform", "product_key") }).toString(), false)

    @SuppressLint("RestrictedApi")
    private fun start(first: RouteDestination) {
        rule.runOnUiThread { window.registry.currentState = Lifecycle.State.RESUMED }
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides window, LocalProductImageLoader provides null) {
                CouliTheme {
                    nav = rememberNavController()
                    NavHost(
                        nav,
                        startDestination = first,
                        enterTransition = { EnterTransition.None },
                        exitTransition = { ExitTransition.None },
                    ) {
                        composable<RouteDestination> { entry ->
                            val page = entry.toRoute<RouteDestination>()
                            when (page.name) {
                                SEARCH -> SearchRoute(search, page) { nav.popBackStack() }
                                DETAIL -> ProductDetailRoute(search, page) { nav.popBackStack() }
                            }
                        }
                    }
                }
            }
        }
        rule.runOnIdle {
            nav.addOnDestinationChangedListener { controller, _, _ -> search.followBackStack(controller.currentBackStack.value) }
            routing.attach(navigator)
        }
        rule.settle(SHORT)
    }

    /** 再打开一页（与现有页面无关的新入口）。 */
    fun openAnotherSearch() {
        rule.runOnIdle { nav.navigate(RouteDestination(SEARCH, """{"q":"另一个词","platform":"jd"}""", false)) }
        rule.settle(SHORT)
    }

    fun openDetail(item: JsonObject) {
        rule.runOnIdle { nav.navigate(detailOf(item)) }
        rule.settle(SHORT)
    }

    fun back() {
        rule.runOnIdle { nav.popBackStack() }
        rule.settle(SHORT)
    }

    /** 去平台 App 再回来。 */
    fun leaveAndReturn() {
        goToBackground()
        comeBack()
    }

    fun goToBackground() {
        rule.runOnIdle {
            window.registry.currentState = Lifecycle.State.CREATED
            orders.onAppBackground()
        }
        rule.settle(SHORT)
    }

    fun comeBack() {
        rule.runOnIdle { window.registry.currentState = Lifecycle.State.RESUMED }
        rule.settle(SHORT)
    }

    fun signOut() {
        rule.runOnIdle {
            member = null
            loginEpoch += 1
            routing.session.value = SessionState.GUEST
        }
        rule.settle(SHORT)
    }

    /** 直接换成另一个会员（没有经过游客）。 */
    fun switchTo(other: String) {
        rule.runOnIdle {
            member = other
            loginEpoch += 1
        }
        rule.settle(SHORT)
    }

    /** 同一个会员退出又登录。 */
    fun signInAgain() {
        rule.runOnIdle { loginEpoch += 1 }
        rule.settle(SHORT)
    }

    fun topRoute(): String = rule.runOnIdle { checkNotNull(nav.currentBackStackEntry).toRoute<RouteDestination>().name }

    private fun tag(key: String) = SearchTags.CARD_PREFIX + key

    fun hasCard(key: String): Boolean = rule.onAllNodes(hasTestTag(tag(key)), true).fetchSemanticsNodes().isNotEmpty()

    private fun buyIn(key: String) = hasText(BUY_TEXT, substring = true) and hasClickAction() and hasAnyAncestor(hasTestTag(tag(key)))

    fun buyButton(key: String): SemanticsNodeInteraction = rule.onNode(buyIn(key))

    /** 这张卡上有购买按钮。 */
    fun canBuy(key: String): Boolean = rule.onAllNodes(buyIn(key)).fetchSemanticsNodes().isNotEmpty()

    fun buy(key: String) {
        buyButton(key).performClick()
        rule.waitForIdle()
    }

    fun buyInDetail() {
        rule.onNodeWithTag(ProductTags.BUY).performClick()
        rule.waitForIdle()
    }

    fun shows(text: String): Boolean = rule.pageTexts().any { text in it }

    fun waitFor(text: String): Boolean = rule.eventually { shows(text) }

    fun opens(): Int = api.count(TradeOperations.OPEN_LINK)

    override fun close() {
        rule.runOnIdle {
            search.followBackStackIds(setOf("closed"))
            window.registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    companion object {
        const val SEARCH = "Search"
        const val DETAIL = "ProductDetail"
        const val BUY_TEXT = "购买"
        private const val SHORT = 300L
        private const val PROCESS_START = 1_000_000L
        private const val AUTH_STATE = "fixture-state"
        private const val CONFIG =
            """{"features":{"flags":{},"search_status":{"taobao":"on","jd":"on","pdd":"on"},""" +
                """"platform_status":{"taobao":"on","jd":"on","pdd":"on"}}}"""

        fun item(
            key: String,
            title: String = "商品 $key",
            platform: String = "jd",
        ): JsonObject =
            json(
                """{"card_id":"card-$key","product_key":"$key","item_ref":"v1.$key","platform":"$platform","title":"$title",
                "price_fen":5678,"coupon_fen":1000,"final_price_fen":4678,"est_net_price_fen":4555,"rebate_min_fen":123,
                "rebate_max_fen":123,"rebate_basis":"normal","stale":false,"age_sec":0,"quoted_at":"2026-10-22T10:00:00+08:00","link_id":"link-$key","cta":{"text_key":"btn.buy.coupon"},
                "benefit_tags":["有券"],"disclaimer_keys":["price_basis","rebate_estimate"],"availability":"ok"}""",
            )

        fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    }
}

/** 按操作回答的假服务；每次搜索、每次取详情都如常返回全部商品。 */
internal class BuyRulesApi : PageApi {
    var items: List<JsonObject> = emptyList()
    var fallback: List<JsonObject> = emptyList()

    /** open 的回答；要迟到的用 [hold]。 */
    var open: () -> ApiResult = { jump("scheme", "fixture-shop://item") }
    var hold: CompletableDeferred<ApiResult>? = null

    /** 绑定授权的回答。 */
    var bind: () -> ApiResult = { fail(50001) }

    /** 取详情的回答要迟到时用。 */
    var holdProduct: CompletableDeferred<ApiResult>? = null
    private val calls = mutableListOf<ApiCall>()

    fun count(operation: String): Int = calls.count { it.operationId == operation }

    /** 每次 open 打的是哪个 link_id（按顺序）。 */
    fun openedLinks(): List<String?> = calls.filter { it.operationId == TradeOperations.OPEN_LINK }.map { it.pathParams["link_id"] }

    override suspend fun send(call: ApiCall): ApiResult {
        calls += call
        return when (call.operationId) {
            "searchProducts" -> ok("""{"items":$items,"next_cursor":null,"has_more":false,"fallback_items":$fallback}""")
            "getProduct" -> holdProduct?.await() ?: product(call)
            TradeOperations.OPEN_LINK -> hold?.await() ?: open()
            TradeOperations.BIND_UNION -> bind()
            TradeOperations.GET_TIPS -> ok("""{"jump_tip":{"taobao":"$READ","jd":"$READ","pdd":"$READ"},"inviter_before_buy":null}""")
            PENDING_TRACKS -> ok("""{"items":[${listOf("taobao", "jd", "pdd").joinToString(",", transform = ::track)}]}""")
            else -> fail(50001)
        }
    }

    private fun product(call: ApiCall): ApiResult {
        val key = call.pathParams["product_key"]
        val item = (items + fallback).firstOrNull { it["product_key"].toString().trim('"') == key }
        return item?.let { ok(it.toString()) } ?: fail(30143)
    }

    override fun cancelOwned(owner: CallOwnership) = Unit

    override fun epochs() = CallEpochs(0, 0)

    companion object {
        const val PENDING_TRACKS = "listPendingTracks"
        private const val READ = "2026-10-01T00:00:00+08:00"

        fun ok(data: String): ApiResult = ApiResult.Success(BuyRulesHost.json(data), "trace-000001", null)

        fun fail(
            code: Int,
            data: String = "{}",
        ): ApiResult =
            ApiResult.Failure(
                code,
                "",
                BuyRulesHost.json(data),
                "trace-000001",
                ErrorEffect(code, ErrorEffectKind.PAGE_ACTION, ReplayMode.NONE, registerPending = false, disableMillis = null),
                null,
            )

        fun jump(
            type: String,
            value: String,
            rebate: Int = 123,
            availability: String = "ok",
            expireAt: String = "2099-10-22T11:00:00+08:00",
        ): ApiResult =
            ok(
                """{"attempt_id":"attempt-1","jump":{"primary":{"type":"$type","value":"$value"},"fallbacks":[],
                "expire_at":"$expireAt"},"price_changed":false,"old_final_price_fen":4678,"new_final_price_fen":4678,
                "new_link_id":null,"requote_failed":false,"new_rebate_min_fen":$rebate,"new_rebate_max_fen":$rebate,
                "no_rebate_cause":null,"availability":"$availability","quoted_at":"2026-10-02T09:30:05+08:00"}""",
            )

        private fun track(platform: String) =
            """{"link_id":"lnk-$platform","attempt_id":"att-$platform","platform":"$platform",""" +
                """"jumped_at":"2026-10-09T09:00:00+08:00","show_claim_entry":false,"dismissed":false}"""
    }
}
