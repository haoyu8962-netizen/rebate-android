package com.couli.core.agent

import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonObject

/**
 * 点购买时买不了的那一条提示（BR-PRICE-14、BR-PRICE-08 细则「搜相似商品」第 3–5 种）：历史里的卡不改，在对话末尾追加。[textKey]：那一句的键；
 * [refresh]：给不给【换一批】（只有 AI 找的商品有，用户自己粘贴的没有）；[action]：另一个按钮做什么。
 */
data class AgentGoneNotice(
    val textKey: String,
    val refresh: Boolean,
    val action: AgentClipAction,
) {
    companion object {
        private const val OFF_SHELF = 30141

        /** 京东这个商品转不了链：取不到标题按钮也不变，搜索框留空（与识别结果同一条）。 */
        private const val NOT_LINKABLE = 30121
        private const val NO_REBATE_KEY = "no_rebate.notice"

        /** [titled]：知道这件商品的标题，能拿它去搜；[recommended]：AI 找来的商品。 */
        fun of(
            code: Int,
            recommended: Boolean,
            titled: Boolean,
        ): AgentGoneNotice =
            AgentGoneNotice(
                textKey = if (code == OFF_SHELF || code == NOT_LINKABLE) "error.$code" else NO_REBATE_KEY,
                refresh = recommended,
                action = if (titled || code == NOT_LINKABLE) AgentClipAction.SEARCH_SIMILAR else AgentClipAction.SEARCH_BY_NAME,
            )
    }
}

/** 提示上【搜相似商品】【用商品名搜索】一次点击的渲染时票据。 */
data class AgentGoneTap(
    val controller: Long,
    val conversation: Long,
    val gone: Long,
)

/** 追加在对话末尾的一条提示（视图只展示）：不是 Agent 消息，没有 AI 标识与【赞】【踩】。[after]：排在第几轮对话之后（0 = 最前）。 */
@Suppress("LongParameterList") // 展示字段逐项
class AgentGoneView(
    val id: Long,
    /** 每说一次换一个：同一件再点一次不重复加，只把已有的这一条重新带到眼前。 */
    val told: Long,
    val text: String,
    val platformCode: String,
    val platformName: String,
    val title: String,
    /** 【换一批】；用户自己粘贴的商品、只读对话里为 null。 */
    val refresh: AgentChipTap?,
    val action: AgentClipAction,
    val search: AgentGoneTap,
    val after: Int,
) {
    val key: String get() = "gone-$id"

    override fun toString(): String = "AgentGoneView($id)"
}

/** 一条提示的内存状态（不落盘、不进日志、不发给 AI）。[word]：没有标题时【用商品名搜索】带过去的词。 */
@Suppress("LongParameterList") // 一条提示的内容逐项
internal class AgentGone(
    override val id: Long,
    val told: Long,
    override var anchor: Any?,
    val product: JsonObject,
    val word: String?,
    val code: Int,
    val recommended: Boolean,
) : AgentLocalBlock {
    val platform: String? get() = AgentJson.stringOf(product["platform"])
    val title: String get() = AgentJson.stringOf(product["title"])?.trim().orEmpty()

    /** 按平台和商品键认；有一边没有商品键（拼多多直链）时按同一个链接认。 */
    fun sameProduct(other: JsonObject): Boolean {
        val keyed = product.has(KEY) && other.has(KEY)
        val field = if (keyed) KEY else LINK
        return product.has(field) && product[field] == other[field] && platform == AgentJson.stringOf(other["platform"])
    }

    private fun JsonObject.has(field: String): Boolean = AgentJson.stringOf(this[field]) != null

    fun view(
        after: Int,
        page: AgentPageTicket,
        refresh: AgentChipTap?,
        platformName: (String) -> String,
    ): AgentGoneView {
        val notice = AgentGoneNotice.of(code, recommended, title.isNotEmpty())
        return AgentGoneView(
            id = id,
            told = told,
            text = DefaultTexts.text(notice.textKey).orEmpty(),
            platformCode = platform.orEmpty(),
            platformName = platform?.let(platformName).orEmpty(),
            title = title,
            refresh = refresh.takeIf { notice.refresh },
            action = notice.action,
            search = AgentGoneTap(page.controller, page.conversation, id),
            after = after,
        )
    }

    private companion object {
        const val KEY = "product_key"
        const val LINK = "link_id"
    }
}
