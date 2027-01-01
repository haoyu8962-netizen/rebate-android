package com.couli.core.agent

import com.couli.core.wallet.WalletDraftTexts
import com.couli.generated.DefaultTexts

/** Agent 页取文案的接口（BR-TEXT-12：页面不写中文，只取键）。生产为 [AgentDraftTexts]（契约字典优先，草稿兜底）。 */
fun interface AgentTexts {
    fun text(key: String): String
}

/**
 * Agent 页（APP-10）里契约 texts.default.json 还没有的文案键（rule-gaps G12、G16、G25、G29、G30；照 N-26、N-30–N-35 的集中草稿表做法）。
 * 整张表都是「待定稿，不得提审」（TODO(N-36)、TODO(N-38)）。取字是契约优先、本表兜底，所以 08 已定键名的一律用原键名，契约补键后自动换成正式文案；
 * `agent.draft.*` 只留给 08 也没有键名的句子，契约登记了同名键（去掉 `.draft`）就删掉草稿、改调用处（AgentDraftTextsTest 拦着）。
 * - agent.guide.*、agent.earnings.* 用契约文案，不在本表。
 * - AgentConsent（G16）：照 AgentConsent 稿的可见文字，「[待定：同意文本其余正文]」待法务定稿（Q-F3），不得提审。
 * - 标「代拟」的：规划与设计稿都没有原文。
 * 收益卡字段标签复用 APP-09 钱包草稿表的同义词（BR-TEXT-01 术语：可提现余额、预估收益、最早预计、入账核对中）。三端同名（鸿蒙 AgentDraftTexts.ets）。
 */
object AgentDraftTexts : AgentTexts {
    /** 金额隐藏的遮罩（与钱包、订单页同一写法，不带 ¥、位数、正负号）。 */
    const val MASK = "****"

    /** 读屏拼接多段文字的分隔（中文逗号，代拟）。 */
    const val SPOKEN_SEPARATOR = "，"

    /** 一行里多段展示文字的分隔（代拟）。 */
    const val LINE_SEPARATOR = " · "

    private const val EARLIEST_KEY = "wallet.earliest"

