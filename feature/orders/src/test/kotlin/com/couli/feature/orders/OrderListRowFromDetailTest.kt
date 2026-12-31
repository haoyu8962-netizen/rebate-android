package com.couli.feature.orders

import android.app.Application
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.orders.OrderAmountCells
import com.couli.core.orders.OrderDraftTexts
import com.couli.core.orders.OrderJson
import com.couli.core.orders.OrderStatusText
import com.couli.core.orders.OrderSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 详情回填列表行（G17）的实返与扣回（BR-TEXT-02）：两项都取自详情，结果与服务端列表直接下发的那一行完全相同（列表只在已入账时带 actual_fen、
 * 只在有扣回时带 clawback_fen；详情两个键都在，没有时为 null 或扣回 0）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class OrderListRowFromDetailTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After fun tearDown() = scope.cancel()

    private class Session : OrderEnv {
        var epoch = 1L
        var user = "user-a"

        override fun loggedIn() = true

        override fun sessionEpoch() = epoch

        override fun account() = user

        override fun helpLinks(): JsonObject? = null

        override fun copy(text: String) = true

        override fun open(
            route: String,
            params: JsonObject,
        ) = Unit

        override fun forceUpdate() = Unit
    }

    private class Api(
        private val rows: List<String>,
    ) : PageApi {
        override suspend fun send(call: ApiCall): ApiResult {
            val page = """{"items":[${rows.joinToString(",")}],"next_cursor":null,"earliest_visible_date":null}"""
            return ApiResult.Success(Json.parseToJsonElement(page), "trace-000123", null)
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }

    /** 列表先显示 [listed]，打开详情 [detail] 后回来的那一行；别的行不动。 */
    private fun patched(
        listed: String,
        detail: String,
        beforePatch: (Session) -> Unit = {},
    ): OrderSummary {
        val other = row("CREDITED", ""","actual_fen":999""", id = "ord-other")
        val session = Session()
        val controller = OrderListController(Api(listOf(other, listed)), session, null, scope, { 0L })
        controller.open(null)
        shadowOf(Looper.getMainLooper()).idle()
        beforePatch(session)
        controller.patch(OrderJson.detail(json(detail))!!)
        val items = controller.state.value.items
        assertEquals(2, items.size)
        assertEquals("别的行不动", summary(other), items[0])
        return items[1]
    }

    private fun pill(item: OrderSummary) =
        OrderUi.statusLabel(OrderDraftTexts, OrderStatusText.of(item.displayStatus).labelKey, item.clawbackFen, masked = false)

    @Test fun waitingToCreditedShowsTheActualAmount() {
        val result = patched(row("WAITING"), detail("CREDITED", actual = 310))
        assertEquals(summary(row("CREDITED", ""","actual_fen":310""")), result)
        assertEquals(310L, OrderAmountCells.of(result).right?.fen)
    }

    @Test fun waitingToCreditedShowsThePromotionIncomeOfASharedOrder() {
        val result = patched(row("WAITING", number = SHARED), detail("CREDITED", actual = 180, number = SHARED))
        assertEquals(summary(row("CREDITED", ""","actual_fen":180""", number = SHARED)), result)
        val cell = OrderAmountCells.of(result).right
        assertEquals(OrderAmountCells.PROMO_KEY, cell?.labelKey)
        assertEquals(180L, cell?.fen)
    }

    @Test fun creditedRowTakesTheDetailAmountNotTheOldOne() {
        val result = patched(row("CREDITED", ""","actual_fen":300"""), detail("CREDITED", actual = 310))
        assertEquals(310L, OrderAmountCells.of(result).right?.fen)
    }

    @Test fun zeroClawbackEndsLikeAnAbsentKey() {
        val result = patched(row("CREDITED", ""","actual_fen":310"""), detail("CREDITED", actual = 310, clawback = 0))
        assertEquals(summary(row("CREDITED", ""","actual_fen":310""")), result)
        assertNull(result.clawbackFen)
        assertEquals(OrderAmountCells.ACTUAL_KEY, OrderAmountCells.of(result).right?.labelKey)
        assertEquals("已结算", pill(result))
    }

    @Test fun partClawedShowsBothAmounts() {
        val result = patched(row("CREDITED", ""","actual_fen":310"""), detail("CREDITED_PART_CLAWED", actual = 210, clawback = 100))
        assertEquals(summary(row("CREDITED_PART_CLAWED", ""","actual_fen":210,"clawback_fen":100""")), result)
        assertEquals(210L, OrderAmountCells.of(result).right?.fen)
        assertEquals("已结算（部分扣回 ¥1）", pill(result))
    }

    @Test fun clawedBackShowsTheClawback() {
        val result = patched(row("CREDITED", ""","actual_fen":320"""), detail("CLAWED_BACK", actual = null, clawback = 320))
        assertEquals(summary(row("CLAWED_BACK", ""","clawback_fen":320""")), result)
        val cell = OrderAmountCells.of(result).right
        assertEquals(OrderAmountCells.CLAWBACK_KEY, cell?.labelKey)
        assertEquals(320L, cell?.fen)
    }

    @Test fun clawedBackWithZeroClawbackHasNoAmounts() {
        val result = patched(row("CREDITED", ""","actual_fen":320"""), detail("CLAWED_BACK", actual = null, clawback = 0))
        assertEquals(summary(row("CLAWED_BACK")), result)
        val cell = OrderAmountCells.of(result).right
        assertEquals(OrderAmountCells.CLAWBACK_KEY, cell?.labelKey)
        assertNull(cell?.fen)
    }

    @Test fun creditedKeepsActualZero() {
        val result = patched(row("WAITING"), detail("CREDITED", actual = 0))
        assertEquals(summary(row("CREDITED", ""","actual_fen":0""")), result)
        assertEquals(0L, OrderAmountCells.of(result).right?.fen)
    }

    @Test fun sharedRowRejectsDetailWithFullOrderNumber() {
        val listed = row("WAITING", number = SHARED)
        val result = patched(listed, detail("CREDITED", actual = 180))
        assertNull(result.orderNo)
        assertEquals(summary(listed), result)
    }

    @Test fun changedEpochPreventsPatch() {
        val listed = row("WAITING")
        val result = patched(listed, detail("CREDITED", actual = 310)) { it.epoch++ }
        assertEquals(summary(listed), result)
    }

    @Test fun changedAccountPreventsPatch() {
        val listed = row("WAITING")
        val result = patched(listed, detail("CREDITED", actual = 310)) { it.user = "user-b" }
        assertEquals(summary(listed), result)
    }

    @Test fun nullInTheDetailClearsTheOldAmounts() {
        val result = patched(row("CREDITED_PART_CLAWED", ""","actual_fen":210,"clawback_fen":100"""), detail("REVIEWING"))
        assertEquals(summary(row("REVIEWING")), result)
    }

    private companion object {
        const val SELF = """"order_no":"3741234567890123456""""
        const val SHARED = """"masked_order_no":"3712****67""""

        fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

        fun summary(text: String): OrderSummary = OrderJson.summary(json(text))!!

        /** 列表接口的一行；[amounts] 是服务端可选带上的实返 / 扣回。 */
        fun row(
            status: String,
            amounts: String = "",
            number: String = SELF,
            id: String = "ord-1",
        ) = """{"order_id":"$id","platform":"taobao","title":"样例商品 A","image_url":null,"pay_amount_fen":4560,"quantity":2,""" +
            """$number,"display_status":"$status","reason":null,"est_rebate_fen":234,"paid_at":"2026-10-08T09:05:00+08:00",""" +
            """"is_other_product":false,"is_price_compare":false$amounts}"""

        fun detail(
            status: String,
            actual: Long? = null,
            clawback: Long? = null,
            number: String = SELF,
        ) = row(status, ""","actual_fen":$actual,"clawback_fen":$clawback""", number).dropLast(1) +
            ""","product_key":null,"reason_action":[],"timeline":[],"expected_credit_period":null,"credit_overdue":false,""" +
            """"appeal_pending":false}"""
    }
}
