package com.couli.app.trade

import com.couli.feature.trade.PurchaseGuide
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * /v1/config 里的购买说明（04 §10.1）：auth_tips.<platform> 一段文字（一行一条）或一组文字；jump_tip.<platform>.claims_enabled 布尔。
 * 契约没有限定形状，认不出的都按没有配置：授权说明用包内的，开关算关。
 */
internal class ConfigPurchaseGuide(
    private val config: () -> JsonObject?,
) : PurchaseGuide {
    override fun authTips(platform: String): List<String> =
        when (val tips = section("auth_tips")?.get(platform)) {
            is JsonArray -> tips.mapNotNull { it.string() }
            else -> tips.string()?.lines().orEmpty()
        }.map(String::trim).filter(String::isNotEmpty)

    override fun claimsEnabled(platform: String): Boolean {
        val enabled = (section("jump_tip")?.get(platform) as? JsonObject)?.get("claims_enabled") as? JsonPrimitive
        return enabled?.takeIf { !it.isString }?.booleanOrNull == true
    }

    private fun section(key: String): JsonObject? = config()?.get(key) as? JsonObject

    private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
}
