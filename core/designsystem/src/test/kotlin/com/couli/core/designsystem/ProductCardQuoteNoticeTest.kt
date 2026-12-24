package com.couli.core.designsystem

import com.couli.generated.DefaultTexts
import java.time.Instant
import java.util.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProductCardQuoteNoticeTest {
    private val texts = ProductCardTexts { DefaultTexts.text(it).orEmpty() }
    private val now = "2026-12-22T00:20:00+08:00"

    @Test
    fun quoteUsesShanghaiCalendarAndKeepsTheTimeForEarlierDates() {
        val deviceZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertQuote("2026-12-22T00:10:00+08:00", now, "00:10")
            assertQuote("2026-12-21T16:10:00Z", now, "00:10")
            assertQuote("2026-12-21T23:50:00+08:00", now, "12-21 23:50")
            assertQuote("2026-12-20T09:30:00+08:00", now, "12-20 09:30")
            assertQuote("2025-12-31T23:50:00+08:00", "2026-01-01T00:20:00+08:00", "12-31 23:50")
        } finally {
            TimeZone.setDefault(deviceZone)
        }
    }

    @Test
    fun missingOrInvalidQuoteTimeShowsOnlyNoticeAndFreshQuoteShowsNone() {
        listOf(null, "bad-time").forEach { value ->
            val data = mapped(value, now)
            assertNull(data.quotedAt)
            assertEquals("价格可能已变化，以下单页为准", data.staleQuoteNotice)
        }
        assertNull(mapped("2026-12-22T00:10:00+08:00", now, stale = false).staleQuoteNotice)
    }

    private fun assertQuote(
        quoted: String,
        clock: String,
        expected: String,
    ) {
        val data = mapped(quoted, clock)
        assertEquals("取价 $expected", data.quotedAt)
        assertEquals("取价 $expected · 价格可能已变化，以下单页为准", data.staleQuoteNotice)
    }

    private fun mapped(
        quoted: String?,
        clock: String,
        stale: Boolean = true,
    ): ProductCardData {
        val card =
            JsonObject(
                buildMap {
                    put("platform", JsonPrimitive("taobao"))
                    put("title", JsonPrimitive("t"))
                    put("price_fen", JsonPrimitive(3990))
                    put("coupon_fen", JsonPrimitive(1000))
                    put("final_price_fen", JsonPrimitive(2990))
                    put("rebate_basis", JsonPrimitive("normal"))
                    put("stale", JsonPrimitive(stale))
                    quoted?.let { put("quoted_at", JsonPrimitive(it)) }
                },
            )
        return ProductCardMapper.map(card, texts, Instant.parse(clock).toEpochMilli()).data
    }
}
