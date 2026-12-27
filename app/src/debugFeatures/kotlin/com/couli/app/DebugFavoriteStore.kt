package com.couli.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** 仅在本机假服务中使用。以已有的收藏样例起步，清除或删除后重读与分享选品同步，进程重启恢复。 */
internal class DebugFavoriteStore {
    private val original by lazy {
        val sample = checkNotNull(DebugFakeSearch.answer("/v1/me/favorites", null) { false })
        val data = Json.parseToJsonElement(sample.second).jsonObject
        val rows = data.getValue("items").jsonArray
        rows.map { it.jsonObject }
    }
    private val deleted = mutableSetOf<Pair<String, String>>()

    @Synchronized
    fun page(): String {
        val remaining = original.filterNot { it.ref() in deleted }
        return JsonObject(mapOf("items" to JsonArray(remaining), "next_cursor" to JsonNull)).toString()
    }

    @Synchronized
    fun remove(body: JsonObject): Boolean {
        val items = body["items"] as? JsonArray ?: return false
        val refs = items.mapNotNull { (it as? JsonObject)?.ref() }
        val valid = items.size in 1..MAX_ITEMS && refs.size == items.size
        if (valid) deleted.addAll(refs)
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
