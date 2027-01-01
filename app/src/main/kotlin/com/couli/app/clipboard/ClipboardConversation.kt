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

    /** 此刻能显示结果；不能时不读剪贴板、不上传。变得不能了也要告诉 [AppClipboard.onConversationChanged]。 */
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
data class LookupSource(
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

/** 这次运行里已经知道这件商品买不了时的错误码（[AppClipboard.unbuyable]）；没记过为 null。 */
internal fun AppClipboard.unbuyableCode(
    platform: String?,
    key: String?,
): Int? = if (platform.isNullOrBlank() || key.isNullOrBlank()) null else unbuyable?.code(platform, key)

internal fun AppClipboard.unbuyableCode(card: JsonObject): Int? = unbuyableCode(card.text("platform"), card.text("product_key"))

/**
 * 识别结果说这件商品买不了（已下架、暂无返利、转不了链）就记下来（BR-PRICE-14、BR-PRICE-08）：之后哪个入口再遇到它都不出卡。[session] 是发请求
 * 那一刻的登录（[com.couli.app.trade.UnbuyableProducts.session]）。没有卡就不知道是哪一件，不记。
 */
internal fun AppClipboard.rememberUnbuyable(
    items: List<LookupItem>,
    session: Any?,
) {
    val products = unbuyable ?: return
    for (item in items) {
        val code = item.notice?.let(ParseNotices::productCode) ?: continue
        val platform = item.card?.words("platform")
        val key = item.card?.words("product_key")
        // 返利金额缺失或不合理的卡也说「暂无返利」，但服务端没说它没有返利，不记
        val told = code != ParseNotices.NOT_PROMOTED || item.card?.words("rebate_basis") == NO_REBATE
        if (told && platform != null && key != null) products.record(platform, key, code, session)
    }
}

/**
 * 一条结果 → 出卡，或一句话加按钮（[ParseNotices]）。首页查返利、识别半屏、搜索页与对话页同一套说法；[number] 是用户提交的第几条。之前已经知道买不了
 * 的商品，这次返回能买也还是那一句；这次也说买不了的，照这次的说。
 */
@Suppress("LongParameterList") // 一条结果的事实逐项
internal fun AppClipboard.lookupItem(
    card: JsonObject?,
    code: Int?,
    source: LookupSource?,
    number: Int? = null,
    failure: ParseFailure? = null,
    traceId: String? = null,
): LookupItem {
    val platform = card?.words("platform") ?: source?.platform
    val title = card?.words("title") ?: source?.title
    val subject =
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
        )
    val notice = ParseNotices.of(subject) ?: card?.let(::unbuyableCode)?.let { ParseNotices.of(subject.copy(errorCode = it)) }
    return LookupItem(number, card, notice, title, platform, title ?: source?.prefill)
}

/** 这件商品买不了（这次的结论，或之前记下的）：识别半屏、搜索页不出它的卡，改出那一句。 */
internal fun AppClipboard.refuses(item: LookupItem): Boolean {
    val notice = item.notice ?: return false
    return ParseNotices.productCode(notice) != null || item.card?.let(::unbuyableCode) != null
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
    val nameless = listOf("title", "image").all { card.words(it) == null }
    return if (nameless) ParseResultAction.UNRECOGNIZED else null
}

/** 服务端明确说没有返利（rebate_basis）。 */
private const val NO_REBATE = "no_rebate"

/** 搜索页参数 q 的长度上限。 */
private const val SEARCH_WORD_MAX = 100
