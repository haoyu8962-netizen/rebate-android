package com.couli.core.me

import com.couli.core.wallet.WalletDraftTexts
import com.couli.generated.DefaultTexts

/** 「我的」类页面取文案的接口（BR-TEXT-12：页面不写中文，只取键）。生产由 App 组合（契约字典 → 本表 → 已有草稿表）。 */
interface MeTexts {
    /** 缺键为空串。 */
    fun text(key: String): String

    /** 填 {变量}；仍有没填上的变量时用契约 fallback，没有 fallback 时去掉未填的占位。 */
    fun format(
        key: String,
        vars: Map<String, String>,
    ): String
}

/**
 * 「我的」、设置、隐私中心、关于、封禁 / 冻结说明、申诉、通知设置、修改昵称与客服半屏里契约 texts.default.json 还没有的文案键（rule-gaps G08、G35；
 * 照 N-26、N-30、N-31、N-32 的集中草稿表做法）。原文逐字取 规划/08 BR-TEXT-23 细则表
 * （risk_reason.*）或设计稿（Me、Settings*、NotifySettings*、PrivacyCenter*、About、RiskNotice*、Appeal*、Cs* 画板）；规划与设计稿都没有的标
 * 「代拟」。三端同名（与鸿蒙 MeDraftTexts 逐键一致）。已在契约字典（privacy.*、perm.*、settings.clear_cache.*、about.copy_diagnostics*、
 * cs.wechat_unavailable / .copy_link / .go_help、amount_mask.*、error.*、settings.logout.*、settings.clipboard_auto.* 等）
 * 与已有草稿表（App 的 LoginDraftTexts、ClipboardDraftTexts）里的键不在这里重复建。
 *
 * 整张表都是「待定稿，不得提审」：TODO(N-33) 契约补键后改为字典优先、本表兜底；提审前（QA-07）必须替换。
 * 代拟：me.load_failed、me.network_error、me.copy_failed、settings.phone.bound（G07）、nickname.empty、nickname.too_long、
 * notify.switch_failed、
 * privacy_center.withdraw_failed、privacy_center.personalization_failed、risk.refresh_failed（Android 追加）、
 * risk.normal.*（G09）、appeal.submitted、appeal.next.logout（去掉了 G30 不显示的注销）、me.switch.*、me.retry、me.close、
 * me.back、appeal.lifted.title.history、appeal.lifted.desc.history、appeal.state_appealing。设计稿自拟的：nickname.saved
 * （flow-map §23.1.7）、settings.reset_tip.done（§23.2.7）。
 */
object MeDraftTexts : MeTexts {
    const val NETWORK_KEY = "me.network_error"

