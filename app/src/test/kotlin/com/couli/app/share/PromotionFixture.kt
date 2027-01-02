package com.couli.app.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.Density
import com.couli.app.clipboard.Clipboard0724Fixture
import com.couli.app.home.HomeVisualApi
import com.couli.app.me.MeVisualEnv
import com.couli.app.me.MeVisualFixtures
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.PageApi
import com.couli.core.orders.OrderJson
import com.couli.core.router.PrivacyState
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateCheck
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeEnv
import com.couli.feature.me.MeGates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** 分享赚、邀请码这几页共用的测试宿主：会员资料、可用路由、剪贴板和接口替身都在本机，不发真实请求。 */
internal class PromotionFixture(
    private val rule: ComposeContentTestRule,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val env = MeVisualEnv()

    /** 远程配置（帮助中心的文章等）；缺省没有。 */
    var config: JsonObject? = null
    private val configured =
        object : MeEnv by env {
            override fun configData(): JsonObject? = config
        }
    val api = HomeVisualApi()

    /** 不为 null 时，已发出的请求等它放行才拿到回包（回包内容在发出时就定了）。 */
    var hold: CompletableDeferred<Unit>? = null
    private val held =
        object : PageApi by api {
            override suspend fun send(call: ApiCall): ApiResult {
                val gate = hold
                val result = api.send(call)
                gate?.await()
                return result
            }
        }
    var now = MeVisualFixtures.now
    val deps = MeDeps(held, configured, MeGates(scope, clock = { now }), clock = { now }, service = scope)
    lateinit var access: PromotionAccess
    private var board: Clipboard0724Fixture? = null
    val clipboard get() = checkNotNull(board)
    val share by lazy { AppShare(api, clipboard.routing, { env.identity().account }, { null }, { true }) }

    fun profile(vararg changes: Pair<String, JsonElement>) =
        JsonObject(
            MeVisualFixtures.profile() +
                json(
                    """{"phone_bound":true,"inviter_bound":false,
                    "invite_backfill":{"eligible":true,"deadline_at":"2040-01-04T20:00:00+08:00"}}""",
                ) + changes,
        )

    /** 停在 [route] 页、资料已取到。 */
    fun start(
        route: String,
        data: JsonObject = profile(),
    ) {
        env.routes += setOf(HUB, BACKFILL, "InviteShare", "Earnings", "ProductShare", "OrderList")
        env.earnings = true
        api.reply = { MeVisualFixtures.ok(data) }
        rule.runOnUiThread {
            access = PromotionAccess(deps, env.identity())
            access.refresh()
            board =
                Clipboard0724Fixture(TestScope(), enabled = false).apply {
                    foreground()
                    routing.availabilityOverrides = { env.routes }
                    routing.privacy.value = PrivacyState.CONSENTED
                    routing.update.value = UpdateCheck.OK
                    routing.session.value = SessionState.PHONE_BOUND
                    clipboard.purchaseStatus = { "on" }
                    clipboard.onBackStack(route, "entry", setOf("entry"))
                }
        }
    }

    fun show(
        dark: Boolean = false,
        fontScale: Float = 1f,
        content: @Composable () -> Unit,
    ) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                CouliTheme(darkTheme = dark) { Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) { content() } }
            }
        }
        rule.waitForIdle()
    }

    fun sent(operation: String) = api.calls.filter { it.operationId == operation }

    override fun close() {
        board?.close()
        if (::access.isInitialized) access.close()
        scope.cancel()
    }

    companion object {
        fun json(text: String) = Clipboard0724Fixture.json(text)

        /** 一件单值返利的京东商品。 */
        fun card(
            key: String = "jd:7",
            title: String = "复古蓝牙音箱",
            basis: String = "normal",
        ) = """{"platform":"jd","product_key":"$key","title":"$title","price_fen":8900,"final_price_fen":7900,"coupon_fen":1000,
            "rebate_basis":"$basis","rebate_min_fen":234,"rebate_max_fen":234,"availability":"ok",
            "disclaimer_keys":["price_basis","rebate_estimate"],"cta":{"text_key":"btn.buy.rebate"}}"""

        fun favorite(
            key: String = "jd:7",
            title: String = "复古蓝牙音箱",
            basis: String = "normal",
            invalid: Boolean = false,
        ) = """{"invalid":$invalid,"platform":"jd","product_key":"$key","product_card":${card(key, title, basis)}}"""

        /** 一条自购订单（订单列表接口的行）。 */
        fun orderRow(
            id: String = "order-1",
            status: String = "PAID",
            est: Long? = 123,
            platform: String = "taobao",
            number: String = "3741234567890121201",
        ) = """{"order_id":"$id","platform":"$platform","title":"纯牛奶 250ml×12 盒","image_url":null,"pay_amount_fen":4560,"quantity":1,
            "display_status":"$status","reason":null,"est_rebate_fen":$est,"paid_at":"2026-10-12T09:05:00+08:00",
            "is_other_product":false,"order_no":"$number"}"""

        fun orders(vararg rows: String) = json("""{"items":[${rows.joinToString(",")}],"next_cursor":null}""")

        fun order(row: String = orderRow()) = checkNotNull(OrderJson.listData(orders(row))).items.single()

        fun favorites(vararg rows: String) = json("""{"items":[${rows.joinToString(",")}],"next_cursor":null}""")
    }
}
