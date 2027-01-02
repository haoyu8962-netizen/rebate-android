package com.couli.core.agent

import com.couli.core.network.CallEpochs
import com.couli.core.router.RouteSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 控制器构造时固定的身份（brief §0 第 3 条；APP-09 第 63、65 条）：环境 + 身份档（basic / guest / member）+ 账号 + 登录世代 + 隐私 / 环境世代 +
 * AI 同意世代 + 页面实例。不含凭据；之后只用来**比较**（是否仍等于此刻的身份），任何地方都不读当前身份来赋值或绑定。
 */
data class AgentIdentity(
    val env: String,
    val level: String,
    val account: String?,
    val loginEpoch: Long,
    val epochs: CallEpochs,
    /** AI 服务同意世代（设置页撤回成功 +1）。 */
    val aiConsent: Long,
    /** 页面实例编号（Agent 页真正销毁后 +1；配置重建不算）。 */
    val page: Long,
) {
    /** 归属键（不含页面实例）：换号、撤回、切环境、撤回 AI 同意才变（情境入口的交接按它核对，鸿蒙 R1-04）。 */
    val ownerKey: AgentIdentity get() = copy(page = 0)

    /** 基本模式（未同意当前隐私版本）：不发任何 /v1/agent/… 请求（BR-ID-11、BR-AI-13）。 */
    val basic: Boolean get() = level == BASIC

    val member: Boolean get() = level == MEMBER

    /** 不带账号的描述（不进日志的东西不放进 toString）。 */
    override fun toString(): String = "AgentIdentity(level=$level, page=$page)"

    companion object {
        const val BASIC = "basic"
        const val GUEST = "guest"
        const val MEMBER = "member"
    }
}

/** 一次 run 的票据（发起时生成，不可变）。 */
data class AgentRunTicket(
    val controller: Long,
    val conversation: Long,
    val run: String,
    val clientMsgId: String,
) {
    fun json(): JsonObject =
        JsonObject(
            linkedMapOf(
                "controller" to JsonPrimitive(controller),
                "conversation" to JsonPrimitive(conversation),
                "run" to JsonPrimitive(run),
            ),
        )
}

/** 页面级动作（发送、新对话、重新同意、重试加载）的渲染时票据。 */
data class AgentPageTicket(
    val controller: Long,
    val conversation: Long,
)

object AgentTapKind {
    const val GUIDE = "guide"
    const val EARNINGS = "earnings"
    const val RULE = "rule"
    const val ORDER = "order"
    const val PRODUCT = "product"
    const val AUTH = "auth"
    const val HANDOFF = "handoff"
    const val SEARCH = "search"
    const val LOGIN = "login"
    const val BIND_PHONE = "bind_phone"
}

/**
 * 卡片按钮的渲染时票据：{run 票据, card_id, route, params, 卡片动作世代}（APP-09 第 63 条：执行时只比较，不读当前控制器或消息列表）。
 * [label]：读屏完整名称（如「去看看，提现记录」）；[text]：按钮上显示的文字。
 */
data class AgentTap(
    val controller: Long,
    val conversation: Long,
    val run: String,
    val cardId: String,
    val kind: String,
    val route: String,
    val params: JsonObject,
    val source: RouteSource,
    val label: String,
    val text: String = label,
    val resumeLinkId: String? = null,
    val epoch: Long = 0,
)

/** 购买按钮的渲染时票据：{run 票据, card_id, link_id, 渲染时的卡片快照, 卡片动作世代}。toString 不带卡片（不进日志）。 */
@Suppress("LongParameterList") // 渲染时票据逐项
class AgentBuyTap(
    val controller: Long,
    val conversation: Long,
    val run: String,
    val cardId: String,
    val itemCardId: String,
    val linkId: String,
    val product: JsonObject,
    val epoch: Long,
    val clipVersion: Long = 0,
) {
    /** 这一次点击所属逻辑卡片的不可变引用（Android R2-01）。 */
    val ref: AgentProductRef get() = AgentProductRef(controller, conversation, run, cardId, itemCardId, linkId, epoch, clipVersion)

    override fun toString(): String = "AgentBuyTap(card=$cardId#$itemCardId)"
}

