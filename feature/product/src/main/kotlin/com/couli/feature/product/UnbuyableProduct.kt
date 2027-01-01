package com.couli.feature.product

import com.couli.generated.Availability
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * 买不了的商品（BR-PRICE-14 下架、BR-PRICE-08 平台不支持给它返利）：在商品上按下架记（availability=off_shelf，购买、分享、收藏都按它关掉），原因的错误码
 * 另记在客户端字段里。两种的排法一样，只有那句原因不同。
 */
object UnbuyableProduct {
    /**
     * 进页就没有返利（BR-PRICE-08 细则「无返利不出卡」）时记的码，与点购买时联盟答不可推广同一个（BR-TEXT-14 表 A）。它有自己的一屏
     * （[ProductPhase.NO_REBATE]），不按下架标。
     */
    const val NO_REBATE = 30148

    /** 客户端字段（不来自接口，不上送）。 */
    private const val CODE = "client_unbuyable_code"

    fun mark(
        product: JsonObject,
        code: Int,
    ): JsonObject = JsonObject(product + mapOf("availability" to JsonPrimitive(Availability.OFF_SHELF.raw), CODE to JsonPrimitive(code)))

    /** 买不了时的错误码；接口直接说下架的按 30141，能买的为 null。 */
    fun code(product: JsonObject): Int? =
        if (product.textOf("availability") == Availability.OFF_SHELF.raw) {
            (product[CODE] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: ProductDetailController.OFF_SHELF
        } else {
            null
        }
}
