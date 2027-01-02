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
    private val texts = ProductCardTexts { (if (it == ProductCardKeys.PRICE_STALE) NOTICE else DefaultTexts.text(it)).orEmpty() }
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
            assertEquals(NOTICE, data.staleQuoteNotice)
        }
        assertNull(mapped("2026-12-22T00:10:00+08:00", now, stale = false).staleQuoteNotice)
    }

    /** 带时间的那一句可以在后台改成任何写法（BR-TEXT-12）：没有取价时间时不从里面截，也不露出占位。 */
    @Test
    fun aRewordedSentenceIsFilledWithTheTimeAndNeverCutWithoutIt() {
        DefaultTexts.deliver(
            DefaultTexts.Delivered { key, _ -> "这是 {time} 的价格，下单前请再看一眼".takeIf { key == ProductCardKeys.QUOTE_TIME } },
        )
        try {
            assertEquals("这是 00:10 的价格，下单前请再看一眼", mapped("2026-12-22T00:10:00+08:00", now).staleQuoteNotice)
            assertEquals(NOTICE, mapped(null, now).staleQuoteNotice)
        } finally {
            DefaultTexts.deliver(null)
        }
    }

    /** 页面的取字会去掉没填的占位（只剩「取价  · …」）：填变量走 format，仍是整句。 */
    @Test
    fun aPageThatStripsUnfilledVariablesStillGetsTheTime() {
        val page =
            object : ProductCardTexts {
                override fun text(key: String) = texts.text(key).replace("{time}", "")

                override fun format(
                    key: String,
                    vars: Map<String, String>,
                ) = texts.format(key, vars)
            }
        assertEquals("取价 00:10 · $NOTICE", mapped("2026-12-22T00:10:00+08:00", now, texts = page).staleQuoteNotice)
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
        texts: ProductCardTexts = this.texts,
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

    private companion object {
        /** 页面草稿里 card.price_stale 的字，与 share_page.quote_time 的后半句相同（BR-PRICE-11）。 */
        const val NOTICE = "价格可能已变化，以下单页为准"
    }
}
