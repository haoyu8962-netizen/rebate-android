package com.couli.feature.product

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PriceTrendTest {
    private val data = json(GOOD)
    private val api = Probe()
    private var consented = true
    private val visible = ProductSnapshot(ProductPhase.CONTENT, json("""{"availability":"on_shelf"}"""))

    @Test
    fun malformedMoneyOrUnknownSourceNeverTurnsIntoPrices() {
        val invalid =
            listOf(
                GOOD.replace("1040", "-1"),
                GOOD.replace("1040", "10.40"),
                GOOD.replace("1040", "\"1040\""),
                GOOD.replace("price_trend.source", "unknown"),
                GOOD.replace("2026-12-21", "2026-11-31"),
                GOOD.replace("2026-12-21", "2026-11-01"),
                GOOD.replace("2026-12-21", "2026-12-03"),
                GOOD.replace("2026-12-21", "2026-12-02"),
                GOOD.replace("2026-12-21", "2027-01-02"),
                GOOD.replaceFirst("2026-12-03", "2026-12-01"),
                GOOD.replace("\"window_days\":30", "\"window_days\":7"),
            )
        for (body in invalid) assertTrue(body, decodeTrend(json(body)) is TrendContent.Failed)
    }

    @Test
    fun noDataAndASingleDayStayEmptyAndThereIsNoLocallyInferredMode() {
        assertEquals(TrendContent.Empty, decodeTrend(json("""{"status":"no_data"}""")))
        assertEquals(TrendContent.Empty, decodeTrend(json(GOOD.substringBefore(",\n") + "]}")))
        val trend = (decodeTrend(data) as TrendContent.Ready).trend
        assertNull(trend.modeFen)
        assertEquals(1000L, trend.lowFen)
        assertEquals(1040L, trend.highFen)
    }

    @Test
    fun labelsDependOnThePlatformAndTheCouponActuallyQuoted() {
        val coupon = json("""{"coupon_fen":3}""")
        val none = json("""{"coupon_fen":0}""")
        assertEquals("", trendSuffix("taobao", coupon))
        assertEquals(".pdd", trendSuffix("pdd", coupon))
        assertEquals(".general", trendSuffix("jd", none))
        assertEquals(".pdd.general", trendSuffix("pdd", none))
        listOf("", ".pdd", ".general", ".pdd.general").forEach { suffix ->
            val source = "price_trend.source$suffix"
            val trend = decodeTrend(json(GOOD.replace("price_trend.source", source))) as TrendContent.Ready
            assertEquals(source, trend.trend.sourceKey)
        }
    }

    @Test
    fun chartCoordinatesSupportFlatZeroAndLargeIntegerAmountsWithoutRoundingTheMoney() {
        val flat = (decodeTrend(json(GOOD.replace("1040", "1000"))) as TrendContent.Ready).trend
        assertEquals(0.5f, flat.verticalRatio(1000L))
        val body = GOOD.replace("1040", "0").replace("1000", Long.MAX_VALUE.toString())
        val wide = (decodeTrend(json(body)) as TrendContent.Ready).trend
        assertEquals(0f, wide.verticalRatio(Long.MAX_VALUE))
        assertEquals(1f, wide.verticalRatio(0L))
        assertEquals(0.5f, wide.verticalRatio(Long.MAX_VALUE / 2L))
    }

    @Test
    fun theNearestRecordIsChosenByDateNotByOrder() {
        val trend = (decodeTrend(data) as TrendContent.Ready).trend
        assertEquals(0, trend.nearest(-1f))
        assertEquals(trend.points.lastIndex, trend.nearest(2f))
        trend.points.forEachIndexed { index, point ->
            val days = (trend.end.toEpochDay() - trend.start.toEpochDay()).toFloat()
            assertEquals(index, trend.nearest((point.day.toEpochDay() - trend.start.toEpochDay()) / days))
        }
    }

    @Test
    fun theChosenRecordSurvivesFoldingAndIsForgottenByAFreshLoad() =
        runTest {
            val controller = controller()
            controller.sync(visible)
            controller.select(0)
            assertNull("没有图时选不了", controller.state.value.selected)
            controller.toggle()
            runCurrent()
            api.success(0, data)
            runCurrent()
            assertNull(controller.state.value.selected)
            controller.select(0)
            controller.toggle()
            controller.toggle()
            controller.sync(visible)
            assertEquals(0, controller.state.value.selected)
            controller.select(99)
            val trend = (controller.state.value.content as TrendContent.Ready).trend
            assertEquals(trend.points.lastIndex, controller.state.value.selected)
            assertEquals(1, api.calls.size)
        }

    @Test
    fun onlyADisconnectIsCalledOffline() {
        assertEquals("net.unavailable" to "net.unavailable.desc", transportFailureKeys("disconnect").let { it.title to it.message })
        assertEquals("state.load_failed.title" to "state.timeout", transportFailureKeys("timeout").let { it.title to it.message })
        listOf("no_envelope", "future", null).forEach { kind ->
            assertEquals("state.load_failed.title" to "state.load_failed.desc", transportFailureKeys(kind).let { it.title to it.message })
        }
    }

    @Test
    fun noReadsBeforeExplicitExpansionAndConsentThenOnlyOnePerProduct() =
        runTest {
            consented = false
            val controller = controller()
            controller.sync(visible)
            controller.toggle()
            runCurrent()
            assertTrue(api.calls.isEmpty())
            assertEquals(TrendContent.Consent, controller.state.value.content)
            consented = true
            controller.sync(visible)
            controller.sync(visible)
            runCurrent()
            val request = api.calls.single().call
            assertEquals("getProductPriceTrend", request.operationId)
            assertEquals(mapOf("product_key" to "tb:one"), request.pathParams)
            assertEquals("platform=taobao", request.query)
            assertNull(request.body)
            api.success(0, data)
            runCurrent()
            controller.toggle()
            controller.toggle()
            controller.retry()
            runCurrent()
            assertEquals(1, api.calls.size)
            assertTrue(controller.state.value.content is TrendContent.Ready)
        }

    @Test
    fun collapseAndExitCancelRequestsAndIgnoreLateCompletions() =
        runTest {
            val controller = controller()
            controller.sync(visible)
            controller.toggle()
            runCurrent()
            controller.toggle()
            controller.toggle()
            runCurrent()
            assertEquals(2, api.calls.size)
            assertEquals(api.calls[0].call.ownership, api.cancelled.single())
            api.success(0, data)
            runCurrent()
            assertTrue(controller.state.value.content is TrendContent.Loading)
            controller.leave()
            api.success(1, data)
            runCurrent()
            assertEquals(2, api.cancelled.size)
            assertTrue(controller.state.value.content is TrendContent.Loading)
        }

    @Test
    fun withdrawalAndEnvironmentChangesCannotExposeStaleHistory() =
        runTest {
            val controller = controller()
            controller.sync(visible)
            controller.toggle()
            runCurrent()
            consented = false
            controller.sync(visible)
            api.success(0, data)
            runCurrent()
            assertEquals(TrendContent.Consent, controller.state.value.content)
            consented = true
            controller.sync(visible)
            runCurrent()
            api.epoch = CallEpochs(0, 1)
            api.success(1, data)
            runCurrent()
            assertFalse(controller.state.value.expanded)
            controller.sync(ProductSnapshot(ProductPhase.CONTENT, json("""{"availability":"off_shelf"}""")))
            controller.toggle()
            runCurrent()
            assertEquals(2, api.calls.size)
        }

    @Test
    fun rateLimitSurvivesFoldingAndRetryDoesNotRepeatTheDetailRequest() =
        runTest {
            val controller = controller()
            controller.sync(visible)
            controller.toggle()
            runCurrent()
            val effect = ErrorEffect(42901, ErrorEffectKind.DISABLE_BUTTON, ReplayMode.NONE, registerPending = false, disableMillis = 4000L)
            api.calls
                .single()
                .result
                .complete(ApiResult.Failure(42901, "", json("{}"), "trace", effect, null))
            runCurrent()
            assertTrue(controller.state.value.blocked)
            controller.retry()
            controller.toggle()
            controller.toggle()
            advanceTimeBy(3999L)
            controller.retry()
            runCurrent()
            assertEquals(1, api.calls.size)
            advanceTimeBy(1L)
            runCurrent()
            assertFalse(controller.state.value.blocked)
            controller.retry()
            controller.retry()
            runCurrent()
            assertEquals(2, api.calls.size)
            api.success(1, json("""{"status":"no_data"}"""))
            runCurrent()
            assertEquals(TrendContent.Empty, controller.state.value.content)
        }

    /** 限流期间换了登录身份再展开：说明原因、到期能重试，不停在加载中。 */
    @Test
    fun expandingForAnotherAccountWhileRateLimitedStillOffersARetry() =
        runTest {
            val controller = controller()
            controller.sync(visible)
            controller.toggle()
            runCurrent()
            val effect = ErrorEffect(42901, ErrorEffectKind.DISABLE_BUTTON, ReplayMode.NONE, registerPending = false, disableMillis = 4000L)
            api.calls
                .single()
                .result
                .complete(ApiResult.Failure(42901, "", json("{}"), "trace", effect, null))
            runCurrent()
            api.epoch = CallEpochs(0, 1)
            controller.sync(visible)
            controller.toggle()
            runCurrent()
            val shown = controller.state.value
            assertEquals("只说限流，不带上一个账号的编号", TrendContent.Failed("error.42901"), shown.content)
            assertTrue(shown.blocked)
            assertEquals(1, api.calls.size)
            advanceTimeBy(4000L)
            runCurrent()
            assertFalse(controller.state.value.blocked)
            controller.retry()
            runCurrent()
            assertEquals(2, api.calls.size)
            api.success(1, json("""{"status":"no_data"}"""))
            runCurrent()
            assertEquals(TrendContent.Empty, controller.state.value.content)
        }

    /** 购买复核换了价：走势里的「当前」跟着页面，不停在先前补查的价，也不被晚到的补查盖回去。 */
    @Test
    fun theCurrentPriceFollowsThePageOnceItIsRequoted() {
        val seed = json("""{"final_price_fen":99999,"quoted_at":"2026-12-30T10:00:00+08:00"}""")
        val ready = (decodeTrend(data) as TrendContent.Ready).copy(detailFen = 2100L)
        assertEquals("还是进来时的卡，用补查的详情价", 2100L, ready.currentFen(seed, seed))
        val requoted = json("""{"final_price_fen":1900,"quoted_at":"2026-12-30T10:05:00+08:00"}""")
        assertEquals(1900L, ready.currentFen(requoted, seed))
        val samePrice = json("""{"final_price_fen":99999,"quoted_at":"2026-12-30T10:05:00+08:00"}""")
        assertEquals("复核后价格没变也以复核为准", 99999L, ready.currentFen(samePrice, seed))
        assertEquals("不是带着卡片进来的，本来就用页面的价", 1900L, ready.copy(detailFen = null).currentFen(requoted, null))
    }

    @Test fun seededPriceIsNeverTheDetailPriceAndOriginalPurchaseLinkDoesNotChange() =
        runTest {
            val seed = json("""{"final_price_fen":99999,"link_id":"original"}""")
            val controller = controller(seed)
            controller.sync(visible.copy(product = seed))
            runCurrent()
            assertTrue(api.calls.isEmpty())
            controller.toggle()
            runCurrent()
            api.success(0, data)
            runCurrent()
            val quote = api.calls.last().call
            assertEquals("getProduct", quote.operationId)
            assertEquals("item_ref=opaque", quote.query)
            assertEquals("tb:one", quote.pathParams["product_key"])
            api.success(1, json("""{"product_key":"tb:one","platform":"taobao","final_price_fen":2100,"link_id":"fresh"}"""))
            runCurrent()
            val ready = controller.state.value.content as TrendContent.Ready
            assertEquals(2100L, ready.detailFen)
            assertEquals("original", seed.textOf("link_id"))
            controller.toggle()
            controller.toggle()
            runCurrent()
            assertEquals(2, api.calls.size)
        }

    @Test fun seedCannotTakeTheQuoteOfAnotherProductAndEmptyHistoryNeedsNoSupplementaryQuote() =
        runTest {
            val controller = controller(json("""{"final_price_fen":123}"""))
            controller.sync(visible)
            controller.toggle()
            runCurrent()
            api.success(0, data)
            runCurrent()
            api.success(1, json("""{"product_key":"tb:two","platform":"taobao","final_price_fen":42}"""))
            runCurrent()
            assertTrue(controller.state.value.content is TrendContent.Failed)
            controller.retry()
            runCurrent()
            api.success(2, json("""{"status":"no_data"}"""))
            runCurrent()
            assertEquals(3, api.calls.size)
            assertEquals(TrendContent.Empty, controller.state.value.content)
        }

    private fun TestScope.controller(seed: JsonObject? = null): PriceTrendController {
        val texts =
            object : ProductTexts {
                override fun text(key: String) = key

                override fun format(
                    key: String,
                    vars: Map<String, String>,
                ) = key
            }
        val config =
            ProductPageConfig(api, texts, "taobao", "tb:one", "opaque", { json("{}") }, clock = { testScheduler.currentTime }, seed = seed)
        return PriceTrendController(this, config, TrendAccess({ consented }) {})
    }

    private data class Pending(
        val call: ApiCall,
        val result: CompletableDeferred<ApiResult> = CompletableDeferred(),
    )

    private class Probe : PageApi {
        val calls = mutableListOf<Pending>()
        val cancelled = mutableListOf<CallOwnership>()
        var epoch = CallEpochs(0, 0)

        override fun epochs() = epoch

        override fun cancelOwned(owner: CallOwnership) {
            cancelled += owner
        }

        override suspend fun send(call: ApiCall): ApiResult = Pending(call).also { calls += it }.result.await()

        fun success(
            index: Int,
            data: JsonObject,
        ) {
            calls[index].result.complete(ApiResult.Success(data, "trace", null))
        }
    }

    private companion object {
        const val GOOD =
            """{"status":"ok","window_days":30,"source_key":"price_trend.source","start_date":"2026-12-03","points":[
                {"date":"2026-12-03","final_price_fen":1040},
                {"date":"2026-12-21","final_price_fen":1000}]}"""

        fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    }
}