/**
 * 快捷追问（suggestions、notice 的 actions、「换一批」、示例问题、「查订单」）：{对话世代, send_text}。卡片上的胶囊带卡片动作世代 [epoch]，
 * 对话级胶囊（追问、示例、查订单）为 -1，不比较（鸿蒙 R1-03）。
 */
data class AgentChipTap(
    val controller: Long,
    val conversation: Long,
    val text: String,
    val sendText: String,
    val epoch: Long = -1,
)

object AgentRetryMode {
    /** 沿用同一 client_msg_id（50401、断线、duplicate 30506）。 */
    const val SAME = "same"

    /** 新消息、新 client_msg_id（流内 error 后的人工重试）。 */
    const val NEW = "new"

    /** APP-10b：断线后的【重试】——先拉历史首页（退避），再按 G07 决定替换 / 同键重发 / 只留【重试】。 */
    const val RELOAD = "reload"

    /** APP-10b G40：duplicate 30506 之后的【刷新】（用户点才拉一次历史首页，不重发）。 */
    const val REFRESH = "refresh"
}

/** 【重试】：{run 票据, client_msg_id}。 */
data class AgentRetryTap(
    val controller: Long,
    val conversation: Long,
    val run: String,
    val clientMsgId: String,
    val mode: String,
) {
    constructor(run: AgentRunTicket, mode: String) : this(run.controller, run.conversation, run.run, run.clientMsgId, mode)
}

/** 同意弹窗：{控制器编号, 弹窗编号, 待重放请求}（进入页面时的 10004 没有待重放请求）。 */
data class AgentConsentTicket(
    val controller: Long,
    val serial: Long,
    val pendingRun: String?,
)

/**
 * 购买所属的逻辑卡片（不可变；只替换这一张卡：controller + conversation + run + 外层 card_id + 商品 card_id + 点击时的 link_id + 卡片动作世代）。
 * card_id 只在一轮之内唯一，跨轮可以重复（Android R2-01，共性第 34 条）：认「同一张卡」一律比较整个引用，不能只比 card_id。
 */
data class AgentProductRef(
    val controller: Long,
    val conversation: Long,
    val run: String,
    val cardId: String,
    val itemCardId: String,
    val linkId: String,
    val epoch: Long,
    /** 本机查返利结果块的内容版本（重试换掉整块后，旧引用对不上新卡）；Agent 消息里的卡恒为 0。 */
    val clipVersion: Long = 0,
)

/**
 * 一件商品的展示：渲染时的商品 JSON + 详情票据 + 购买票据 + 「换一批」（30141 下架、coupon_gone，G25；只有推荐卡有）。
 * [mark]：唯一的条件标记；[quotedNote]：「价格更新于 HH:mm」（不用写为 null）；[infoKeys]：点 ⓘ 看到的几句说明的键。
 */
@Suppress("LongParameterList") // 商品展示字段逐项
class AgentProductView(
    val json: JsonObject,
    val detail: AgentTap?,
    val buy: AgentBuyTap?,
    val refresh: AgentChipTap?,
    val couponGone: Boolean,
    val mark: AgentMatchMark? = null,
    val quotedNote: String? = null,
    val infoKeys: List<String> = emptyList(),
) {
    val itemCardId: String get() = AgentJson.stringOf(json["card_id"]).orEmpty()

    override fun toString(): String = "AgentProductView($itemCardId)"
}

