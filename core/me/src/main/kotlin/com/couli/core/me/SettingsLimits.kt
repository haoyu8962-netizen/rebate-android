package com.couli.core.me

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 昵称的长度和每月次数（`/v1/config` 的 `nickname`，取值只按 BR-ID-39）。只用来写说明、计数和判断长度；次数用没用完由服务端答。 */
data class NicknameLimits(
    val shortest: Int,
    val longest: Int,
    val monthlyLimit: Int,
) {
    companion object {
        /** 三项都是正整数、最短不超过最长才算取到；缺一项或不合法时整块不用（null）。 */
        @Suppress("ReturnCount") // 三项逐项核对
        fun of(config: JsonObject?): NicknameLimits? {
            val block = config?.get("nickname") as? JsonObject ?: return null
            val min = positive(block["min_len"]) ?: return null
            val max = positive(block["max_len"]) ?: return null
            val monthly = positive(block["monthly_limit"]) ?: return null
            return NicknameLimits(min, max, monthly).takeIf { min <= max }
        }

        private fun positive(value: JsonElement?): Int? =
            (value as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.content
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
    }
}

/** 自助换号开关的客户端副本（BR-ID-06 细则）：只用于展示，能不能换以服务端为准。 */
object PhoneChangeSwitch {
    private const val KEY = "account.phone_change_enabled"

    /** 只有明确的布尔 false 才算关；没有这个键、值不是布尔，都按开启。 */
    fun isOn(config: JsonObject?): Boolean {
        val flags = (config?.get("features") as? JsonObject)?.get("flags") as? JsonObject
        val value = (flags?.get(KEY) as? JsonPrimitive)?.takeIf { !it.isString }
        return value?.content?.toBooleanStrictOrNull() != false
    }
}