    /** TODO(N-33) 待定稿，不得提审。键 → 草稿文字。末尾几个是余额卡与钱包页共用的说法，直接取钱包那张表，不另写一份。 */
    val DRAFTS: Map<String, String> =
        mapOf(
            "me.title" to "我的",
            "me.invite_code" to "我的邀请码",
            "me.copy" to "复制",
            "me.inviter_bound" to "邀请人：已绑定",
            "me.inviter_unbound" to "邀请人：未绑定",
            "me.withdrawable" to "可提现余额",
            "me.withdraw" to "提现",
            "me.estimated" to "预估收益",
            "me.grid.withdraw_records" to "提现记录",
            // 余额卡右上角进钱包的入口字（BR-TEXT-14 表 C，D-21）；me.grid.wallet 只在余额卡没出来、钱包格还留在宫格时用
            "me.balance.wallet_entry" to "钱包",
            "me.grid.share" to "分享赚",
            "me.grid.backfill" to "补填邀请码",
            "me.grid.earnings" to "收益看板",
            "me.grid.auth" to "授权管理",
            "me.bell" to "消息中心",
            "me.guide_bar.close" to "关闭提示",
            "me.amount_hidden" to "金额已隐藏",
            // APP-12v G-M13：眼睛切换为显示后的播报（草稿，待 content 登记）
            "me.amount_shown" to "金额已显示",
            "me.copy_failed" to "复制失败，请重试",
            "me.load_failed" to "资料没有加载出来",
            "me.network_error" to "网络不可用，请检查网络后重试",
            "me.retry" to "重试",
            "me.close" to "关闭",
            "me.back" to "返回",
            "me.switch.role" to "开关",
            "me.switch.on" to "已打开",
            "me.switch.off" to "已关闭",
            "settings.title" to "设置",
            "settings.phone.bound" to "已绑定",
            "settings.agreement" to "用户协议与隐私政策",
            "settings.agreement.user" to "用户协议",
            "settings.agreement.privacy" to "隐私政策",
            "settings.reset_tip" to "重新显示下单须知",
            "settings.reset_tip.done" to "已重新显示下单须知",
            "settings.guest_footer" to "登录后可以管理账号、授权和通知",
            "settings.go_login" to "去登录",
            "nickname.title" to "修改昵称",
            "nickname.label" to "昵称",
            "nickname.counter" to "{n}/{max_len}",
            "nickname.save" to "保存",
            "nickname.clear" to "清除昵称",
            "nickname.saved" to "昵称已修改",
            "nickname.empty" to "请输入昵称",
            "nickname.too_long" to "昵称最多 {max_len} 个字",
            "notify.title" to "通知设置",
            "notify.service" to "服务类推送",
            "notify.service_desc" to "跟单成功、返利结算、提现结果等消息。关闭后不再推送，消息中心里照常可以看到",
            "notify.switch_failed" to "设置没有保存，请稍后再试",
            "privacy_center.title" to "隐私中心",
            "privacy_center.collect_list" to "个人信息收集清单",
            "privacy_center.share_list" to "第三方共享清单",
            "privacy_center.privacy_policy" to "隐私政策",
            "privacy_center.agreement" to "用户协议",
            "privacy_center.personalization" to "个性化推荐",
            "privacy_center.personalization_desc" to "关闭后，首页推荐不再参考你的浏览、搜索和点击记录",
            "privacy_center.withdraw_title" to "撤回同意",
            "privacy_center.withdraw_desc" to "撤回后本机会退出登录并进入基本模式，只能浏览",
            // 没登录、从强更页进来时的卡片说明：取确认框同一情形那一句的说法；08 还没登记键名
            "privacy_center.withdraw_desc_guest" to "撤回后本机会进入基本模式，只能浏览",
            "privacy_center.withdraw_desc_update" to "撤回后，更新完要重新同意隐私政策才能使用完整功能",
            // BR-TEXT-14 表 D：确认框正文在没有注销入口的安装包、没登录、从强更页进来时各用一句；契约字典补上同名键后自动取字典
            "privacy.withdraw.confirm.body_beta" to "撤回后本机会退出登录并进入基本模式，只能浏览。账号和数据不会删除",
            "privacy.withdraw.confirm.body_guest" to "撤回后本机会进入基本模式，只能浏览",
            "privacy.withdraw.confirm.body_update" to
                "撤回后，更新完要重新同意隐私政策才能使用完整功能。已登录的会退出登录，账号和数据不会删除",
            "privacy_center.withdraw" to "撤回同意",
            "privacy_center.withdraw_failed" to "撤回没有生效，请稍后再试",
            "privacy_center.basic_title" to "开启完整功能",
            "privacy_center.basic_desc" to "同意隐私政策后，可以登录、领券购买、查看返利",
            "about.title" to "关于凑狸",
            "about.app_name" to "凑狸",
            "about.version" to "版本 {version}（{build}）",
            "about.filing_title" to "生成式 AI 服务公示",
            "risk_reason.malicious_rights" to "异常售后维权",
            "risk_reason.fraud_invite" to "异常邀请行为",
            "risk_reason.abnormal_trade" to "异常交易",
            "risk_reason.account_security" to "账户安全核验",
            "risk_reason.other" to "违反用户协议",
            "risk.banned.desc" to "限制期间只能查看本页、提交申诉、联系客服、注销账号或退出登录。",
            "risk.banned.desc.no_deletion" to "限制期间只能查看本页、提交申诉、联系客服或退出登录。",
            // BR-TEXT-14 表 C 账号状态页：处理中或不能再申诉时去掉「提交申诉」的整句；08 还没登记键名
            "risk.banned.desc.no_appeal" to "限制期间只能查看本页、联系客服、注销账号或退出登录。",
            "risk.banned.desc.no_deletion.no_appeal" to "限制期间只能查看本页、联系客服或退出登录。",
            "risk.banned.note.no_appeal" to "限制期间不能使用消息中心，申诉的处理进度和结果、进行中提现的处理进度都在本页查看。",
            "risk.frozen.note.no_appeal" to "到期后会自动恢复，恢复时会发站内信通知你。",
            "risk.frozen.note_no_until.no_appeal" to "恢复时会发站内信通知你。",
            "risk.withdrawal_row" to "{amount} · {status}",
            "risk.normal.title" to "账号状态正常",
            "risk.normal.back_home" to "返回首页",
            "appeal.title" to "申诉",
            "appeal.placeholder" to "请说明情况，方便我们核实",
            "appeal.submitted" to "申诉已提交",
            "appeal.content" to "说明",
            "appeal.lifted.desc" to "你的申诉已通过，相关限制已解除。",
            "appeal.lifted.title.history" to "申诉已通过",
            "appeal.lifted.desc.history" to "你的申诉已通过。当前状态以下方显示为准。",
            "appeal.state_normal" to "正常",
            "appeal.lifted.note.banned" to "购物前需重新完成平台授权。限制期间的通知已放进消息中心，现在可以查看。",
            // BR-TEXT-14 表 C 申诉结果页、BR-TEXT-23 need_reauth：只在淘宝绑定是 invalid 时显示；08 还没登记键名
            "appeal.lifted.reauth_taobao" to "想拿淘宝返利，购买前需要重新完成淘宝授权。",
            "appeal.withdraw" to "提现",
            "appeal.withdraw_ok" to "可以正常申请",
            "appeal.upheld.desc" to "你的申诉已处理，维持原处理结果。如有疑问请联系客服。",
            "appeal.upheld.result_line" to "维持原处理结果 · {time}",
            "appeal.current_account_state" to "当前账号状态",
            "appeal.state" to "状态",
            "appeal.next.logout" to "也可以退出登录。",
            "cs.title" to "联系客服",
            "cs.safety" to "客服不会向你索要验证码或密码",
            "cs.retry" to "重试",
            // BR-TEXT-14 表 C 已登记原键名，待契约入字典
            "cs.wechat_unavailable.no_link" to "未安装微信，无法直接打开客服",
            "cs.open_failed.desc_no_link" to "请稍后再试",
            // 设计稿 service.fail 的原句，08 还没有登记键
            "cs.copy_link.failed" to "复制失败，请长按下方链接手动复制",
            "我的订单" to "me.grid.orders",
            "钱包" to "me.grid.wallet",
            "余额流水" to "me.grid.ledger",
            "提现记录" to "me.grid.withdraw_records",
            "我的收藏" to "me.grid.favorites",
            "分享赚" to "me.grid.share",
            "补填邀请码" to "me.grid.backfill",
            "邀请好友" to "me.grid.invite",
            "收益看板" to "me.grid.earnings",
            "帮助中心" to "me.grid.help",
            "联系客服" to "me.grid.cs",
            "授权管理" to "me.grid.auth",
            "设置" to "me.grid.settings", // Android 追加：BR-TEXT-14 正文的兜底句（统一错误消息函数：字典 → 服务端 msg → 本句，G13）；加载中的读屏名（代拟）
            "me.unfinished" to "操作未完成，请稍后再试",
            "me.loading" to "加载中",
            // Android 追加（代拟，R2-04）：RiskNotice 已有内容时刷新失败的标示（后接统一错误文案）
            "risk.refresh_failed" to "状态没有刷新，下面是上次读到的结果。",
            // Android 追加（代拟）：个性化开关同步失败的一次性提示（brief §2.5：本机仍按用户选择保存，不回滚）
            "privacy_center.personalization_failed" to "设置已在本机生效，同步到服务器没有成功，可以稍后再切换一次",
        ) +
            WalletDraftTexts.DRAFTS.filterKeys {
                it in
                    setOf("wallet.received", "wallet.earliest_label", "wallet.earliest", "wallet.overdue")
            }

