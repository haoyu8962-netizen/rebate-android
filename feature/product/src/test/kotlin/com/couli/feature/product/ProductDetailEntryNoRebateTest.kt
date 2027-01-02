package com.couli.feature.product

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 进页就没有返利的判定（BR-PRICE-08 细则「搜相似商品」：rebate_basis=no_rebate、不带 tlj，不看原因）：只看进页取到的结果
 * （首次加载、重试、卡片种子），购买复核与静默重取改出来的无返利保留原卡。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProductDetailEntryNoRebateTest {
    private val api = QueueApi()

    private fun TestScope.controller() =
        ProductDetailController(api, { JsonObject(emptyMap()) }, backgroundScope) { testScheduler.currentTime }

    private fun TestScope.entered(card: JsonObject): ProductDetailController {
        api.answers += success(card)
        return controller().also {
            it.load("taobao", "tb:1", null)
            runCurrent()
        }
    }

    @Test
    fun entryResultWithoutRebateIsItsOwnPhaseAndKeepsTheProductForSimilar() =
        runTest {
            val state = entered(NO_REBATE).state.value
            assertEquals(ProductPhase.NO_REBATE, state.phase)
            assertEquals("【搜相似商品】要用它的标题与平台", NO_REBATE, state.product)
        }

    @Test
    fun causeNeverMattersWhenTheProductHasNoRebate() =
        runTest {
            listOf("price_compare", "future").forEach { cause ->
                val card = NO_REBATE.with("no_rebate_cause", JsonPrimitive(cause))
                assertEquals(cause, ProductPhase.NO_REBATE, entered(card).state.value.phase)
            }
            val gone = NO_REBATE.with("no_rebate_cause", JsonPrimitive("price_compare")).with("availability", JsonPrimitive("off_shelf"))
            assertEquals("下架优先", ProductPhase.CONTENT, entered(gone).state.value.phase)
            assertEquals(ProductPhase.NO_REBATE, entered(JsonObject(NO_REBATE - "tlj" - "no_rebate_cause")).state.value.phase)
        }

    @Test
    fun taolijinOffShelfAndOtherBasesKeepTheNormalPage() =
        runTest {
            val tlj = Json.parseToJsonElement("""{"amount_fen":100,"remain":1}""")
            val cards =
                mapOf(
                    "淘礼金" to NO_REBATE.with("tlj", tlj),
                    "已下架优先" to NO_REBATE.with("availability", JsonPrimitive("off_shelf")),
                    "有返利" to NORMAL,
                    "登录查看" to NO_REBATE.with("rebate_basis", JsonPrimitive("login_required")),
                    "金额未知" to NO_REBATE.with("rebate_basis", JsonPrimitive("amount_unknown")),
                    "不认识的口径" to NO_REBATE.with("rebate_basis", JsonPrimitive("future")),
                )
            cards.forEach { (name, card) -> assertEquals(name, ProductPhase.CONTENT, entered(card).state.value.phase) }
        }

    @Test
    fun seededCardIsJudgedTheSameWayWithoutARequest() =
        runTest {
            val c = controller()
            c.loadSeeded("taobao", "tb:1", null, NO_REBATE)
            assertEquals(ProductPhase.NO_REBATE, c.state.value.phase)
            c.loadSeeded("taobao", "tb:1", null, NORMAL)
            assertEquals(ProductPhase.CONTENT, c.state.value.phase)
            assertEquals(0, api.sent)
        }

    @Test
    fun retryShowsWhateverTheNewResultSays() =
        runTest {
            api.answers += failure()
            val c = controller()
            c.load("taobao", "tb:1", null)
            runCurrent()
            assertEquals(ProductPhase.ERROR, c.state.value.phase)
            api.answers += success(NO_REBATE)
            assertTrue(c.retry())
            runCurrent()
            assertEquals(ProductPhase.NO_REBATE, c.state.value.phase)
            api.answers += success(NORMAL)
            c.reload()
            runCurrent()
            assertEquals(ProductPhase.CONTENT, c.state.value.phase)
        }

    @Test
    fun aRefusalOnEntryIsTheNoRebatePhaseAndCannotBeRetried() =
        runTest {
            api.answers += failure(30148)
            val c = controller()
            c.load("taobao", "tb:1", null)
            runCurrent()
            assertEquals(ProductPhase.NO_REBATE, c.state.value.phase)
            assertEquals(
                mapOf("platform" to JsonPrimitive("taobao"), "product_key" to JsonPrimitive("tb:1")),
                c.state.value.product
                    ?.toMap(),
            )
            assertFalse(c.retry())
            assertEquals(1, api.sent)
        }

    @Test
    fun aRefusalOnReloadKeepsOnlyTheKnownTitle() =
        runTest {
            val c = entered(NORMAL)
            api.answers += failure(30148)
            c.reload()
            runCurrent()
            assertEquals(ProductPhase.NO_REBATE, c.state.value.phase)
            assertEquals(
                setOf("platform", "product_key", "title"),
                c.state.value.product
                    ?.keys,
            )
        }

    @Test
    fun otherCodesAreStillErrors() =
        runTest {
            listOf(30121, 30141, 30143, 42901, 50303).forEach { code ->
                api.answers += failure(code)
                val c = controller()
                c.load("taobao", "tb:1", null)
                runCurrent()
                assertEquals("$code", ProductPhase.ERROR, c.state.value.phase)
                assertEquals(code, c.state.value.errorCode)
            }
        }

    /** 已经在看的商品静默重取：不换成这一屏。 */
    @Test
    fun aRefusalOnASilentRefreshKeepsTheCard() =
        runTest {
            val c = entered(NORMAL)
            api.answers += failure(30148)
            c.refreshCard()
            runCurrent()
            assertEquals(ProductPhase.CONTENT, c.state.value.phase)
            assertEquals(NORMAL, c.state.value.product)
        }

    @Test
    fun rebateLostAfterEntryKeepsTheCard() =
        runTest {
            val c = entered(NORMAL)
            c.updateProduct { NO_REBATE }
            assertEquals("购买复核", ProductPhase.CONTENT, c.state.value.phase)
            assertEquals(NO_REBATE, c.state.value.product)
            api.answers += success(NO_REBATE)
            c.refreshCard()
            runCurrent()
            assertEquals("静默重取", ProductPhase.CONTENT, c.state.value.phase)
        }

    private class QueueApi : PageApi {
        val answers = ArrayDeque<ApiResult>()
        var sent = 0

        override suspend fun send(call: ApiCall): ApiResult {
            sent += 1
            return answers.removeFirst()
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs(): CallEpochs = CallEpochs(0, 0)
    }

    private companion object {
        val NORMAL =
            Json
                .parseToJsonElement(
                    """{"product_key":"tb:1","platform":"taobao","title":"t","price_fen":3990,"coupon_fen":0,"final_price_fen":3990,""" +
                        """"rebate_min_fen":269,"rebate_max_fen":269,"rebate_basis":"normal","no_rebate_cause":null,"tlj":null,""" +
                        """"cta":{"text_key":"btn.buy"},"availability":"ok"}""",
                ).jsonObject
        val NO_REBATE =
            JsonObject(
                NORMAL +
                    mapOf(
                        "rebate_min_fen" to JsonPrimitive(0),
                        "rebate_max_fen" to JsonPrimitive(0),
                        "rebate_basis" to JsonPrimitive("no_rebate"),
                        "no_rebate_cause" to JsonNull,
                    ),
            )

        fun JsonObject.with(
            key: String,
            value: JsonElement,
        ): JsonObject = JsonObject(this + (key to value))

        fun success(card: JsonObject): ApiResult = ApiResult.Success(card, "trace-000456", null)

        fun failure(code: Int = 50401): ApiResult {
            val effect = ErrorEffect(code, ErrorEffectKind.GENERIC_ERROR, ReplayMode.NONE, registerPending = false, disableMillis = null)
            return ApiResult.Failure(code, "", JsonObject(emptyMap()), "trace-000456", effect, null)
        }
    }
}
