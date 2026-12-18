package com.couli.feature.home

import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** 本机再次过滤投放时间。到第一张有效素材截止或页面过期时，旧位整体撤下。 */
internal data class SearchPlacement(
    val raw: JsonObject,
    val end: Long,
)

private const val MS_PER_SECOND = 1000L

private fun JsonObject.bound(
    name: String,
    fallback: Long,
): Long? {
    if (name !in this) return fallback
    val raw = (this[name] as? JsonPrimitive)?.content
    // 下发的时间带 +08:00（BR-TEXT-29）；Instant.parse 在 Android 13 及以下只认 Z 结尾，会把排期全部当成读不懂
    return runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
}

private fun JsonObject.activeEnd(now: Long): Long? {
    val start = bound("start_at", Long.MIN_VALUE)
    val end = bound("end_at", Long.MAX_VALUE)
    return end?.takeIf { start != null && now >= start && now < it }
}

@Suppress("ReturnCount") // 页、区块、素材逐级校验，不对异常时间做默认放行
internal fun activePlacement(
    raw: JsonObject,
    now: Long,
): SearchPlacement? {
    val ttl = (raw["ttl_sec"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 } ?: return null
    val section = (raw["sections"] as? JsonArray)?.singleOrNull() as? JsonObject ?: return null
    var end = minOf(section.activeEnd(now) ?: return null, now + ttl * MS_PER_SECOND)
    val source = section["data_source"] as? JsonObject ?: return null
    val items = source["items"] as? JsonArray ?: return SearchPlacement(raw, end)
    val live =
        items.filter { item ->
            val deadline = (item as? JsonObject)?.activeEnd(now) ?: return@filter false
            end = minOf(end, deadline)
            true
        }
    val filtered = JsonObject(source + ("items" to JsonArray(live)))
    val visible = JsonObject(section + ("data_source" to filtered))
    return SearchPlacement(JsonObject(raw + ("sections" to JsonArray(listOf(visible)))), end)
}
