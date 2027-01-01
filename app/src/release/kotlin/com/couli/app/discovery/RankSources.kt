package com.couli.app.discovery

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonObject

/** 正式构建只认配置下发的榜源。 */
@Composable
internal fun currentRankPlatforms(data: JsonObject?): List<String> = availableRanks(data)