    /**
     * 页面沿用的键 → 契约字典里同一句话的正式键（账号状态页、申诉页）。这些句子只在契约里维护，草稿表不再存；页面改用正式键后删掉对应的行。
     */
    val CONTRACT_KEYS: Map<String, String> =
        mapOf(
            "risk.title" to "risk_notice.title",
            "risk.banned.title" to "error.10006",
            "risk.reason" to "risk_notice.reason_label",
            "risk.limit" to "risk_notice.period_label",
            "risk.limit.long" to "risk_notice.period_none",
            "risk.withdrawals" to "risk_notice.withdrawal_label",
            "risk.banned.note" to "risk_notice.banned.appeal_hint",
            "risk.submit" to "appeal.submit_entry",
            "risk.contact_cs" to "cs.sheet.title",
            "risk.logout" to "settings.logout",
            "risk.appeal" to "risk_notice.appeal_label",
            "risk.appeal.processing" to "risk_notice.appeal_processing",
            "risk.banned_appealing.note" to "risk_notice.banned.appealing",
            "risk.view_progress" to "appeal.view_progress",
            "risk.latest_appeal" to "risk_notice.appeal_last_label",
            "risk.upheld" to "appeal.result.upheld",
            "risk.banned_upheld.note" to "risk_notice.banned.upheld",
            "risk.frozen.title" to "risk_notice.frozen.title",
            "risk.frozen.desc" to "risk_notice.frozen.desc",
            "risk.frozen_until" to "risk_notice.frozen.until_label",
            "risk.frozen.note" to "risk_notice.frozen.hint",
            "risk.frozen.note_no_until" to "risk_notice.frozen.hint_no_until",
            "risk.frozen_appealing.note" to "risk_notice.frozen.appealing",
            "risk.frozen_upheld.note" to "risk_notice.banned.upheld",
            "appeal.target" to "appeal.form.target",
            "appeal.type" to "appeal.form.type",
            "appeal.type.account" to "appeal.form.type.account",
            "appeal.current_state" to "appeal.form.current_status",
            "appeal.reason" to "risk_notice.reason_label",
            "appeal.frozen_until" to "risk_notice.frozen.until_label",
            "appeal.content_label" to "appeal.form.note_title",
            "appeal.note.banned" to "appeal.form.desc.banned",
            "appeal.note.frozen" to "appeal.form.desc.frozen",
            "appeal.submit" to "appeal.form.submit",
            "appeal.progress.badge" to "appeal.progress.step.processing",
            "appeal.progress.heading" to "appeal.progress.processing",
            "appeal.timeline.submitted" to "appeal.progress.step.submitted",
            "appeal.timeline.processing" to "appeal.progress.step.processing",
            "appeal.timeline.processing_desc.banned" to "appeal.progress.scope.banned",
            "appeal.timeline.processing_desc.frozen" to "appeal.progress.scope.frozen",
            "appeal.timeline.result" to "appeal.progress.step.result",
            "appeal.timeline.result_pending.banned" to "appeal.progress.result_pending.banned",
            "appeal.timeline.result_pending.frozen" to "appeal.progress.result_pending.frozen",
            "appeal.content_section" to "appeal.progress.content_title",
            "appeal.footer" to "appeal.progress.no_repeat",
            "appeal.contact_cs" to "cs.sheet.title",
            "appeal.lifted.title.banned" to "appeal.result.lifted.title",
            "appeal.lifted.title.frozen" to "appeal.result.lifted_frozen.title",
            "appeal.conclusion" to "appeal.result.conclusion",
            "appeal.passed" to "appeal.result.passed",
            "appeal.closed_at" to "appeal.result.handled_at",
            "appeal.account_state" to "risk_notice.title",
            "appeal.state_appealing" to "appeal.progress.processing",
            "appeal.start" to "appeal.result.lifted.start",
            "appeal.view_messages" to "appeal.result.lifted.view_messages",
            "appeal.lifted.note.frozen" to "appeal.result.lifted_frozen.hint",
            "appeal.go_wallet" to "appeal.result.lifted_frozen.go_wallet",
            "appeal.upheld.badge" to "appeal.result.handled",
            "appeal.upheld.title" to "appeal.result.upheld",
            "appeal.current_frozen_state" to "appeal.form.current_status",
            "appeal.next" to "appeal.result.next.title",
            "appeal.next.again" to "appeal.result.next.resubmit",
            "appeal.next.cs" to "appeal.result.next.ask_cs",
            "appeal.next.logout.with_deletion" to "appeal.result.next.leave",
            "appeal.next.frozen" to "appeal.result.next.frozen_others",
            "appeal.again" to "appeal.resubmit",
        )

