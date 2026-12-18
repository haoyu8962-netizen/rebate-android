package com.couli.core.me

import com.couli.core.router.AppVersion
import java.net.URI
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Only public, read-only destinations. No generic route, web content or image loader. */
data class MoreService(
    val title: String,
    val route: String,
    val params: JsonObject,
    val expiresAt: Long,
)

/** BR-TEXT-28/29/30. The server applies audience rules. Recheck time, version and target locally. */
object MoreServices {
    private const val MAX_ITEMS = 12
    private const val COLUMNS = 4
    private const val MAX_TITLE = 6
    private const val MAX_ICON_URL = 2048
    private const val MILLIS = 1000L
    private val hash = Regex("[0-9a-f]{64}")
    private val article = Regex("[A-Za-z0-9_-]{1,64}")
    private val keys = setOf("title", "icon", "action", "start_at", "end_at", "badge")
    private val targets = setOf("Search", "Help", "Rules", "Notice")

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement?.number(): Int? = (this as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private fun supports(
        minimum: JsonElement?,
        app: String,
    ): Boolean {
        if (minimum == null) return true
        val required = (minimum as? JsonObject)?.get("android").text()
        return required != null && AppVersion.atLeast(app, required)
    }

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun boundIcon(icon: JsonObject?): Boolean {
        if (icon == null || icon.keys != setOf("url", "sha256")) return false
        val digest = icon["sha256"].text()?.takeIf(hash::matches) ?: return false
        val url = icon["url"].text()?.takeIf { it.length <= MAX_ICON_URL } ?: return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath.substringAfterLast('/') in setOf("$digest.png", "$digest.svg")
    }

    private data class Window(
        val from: Long,
        val until: Long,
    )

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun window(
        value: JsonObject,
        parent: Window,
        now: Long,
    ): Window? {
        // 下发的时间带 +08:00（BR-TEXT-29）；Instant.parse 在 Android 13 及以下只认 Z 结尾，会把带排期的条目全部丢掉
        fun time(key: String): Long? =
            runCatching { OffsetDateTime.parse(value[key].text().orEmpty()).toInstant().toEpochMilli() }.getOrNull()
        val start = if ("start_at" in value) time("start_at") ?: return null else parent.from
        val end = if ("end_at" in value) time("end_at") ?: return null else parent.until
        if (start < parent.from || end > parent.until || now !in start until end) return null
        return Window(start, end)
    }

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun targetParams(
        route: String,
        action: JsonObject,
    ): JsonObject? {
        if (action.keys.any { it != "route" && it != "params" }) return null
        val params = (action["params"] ?: JsonObject(emptyMap())) as? JsonObject ?: return null
        if (params.isEmpty()) return params
        if (route != "Help" && route != "Notice") return null
        return params.takeIf { it.keys == setOf("article_id") && article.matches(it["article_id"].text().orEmpty()) }
    }

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun service(
        item: JsonObject,
        section: Window,
        now: Long,
        routes: Set<String>,
    ): MoreService? {
        if (item.keys.any { it !in keys } || !boundIcon(item["icon"] as? JsonObject)) return null
        val title = item["title"].text()?.trim() ?: return null
        if (title.codePointCount(0, title.length) !in 1..MAX_TITLE || title.any(Char::isISOControl)) return null
        val action = item["action"] as? JsonObject ?: return null
        val route = action["route"].text()?.takeIf { it in targets && it in routes } ?: return null
        val params = targetParams(route, action) ?: return null
        val range = window(item, section, now) ?: return null
        return MoreService(title, route, params, range.until)
    }

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun grid(
        section: JsonObject,
        appVersion: String,
    ): JsonArray? {
        if (section["id"].text() != "more_services" || section["type"].text() != "icon_grid") return null
        if (section["version"].number() != 1 || !supports(section["min_app_version"], appVersion)) return null
        val props = (section["props"] ?: JsonObject(emptyMap())) as? JsonObject ?: return null
        if ("columns" in props && props["columns"].number() != COLUMNS) return null
        val source = section["data_source"] as? JsonObject ?: return null
        if (source["kind"].text() != "static") return null
        return (source["items"] as? JsonArray)?.takeIf { it.size in 1..MAX_ITEMS }
    }

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    fun read(
        data: JsonElement?,
        routes: Set<String>,
        appVersion: String,
        now: Long,
    ): List<MoreService> {
        val page = data as? JsonObject ?: return emptyList()
        if (page["page_key"].text() != "me" || (page["version"].number() ?: 0) < 1) return emptyList()
        val ttl = page["ttl_sec"].number()?.takeIf { it > 0 } ?: return emptyList()
        val section = (page["sections"] as? JsonArray)?.singleOrNull() as? JsonObject ?: return emptyList()
        val items = grid(section, appVersion) ?: return emptyList()
        val range = window(section, Window(Long.MIN_VALUE, Long.MAX_VALUE), now) ?: return emptyList()
        return items
            .mapNotNull { (it as? JsonObject)?.let { row -> service(row, range, now, routes) } }
            .distinctBy { it.route to it.params }
            .distinctBy { it.title }
            .map { it.copy(expiresAt = minOf(it.expiresAt, now + ttl * MILLIS)) }
    }
}
