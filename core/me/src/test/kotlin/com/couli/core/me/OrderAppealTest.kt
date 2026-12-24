package com.couli.core.me

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 订单申诉的规则（BR-ID-36；契约 Appeal / SubmitAppealRequest / OrderDetail）。账户申诉的规则仍由 me-vectors.json 的 MeVectorTest 管，不在这里重复。 */
class OrderAppealTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun appeal(
        id: String,
        status: String = "processing",
        type: String = "order",
        target: String = ORDER,
        extra: String = "",
    ): JsonObject =
        json(
            """{"appeal_id":"$id","target_type":"$type","target_id":"$target","status":"$status","content":"说明",""" +
                """"created_at":"2026-10-05T09:30:00+08:00","closed_at":null$extra}""",
        )

    private fun layoutOf(
        vararg items: JsonObject,
        pending: Boolean = false,
    ) = OrderAppeal.layout(OrderAppeal.latest(items.toList(), ORDER), pending)

    @Test fun onlyTheNewestAppealOfThisOrderCounts() {
        val items =
            listOf(
                appeal("account", type = "account"),
                appeal("other", target = "ord-b"),
                appeal("newest", "upheld"),
                appeal("older", "processing"),
            )
        assertEquals(JsonPrimitive("newest"), OrderAppeal.latest(items, ORDER)?.get("appeal_id"))
        assertNull("账户申诉的 target_id 恰好相同也不算", OrderAppeal.latest(listOf(appeal("account", type = "account")), ORDER))
    }

    @Test fun layoutFollowsTheStatus() {
        assertEquals(AppealView.SUBMIT, layoutOf())
        assertEquals("只有别的申诉仍是提交态", AppealView.SUBMIT, layoutOf(appeal("a", type = "account"), appeal("b", target = "ord-b")))
        assertEquals(AppealView.PROGRESS, layoutOf(appeal("a")))
        assertEquals("不认识的状态按处理中", AppealView.PROGRESS, layoutOf(appeal("a", "escalated")))
        assertEquals(AppealView.RESULT_UPHELD, layoutOf(appeal("a", "upheld")))
        assertEquals(AppealView.RESULT_LIFTED, layoutOf(appeal("a", "revoked")))
    }

    @Test fun pendingOrderWithoutARecordIsStillInProgress() {
        assertEquals(AppealView.PROGRESS, layoutOf(pending = true))
        assertEquals("列表比订单晚取到，找到记录就以它为准", AppealView.RESULT_UPHELD, layoutOf(appeal("a", "upheld"), pending = true))
    }

    @Test fun resubmitNeedsAnExplicitTrueOnAnUpheldAppeal() {
        assertTrue(OrderAppeal.canResubmit(appeal("a", "upheld", extra = ",\"can_resubmit\":true")))
        assertFalse(OrderAppeal.canResubmit(appeal("a", "upheld", extra = ",\"can_resubmit\":false")))
        assertFalse("缺字段按不能", OrderAppeal.canResubmit(appeal("a", "upheld")))
        assertFalse("类型不对按不能", OrderAppeal.canResubmit(appeal("a", "upheld", extra = ",\"can_resubmit\":\"true\"")))
        assertFalse(OrderAppeal.canResubmit(appeal("a", "revoked", extra = ",\"can_resubmit\":true")))
        assertFalse(OrderAppeal.canResubmit(null))
    }

    @Test fun bodyNamesTheOrderAndTrimsTheText() {
        assertEquals(
            json("""{"target_type":"order","target_id":"ord-a","content":"请核查"}"""),
            OrderAppeal.body(ORDER, " \n请核查\t "),
        )
        assertNull(OrderAppeal.body(ORDER, " \n "))
        assertEquals(
            "账户申诉的请求体不变",
            json("""{"target_type":"account","content":"请核查"}"""),
            AppealForm.body(" 请核查 "),
        )
    }

    @Test fun targetReadsTheServerNumberAsIs() {
        val own = OrderAppeal.target(json(order("\"order_no\":\"3768888888888888888\"")), ORDER)
        assertEquals("3768888888888888888", own?.orderNo)
        assertFalse(own!!.appealPending)
        val shared = OrderAppeal.target(json(order("\"masked_order_no\":\"3768***8888\"", pending = "true")), ORDER)
        assertEquals("3768***8888", shared?.orderNo)
        assertTrue(shared!!.appealPending)
    }

    @Test fun brokenOrderDataIsNotAnAppealTarget() {
        assertNull(OrderAppeal.target(null, ORDER))
        assertNull("不是这笔订单", OrderAppeal.target(json(order("\"order_no\":\"1\"")), "ord-b"))
        assertNull("没有订单号", OrderAppeal.target(json(order("\"title\":null")), ORDER))
        assertNull("申诉中读不出，不当成没有", OrderAppeal.target(json(order("\"order_no\":\"1\"", pending = "null")), ORDER))
    }

    @Test fun pageKeepsTheCursor() {
        val page = OrderAppeal.page(json("""{"items":[${appeal("a")}],"next_cursor":"c2"}"""))
        assertEquals(1, page?.items?.size)
        assertEquals("c2", page?.nextCursor)
        assertNull(OrderAppeal.page(json("""{"items":[],"next_cursor":null}"""))!!.nextCursor)
        assertNull("空游标等于没有下一页", OrderAppeal.page(json("""{"items":[],"next_cursor":""}"""))!!.nextCursor)
        assertNull("外壳坏了整页失败", OrderAppeal.page(json("""{"items":[]}""")))
    }

    @Test fun usedUpAndGoneCloseTheForm() {
        assertTrue(OrderAppeal.closes(30418))
        assertTrue(OrderAppeal.closes(30701))
        listOf(20001, 42901, 10405, 50001, null).forEach { assertFalse("$it", OrderAppeal.closes(it)) }
    }

    private companion object {
        const val ORDER = "ord-a"

        fun order(
            number: String,
            pending: String = "false",
        ) = """{"order_id":"ord-a","display_status":"INVALID","reason":"BLACKLIST","appeal_pending":$pending,$number}"""
    }
}
