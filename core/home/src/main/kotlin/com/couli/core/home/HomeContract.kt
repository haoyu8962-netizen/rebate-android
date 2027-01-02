package com.couli.core.home

import com.couli.core.clientcore.TextTable
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.network.percentEncode
import com.couli.core.wallet.SensitiveOutcome
import com.couli.generated.DefaultTexts

/**
 * 首页控制器的固定身份（brief §0「身份构造时一次性取、之后只比较」，APP-09 第 63、65 条，APP-12 第 6、13、18 条）：身份档 + 账号 + 登录世代 + 隐私 / 环境世代 +
 * 环境名。控制器在构造时取得一次，拉取、写 LKG、写关闭记录、写弹窗计数、渲染回调都只用这一份；读「当前身份」只用于比较。
 */
data class HomeIdentity(
    val level: String,
    val account: String?,
    val loginEpoch: Long,
    val epochs: CallEpochs,
    val env: String,
    /** 与固定身份来自同一快照的持久化登录世代；未知为 null。 */
    val partition: String? = null,
) {
    /** LKG 分区（G16 ②）。 */
    val scope: String get() = HomeLkgScope.of(level, account, env)

    val basic: Boolean get() = level == HomeLevel.BASIC
}

/**
 * 首页 operation（getPage、listPageSectionItems）的一次调用。
 * [anonymous] = 基本模式（不带 Authorization、X-Device-Id、签名，BR-ID-11）；[expectedAccount] 是发起时固定的账号；
 * [allowed] 是执行层的发送前闸门（42901 禁用期、归属），实现方在每次实际「发送」前调用，为 false 返回本地拒绝 call_cancelled；[stillOwned] 是归属。
 */
class HomeCall(
    val anonymous: Boolean,
    val expectedAccount: String?,
    val allowed: () -> Boolean,
    val stillOwned: () -> Boolean,
    /** 本次请求所属首页固定身份的持久化登录世代（与写入票据同源）；未知为 null。只读观察。 */
    val loginEpoch: String? = null,
    /** 发起时固定的隐私 / 环境世代（控制器固定身份）：生产端口用它绑定调用归属；为 null 时取执行层当前世代。 */
    val epochs: CallEpochs? = null,
)

/**
 * 首页的两个 operation（契约 getPage `GET /v1/pages/{page_key}`、listPageSectionItems `GET /v1/pages/{page_key}/sections/{section_id}/items`）。
 * 生产实现是 [ApiClientHomeContractPort]（经 ApiClient 发）；debug / staging 只在假服务开关打开（测试参数）时换成本机假服务（F-X-02）。
 */
interface HomeContractPort {
    /** data：`{page_key, version, ttl_sec?, sections}`。 */
    suspend fun getPage(
        pageKey: String,
        call: HomeCall,
    ): ApiResult

    /**
     * data：`{items: ProductCard[], next_cursor}`（游标字段名代拟，与 ArticleListData 同名）。请求只带页面键、section id 与游标，**不带频道、排序参数**
     * （AC-S1-90 ③）。
     */
    suspend fun listSectionItems(
        pageKey: String,
        sectionId: String,
        cursor: String?,
        call: HomeCall,
    ): ApiResult
}

/**
 * 首页契约接口的生产端口（FU-X-HOME-PAGE-API）：两次调用只翻成经 [PageApi]（生产 ApiClientPageApi(ApiClient)）的 [ApiCall]，按生成的操作表发，
 * 不写死路径；listPageSectionItems 只带 `cursor`（RFC 3986 编码，首屏不带），不带 kind / pool_id / limit / 频道 / 排序（AC-S1-90 ③）。
 * [HomeCall.allowed] 是发送前闸门、[HomeCall.stillOwned] 是归属；是否带凭据由 ApiClient 按隐私结论决定（基本模式匿名，RequestHeaderPolicy）。
 * 结果原样交回（30701、20001、42901、10405、传输失败都不在这里改写、不重试）。
 */
class ApiClientHomeContractPort(
    private val api: PageApi,
) : HomeContractPort {
    override suspend fun getPage(
        pageKey: String,
        call: HomeCall,
    ): ApiResult = api.send(apiCall(OP_GET_PAGE, mapOf(PAGE_KEY to pageKey), null, call))

    override suspend fun listSectionItems(
        pageKey: String,
        sectionId: String,
        cursor: String?,
        call: HomeCall,
    ): ApiResult =
        api.send(
            apiCall(
                OP_LIST_SECTION_ITEMS,
                mapOf(PAGE_KEY to pageKey, SECTION_ID to sectionId),
                cursor?.let { "$CURSOR=" + percentEncode(it) },
                call,
            ),
        )

    private fun apiCall(
        operationId: String,
        pathParams: Map<String, String>,
        query: String?,
        call: HomeCall,
    ) = ApiCall(
        operationId,
        pathParams,
        query = query,
        ownership = CallOwnership(call.epochs ?: api.epochs(), sendAllowed = call.allowed, stillOwned = call.stillOwned),
        expectedAccount = call.expectedAccount,
    )

    private companion object {
        const val OP_GET_PAGE = "getPage"
        const val OP_LIST_SECTION_ITEMS = "listPageSectionItems"
        const val PAGE_KEY = "page_key"
        const val SECTION_ID = "section_id"
        const val CURSOR = "cursor"
    }
}