    /** 宫格名（MeView 的 item，设计稿原文）→ 文案键。 */
    private val GRID_KEYS: Map<String, String> =
        mapOf(
            "我的订单" to "me.grid.orders",
            "钱包" to "me.grid.wallet",
            "余额流水" to "me.grid.ledger",
            "提现记录" to "me.grid.withdraw_records",
            "我的收藏" to "me.grid.favorites",
            "分享赚" to "me.grid.share",
            "补填邀请码" to "me.grid.backfill",
            "邀请好友" to "me.grid.invite",
            "收益看板" to "me.grid.earnings",
            "帮助中心" to "me.grid.help",
            "联系客服" to "me.grid.cs",
            "授权管理" to "me.grid.auth",
            "设置" to "me.grid.settings",
        )

    /** 设置行（SettingsItems 的 id，设计稿原文）→ 文案键。 */
    private val SETTINGS_KEYS: Map<String, String> =
        mapOf(
            SettingsItems.ID_PRIVACY to "settings.privacy_center",
            SettingsItems.ID_AGREEMENT to "settings.agreement",
            SettingsItems.ID_ABOUT to "settings.about",
            SettingsItems.ID_HELP to "settings.help",
            SettingsItems.ID_CLEAR_CACHE to "settings.clear_cache",
            SettingsItems.ID_CLIPBOARD to "settings.clipboard_auto",
            SettingsItems.ID_NICKNAME to "settings.nickname",
            SettingsItems.ID_PHONE to "settings.phone",
            // APP-13a：注销账号行
            SettingsItems.ID_DELETE to "settings.delete_account",
            SettingsItems.ID_AUTH to "me.grid.auth",
            SettingsItems.ID_NOTIFY to "settings.notify",
            SettingsItems.ID_RESET_TIP to "settings.reset_tip",
            SettingsItems.GROUP_ACCOUNT to "settings.group.account",
            SettingsItems.GROUP_PRIVACY to "settings.group.privacy",
            SettingsItems.GROUP_GENERAL to "settings.group.general",
        )

