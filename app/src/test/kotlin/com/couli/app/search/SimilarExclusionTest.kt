package com.couli.app.search

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.ProductVisualApi
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.trade.AndroidJumpPorts
import com.couli.app.trade.AppTrade
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.designsystem.CouliTheme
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
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.core.tradejump.UnavailableBaichuan
import com.couli.feature.product.ProductDetailScreen
import com.couli.feature.search.SearchPhase
import com.couli.feature.search.SearchSnapshot
import com.couli.feature.search.SearchViewModel
import com.couli.feature.trade.PurchaseDialog
import com.couli.feature.trade.UnavailableWebCodeAuthorizer
import com.couli.generated.Sort
import javax.inject.Provider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 搜相似的结果里去掉原商品（BR-PRICE-08 细则「搜相似商品」「无返利原因」，规格 app-product-detail §3、app-search）：真实 AppSearch、Router、
 * 购买执行器与 SearchViewModel；直达下架用例从真实详情页点击，网络用替身。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SimilarExclusionTest {
    @get:Rule val rule = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val opened = mutableListOf<Pair<String, JsonObject>>()
    private val api = Pages()

    @Before fun noPendingFromEarlierTests() {
        SharedPreferencesPendingBackend(context).delete()
    }

    /** 每个词两页：第一页是原商品与别的商品，第二页还会再给一次原商品。 */
    private class Pages : PageApi {
        val detail = ProductVisualApi()
        var first = listOf(ORIGIN, "tb:2")
        var second = listOf(ORIGIN, "tb:3")

        override suspend fun send(call: ApiCall): ApiResult =
            when (call.operationId) {
                "getProduct" -> detail.send(call)
                "openLink" -> ApiResult.Success(json(PRICE_COMPARE_REPLY), "trace-000001", null)
                "searchProducts" -> page(call)
                else -> error("没有准备的请求：${call.operationId}")
            }

        private fun page(call: ApiCall): ApiResult {
            val more = "cursor=" in call.query.orEmpty()
            val items = (if (more) second else first).joinToString(",") { """{"product_key":"$it","platform":"taobao","title":"$it"}""" }
            val tail = if (more) """"next_cursor":null,"has_more":false""" else """"next_cursor":"c2","has_more":true"""
            return ApiResult.Success(json("""{"items":[$items],$tail,"fallback_items":[]}"""), "trace-000001", null)
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }

    private fun search(): AppSearch {
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.CLEANED_AND_RECORDED }.also { it.settleAtStartup() }
        val routing = AppRouting(context, gate)
        routing.attach(
            object : RouteNavigator {
                override fun open(
                    route: String,
                    params: JsonObject,
                    readonly: Boolean,
                ) {
                    opened += route to params
                }

                override fun showUpgradePrompt(request: RouteRequest) = Unit

                override fun requestConsent(request: RouteRequest) = Unit

                override fun blocked(
                    request: RouteRequest,
                    decision: GuardDecision,
                ) = Unit
            },
        )
        val store = ConfigStore({ null }, {}, { _, _ -> }, { 0L }, CONFIG)
        val client =
            ApiClient(
                identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
                baseUrl = { "https://api.example.test/" },
                context = { NetworkContext(PrivacyRaw.FULL, true, true, UpdateRaw.SUPPORTED) },
                device = UnregisteredDevice,
                tokens = MemorySessionTokens(),
                pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
                sleeper = {},
            )
        val trade =
            AppTrade(
                api = api,
                store = store,
                routing = routing,
                tracker = Provider { error("not used") },
                baichuan = UnavailableBaichuan(),
                webCode = UnavailableWebCodeAuthorizer,
                ports = AndroidJumpPorts(context),
            )
        return AppSearch(client, store, routing, { PrivacyState.CONSENTED }, api = api, trade = trade)
    }

    private fun card(extra: String) = json("""{"product_key":"$ORIGIN","platform":"taobao","title":"$TITLE","availability":"ok",$extra}""")

    private fun AppSearch.page(
        entry: String,
        params: JsonObject,
        saved: SavedStateHandle = SavedStateHandle(),
    ) = SearchViewModel(searchConfig(RouteDestination("Search", params.toString(), false), entry) {}, saved)

    /** 在这件商品的详情页点搜相似，照 Router 收到的参数打开搜索页。 */
    private fun AppSearch.similarFromDetail(card: JsonObject): SearchViewModel {
        val route = RouteDestination("ProductDetail", """{"platform":"taobao","product_key":"$ORIGIN"}""", false)
        checkNotNull(productConfig(route, "detail") {}).actions.onSimilar(card)
        val (name, params) = opened.last()
        assertEquals("Search", name)
        assertEquals("原商品不写进路由参数", setOf("q", "platform"), params.keys)
        return page("similar", params)
    }

    private fun SearchViewModel.type(word: String) {
        onInput(word)
        assertTrue(onSubmit())
    }

    private val SearchSnapshot.keys get() = items.map { (it.getValue("product_key") as JsonPrimitive).content }

    @Test fun offShelfOriginStaysOutOnLaterPagesAndOtherWords() = staysOut("""$PRICED,"availability":"off_shelf"""")

    @Test fun directOffShelfOriginStaysOutForTheFirstAndLaterKeywords() {
        api.detail.fail(30141)
        val search = search()
        val route = RouteDestination("ProductDetail", """{"platform":"taobao","product_key":"$ORIGIN"}""", false)
        val config = checkNotNull(search.productConfig(route, "detail") {})
        rule.setContent { CouliTheme { ProductDetailScreen(config) } }
        rule.onNodeWithText("用商品名搜索").performClick()

        rule.runOnIdle {
            val (name, params) = opened.single()
            assertEquals("Search", name)
            assertEquals(json("""{"platform":"taobao"}"""), params)
            val page = search.page("similar", params)
            assertEquals("", page.input.value)
            listOf("第一个词", "换一个词").forEach { word ->
                page.type(word)
                assertEquals(word, page.state.value.keyword)
                assertEquals(listOf("tb:2"), page.state.value.keys)
            }
        }
    }

    @Test fun noRebateOriginStaysOutOnLaterPagesAndOtherWords() = staysOut(""""rebate_basis":"no_rebate","no_rebate_cause":null""")

    @Test fun anUnknownCauseCountsAsNoRebate() = staysOut(""""rebate_basis":"no_rebate","no_rebate_cause":"later_added"""")

    private fun staysOut(origin: String) {
        val page = search().similarFromDetail(card(origin))
        assertEquals(listOf("tb:2"), page.state.value.keys)
        assertTrue(page.controller.loadMore())
        assertEquals("翻页后再出现仍去掉", listOf("tb:2", "tb:3"), page.state.value.keys)
        page.type("别的词")
        assertEquals("改词后仍不出现", listOf("tb:2"), page.state.value.keys)
    }

    @Test fun priceCompareOriginIsOnlyLeftOutForThatSearch() {
        val page = search().similarFromDetail(card(""""rebate_basis":"no_rebate","no_rebate_cause":"price_compare""""))
        assertEquals(listOf("tb:2"), page.state.value.keys)
        assertTrue(page.controller.selectSort(Sort.known.first { it != Sort.RELEVANCE }.raw))
        assertEquals("同一个词换排序还是这次搜相似", listOf("tb:2"), page.state.value.keys)
        page.type("别的词")
        assertEquals("换了词就可以再出现", listOf(ORIGIN, "tb:2"), page.state.value.keys)
    }

    /** 比价弹窗里的入口不带卡片：原商品是本次购买的那张。 */
    @Test fun priceCompareDialogUsesTheCardBeingBought() {
        val search = search()
        val route = RouteDestination("ProductDetail", """{"platform":"taobao","product_key":"$ORIGIN"}""", false)
        search.productConfig(route, "detail") {}
        val controller = checkNotNull(search.purchaseController("detail"))
        controller.buy(card("""$PRICED,"link_id":"link-1""""), AppSearch.PRODUCT_BUY_SPM)
        assertEquals(PurchaseDialog.CompareNoRebate, controller.state.value.dialog)
        controller.similar()
        val (name, params) = opened.last()
        assertEquals("Search", name)
        val page = search.page("similar", params)
        assertEquals(listOf("tb:2"), page.state.value.keys)
        page.type("别的词")
        assertEquals("比价只算这一次", listOf(ORIGIN, "tb:2"), page.state.value.keys)
    }

    @Test fun onlyTheOriginLeftIsAnEmptyResultThatCanStillLoadMore() {
        api.first = listOf(ORIGIN)
        val page = search().similarFromDetail(card("""$PRICED,"availability":"off_shelf""""))
        assertEquals(SearchPhase.EMPTY, page.state.value.phase)
        assertFalse(page.state.value.endReached)
        assertTrue(page.controller.loadMore())
        assertEquals(SearchPhase.CONTENT, page.state.value.phase)
        assertEquals(listOf("tb:3"), page.state.value.keys)
    }

    @Test fun anOrdinarySearchKeepsEveryResult() {
        val search = search()
        search.similarFromDetail(card("""$PRICED,"availability":"off_shelf""""))
        val sameWord = search.page("other", opened.last().second)
        assertEquals("同样的词另开一页是普通搜索", listOf(ORIGIN, "tb:2"), sameWord.state.value.keys)
    }

    /** 进程被回收后重开：没有原商品的记录，照保存的条件搜，不崩溃。 */
    @Test fun aRestoredPageStillSearchesAfterProcessDeath() {
        val saved = SavedStateHandle()
        search().let { first ->
            first.similarFromDetail(card("""$PRICED,"availability":"off_shelf""""))
            first.page("similar", opened.last().second, saved)
        }
        val page = search().page("similar", opened.last().second, SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        assertTrue(page.restored)
        assertEquals(TITLE, page.state.value.keyword)
        assertEquals(SearchPhase.CONTENT, page.state.value.phase)
    }

    private companion object {
        const val ORIGIN = "tb:1"
        const val TITLE = "样例商品"
        const val PRICED = """"rebate_basis":"estimated","rebate_min_fen":100,"rebate_max_fen":100,"final_price_fen":2990"""
        const val PRICE_COMPARE_REPLY =
            """{"attempt_id":"attempt-1","jump":{"type":"taobao_sdk"},"price_changed":false,"old_final_price_fen":2990,
            "new_final_price_fen":2990,"new_link_id":null,"requote_failed":false,"new_rebate_min_fen":0,"new_rebate_max_fen":0,
            "no_rebate_cause":"price_compare","availability":"ok","quoted_at":"2026-10-02T09:30:05+08:00"}"""
        const val CONFIG =
            """{"features":{"flags":{},"search_status":{"taobao":"on","jd":"off","pdd":"off"},"platform_status":{"taobao":"on"}}}"""

        fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    }
}
