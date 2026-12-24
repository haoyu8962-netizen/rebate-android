package com.couli.app.routing

import com.couli.feature.search.SearchExclusion
import com.couli.generated.NoRebateCause
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 【搜相似商品】【看看相似商品】的原商品：打开的搜索页要把它从结果里去掉（BR-PRICE-08）。Search 的路由参数只有 q、platform，原商品只在进程内
 * 经这里交给那一页；进程被回收后重开的页面没有这份记录，不再过滤。只在主线程用。
 */
class SimilarOrigins {
    private class Waiting(
        val q: String?,
        val platform: String?,
        val exclusion: SearchExclusion,
    )

    private var waiting: Waiting? = null
    private val claimed = mutableMapOf<String, SearchExclusion?>()

    /** 马上要以 [params] 为 [product] 打开搜索页。没有参数的是普通打开搜索（如「重新搜索」），不登记。 */
    fun put(
        product: JsonObject,
        params: JsonObject,
    ) {
        val key = product.text("product_key")
        val q = params.text("q")
        waiting =
            if (key == null || params.isEmpty()) {
                null
            } else {
                Waiting(q, params.text("platform"), SearchExclusion(key, onlyKeyword = if (unavailable(product)) null else q.orEmpty()))
            }
    }

    /** 搜索页 [entryId]（参数 [q]、[platform]）认领自己的原商品；第一次问就定下来，之后给同一份。 */
    fun claim(
        entryId: String?,
        q: String?,
        platform: String?,
    ): SearchExclusion? {
        val id = entryId ?: return null
        if (id !in claimed) {
            val mine = waiting?.takeIf { it.q == q && it.platform == platform }
            if (mine != null) waiting = null
            claimed[id] = mine?.exclusion
        }
        return claimed[id]
    }

    /** 回退栈里已不存在的条目不再保留。 */
    fun retain(ids: Set<String>) {
        claimed.keys.retainAll(ids)
    }

    /** 商品本身下架或没有返利（判定条件见 BR-PRICE-08 细则「搜相似商品」，不认识的原因按没有处理）；比价无返利只是那一次点击的结论，不算。 */
    private fun unavailable(product: JsonObject): Boolean =
        product.text("availability") == "off_shelf" ||
            (
                product.text("rebate_basis") == "no_rebate" &&
                    NoRebateCause.known.none { it.raw == product.text("no_rebate_cause") } &&
                    (product["tlj"] ?: JsonNull) == JsonNull
            )

    private fun JsonObject.text(name: String): String? =
        (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotEmpty)
}