/** 一张卡的展示（视图只展示；所有可点的东西都带票据；文字已在 Core 取好）。 */
@Suppress("LongParameterList") // 卡片展示字段逐项
class AgentCardView(
    val card: AgentCard,
    val products: List<AgentProductView> = emptyList(),
    /** 整组商品卡下面各出一次的口径与披露（文案键，按顺序）。 */
    val footerKeys: List<String> = emptyList(),
    val guideText: String = "",
    val guide: AgentTap? = null,
    val earnings: EarningsView? = null,
    val earningsTaps: List<AgentTap> = emptyList(),
    val rule: AgentTap? = null,
    val order: AgentTap? = null,
    val auth: AgentTap? = null,
    val handoff: AgentTap? = null,
    val chips: List<AgentChipTap> = emptyList(),
    val title: String = "",
    val lines: List<String> = emptyList(),
    /** 订单卡标题前的平台标签（编码与中文名）；其他卡为空。 */
    val platformCode: String = "",
    val platformName: String = "",
    val amountLabel: String = "",
    /** 订单卡的预估返（受金额隐藏约束，与订单页同一偏好，G14）；没有为 null。 */
    val amountText: String? = null,
) {
    override fun toString(): String = "AgentCardView(${card.type}#${card.cardId})"
}

object AgentTurnPhase {
    const val CONNECTING = "connecting"
    const val STREAMING = "streaming"
    const val ENDED = "ended"

    /** JSON 错误（发送失败）。 */
    const val FAILED = "failed"
    const val AWAITING_CONSENT = "awaiting_consent"
}

/** 一条回复的错误区：统一文案（5xxxx 带 trace6）+ 【重试】/【新对话】/【去搜索】/【登录】【绑定手机号】。 */
data class AgentErrorView(
    val text: String,
    val retry: AgentRetryTap? = null,
    val newChat: AgentPageTicket? = null,
    val search: AgentTap? = null,
    val searchHint: String = "",
    val upgrade: AgentTap? = null,
    val quotaHint: String = "",
    /** 「连接中断」稿的说明行（AgentDisconnected：「已生成的内容保留在上面，点「重试」继续查询」）。 */
    val hint: String = "",
)

/** 一条回复的【赞】【踩】与举报入口（只对可信的回复 id 画，G03、G28；票据渲染时固定）。 */
data class AgentReplyActions(
    val ticket: AgentReplyTicket,
    /** 已选（up / down / null）。 */
    val selected: String?,
    /** 在途时两个按钮都不可点。 */
    val enabled: Boolean,
    /** 读屏：「已赞 / 已踩」（未选为空串）。 */
    val a11y: String,
    /** 已举报（本对话内不再提供入口，G29）。 */
    val reported: Boolean,
)

/** 举报半屏（AgentReport 稿；只关本实例，系统返回先关）。原因与补充说明只在内存。toString 不带内容。 */
@Suppress("LongParameterList") // 字段逐项
class AgentReportSheet(
    val ticket: AgentReplyTicket,
    /** 被举报回复的摘要（受限渲染、截断）。 */
    val excerpt: String,
    val reasons: List<String>,
    val selected: String?,
    val supplement: String,
    /** 补充说明输入框的码点上限（200 − 原因长度 − 1，G29）。 */
    val supplementLimit: Int,
    val submitEnabled: Boolean,
    val inFlight: Boolean,
    /** 20001：原因旁提示。 */
    val reasonError: Boolean,
    /** 超出 200 码点：不让提交并提示。 */
    val tooLong: Boolean,
) {
    override fun toString(): String = "AgentReportSheet(${ticket.messageId})"
}

/** 一轮对话（用户这一条 + assistant 回复）的展示。toString 不带对话内容。 */
@Suppress("LongParameterList") // 一轮对话展示字段逐项
class AgentTurnView(
    val key: String,
    val run: AgentRunTicket,
    val userText: String,
    val phase: String,
    val status: String,
    val blocks: List<AgentTextBlock>,
    val tools: List<AgentTool>,
    val cards: List<AgentCardView>,
    val chips: List<AgentChipTap>,
    /** 已结束的 assistant 回复底部 AiLabel（meta.ai_label，缺则 ai_label 键；error 收尾也有，鸿蒙 R1-08）。 */
    val aiLabel: String?,
    val error: AgentErrorView?,
    val streaming: Boolean,
    /** APP-10b：这一轮来自历史接口（只用历史形状、没有【停止】）。 */
    val history: Boolean = false,
    /** 【赞】【踩】与举报入口（不满足显示条件为 null）。 */
    val actions: AgentReplyActions? = null,
    /** 本条状态的说明（「正在停止」「已停止」「回复内容过长…」「这条回复不完整…」；没有为空串）。 */
    val statusText: String = "",
) {
    override fun toString(): String = "AgentTurnView($key, $phase, $status)"
}

