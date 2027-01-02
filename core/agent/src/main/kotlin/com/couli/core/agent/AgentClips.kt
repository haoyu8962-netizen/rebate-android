package com.couli.core.agent

import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 不出卡的一条带的按钮。 */
enum class AgentClipAction(
    /** 按钮文字的键。 */
    val textKey: String,
) {
    SEARCH_BY_NAME("clipboard.search_by_name"),
    SEARCH_SIMILAR("btn.search_similar"),
    RETRY("state.retry"),
}

/**
 * 粘贴或识别得到的一条：[product] 不为 null 时出卡，否则只说 [text] 这一句（[detail] 是它下面的补充）。[open]：点卡看详情，不能看时为 null；
 * [act]：句子后面那个按钮做的事。打开哪一页、能不能重试都由给出结果的剪贴板识别判断，这里只在块还在、页面可见时转交。[prefill]：出卡而点购买时
 * 买不了、又没有标题时，【用商品名搜索】带过去的词。
 */
@Suppress("LongParameterList") // 一条结果的展示与两个动作逐项
class AgentClipItem(
    val product: JsonObject? = null,
    val title: String? = null,
    val text: String = "",
    val detail: String? = null,
    val action: AgentClipAction? = null,
    val open: ((JsonObject) -> Unit)? = null,
    val act: () -> Unit = {},
    val prefill: String? = null,
)

/** 结果块里一次点击的渲染时票据：块、第几条、块内容的版本（重试之后旧按钮失效）。 */
data class AgentClipTap(
    val controller: Long,
    val conversation: Long,
    val clip: Long,
    val version: Long,
    val index: Int,
)

/** 结果块里的一条（视图只展示）。[open]、[act] 为 null 表示不能点。 */
@Suppress("LongParameterList") // 展示字段逐项
class AgentClipItemView(
    val product: AgentProductView?,
    val title: String?,
    val text: String,
    val detail: String?,
    val action: AgentClipAction?,
    val open: AgentClipTap?,
    val act: AgentClipTap?,
)

/**
 * 本机查返利的一块（BR-ID-16、BR-AI-15 细则）：不是 Agent 消息，不带 AI 标识与佣金披露，不进发给 AI 的内容。[after]：排在第几轮对话之后（0 = 最前）。
 */
@Suppress("LongParameterList") // 展示字段逐项
class AgentClipView(
    val id: Long,
    val version: Long,
    val title: String,
    val loading: Boolean,
    /** 用户自己点【粘贴查返利】（或重试）得到的；回到本页自动识别的为 false。 */
    val manual: Boolean,
    val items: List<AgentClipItemView>,
    val footerKeys: List<String>,
    val after: Int,
) {
    val key: String get() = AgentClips.runOf(id)

    override fun toString(): String = "AgentClipView($id, items=${items.size})"
}

/** 对话列表里从上到下的一项：一轮对话、一块本机查返利的结果，或一条买不了的提示。 */
sealed interface AgentFeedItem {
    val key: String

    class Turn(
        val turn: AgentTurnView,
    ) : AgentFeedItem {
        override val key: String get() = turn.key
    }

    class Clip(
        val clip: AgentClipView,
    ) : AgentFeedItem {
        override val key: String get() = clip.key
    }

    class Gone(
        val gone: AgentGoneView,
    ) : AgentFeedItem {
        override val key: String get() = gone.key
    }
}

/** 只在本机、插在对话轮次之间的一块。[anchor]：它出现时最后一轮对话，没有为 null。 */
internal interface AgentLocalBlock {
    val id: Long
    var anchor: Any?
}

/** 一块结果的内存状态（不落盘、不进日志）。 */
internal class AgentClip(
    override val id: Long,
    override var anchor: Any?,
) : AgentLocalBlock {
    var manual = true
    var items: List<AgentClipItem> = emptyList()

    /** 复制内容里有几件商品（来源行用）。 */
    var count = 1
    var loading = false
    var version = 0L
}

/**
 * 对话里只在本机的块（查返利的结果、买不了的提示），按出现先后排，编号也按先后递增。编号进程内唯一：换号、换对话之后到达的结果对不上任何一块，
 * 直接丢弃。只在主线程使用。
 */
internal class AgentClips {
    private val blocks = mutableListOf<AgentLocalBlock>()

    val all: List<AgentClip> get() = blocks.filterIsInstance<AgentClip>()

    val gone: List<AgentGone> get() = blocks.filterIsInstance<AgentGone>()

    fun find(id: Long): AgentClip? = all.firstOrNull { it.id == id }

    /** 在对话末尾说 [product] 买不了；末尾已经是同一件就不再加，原地换成这一次点的那张卡、重新说一次。[anchor]：此刻最后一轮对话。 */
    fun refuse(
        anchor: Any?,
        product: JsonObject,
        word: String?,
        code: Int,
        recommended: Boolean,
    ) {
        val told = IDS.incrementAndGet()
        val last = (blocks.lastOrNull() as? AgentGone)?.takeIf { it.anchor === anchor && it.sameProduct(product) }
        if (last != null) blocks -= last
        blocks += AgentGone(last?.id ?: told, told, anchor, product, word, code, recommended)
    }

    /** 新的一块，先显示加载；还没有结果就被取消时整块拿掉。 */
    fun begin(anchor: Any?): Long {
        val clip = AgentClip(IDS.incrementAndGet(), anchor)
        clip.loading = true
        blocks += clip
        return clip.id
    }

