package com.couli.app.product

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.search.AppSearch
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ClientIdentity
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PageApi
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UnregisteredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.router.GuardDecision
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteNavigator
import com.couli.core.router.RouteRequest
import com.couli.core.router.SessionState
import com.couli.feature.product.ProductPageConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** APP-16 黑盒夹具。走 AppSearch 的详情装配和真实待办存储，仅替换网络、凭据与导航落点。 */
internal class DetailFavoriteTrendFixture(
    initial: PrivacyState,
) : PageApi,
    RouteNavigator {
    val routing =
        AppRouting(
            context = ApplicationProvider.getApplicationContext<Context>(),
            environmentGate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
            initialPrivacy = initial,
            clock = { ProductVisualFixtures.now },
        )
    private val tokens = MemorySessionTokens()
    private val client =
        ApiClient(
            identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
            baseUrl = { "http://127.0.0.1:1/" },
            context = {
                val privacy = if (routing.privacy.value == PrivacyState.CONSENTED) PrivacyRaw.FULL else PrivacyRaw.BASIC
                NetworkContext(privacy, true, true, UpdateRaw.SUPPORTED)
            },
            device = UnregisteredDevice,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { ProductVisualFixtures.now },
            clock = { ProductVisualFixtures.now },
            sleeper = {},
        )
    private val store = ConfigStore({ null }, {}, { _, _ -> }, { 0L }, """{"features":{"flags":{},"platform_status":{"taobao":"on"}}}""")
    private val search = AppSearch(client, store, routing, { routing.privacy.value }, api = this, loginEpoch = { tokens.loginEpoch })
    val navigations = mutableListOf<String>()
    val calls = mutableListOf<ApiCall>()
    val writes get() = calls.filter { it.operationId == "addFavorite" || it.operationId == "removeFavorite" }

    private var saved = false

    fun attach(): ProductPageConfig {
        routing.attach(this)
        val params = """{"platform":"taobao","product_key":"tb:visual-milk","item_ref":"opaque-detail-only"}"""
        val detail = RouteDestination("ProductDetail", params, routing.privacy.value == PrivacyState.BASIC_MODE)
        return checkNotNull(search.productConfig(detail, "detail-entry") {})
    }

    fun finishLogin() {
        tokens.save("local-access", "local-refresh", "full", "member-A")
        routing.updateSession(SessionState.PHONE_BOUND, resumePending = true)
        routing.router.onPrerequisiteCompleted()
    }

    fun close() {
        search.followBackStackIds(setOf("home"))
        routing.detach(this)
        routing.router.discardPendingAction()
    }

    override fun open(
        route: String,
        params: JsonObject,
        readonly: Boolean,
    ) {
        navigations += route
    }

    override fun requestConsent(request: RouteRequest) {
        navigations += "consent"
    }

    override fun showUpgradePrompt(request: RouteRequest) {
        error("不应进入升级提示：${request.route}")
    }

    override fun blocked(
        request: RouteRequest,
        decision: GuardDecision,
    ) {
        navigations += "blocked:${decision.kind}"
    }

    override fun epochs(): CallEpochs = CallEpochs(0, 0)

    override fun cancelOwned(owner: CallOwnership) = Unit

    override suspend fun send(call: ApiCall): ApiResult {
        calls += call
        val body =
            when (call.operationId) {
                "getProduct" -> {
                    JsonObject(ProductVisualFixtures.card() + ("favorited" to JsonPrimitive(saved)))
                }

                "addFavorite" -> {
                    saved = true
                    val record = """{"platform":"taobao","product_key":"tb:visual-milk","favorited_at":"2026-10-22T09:10:00+08:00"}"""
                    Json.parseToJsonElement(record).jsonObject
                }

                "removeFavorite" -> {
                    saved = false
                    JsonObject(emptyMap())
                }

                "getProductPriceTrend" -> {
                    Json.parseToJsonElement(TREND).jsonObject
                }

                else -> {
                    error("未预期的请求：${call.operationId}")
                }
            }
        return ApiResult.Success(body, ProductVisualApi.TRACE, null)
    }

    private companion object {
        // 故意令服务端给的统计值不同于客户端从点列推算出的众数，捕获重算。尾点也与当前详情价不同。
        const val TREND =
            """{"status":"ok","window_days":30,"source_key":"price_trend.source","start_date":"2026-10-02",
                "mode_price_fen":4512,"points":[
                    {"date":"2026-10-02","final_price_fen":4389},
                    {"date":"2026-10-05","final_price_fen":4512},
                    {"date":"2026-10-09","final_price_fen":4389},
                    {"date":"2026-10-20","final_price_fen":5134}
                ]}"""
    }
}
