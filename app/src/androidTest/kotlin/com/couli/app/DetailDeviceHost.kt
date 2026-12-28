package com.couli.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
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
import com.couli.core.network.percentEncode
import com.couli.core.router.GuardDecision
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteNavigator
import com.couli.core.router.RouteRequest
import com.couli.core.router.SessionState
import com.couli.feature.product.ProductPageConfig
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal class DetailDeviceHost(
    initial: PrivacyState,
) : PageApi,
    RouteNavigator {
    private val context =
        object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getApplicationContext(): Context = this

            override fun getSharedPreferences(
                name: String,
                mode: Int,
            ): SharedPreferences = baseContext.getSharedPreferences("detail_test_$name", mode)
        }
    val routing =
        AppRouting(
            context,
            EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
            initialPrivacy = initial,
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
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend(), System::currentTimeMillis),
            clock = System::currentTimeMillis,
            sleeper = {},
        )
    private val store =
        ConfigStore(
            { null },
            {},
            { _, _ -> },
            { 0L },
            """{"features":{"flags":{},"platform_status":{"taobao":"on","jd":"on","pdd":"on"}}}""",
        )
    private val search = AppSearch(client, store, routing, { routing.privacy.value }, api = this, loginEpoch = { tokens.loginEpoch })
    private val local = DebugFakeShare(File(context.cacheDir, "test_unused_state"), File(context.cacheDir, "test_unused_log"))
    val routes = mutableListOf<String>()
    val calls = mutableListOf<String>()
    val writes get() = calls.filter { it == "addFavorite" || it == "removeFavorite" }

    init {
        routing.router.discardPendingAction()
        routing.attach(this)
    }

    fun config(key: String): ProductPageConfig {
        val platform = if (key.startsWith("tb:")) "taobao" else key.substringBefore(':')
        val args = """{"platform":"$platform","product_key":"$key"}"""
        val page = RouteDestination("ProductDetail", args, routing.privacy.value == PrivacyState.BASIC_MODE)
        return checkNotNull(search.productConfig(page, "test-entry") {})
    }

    fun login() {
        tokens.save("local-access", "local-refresh", "full", "fixture")
        routing.updateSession(SessionState.PHONE_BOUND, resumePending = true)
        routing.router.onPrerequisiteCompleted()
    }

    fun has(
        platform: String,
        key: String,
    ) = local.favorites.contains(platform, key)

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
        routes += route
    }

    override fun requestConsent(request: RouteRequest) {
        routes += "consent"
    }

    override fun blocked(
        request: RouteRequest,
        decision: GuardDecision,
    ) = error("Unexpected guard $decision")

    override fun showUpgradePrompt(request: RouteRequest) = error("Unexpected upgrade")

    override fun epochs() = CallEpochs(0L, 0L)

    override fun cancelOwned(owner: CallOwnership) = Unit

    override suspend fun send(call: ApiCall): ApiResult {
        calls += call.operationId
        val key = percentEncode(call.pathParams.getValue("product_key"))
        val loggedIn = routing.session.value == SessionState.PHONE_BOUND
        val response =
            when (call.operationId) {
                "getProduct" -> {
                    DebugFakeSearch.answer("/v1/products/$key", call.query, favorites = local.favorites.takeIf { loggedIn }) { false }
                }

                "getProductPriceTrend" -> {
                    DebugFakeSearch.answer("/v1/products/$key/price-trend", call.query) { false }
                }

                "addFavorite", "removeFavorite" -> {
                    local.answer(
                        if (call.operationId == "addFavorite") "PUT" else "DELETE",
                        "/v1/me/favorites/" + call.pathParams.getValue("platform") + "/$key",
                        JsonObject(emptyMap()),
                        mapOf("Idempotency-Key" to checkNotNull(call.idempotencyKey)),
                        loggedIn,
                    ) { false }
                }

                else -> {
                    error("Unexpected request " + call.operationId)
                }
            }
        val (code, body) = checkNotNull(response)
        check(code == 0)
        return ApiResult.Success(Json.parseToJsonElement(body), "test-trace", null)
    }
}