    /** 宫格名 → 文案键；不认识的为 null（不显示该格）。 */
    fun gridKey(item: String): String? = GRID_KEYS[item]

    /** 设置行 / 分组名 → 文案键；不认识的为 null。 */
    fun settingsKey(id: String): String? = SETTINGS_KEYS[id]

    private fun contractKey(key: String): String = CONTRACT_KEYS[key] ?: key

    /** 契约字典（先按 [CONTRACT_KEYS] 换成正式键）→ 本表；都没有为 null（App 再查已有草稿表）。 */
    fun textOrNull(key: String): String? = DefaultTexts.text(contractKey(key)) ?: DRAFTS[key]

    override fun text(key: String): String = textOrNull(key) ?: DefaultTexts.fallback(contractKey(key)).orEmpty()

    override fun format(
        key: String,
        vars: Map<String, String>,
    ): String = fill(textOrNull(key).orEmpty(), key, vars)

    /** 填变量；仍有未填占位时用契约 fallback，没有 fallback 时去掉占位并收掉多余空白与括号。 */
    fun fill(
        template: String,
        key: String,
        vars: Map<String, String>,
    ): String {
        var text = template
        vars.forEach { (name, value) -> text = text.replace("{$name}", value) }
        if (!PLACEHOLDER.containsMatchIn(text)) return text
        return DefaultTexts.fallback(contractKey(key)) ?: text.replace(DANGLING, "").trim()
    }

    private val PLACEHOLDER = Regex("\\{[a-z0-9_]+\\}")
    private val DANGLING = Regex("\\s*[（(]?\\{[a-z0-9_]+\\}[）)]?\\s*")
}
