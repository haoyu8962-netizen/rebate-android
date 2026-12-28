package com.couli.app

import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** 仅在本机假服务中使用。以已有的收藏样例起步，清除或删除后重读与分享选品同步，进程重启恢复。 */
internal class DebugFavoriteStore {
    private val rows by lazy {
        val sample = checkNotNull(DebugFakeSearch.answer("/v1/me/favorites", null) { false })
        val data = Json.parseToJsonElement(sample.second).jsonObject
        val rows = data.getValue("items").jsonArray
        rows.map { it.jsonObject }.toMutableList()
    }

    @Synchronized
    fun contains(
        platform: String,
        key: String,
    ): Boolean = rows.any { it.ref() == (platform to key) }

    @Synchronized
    fun update(
        platform: String,
        key: String,
        product: JsonObject?,
        add: Boolean,
    ): String? {
        val ref = platform to key
        if (!add) {
            rows.removeAll { it.ref() == ref }
            return "{}"
        }
        return product?.takeIf { it.ref() == ref }?.let { save(platform, key, it) }
    }

    private fun save(
        platform: String,
        key: String,
        product: JsonObject,
    ): String {
        val saved = rows.firstOrNull { it.ref() == (platform to key) }
        val record =
            mapOf(
                "platform" to JsonPrimitive(platform),
                "product_key" to JsonPrimitive(key),
                "favorited_at" to (saved?.get("favorited_at") ?: JsonPrimitive(Instant.now().toString())),
            )
        if (saved == null) {
            val card = JsonObject(product.toMap() - "favorited" - "images")
            rows.add(0, JsonObject(record + mapOf("invalid" to JsonPrimitive(false), "product_card" to card)))
        }
        return JsonObject(record).toString()
    }

    @Synchronized
    fun page(): String = JsonObject(mapOf("items" to JsonArray(rows), "next_cursor" to JsonNull)).toString()

    @Synchronized
    fun remove(body: JsonObject): Boolean {
        val items = body["items"] as? JsonArray ?: return false
        val refs = items.mapNotNull { (it as? JsonObject)?.ref() }
        val valid = items.size in 1..MAX_ITEMS && refs.size == items.size
        if (valid) rows.removeAll { it.ref() in refs }
        return valid
    }

    private fun JsonObject.ref(): Pair<String, String>? {
        val platform = (get("platform") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val key = (get("product_key") as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (platform.isNullOrBlank() || key.isNullOrBlank()) null else platform to key
    }

    private companion object {
        const val MAX_ITEMS = 100
    }
}
