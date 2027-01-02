package com.couli.core.clipboard

import com.couli.core.network.ResultSignals
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 请求没有拿到结果的种类：断网、超时，或连上了却拿不到像样的响应。 */
enum class ParseFailure { OFFLINE, TIMEOUT, NO_RESPONSE }

/** 不出卡的那一条给的按钮。 */
enum class ParseNoticeAction { SEARCH_BY_NAME, SEARCH_SIMILAR, RETRY }

/** 一条识别结果的事实，全部来自服务端字段与配置；[noRebate] 由调用方按商品卡映射给出，这里不算金额。 */
data class ParseSubject(
    val errorCode: Int? = null,
    val failure: ParseFailure? = null,
    val card: JsonObject? = null,
    val noRebate: Boolean = false,
    /** 这一条的平台；多条整体失败、分不清平台时为 null。 */
    val platform: String? = null,
    /** 这个平台处在「暂不支持返利」。「维护中」不算。 */
    val platformUnsupported: Boolean = false,
    /** 商品标题；没有标题就搜不了相似。 */
    val title: String? = null,
    /** 提交识别的那个链接。 */
    val link: String? = null,
    val traceId: String? = null,
)

/** 不出卡时说的那句话：[text] 已填好平台名与追踪号，[detail] 只有断网时有，[action] 为 null 表示不带按钮。 */
data class ParseNotice(
    val textKey: String,
    val text: String,
    val detail: String? = null,
    val action: ParseNoticeAction? = null,
    /** 没认出来，换一段链接或口令可能就好了；商品本身的事（暂无返利、已下架、转不了链）、平台的事和没查成都不算。 */
    val unrecognized: Boolean = false,
)

/**
 * 识别结果的一条 → 句子 + 按钮（BR-PRICE-08 细则「无返利不出卡」、BR-TEXT-14 表 A 与表 C）。与界面无关，查返利页、识别半屏和搜索页说同样的话。
 * 按钮的字由页面给，这里只说是哪一种。
 */
object ParseNotices {
    const val NOT_PROMOTED = 30148

    /** 京东这个商品转不了链：取不到标题按钮也不变，搜索框留空（BR-PRICE-08 细则「搜相似商品」第 4 种）。 */
    private const val NOT_LINKABLE = 30121

    /** 说的是这件商品本身（已下架、暂无返利、转不了链），不是没认出来、没查成或平台的事（BR-ID-16 细则「识别结果」）。 */
    val PRODUCT_CODES: Set<Int> = setOf(ParseResultAction.OFF_SHELF, NOT_PROMOTED, NOT_LINKABLE)
    private const val SERVER_ERROR_MIN = 50_000
    private const val BUSINESS_MIN = 30_000
    private const val GENERIC_KEY = "error.50001"
    private const val NO_REBATE_KEY = "no_rebate.notice"
    private const val PLATFORM_KEY = "platform_no_rebate"
    private const val PDD_KEY = "pdd.parse_failed"
    private const val OFFLINE_KEY = "net.unavailable"
    private const val OFFLINE_DETAIL_KEY = "net.unavailable.desc"
    private const val TIMEOUT_KEY = "state.timeout"
    private const val NO_RESPONSE_KEY = "state.load_failed.desc"
    private const val OFF_SHELF = "off_shelf"
    private const val PRICE_UNAVAILABLE = "price_unavailable"
    private const val PLATFORM_VAR = "{platform_name}"
    private val PLACEHOLDER = Regex("\\{[a-z0-9_]+\\}")
    private val PDD_GOODS_ID = Regex("[?&]goods_id=[0-9]+")

    /** null = 照常出卡。 */
    @Suppress("ReturnCount") // 传输失败、限流、平台、下架、无返利、错误码逐级短路
    fun of(subject: ParseSubject): ParseNotice? {
        val code = subject.errorCode
        subject.failure?.let { return transport(it) }
        if (code == ParseResultAction.RATE_LIMITED) return notice("error.$code", subject, ParseNoticeAction.RETRY)
        if (subject.platformUnsupported) return notice(PLATFORM_KEY, subject, null)
        if (code == ParseResultAction.OFF_SHELF || (code == null && offShelf(subject.card))) {
            return notice("error.${ParseResultAction.OFF_SHELF}", subject, similar(subject.title))
        }
        if (code == NOT_PROMOTED || (code == null && noRebate(subject))) return notice(NO_REBATE_KEY, subject, similar(subject.title))
        if (code == null) return if (subject.card == null) notice(GENERIC_KEY, subject, ParseNoticeAction.RETRY) else null
        return failed(code, subject)
    }