/** 首页文案（BR-TEXT-12：契约字典 → 草稿表）。 */
fun interface HomeTexts {
    fun text(key: String): String
}

/**
 * 首页的统一错误消息（APP-06a 第 6、12 条，APP-07 第 9 条，APP-08 第 8、16 条）：5xxxx 由这里独立追加 trace_id 末 6 位，不依赖文案里有 {trace6} 占位符；
 * 未收录的 5xxxx 回落 error.50001；没有 trace_id 时用不带编号的 fallback。
 */
object HomeErrors {
    const val GENERIC = "error.50001"
    const val RATE_LIMITED = "error.42901"

    /** 失败结果 → 文案键（42901、5xxxx、其余一律 error.50001）。 */
    fun keyOf(result: ApiResult): String =
        when (result) {
            is ApiResult.Failure -> {
                when {
                    result.code == ResultSignals.RATE_LIMITED -> RATE_LIMITED
                    result.code / SERVER_DIVISOR == SERVER_CLASS -> SensitiveOutcome.serverKey(result.code)
                    else -> "error.${result.code}".takeIf { DefaultTexts.text(it) != null } ?: GENERIC
                }
            }

            else -> {
                GENERIC
            }
        }

    /**
     * 一次失败结果 → [HomeFailure]（R2-04，共性第 35 条）：保留实际错误码与 trace_id，文案键按 [keyOf]；42901 不带编号。[gated] = 本请求被发送前限流拦下
     * （本地拒绝、没有发出）：按 42901 处理。下拉刷新、信息流、商品池、公告、StateLoadFailed 都经这里，再经 [message] 出文案。
     */
    fun failure(
        result: ApiResult?,
        gated: Boolean = false,
    ): HomeFailure {
        if (gated) return HomeFailure(ResultSignals.RATE_LIMITED, RATE_LIMITED, null)
        val failed = result as? ApiResult.Failure
        val key = result?.let(::keyOf) ?: GENERIC
        val offline = (result as? ApiResult.TransportFailure)?.kind == DISCONNECT
        return HomeFailure(failed?.code, key, failed?.traceId?.takeIf { key != RATE_LIMITED }, offline)
    }

    /** 文案 + trace6（统一错误消息函数）。 */
    fun message(
        key: String,
        traceId: String?,
    ): String {
        val trace = ResultSignals.trace6(traceId)
        if (trace.isEmpty()) {
            val plain = DefaultTexts.text(key).orEmpty().replace(TRACE_SLOT, "")
            return DefaultTexts.fallback(key) ?: plain.replace(TRACE_PLACEHOLDER, "")
        }
        val text = (DefaultTexts.text(key) ?: DefaultTexts.fallback(key).orEmpty()).replace(TRACE_PLACEHOLDER, trace)
        return ResultSignals.withTrace6(text, traceId)
    }

    /** 网络层「连不上」（没有网络、域名解析或连接失败）；超时不算，那时网络可能只是慢。 */
    private const val DISCONNECT = "disconnect"
    private const val SERVER_DIVISOR = 10_000
    private const val SERVER_CLASS = 5
    private const val TRACE_PLACEHOLDER = "{trace6}"
    private const val TRACE_SLOT = "（{trace6}）"
}

/** 首页的一次局部失败（R2-04）：实际错误码（本地失败为 null）、文案键与 trace_id；展示文案只经 [HomeErrors.message]。 */
data class HomeFailure(
    val code: Int?,
    val key: String,
    val traceId: String?,
    /** 没有网络（连不上），不是服务端答了失败，也不是超时。 */
    val offline: Boolean = false,
) {
    val message: String get() = HomeErrors.message(key, traceId)

    val rateLimited: Boolean get() = key == HomeErrors.RATE_LIMITED
}