    /** 重试：原地换成加载，结果没回来就被取消时恢复成重试前的样子。 */
    fun resume(id: Long): Boolean {
        val clip = find(id)?.takeUnless { it.loading } ?: return false
        clip.loading = true
        clip.manual = true
        clip.version += 1
        return true
    }

    /** 第 [id] 块出结果；那一块已不在时丢弃。 */
    fun show(
        id: Long,
        items: List<AgentClipItem>,
        count: Int,
        manual: Boolean,
    ): Boolean {
        val clip = find(id)?.takeIf { it.loading && items.isNotEmpty() } ?: return cancel(id)
        clip.items = items
        clip.count = count
        clip.manual = manual
        clip.loading = false
        clip.version += 1
        return true
    }

    /** 查询作废：第一次就没有结果的拿掉，重试中的恢复原样（内容没换过，版本也退回 [resume] 之前的）。 */
    fun cancel(id: Long): Boolean {
        val clip = find(id)?.takeIf { it.loading } ?: return false
        if (clip.items.isEmpty()) blocks -= clip else clip.version -= 1
        clip.loading = false
        return true
    }

    /** 购买结果更新了第 [index] 条的商品。 */
    fun update(
        clip: AgentClip,
        index: Int,
        product: JsonObject,
    ) {
        clip.items = clip.items.mapIndexed { i, item -> if (i == index) item.withProduct(product) else item }
    }

    /** 对话轮次从 [old] 变成 [new]：原来排在某一轮后面、而那一轮不在了的块，改排到它前面还在的那一轮之后。 */
    fun turnsChanged(
        old: List<Any>,
        new: List<Any>,
    ) {
        for (block in blocks) {
            val anchor = block.anchor
            if (anchor == null || new.any { it === anchor }) continue
            block.anchor = old.take(old.indexOfFirst { it === anchor } + 1).lastOrNull { kept -> new.any { it === kept } }
        }
    }

    fun clear() = blocks.clear()

    companion object {
        private val IDS = AtomicLong(0)
        private const val RUN_PREFIX = "clip-"

        /** 这一块在购买票据与列表里的编号（不与对话轮次的编号重合）。 */
        fun runOf(id: Long): String = RUN_PREFIX + id

        fun idOf(run: String): Long? = run.takeIf { it.startsWith(RUN_PREFIX) }?.removePrefix(RUN_PREFIX)?.toLongOrNull()

        private fun AgentClipItem.withProduct(product: JsonObject) =
            AgentClipItem(
                product = product,
                title = title,
                text = text,
                detail = detail,
                action = action,
                open = open,
                act = act,
                prefill = prefill,
            )
    }
}

/** 结果块的展示：卡片的购买票据用块与条目的编号认，不用服务端的 card_id（几次粘贴的结果之间可能相同）。 */
internal object AgentClipViews {
    const val CARD_ID = "card_id"

    fun of(
        clip: AgentClip,
        after: Int,
        page: AgentPageTicket,
        epoch: Long,
    ): AgentClipView {
        val run = AgentClips.runOf(clip.id)
        val items = if (clip.loading) emptyList() else clip.items
        return AgentClipView(
            id = clip.id,
            version = clip.version,
            title =
                if (clip.count > 1 && !clip.loading) {
                    AgentDraftTexts.format("clipboard.sheet.title_multi", mapOf("count" to clip.count.toString()))
                } else {
                    AgentDraftTexts.text("clipboard.sheet.title")
                },
            loading = clip.loading,
            manual = clip.manual,
            items =
                items.mapIndexed { i, item ->
                    val tap = AgentClipTap(page.controller, page.conversation, clip.id, clip.version, i)
                    AgentClipItemView(
                        product = item.product?.let { product(it, run, clip.version, i, page, epoch) },
                        // 只有几件一起查时才要说是哪一件
                        title = item.title?.takeIf { items.size > 1 },
                        text = item.text,
                        detail = item.detail,
                        action = item.action,
                        open = tap.takeIf { item.open != null },
                        act = tap.takeIf { item.action != null },
                    )
                },
            footerKeys = AgentDisclaimers.ofGroup(items.mapNotNull { it.product }, recommended = false),
            after = after,
        )
    }

    @Suppress("LongParameterList") // 购买票据逐项
    private fun product(
        card: JsonObject,
        run: String,
        version: Long,
        index: Int,
        page: AgentPageTicket,
        epoch: Long,
    ): AgentProductView {
        val item = index.toString()
        val json = JsonObject(card + (CARD_ID to JsonPrimitive(item)))
        return AgentProductView(
            json = json,
            detail = null,
            buy =
                AgentJson.stringOf(card["link_id"])?.let {
                    AgentBuyTap(page.controller, page.conversation, run, run, item, it, json, epoch, version)
                },
            refresh = null,
            couponGone = AgentJson.stringOf(card["availability"]) == COUPON_GONE,
            quotedNote =
                AgentQuotedTime.of(AgentJson.stringOf(card["quoted_at"]), AgentJson.intOf(card["age_sec"]))?.let {
                    AgentDraftTexts.format("agent.card.quoted_at", mapOf("time" to it))
                },
            infoKeys = AgentDisclaimers.ofCard(card, recommended = false),
        )
    }

    private const val COUPON_GONE = "coupon_gone"
}
