package com.couli.feature.product

import com.couli.core.designsystem.CouliFormat
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.math.abs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** 价格按分保留到展示边界。日序只用于横坐标，缺测日不补点。 */
internal data class DailyPrice(
    val day: LocalDate,
    val fen: Long,
)

internal data class PriceTrend(
    val points: List<DailyPrice>,
    val sourceKey: String,
    val modeFen: Long?,
) {
    val start: LocalDate get() = points.first().day
    val end: LocalDate get() = points.last().day
    val lowFen = points.minOf { it.fen }
    val highFen = points.maxOf { it.fen }

    /** 横向位置（0 到 1）最近的那条记录。缺测日没有点，按日期距离算。 */
    fun nearest(fraction: Float): Int {
        val day = start.toEpochDay() + fraction.coerceIn(0f, 1f) * (end.toEpochDay() - start.toEpochDay())
        return points.indices.minBy { abs(points[it].day.toEpochDay() - day) }
    }

    /** BR-TEXT-13：摘要起点是窗口内首条记录。当前价不取折线尾点，统计值不拼进摘要。 */
    fun summary(
        currentFen: Long,
        texts: ProductTexts,
    ): String =
        texts.format(
            "price_trend.summary",
            mapOf(
                "start_date" to start.toString(),
                "current" to CouliFormat.moneySpoken(currentFen),
                "low" to CouliFormat.moneySpoken(lowFen),
            ),
        )
}

internal sealed interface TrendContent {
    data object Loading : TrendContent

    data object Consent : TrendContent

    data object Empty : TrendContent

    data class Ready(
        val trend: PriceTrend,
        val detailFen: Long? = null,
    ) : TrendContent

    data class Failed(
        val key: String = ProductDetailController.GENERIC_ERROR_KEY,
        val traceId: String? = null,
        /** 没有拿到统一外壳时的原因；有错误码时为 null。 */
        val transportKind: String? = null,
    ) : TrendContent
}

private const val WINDOW_DAYS = 30
private const val MIN_DAYS = 2
private const val SOURCE = "price_trend.source"
private val QUOTE_FIELDS = listOf("final_price_fen", "quoted_at")
private val sourceKeys = setOf(SOURCE, "$SOURCE.general", "$SOURCE.pdd", "$SOURCE.pdd.general")

internal fun JsonObject.amountFen(name: String): Long? =
    (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0L }

/**
 * 走势里的「当前」价。带着卡片进来的页面，卡上的报价可能是早先的，用展开时补查的详情价 [TrendContent.Ready.detailFen]；
 * 购买复核换成新报价后以页面上的为准，先前补查的、之后才到的都不再盖过它。
 */
internal fun TrendContent.Ready.currentFen(
    product: JsonObject,
    seed: JsonObject?,
): Long? {
    val requoted = seed == null || QUOTE_FIELDS.any { product[it] != seed[it] }
    return detailFen.takeUnless { requoted } ?: product.amountFen("final_price_fen")
}

/** 无券和拼多多的标题在折叠状态就要正确。 */
internal fun trendSuffix(
    platform: String,
    product: JsonObject,
): String {
    val group = if (platform == "pdd") ".pdd" else ""
    val general = if ((product.amountFen("coupon_fen") ?: 0L) > 0L) "" else ".general"
    return group + general
}

private fun point(raw: JsonObject): DailyPrice? {
    val day = raw.textOf("date")?.let(::parsedDay)
    val amount = raw.amountFen("final_price_fen")
    return if (day != null && amount != null) DailyPrice(day, amount) else null
}

private fun parsedDay(date: String): LocalDate? =
    try {
        LocalDate.parse(date)
    } catch (_: DateTimeParseException) {
        null
    }

/** 错包与空历史分开处理。来源只认接口枚举。最常见价由服务端统计，缺字段时不补算。 */
@Suppress("ReturnCount") // 逐项校验窗口、点列、首日和顺序，任何一项无效均不画图
internal fun decodeTrend(data: JsonObject): TrendContent {
    val invalid = TrendContent.Failed()
    if (data.textOf("status") == "no_data") return TrendContent.Empty
    if (data.textOf("status") != "ok" || data.amountFen("window_days") != WINDOW_DAYS.toLong()) return invalid
    val source = data.textOf("source_key")?.takeIf { it in sourceKeys } ?: return invalid
    val rows = data["points"] as? JsonArray ?: return invalid
    if (rows.size > WINDOW_DAYS) return invalid
    val points = rows.map { point(it as? JsonObject ?: return invalid) ?: return invalid }
    if (points.size < MIN_DAYS) return TrendContent.Empty
    val result = PriceTrend(points, source, data.amountFen("mode_price_fen"))
    val ordered = points.zipWithNext().all { (a, b) -> a.day < b.day }
    val window = result.end.toEpochDay() - result.start.toEpochDay()
    return if (ordered && window < WINDOW_DAYS && data.textOf("start_date") == result.start.toString()) {
        TrendContent.Ready(result)
    } else {
        invalid
    }
}