object AgentPhase {
    /** Release / 无接口 / 30501：「未开放」（不显示输入框、不弹同意框、不发请求，G01）。 */
    const val UNAVAILABLE = "unavailable"

    /** 基本模式：不发请求（EntryGuard 已拦 AgentChat，这里只防 Tab 根页被挂载时发请求）。 */
    const val BLOCKED = "blocked"
    const val IDLE = "idle"
    const val LOADING = "loading"
    const val READY = "ready"
    const val LOAD_FAILED = "load_failed"

    /** 【暂不使用】、同意记录失败、迟到的 AI 10004 之后：说明 +【重新同意】（G17）。 */
    const val CONSENT_DECLINED = "consent_declined"
}

/**
 * AI 同意的发送闸门（BR-ID-14、BR-AI-13；APP-10 共性第 1、16、22 条，S0）：待同意 → 提交中 → 已记录。只有 recordConsent 成功才回到 clear；
 * 提交中、记录失败、暂不使用、关闭弹窗、任何一次 AI 10004（HTTP 与 SSE 一视同仁）都禁发。发送、快捷追问、示例、【重试】、自动重放与实际发包
 * （[AgentCall.sendAllowed]）统一核对它。
 */
object AgentConsentGate {
    const val CLEAR = "clear"

    /** 收到 10004(ai_third_party)，等用户在弹窗里选择。 */
    const val AWAITING = "awaiting"

    /** 已点【同意并使用】，recordConsent 还没有结果。 */
    const val SUBMITTING = "submitting"

    /** 暂不使用、关闭弹窗、记录失败、流内 10004：仍禁发，【重新同意】再弹。 */
    const val REFUSED = "refused"
}

/** 四个待定 operation 共用错误规则的结论（[AgentController] 内部）。 */
internal object AgentSharedError {
    const val RATE_LIMITED = "rate_limited"
    const val FORCE_UPDATE = "force_update"
    const val CONSENT = "consent"
    const val UNIFIED = "unified"
    const val UNAVAILABLE = "unavailable"
    const val SILENT = "silent"
    const val OTHER = "other"
}