    /** TODO(N-36) 待定稿，不得提审。键 → 草稿文字。 */
    val DRAFTS: Map<String, String> =
        mapOf(
            // ---- 收益卡字段标签（复用钱包草稿表同义词；「我的收益」代拟，G12）
            "agent.draft.earnings.title" to "我的收益",
            "agent.draft.earnings.withdrawable" to WalletDraftTexts.text("wallet.withdrawable"),
            "agent.draft.earnings.estimated" to WalletDraftTexts.text("wallet.estimated"),
            // 收益汇总的 next_credit_period 是「最早预计」结算月份（BR-TEXT-04，鸿蒙 R1-15）：复用钱包「最早预计」+「{month}结算」，不与订单卡共用键
            "agent.draft.earnings.earliest" to WalletDraftTexts.text("wallet.earliest_label") + " " + WALLET_EARLIEST,
            "agent.draft.earnings.credit_overdue" to WalletDraftTexts.text("wallet.overdue"),
            "agent.draft.amount_hidden" to "金额已隐藏",
            // ---- 页面骨架（键名与文字按 BR-TEXT-14「AI 助手·第 4 批对话页」）
            "agent.hero_title" to "今天想买什么？",
            "agent.chip.help" to "订单帮助",
            // 查余额显示短名，发送 BR-AI-01 收益例句。服务端无模型时会把「查余额」三个字分流成商品搜索。
            "agent.chip.balance" to "查余额",
            "agent.chip.balance_send" to "我余额还有多少",
            "agent.draft.context.text" to "关于这段文字",
            // ---- 粘贴查返利的结果块（来源行按 BR-TEXT-14 表 C 的原键名；「用商品名搜索」08 没有键名，与剪贴板草稿表同键同字）
            "clipboard.sheet.title" to "你复制的商品",
            "clipboard.sheet.title_multi" to "你复制的 {count} 件商品",
            "clipboard.search_by_name" to "用商品名搜索",
            "agent.draft.ask_ai" to "问问 AI",
            // 代拟：读屏的「用户说」前缀与 AI 回复前缀
            "agent.draft.a11y.user_said" to "我说：{text}",
            "agent.draft.a11y.button" to "{action}，{target}",
            "agent.draft.a11y.thinking" to "正在生成",
            // ---- 额度用完
            // 已绑手机的会员额度用完（鸿蒙 H10 / H23，BR-AI-15 none 分支；AgentQuotaPhone 稿没有这一态，代拟）：不再引导绑定
            "agent.draft.quota.member_hint" to "今天的提问次数用完了，明天再来吧。",
            // ---- 商品卡：缓存价格的时间（BR-TEXT-14，BR-AI-04）；口径说明弹窗的标题与关闭（与搜索、首页同键同字）
            "agent.card.quoted_at" to "价格更新于 {time}",
            "card.disclaimer_title" to "价格与返利说明",
            "card.disclaimer_close" to "知道了",
            // ---- 卡片（代拟：auth_required、claim_draft、order_status 的按钮与标签；【查看订单】出自规格 app-agent-chat-orders §2）
            "agent.draft.order.view" to "查看订单",
            "agent.draft.auth.union" to "购买前需要先完成{platform_name}授权",
            "agent.draft.auth.go" to "去授权",
            "agent.draft.claim.title" to "订单帮助",
            "agent.draft.claim.order_no" to "订单号",
            "agent.draft.claim.click_time" to "点击时间",
            "agent.draft.material.title" to "素材参考",
            // ---- AgentConsent（G16：照稿；待法务定稿，不得提审）
            "agent.draft.consent.title" to "使用 AI 助手前，请先确认",
            "agent.draft.consent.line1" to "对话内容和搜索词将发送给阿里云通义千问",
            "agent.draft.consent.line2" to "对话日志保存期限：190 天",
            "agent.draft.consent.line3" to "请勿输入他人姓名、地址等个人信息",
            "agent.draft.consent.pending" to "[待定：同意文本其余正文]",
            "agent.draft.consent.check" to "我已阅读并同意以上说明",
            "agent.draft.consent.agree" to "同意并使用",
            "agent.draft.consent.decline" to "暂不使用",
            "agent.draft.consent.declined" to "你已选择暂不使用 AI 助手，App 其他功能不受影响。",
            "agent.draft.consent.reagree" to "重新同意",
            // 同意没有记录成功（鸿蒙 R1-01 / H18；代拟）：仍不能使用，给【重新同意】
            "agent.draft.consent.failed" to "同意没有保存成功，暂时不能使用 AI 助手，请重新同意。",
            // ---- 设置页撤回（G18；代拟）
            "agent.draft.withdraw.row" to "撤回 AI 服务同意",
            "agent.draft.withdraw.confirm_title" to "撤回 AI 服务同意？",
            "agent.draft.withdraw.confirm_body" to "撤回后当前对话会清空，下次使用 AI 助手需要重新同意。",
            "agent.draft.withdraw.confirm" to "撤回",
            "agent.draft.withdraw.cancel" to "取消",
            "agent.draft.withdraw.done" to "已撤回 AI 服务同意",
            // ---- 读屏：页面引导卡按钮的完整名称里的页面名（代拟，与页面标题一致，鸿蒙 H03）
            "agent.draft.route.Wallet" to "钱包",
            "agent.draft.route.WithdrawRecords" to "提现记录",
            "agent.draft.route.AuthManage" to "授权管理",
            "agent.draft.route.OrderList" to "我的订单",
            "agent.draft.route.InviteShare" to "邀请好友",
            "agent.draft.route.Messages" to "消息中心",
            // ---- APP-10b（TODO(N-38)，G30）：契约 texts.default.json 没有这些键。照 AgentResult / AgentReport / AgentReported 稿与 flow-map 23.2.22
            // 逐字；标「代拟」的规划与设计稿都没有原文（三端同一张，鸿蒙 AgentDraftTexts.ets）。error.30505 不显示（G25 静默），不进本表。
            "agent.draft.feedback.up" to "赞",
            "agent.draft.feedback.down" to "踩",
            "agent.draft.feedback.up_selected" to "已赞",
            "agent.draft.feedback.down_selected" to "已踩",
            // 读屏等价入口（G29、G54）：无障碍「更多操作」里的动作名（代拟）
            "agent.draft.report.more" to "更多操作",
            "agent.draft.report.more_entry" to "更多操作，举报",
            // 只有卡片、没有文字的回复的读屏操作宿主（Android R2-06，代拟）
            "agent.draft.a11y.card_reply" to "AI 回复的卡片",
            "agent.draft.report.joiner" to "：",
            "agent.draft.replying" to "回复中",
            "agent.draft.history.load_failed" to "对话记录加载失败",
            "agent.draft.readonly" to "这个对话已结束，只能查看",
            "agent.draft.consent.not_saved" to "同意没有保存成功",
            "agent.draft.quota.tomorrow" to "今天的提问次数用完了，明天再来吧",
        )

    /** 带 {month} 的原文，留给 [format] 填；先取契约，再取钱包草稿（[WalletDraftTexts.text] 会去掉没填的占位）。 */
    private val WALLET_EARLIEST: String get() = DefaultTexts.text(EARLIEST_KEY) ?: WalletDraftTexts.DRAFTS[EARLIEST_KEY].orEmpty()

    private val PLACEHOLDER = Regex("\\{[a-z0-9_]+\\}")

    /** 契约优先（texts.default.json），其次本表；都没有返回空串（不显示原始键）。带 {变量} 的原文原样返回，由 [format] 填。 */
    override fun text(key: String): String = DefaultTexts.text(key) ?: DRAFTS[key].orEmpty()

    /** 服务端给的一句话；服务端字典没接上时会把键名原样下发，这时换成本机的同键文字，不把键名显示给用户。 */
    fun resolve(serverText: String): String = text(serverText).ifEmpty { serverText }

    fun has(key: String): Boolean = DefaultTexts.text(key) != null || key in DRAFTS

    /** 填 {变量}；仍有没填上的变量时去掉占位（不把占位符显示给用户）。 */
    fun format(
        key: String,
        vars: Map<String, String>,
    ): String = vars.entries.fold(text(key)) { acc, (name, value) -> acc.replace("{$name}", value) }.replace(PLACEHOLDER, "")

    /** 收益卡预估收益下的说明行（鸿蒙 R1-15）：「最早预计 11 月结算」+ 逾期时「入账核对中」，用 · 连接；都没有为空串。 */
    fun earningsCredit(
        month: String?,
        overdue: Boolean,
    ): String =
        listOfNotNull(
            month?.let { format("agent.draft.earnings.earliest", mapOf("month" to it)) },
            text("agent.draft.earnings.credit_overdue").takeIf { overdue },
        ).joinToString(LINE_SEPARATOR)
}
