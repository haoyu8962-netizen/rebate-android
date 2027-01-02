package com.couli.app.discovery

import com.couli.app.search.SearchDraftTexts
import com.couli.core.clientcore.TextTable

/** TODO(N-27) 缺失键集中在这里，契约补齐后删除草稿。 */
internal object DiscoveryDraftTexts {
    val DRAFTS =
        mapOf(
            "discovery.hot" to "热销榜",
            "discovery.all" to "全部",
            "discovery.back" to "返回",
            "discovery.loading" to "正在加载…",
            "discovery.unavailable" to "当前平台暂无热销榜",
            "discovery.error" to "加载失败，请重试",
            "discovery.expired" to "列表已更新，请重新加载",
            "discovery.refresh" to "重新加载",
            "list.no_more" to "没有更多了",
            "favorites.unavailable.notice" to "有 {count} 件收藏的商品暂时看不到",
            "favorites.delete_confirm.title" to "从收藏夹删除选中的 {n} 件商品？",
            "rank.position" to "第 {n} 名",
            "rank.empty.title" to "这个类目暂无榜单数据",
            "rank.empty.desc" to "换个类目或平台看看",
            "rank.empty.all_categories" to "看全部类目",
        )

    private val TABLE = TextTable({ SearchDraftTexts.DRAFTS[it] ?: DRAFTS[it] })

    /** 契约字典在前，搜索草稿表与本表在后；下发的文字先于它们（[TextTable]，BR-TEXT-12）。缺键返回空串。 */
    fun text(key: String): String = TABLE.text(key)

    fun count(
        key: String,
        count: Int,
    ): String {
        val variable = if (key == "favorites.unavailable.notice") "count" else "n"
        return TABLE.format(key, mapOf(variable to count.toString()))
    }

    fun sales(
        platform: String,
        value: String,
    ): String =
        SearchDraftTexts.format(
            if (platform == "taobao") "rank.sales.tb" else "rank.sales.neutral",
            mapOf("sales" to value),
        )
}