/** 页面快照（不可变）。toString 不带对话内容与金额。 */
data class AgentSnapshot(
    val owner: Long = 0,
    val conversation: Long = 0,
    val phase: String = AgentPhase.IDLE,
    val turns: List<AgentTurnView> = emptyList(),
    /** 发送中（发送按钮与胶囊禁用并显示【停止】）。 */
    val sending: Boolean = false,
    /** 【停止】的票据（当前活动 run）。 */
    val stop: AgentRunTicket? = null,
    /** 42901 / 30506 禁用期（Retry-After，缺省 5 秒）。 */
    val limited: Boolean = false,
    /** 30502：今日额度用完（输入框禁用，以服务端为准）。 */
    val quotaExhausted: Boolean = false,
    /** 最近一次非 duplicate 流的 done.quota_left（只在内存，G28；设计稿没有位置，不显示）。 */
    val quotaLeft: Long? = null,
    val consent: AgentConsentTicket? = null,
    val consentGate: String = AgentConsentGate.CLEAR,
    /** 同意记录失败（仍禁发；显示失败说明与【重新同意】）。 */
    val consentFailed: Boolean = false,
    val page: AgentPageTicket = AgentPageTicket(0, 0),
    val examples: List<AgentChipTap> = emptyList(),
    val ordersChip: AgentChipTap? = null,
    /** 【查余额】：显示短名、发送 BR-AI-01 的收益问句（只读会话为 null）。 */
    val balanceChip: AgentChipTap? = null,
    val filingText: String = "",
    /** 情境入口的提示文案键（G27：附在用户发的第一条上，不自动发送）。 */
    val contextLabelKey: String? = null,
    val loadErrorText: String = "",
    /** 数据变化的版本号（自动滚动与读屏播报用）。 */
    val revision: Long = 0,
    /** 最近一条结束的回复的纯文字（读屏开启时用无障碍播报；不含卡片与金额）。 */
    val announcement: String = "",
    /** 金额隐藏偏好此刻的值（收益卡、订单卡已按它取好展示值；页面只用于读屏说明）。 */
    val amountMasked: Boolean = false,
    /** APP-10b：读取闸门（42901，取会话、历史、翻页、重载）禁用期：整页【重试】、翻页、【刷新】、重连查询置灰（G24、鸿蒙 R2-06）。 */
    val readLimited: Boolean = false,
    /** 动作闸门（反馈、举报、cancel）禁用期：【赞】【踩】、【提交举报】置灰。 */
    val actionLimited: Boolean = false,
    /** 还有更早的消息（next_cursor 不为 null，G08）。 */
    val hasEarlier: Boolean = false,
    /** 更早一页在途。 */
    val earlierLoading: Boolean = false,
    /** 翻页失败的统一文案（空串没有失败，鸿蒙 G74；点它重试）。 */
    val earlierError: String = "",
    /** 已经拉过历史且没有更早的了（显示「没有更早的消息」，G08）。 */
    val historyExhausted: Boolean = false,
    /** 会话已过期（expired=true）：整段只读，输入框与胶囊禁用，显示 error.30504 +【新对话】（G09）。 */
    val readOnly: Boolean = false,
    /** 会话已结束（历史 30504 / 翻页 30504）：error.30504 +【新对话】（下次发送重建会话）。 */
    val sessionEndedText: String = "",
    /** 此刻打开的举报半屏（没有为 null）。 */
    val reportSheet: AgentReportSheet? = null,
    /** 本机查返利的结果块，按出现先后（BR-AI-15 细则；不是 Agent 消息）。 */
    val clips: List<AgentClipView> = emptyList(),
    /** 点购买时买不了、追加在对话末尾的提示（BR-PRICE-14；不是 Agent 消息）。 */
    val gone: List<AgentGoneView> = emptyList(),
) {
    /** 对话列表：对话轮次与只在本机的块，按时间先后。 */
    val feed: List<AgentFeedItem> =
        buildList {
            fun localAfter(count: Int) {
                val local =
                    clips.filter { it.after == count }.map { it.id to AgentFeedItem.Clip(it) } +
                        gone.filter { it.after == count }.map { it.id to AgentFeedItem.Gone(it) }
                local.sortedBy { it.first }.mapTo(this) { it.second }
            }
            localAfter(0)
            turns.forEachIndexed { i, turn ->
                add(AgentFeedItem.Turn(turn))
                localAfter(i + 1)
            }
        }

    /** 对话此刻能显示查返利的结果（与 [AgentController.acceptsClip] 同一个判断）：结果块里的【重试】按它置灰。 */
    val acceptsClip: Boolean get() = acceptsClip(phase, consentGate, readOnly)

    /**
     * 【粘贴查返利】此刻可用：不经 AI、不占次数，当日次数用完时照常（BR-AI-15 细则）；其余与发送相同——发送中、限流期、AI 同意没记录成功、
     * 只读会话都不可用。识别自己的限流与在途另由页面给（AgentPageUi.pasteReady）。
     */
    val canPaste: Boolean
        get() = acceptsClip && !sending && !limited

    /** 发送与胶囊此刻可用（限流期、AI 同意没记录成功、额度用完、发送中、只读都不可用；执行层另有同一闸门）。 */
    val canCompose: Boolean
        get() = canPaste && !quotaExhausted

    override fun toString(): String = "AgentSnapshot(owner=$owner, conversation=$conversation, phase=$phase, turns=${turns.size})"

    internal companion object {
        /** 对话已就绪、不是只读、AI 同意没有被拒或待定。 */
        fun acceptsClip(
            phase: String,
            consentGate: String,
            readOnly: Boolean,
        ): Boolean = phase == AgentPhase.READY && !readOnly && consentGate == AgentConsentGate.CLEAR
    }
}
