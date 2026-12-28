package com.couli.app.discovery

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.couli.app.DebugRankPreview
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 仅在取榜处提供本次预览的频道集合，不将样例写入 ConfigStore 或改变购买状态。 */
@Composable
internal fun currentRankPlatforms(
    data: JsonObject?,
    status: (String) -> String?,
): List<String> {
    val demo = DebugRankPreview.fixture(LocalContext.current)
    val config =
        demo?.let {
            val platforms = JsonArray(it.platforms.map(::JsonPrimitive))
            JsonObject(mapOf("features" to JsonObject(mapOf("rank_platforms" to platforms))))
        } ?: data
    return availableRanks(config, status)
}
