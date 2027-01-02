package com.couli.app.login

import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.AppRouting
import com.couli.app.trade.AppTrade
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.core.tradejump.UnavailableBaichuan
import com.couli.feature.trade.JumpPorts
import com.couli.feature.trade.OpenPurchaseController
import com.couli.feature.trade.PurchaseDialog
import com.couli.feature.trade.PurchaseEnv
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.UnavailableWebCodeAuthorizer
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** 来源页上的一次购买：真实 AppTrade 与购买执行器，只有接口和外跳是替身。主线程使用。 */
internal class PostLoginPurchase(
    routing: AppRouting,
    account: () -> String?,
) {
    private val opens = mutableListOf<CompletableDeferred<ApiResult>>()

    /** 下单须知读没读过的回包。 */
    private val tips = CompletableDeferred<ApiResult>()
    private val api =
        object : PageApi {
            override suspend fun send(call: ApiCall): ApiResult =
                when (call.operationId) {
                    TradeOperations.OPEN_LINK -> CompletableDeferred<ApiResult>().also { opens += it }.await()
                    TradeOperations.GET_TIPS -> tips.await()
                    else -> MeVisualFixtures.offline()
                }

            override fun cancelOwned(owner: CallOwnership) = Unit

            override fun epochs(): CallEpochs = CallEpochs(0, 0)
        }
    val trade =
        AppTrade(
            api = api,
            store = null,
            routing = routing,
            tracker = Provider { error("这里不外跳") },
            baichuan = UnavailableBaichuan(),
            webCode = UnavailableWebCodeAuthorizer,
            ports = NoJumps,
            browserNoticeMillis = NOTICE_STAYS,
            sessionAccount = account,
        )
    private val page by lazy { trade.purchaseController(purchasePage(trade), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) }
    val dialog: PurchaseDialog? get() = page.state.value.dialog
    val phase: String get() = page.state.value.phase
    val browserNotice: Boolean get() = page.state.value.browserNotice

    /** 点【购买】：请求发出去，还没有回包。 */
    fun buy() = page.buy(CARD, null)

    /** 回包：到手价变了，要用户先确认。 */
    fun priceChanged() = opened(changed = true, newFen = 4990)

    /** 回包：价格没变，可以买；接着查下单须知读没读过。 */
    fun unchanged() = opened(changed = false, newFen = 4678)

    /** 下单须知早就读过：不再问，直接去平台（这里走系统浏览器，先停在「将通过浏览器打开」）。 */
    fun tipAlreadyRead() = tips.complete(MeVisualFixtures.ok(json("""{"jump_tip":{"taobao":"2026-10-01T00:00:00+08:00"}}""")))

    /** 下单须知还没读过：要先给用户看。 */
    fun tipNotRead() = tips.complete(MeVisualFixtures.ok(json("""{"jump_tip":{}}""")))

    private fun opened(
        changed: Boolean,
        newFen: Long,
    ) = opens.last().complete(
        MeVisualFixtures.ok(
            json(
                """{"attempt_id":"attempt-1","jump":{"primary":{"type":"h5","value":"https://shop.example.test/item"},"fallbacks":[],
                    "expire_at":"2099-01-01T00:00:00+08:00"},"price_changed":$changed,"old_final_price_fen":4678,"new_final_price_fen":$newFen,
                    "new_link_id":null,"requote_failed":false,"new_rebate_min_fen":123,"new_rebate_max_fen":234,"no_rebate_cause":null,
                    "availability":"ok","quoted_at":"2026-10-02T09:30:05+08:00"}""",
            ),
        ),
    )

    /** 回包：先要平台授权。 */
    fun needsAuth() =
        opens.last().complete(
            ApiResult.Failure(
                UNAUTHORIZED,
                "",
                json("""{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["web_code"]}"""),
                "trace-1",
                ErrorEffect(UNAUTHORIZED, ErrorEffectKind.PAGE_ACTION, ReplayMode.NONE, registerPending = false, disableMillis = null),
                null,
            ),
        )

    /** 「将通过浏览器打开」点【取消】。 */
    fun cancelBrowser() = page.cancelBrowser()

    /** 关掉眼前的弹层。 */
    fun dismiss() = page.dismissDialog()

    private object NoJumps : JumpPorts {
        override fun installed(platform: String): String = OpenPurchaseController.INSTALLED_UNKNOWN

        override fun launchApp(
            type: String,
            value: String,
        ): Boolean = false

        override fun openBrowser(url: String): Boolean = false

        override fun copy(text: String): Boolean = false
    }

    companion object {
        private const val UNAUTHORIZED = 30101

        /** 「将通过浏览器打开」一直停着，用例自己点【取消】。 */
        private const val NOTICE_STAYS = 600_000L

        private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

        /** 一件能买的商品。 */
        val CARD =
            json(
                """{"card_id":"c1","product_key":"tb:c1","item_ref":"v1.r","platform":"taobao","title":"milk","price_fen":5678,
                "coupon_fen":1000,"final_price_fen":4678,"rebate_min_fen":123,"rebate_max_fen":234,"rebate_basis":"normal",
                "link_id":"link-1","cta":{"text_key":"btn.buy.coupon"},"availability":"ok"}""",
            )
    }
}

/** 发起购买的那一页：平台都能买，其余页面能力用不到。 */
internal fun purchasePage(trade: AppTrade): PurchaseEnv =
    object : PurchaseEnv {
        override fun loggedIn(): Boolean = trade.loggedIn()

        override fun account(): String? = trade.account()

        override fun platformStatus(platform: String): String = "on"

        override fun updateCard(
            target: JsonObject,
            transform: (JsonObject) -> JsonObject,
        ) = Unit

        override fun open(
            route: String,
            params: JsonObject,
        ) = trade.open(route, params)

        override fun refetchCard(
            target: JsonObject,
            merge: (JsonObject, JsonObject) -> JsonObject,
        ) = Unit
    }
