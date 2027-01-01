package com.couli.core.orders

import org.junit.Assert.assertEquals
import org.junit.Test

/** 时间线两行金额的键名与写法（BR-TEXT-14 表 C「订单时间线·入账与扣回金额」）。 */
class OrderTimelineAmountTextsTest {
    @Test fun timelineAmountKeysCarryTheAmount() {
        assertEquals("入账 ¥5.4", OrderDraftTexts.format("order_status.timeline.credited", mapOf("amount" to "¥5.4")))
        assertEquals("扣回 -¥4", OrderDraftTexts.format("order_status.timeline.clawed_back", mapOf("amount" to "-¥4")))
    }
}
