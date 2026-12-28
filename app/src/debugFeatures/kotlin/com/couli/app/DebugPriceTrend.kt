package com.couli.app

import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** 仅假服务。从同一张样例卡派生近 30 天记录；milk3 走空态，p2b 由假搜索返回超时。 */
internal object DebugPriceTrend {
    private const val DAYS = 30
    private const val CHINA_HOURS = 8

    @Suppress("MagicNumber") // 逐日样例价相对详情价的偏移（分），不影响实际取价
    private val offsets = listOf(90L, 50L, 50L, 0L, -20L, 20L, 50L, 30L, 20L, -10L, -10L, 0L, 50L, 30L, 50L)

    fun sample(
        card: JsonObject,
        platform: String,
        id: String,
    ): String {
        val current = (card["final_price_fen"] as? JsonPrimitive)?.longOrNull
        val coupon = (card["coupon_fen"] as? JsonPrimitive)?.longOrNull ?: 0L
        val group = if (platform == "pdd") ".pdd" else ""
        val suffix = if (coupon > 0L) "" else ".general"
        val start = LocalDate.now(ZoneOffset.ofHours(CHINA_HOURS)).minusDays(DAYS - 1L)
        return buildJsonObject {
            put("window_days", DAYS)
            put("source_key", "price_trend.source$group$suffix")
            if (id == "milk3" || current == null) {
                put("status", "no_data")
                putJsonArray("points") {}
            } else {
                put("status", "ok")
                put("start_date", start.toString())
                put("mode_price_fen", current + offsets.last())
                putJsonArray("points") {
                    offsets.forEachIndexed { index, offset ->
                        addJsonObject {
                            put("date", start.plusDays(index * 2L).toString())
                            put("final_price_fen", current + offset)
                        }
                    }
                }
            }
        }.toString()
    }
}
