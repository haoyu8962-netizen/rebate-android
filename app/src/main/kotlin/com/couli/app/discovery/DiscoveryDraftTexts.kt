package com.couli.app.discovery

import com.couli.app.search.SearchDraftTexts

/** TODO(N-27) 缺失键集中在这里，契约补齐后删除草稿。 */
internal object DiscoveryDraftTexts {
    private val drafts =
        mapOf(
            "discovery.hot" to "平台热销榜",
            "discovery.all" to "全部",
            "discovery.back" to "返回",
            "discovery.loading" to "正在加载…",
            "discovery.unavailable" to "当前平台暂无热销榜",
            "discovery.error" to "加载失败，请重试",
            "discovery.expired" to "列表已更新，请重新加载",
            "discovery.refresh" to "重新加载",
            "discovery.empty_rank" to "暂无上榜商品",
            "discovery.more" to "加载更多",
            "discovery.end" to "已经到底了",
        )

    fun text(key: String): String = SearchDraftTexts.text(key).ifBlank { drafts[key].orEmpty() }

    fun sales(
        platform: String,
        value: String,
    ): String =
        SearchDraftTexts.format(
            if (platform == "taobao") "rank.sales.tb" else "rank.sales.neutral",
            mapOf("sales" to value),
        )
}
