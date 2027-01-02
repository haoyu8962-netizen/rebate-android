package com.couli.app.clipboard

import com.couli.core.clientcore.TextTable

/**
 * 剪贴板识别（APP-07）里契约 texts.default.json 还没有的文案键（规则空白 G11，needs.md N-30）：照规划原文（BR-TEXT-14、BR-INV-04）或设计稿
 * HomeClipboard、HomeClipboardInvite、SearchTyping、LoginCodeInvite、Settings、SettingsGuest、ShareHubInvalid 逐字集中放在这一处。三端同名
 * （iOS / Android / 鸿蒙 ClipboardDraftTexts）。有键的（clipboard.prompt、clipboard.invite_prompt、error.*）一律读 DefaultTexts，不放这里。
 *
 * TODO(N-30) 整张表都是「待定稿，不得提审」：契约补键后删除本文件、改读 DefaultTexts；提审前（QA-07）必须替换。
 */
internal object ClipboardDraftTexts {
    /** TODO(N-30) 待定稿，不得提审。键 → 草稿文字。 */
    val DRAFTS: Map<String, String> =
        mapOf(
            // ---- HomeClipboard / HomeClipboardInvite-v3：提示条按钮（商品条设计稿按钮字「粘贴」；邀请条按 HomeClipboardInvite-v3 与 BR-INV-04 为「绑定」，
            // APP-11v A6，三端同键；行为不变）、读屏名与关闭
            "clipboard.prompt.action" to "粘贴",
            "clipboard.prompt.action_label" to "粘贴查返利",
            "clipboard.invite_prompt.action" to "绑定",
            "clipboard.invite_prompt.action_label" to "绑定邀请人",
            "clipboard.prompt.close" to "关闭",
            // ---- Android 自绘粘贴按钮（BR-ID-16「粘贴查返利」）与 SearchTyping 的说明文字
            "clipboard.paste_entry" to "粘贴查返利",
            "clipboard.paste_entry.hint" to "复制了商品链接？点下方按钮识别并查返利",
            // ---- 30132 的【用商品名搜索】（BR-TEXT-14 表 A；ShareHubInvalid 的提示样式）
            "clipboard.search_by_name" to "用商品名搜索",
            "clipboard.notice.close" to "关闭",
            // ---- 识别半屏的标题（08 README §7 的键，契约未收录；与 AI 助手页同键同字）；从别的 App 分享来的、搜索框提交的不是复制来的，用 card_list.title
            "clipboard.sheet.title" to "你复制的商品",
            "clipboard.sheet.title_multi" to "你复制的 {count} 件商品",
            "clipboard.card_list.title" to "识别到的商品",
            "clipboard.card_list.close" to "关闭",
            // ---- 游客在邀请条上点【绑定】之后（BR-INV-04）：只说记下了，登录成功后才绑定
            "clipboard.invite_saved" to "已记下好友邀请码 {invite_code}",
            // ---- FU-CLIP C6 / C7：系统分享提示条与「上传前可见平台」（K26、K28；TODO(N-34) 待契约补键，提审前替换；与鸿蒙同键同字）
            "clipboard.share_prompt" to "收到分享的{platform_name}商品，查返利？",
            "clipboard.share_prompt.action" to "查返利",
            "clipboard.share_prompt.label" to "检测到{platform_name}商品链接，查返利",
            "clipboard.share_prompt.label_tpwd" to "检测到{platform_name}口令，查返利",
            "clipboard.prompt.detail" to "{platform_name}商品链接 {display}",
            "clipboard.prompt.detail.tpwd" to "{platform_name}口令",
            "clipboard.prompt.detail.more" to "等 {count} 个",
        )

    private val TABLE = TextTable(DRAFTS::get)

    /** 契约字典在前，草稿在后；下发的文字先于两者（[TextTable]，BR-TEXT-12）。缺键返回空串。 */
    fun text(key: String): String = TABLE.text(key)

    /** 填 {变量}；缺变量时用不带变量的那一句，没有那一句就不显示。 */
    fun format(
        key: String,
        vars: Map<String, String>,
    ): String = TABLE.format(key, vars)
}