/**
 * 首页文案草稿表（G28，TODO(N-35)：只放契约 texts.default.json 还没有的键，取字先契约后本表）：逐字照 Main / MainPopup 稿或标「代拟」。已在契约字典里的键（error.*、
 * external_page.retry、privacy.basic_mode.*）一律取契约，不在这里重复建。HomePreview 的文字只在调试源码集，不进这里（G24 ⑧）。
 * 整张表都是「待定稿，不得提审」：契约补键后删除本表、改读 DefaultTexts。
 */
object HomeDraftTexts : HomeTexts {
    const val ORDER_HELP = "order_list.find_entry"
    const val NOTICE_CLOSE = "home.notice.close"
    const val NOTICE_ICON = "home.notice.icon"
    const val POPUP_CLOSE = "home.popup.close"
    const val POPUP_NAME = "home.popup.name"
    const val BANNER_IMAGE = "home.banner.image"
    const val BANNER_POSITION = "home.banner.position"
    const val SCROLL_MORE = "home.scroll.more"
    const val SCROLL_SWAP = "home.scroll.swap"
    const val NO_MORE = "list.no_more"
    const val LOADING = "state.loading"
    const val ASK_AI = "home.search.ask_ai"
    const val LOAD_FAILED_TITLE = "home.load_failed.title"
    const val ICON_IMAGE = "home.icon.image"
    const val ACTIVITY_IMAGE = "home.activity.image"
    const val RETRY = "external_page.retry"

    /** 没有网络时商品位置的断网块（契约文案）。 */
    const val OFFLINE_TITLE = "net.unavailable"
    const val OFFLINE_DESC = "net.unavailable.desc"
    const val STATE_RETRY = "state.retry"

    /** 下拉刷新失败的提示（契约文案，X-26）。 */
    const val TIMEOUT = "state.timeout"

    /** 首页（GUEST / MEMBER）的搜索入口占位（G-V09：三端同键，契约文案）。搜索页输入框、基本模式首页都不用这个键。 */
    const val SEARCH_PLACEHOLDER = "search.placeholder"

    /** 基本模式首页的搜索入口占位（G-V09 更正，app-basic-mode.md 顶栏，契约文案）。 */
    const val BASIC_SEARCH_PLACEHOLDER = "basic.search.placeholder"

    /** 游客价值卡（BR-TEXT-14 表 C，契约文案）。 */
    const val GUEST_VALUE_DESC = "home.guest_value.desc"
    const val GUEST_VALUE_LOGIN = "home.guest_value.login"

    /** 读屏拼接多段文字的分隔（中文逗号，代拟）。 */
    const val SEPARATOR = "，"

    val DRAFTS: Map<String, String> =
        mapOf(
            // 照 Main 稿（公告条关闭按钮读屏「关闭公告」）
            ORDER_HELP to "订单帮助",
            NOTICE_CLOSE to "关闭公告",
            // 代拟：公告图标的读屏（装饰，读屏跳过时不用）
            NOTICE_ICON to "公告",
            // 代拟（G28）：弹窗关闭按钮、banner 无 alt 时的读屏名；弹窗读屏名照 app-home.md §6 默认「首页弹窗」（G-V07，契约 alt 进锁后优先 alt）
            POPUP_CLOSE to "关闭",
            POPUP_NAME to "首页弹窗",
            BANNER_IMAGE to "活动图片",
            // 代拟：轮播的位置读屏
            BANNER_POSITION to "第 {index} 张，共 {count} 张",
            // 照 Main 稿「更多 ›」（箭头是图形，不是文字）
            SCROLL_MORE to "更多",
            // 照第 4 批稿「今日精选」标题右侧
            SCROLL_SWAP to "换一组",
            // BR-TEXT-14 表 C「到底」
            NO_MORE to "没有更多了",
            // 照 Main 稿搜索框右侧【问 AI】（G26 固定区）
            ASK_AI to "问 AI",
            // 照 StateLoadFailed 稿标题（正文用 error.50001，按钮用 external_page.retry）
            LOAD_FAILED_TITLE to "加载失败",
            // 代拟：金刚区图标加载失败时的占位读屏（整格读格名，图标本身不单独读）
            ICON_IMAGE to "图标",
            // 代拟（G28，R1-08）：活动入口只有图片、没有标题时，整个入口的读屏名
            ACTIVITY_IMAGE to "活动入口",
        )

    private val TABLE = TextTable(DRAFTS::get)

    /** 下发的文字 → 契约字典 → 本表（[TextTable]，BR-TEXT-12）；带 {变量} 的原文由 [format] 填。 */
    override fun text(key: String): String = TABLE.raw(key) ?: TABLE.text(key)

    /** 填 {变量}；缺变量时用不带变量的那一句，没有那一句就不显示。 */
    fun format(
        key: String,
        vars: Map<String, String>,
    ): String = TABLE.format(key, vars)
}
