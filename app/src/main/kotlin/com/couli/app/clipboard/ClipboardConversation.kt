package com.couli.app.clipboard

import com.couli.app.search.SearchDraftTexts
import com.couli.core.clipboard.ClipboardCandidate
import com.couli.core.clipboard.ClipboardCandidates
import com.couli.core.clipboard.ClipboardText
import com.couli.core.clipboard.ClipboardTitlePolicy
import com.couli.core.clipboard.ParseFailure
import com.couli.core.clipboard.ParseNotice
import com.couli.core.clipboard.ParseNotices
import com.couli.core.clipboard.ParseResultAction
import com.couli.core.clipboard.ParseSubject
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.RebateKind
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 在对话里显示识别结果的页面（AI 助手页，BR-ID-16）：读取、提取、上传与结果的取舍都在 [AppClipboard]，这里只管显示。结果只进发起时的那段
 * 对话（[current]），换了对话或账号就丢弃。
 */
internal interface ClipboardConversation {
    /** 此刻是哪一段对话；没有对话时为 null。变了要告诉 [AppClipboard.onConversationChanged]。 */
    fun current(): Any?

    /** 此刻能显示结果；不能时不读剪贴板、不上传。 */
    fun accepts(): Boolean

    /** 新占一块，先显示加载；此刻显示不了时为 null。 */
    fun begin(): Long?

    /** 重试这一块；已不在时返回 false。 */
    fun resume(block: Long): Boolean

    fun show(
        block: Long,
        result: ConversationResult,
    )

    /** 查询作废：拿掉加载。 */
    fun cancel(block: Long)
}

/** 一次粘贴或识别的全部结果。[count]：复制内容里有几件商品。 */
internal class ConversationResult(
    val items: List<ConversationItem>,
    val count: Int,
    val manual: Boolean,
)

/** 一条结果：[item] 的 notice 为 null 时出卡。[open] 为 null 表示这张卡不能进详情。 */
internal class ConversationItem(
    val item: LookupItem,
    val open: ((JsonObject) -> Unit)?,
    val act: () -> Unit,
)

/** 一条结果对应的那份提交。原文的其余部分不留。 */
internal data class LookupSource(
    /** 抽出的链接或口令。 */
    val raw: String?,
    val platform: String?,
    /** 分享文案里最小化后的商品名。 */
    val title: String?,
    /** 【用商品名搜索】带过去的词；没有商品名时为 null。 */
    val prefill: String?,
)

internal fun AppClipboard.sourceOf(entry: ClipboardCandidates.Entry): LookupSource =
    LookupSource(entry.candidate?.raw, entry.candidate?.platform, quotedIn(entry), nameIn(entry))

private fun AppClipboard.quotedIn(entry: ClipboardCandidates.Entry): String? =
    ClipboardTitlePolicy.minimize(ClipboardText.quotedTitle(entry.text), rules(), shareDomains())

/**
 * 这一条里的商品名（BR-TEXT-14 表 A 30132）：口令取「」内或首行，链接只取「」内——链接前后的字多半是聊天内容。
 * 本机什么都没认出来时没有条目，也就不会把普通文字带去搜索。平台的识别关着的那一条同样只取「」内。
 */
internal fun AppClipboard.nameIn(entry: ClipboardCandidates.Entry): String? {
    val token = entry.candidate?.kindRaw == ClipboardCandidate.KIND_TPWD
    val name = if (token) ClipboardText.localPrefill(entry.text, rules(), shareDomains()) else quotedIn(entry)
    return name?.take(SEARCH_WORD_MAX)
}

/** 一条结果 → 出卡，或一句话加按钮（[ParseNotices]）。首页查返利与对话页同一套说法；[number] 是用户提交的第几条。 */
@Suppress("LongParameterList") // 一条结果的事实逐项
internal fun AppClipboard.lookupItem(
    card: JsonObject?,
    code: Int?,
    source: LookupSource?,
    number: Int? = null,
    failure: ParseFailure? = null,
    traceId: String? = null,
): LookupItem {
    val platform = card?.let { (it["platform"] as? JsonPrimitive)?.content } ?: source?.platform
    val named = (card?.get("title") as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
    val title = named ?: source?.title
    val notice =
        ParseNotices.of(
            ParseSubject(
                errorCode = code,
                failure = failure,
                card = card,
                noRebate =
                    card != null && ProductCardMapper
                        .map(card, SearchDraftTexts)
                        .data.rebate.kind == RebateKind.NONE,
                platform = platform,
                platformUnsupported = platform?.let(purchaseStatus) == ProductCardMapper.PURCHASE_NOT_LAUNCHED,
                title = title,
                link = source?.raw,
                traceId = traceId,
            ),
        )
    return LookupItem(number, card, notice, title, platform, title ?: source?.prefill)
}

/** 没有发请求就有结论的那一句：认不出（30132），或平台的识别关着（30131）。[prefill] 是【用商品名搜索】带过去的词。 */
internal fun localNotice(
    code: Int,
    prefill: String?,
): LookupItem {
    val notice: ParseNotice? = ParseNotices.of(ParseSubject(errorCode = code))
    return LookupItem(null, null, notice, null, null, prefill)
}

/** 标题和主图都没有的卡看不出是哪件商品，不出卡，按识别不了说（BR-PRICE-08 细则「残缺卡不出」）。 */
internal fun codeOf(
    card: JsonObject?,
    code: Int?,
): Int? {
    if (code != null || card == null) return code
    val nameless = listOf("title", "image").all { (card[it] as? JsonPrimitive)?.content.isNullOrBlank() }
    return if (nameless) ParseResultAction.UNRECOGNIZED else null
}

/** 搜索页参数 q 的长度上限。 */
private const val SEARCH_WORD_MAX = 100