    private fun transport(failure: ParseFailure): ParseNotice =
        when (failure) {
            ParseFailure.OFFLINE -> {
                ParseNotice(OFFLINE_KEY, sentence(OFFLINE_KEY, null), sentence(OFFLINE_DETAIL_KEY, null), ParseNoticeAction.RETRY)
            }

            ParseFailure.TIMEOUT -> {
                ParseNotice(TIMEOUT_KEY, sentence(TIMEOUT_KEY, null), action = ParseNoticeAction.RETRY)
            }

            ParseFailure.NO_RESPONSE -> {
                ParseNotice(NO_RESPONSE_KEY, sentence(NO_RESPONSE_KEY, null), action = ParseNoticeAction.RETRY)
            }
        }

    private fun failed(
        code: Int,
        subject: ParseSubject,
    ): ParseNotice {
        if (code == ParseResultAction.UNRECOGNIZED &&
            pddWithoutId(subject)
        ) {
            return notice(PDD_KEY, subject, ParseNoticeAction.SEARCH_BY_NAME).copy(unrecognized = true)
        }
        val key = "error.$code".takeIf { DefaultTexts.text(it) != null } ?: GENERIC_KEY
        val action =
            when (code) {
                NOT_LINKABLE -> ParseNoticeAction.SEARCH_SIMILAR
                in BUSINESS_MIN until SERVER_ERROR_MIN -> ParseNoticeAction.SEARCH_BY_NAME
                else -> ParseNoticeAction.RETRY
            }
        val said = notice(key, subject, action, traced = code >= SERVER_ERROR_MIN)
        return said.copy(unrecognized = action == ParseNoticeAction.SEARCH_BY_NAME)
    }

    /** [notice] 说的是这件商品买不了（[PRODUCT_CODES]）时的错误码；平台的事、没认出来、没查成都为 null。 */
    fun productCode(notice: ParseNotice): Int? =
        if (notice.textKey == NO_REBATE_KEY) NOT_PROMOTED else PRODUCT_CODES.find { notice.textKey == "error.$it" }

    /** 链接里带着商品编号仍识别不了，不是「抽不出编号」，照 30132 说。 */
    private fun pddWithoutId(subject: ParseSubject): Boolean {
        val link = subject.link ?: return false
        return subject.platform == ClipboardRules.PLATFORM_PDD && !PDD_GOODS_ID.containsMatchIn(link)
    }

    private fun offShelf(card: JsonObject?): Boolean = availability(card) == OFF_SHELF

    /** 查不到价格的商品也没有返利金额，但不算「无返利」，照常出卡说查不到价格（BR-PRICE-01、BR-PRICE-21）。 */
    private fun noRebate(subject: ParseSubject): Boolean = subject.noRebate && availability(subject.card) != PRICE_UNAVAILABLE

    private fun availability(card: JsonObject?): String? = (card?.get("availability") as? JsonPrimitive)?.content

    private fun notice(
        key: String,
        subject: ParseSubject,
        action: ParseNoticeAction?,
        traced: Boolean = key == GENERIC_KEY,
    ): ParseNotice {
        val text = sentence(key, subject.platform?.let(ClipboardRules::displayNameOf))
        return ParseNotice(key, if (traced) ResultSignals.withTrace6(text, subject.traceId) else text, action = action)
    }

    /** 字典原文；填不上的变量用字典的 fallback（BR-TEXT-14）。 */
    private fun sentence(
        key: String,
        platformName: String?,
    ): String {
        val raw = DefaultTexts.text(key).orEmpty()
        val text = if (platformName == null) raw else raw.replace(PLATFORM_VAR, platformName)
        return if (PLACEHOLDER.containsMatchIn(text)) DefaultTexts.fallback(key) ?: text.replace(PLACEHOLDER, "") else text
    }
}

/** 没有标题就搜不了相似，改用商品名搜索。 */
private fun similar(title: String?): ParseNoticeAction =
    if (title.isNullOrBlank()) ParseNoticeAction.SEARCH_BY_NAME else ParseNoticeAction.SEARCH_SIMILAR
