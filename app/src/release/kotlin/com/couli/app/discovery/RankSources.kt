package com.couli.app.discovery

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonObject

/** 正式构建只认配置下发的榜源和当前平台状态。 */
@Composable
internal fun currentRankPlatforms(
    data: JsonObject?,
    status: (String) -> String?,
): List<String> = availableRanks(data, status)
