package com.couli.app.share

import com.couli.app.search.SearchDraftTexts
import com.couli.core.clientcore.TextTable
import com.couli.feature.product.ProductTexts

/**
 * 分享商品页里契约 texts.default.json 还没有的文案键（APP-13s；BR-TEXT-14 表 C 只登记了 share.* 的一部分，页面标题、商品图区、编辑态、大图预览等
 * 未入契约，对应 N-27）。照设计稿 ProductShare-v2、ProductShareConverting-v2、ProductShareUnavailable-v2、ProductShareEdit / Edited-v2 逐字集中放在
 * 这一处；画板没有原句的（大图预览、未选图说明、取不到图、拉不起系统分享、读屏句）是代理补全的默认。有键的（share.*、share_hub.rule_note、
 * price_basis*、state.*、error.*）一律读 DefaultTexts；平台名、商品图占位沿用 [SearchDraftTexts]。
 *
 * TODO(N-27) 整张表都是「待定稿，不得提审」：契约补键后删除本文件、改读 DefaultTexts；提审前（QA-07）必须替换。
 */
internal object ShareDraftTexts : ProductTexts {
    /** TODO(N-27) 待定稿，不得提审。键 → 草稿文字。 */
    val DRAFTS: Map<String, String> =
        mapOf(
            // ---- 页面与生成（ProductShare-v2 顶栏、ProductShareConverting-v2、ProductShareUnavailable-v2）
            "home.benefits" to "我的返利",
            "home.wallet" to "我的钱包",
            "home.no_order" to "暂无待跟进的订单",
            "home.no_order.hint" to "看看第一单怎么省",
            "hub.empty_clip" to "剪贴板中没有可粘贴的文字",
            "hub.manage" to "管理收藏",
            "hub.refresh" to "刷新收藏",
            "hub.supported" to "可识别",
            "hub.all" to "全部",
            "hub.no_match" to "已加载的收藏中没有匹配商品",
            "hub.input_tab" to "粘贴链接或口令",
            "hub.title" to "分享好物，赚推广收益",
            "hub.parse" to "识别商品",
            "hub.clear" to "清空",
            "hub.rules" to "分享规则",
            "hub.orders" to "分享订单",
            "hub.earnings" to "收益看板",
            "hub.error" to "获取失败，请稍后重试",
            "hub.retry" to "重试",
            "hub.loading" to "正在加载…",
            "hub.stale" to "商品状态已变化，请重新选品",
            "hub.more" to "加载更多",
            "hub.unavailable" to "当前无法使用此功能",
            "hub.preview" to "好友看到的内容",
            "hub.preview.hide" to "收起预览",
            "hub.preview.up" to "前移",
            "hub.preview.down" to "后移",
            "backfill.confirm" to "确认绑定",
            "share.page.title" to "分享商品",
            "share.page.back" to "返回",
            "share.generating" to "正在生成你的分享链接",
            "share.failed.dismiss" to "知道了",
            "share.authorize" to "去授权",
            "share.contact" to "联系客服",
            "share.auth_unknown" to "暂时查不到授权结果，请稍后再试",
            "btn.back_to_product" to "返回商品",
            // ---- 预估推广收益提示条（只在本页）
            "share.est_promo.note" to "仅你可见，以平台结算为准",
            // ---- 商品图
            "share.images.title" to "选择素材",
            "share.images.selected" to "已选 {n} / {total}",
            "share.images.select_all" to "全选",
            // 08 BR-TEXT-14 表 C 已有、契约还没收的原句
            "share.images.deselect_all" to "取消全选",
            "share.images.hint" to "图片来自平台商品信息；点图片看大图。圈里的数字是发出去的顺序",
            "share.images.hint_not_ready" to "图片来自平台商品信息；点图片看大图。圈里的数字是发出去的顺序。还没加载好的图片暂时不能选",
            "share.images.none_selected" to "先选至少 1 张图片，才能保存图片；现在分享只带文案",
            // 没有【保存图片】时（Android 8、9）沿用原来这一句
            "share.images.none_selected.text_only" to "没有选择图片，分享时只发送文案",
            "image.name.poster" to "分享海报（含二维码）",
            "image.name.other" to "商品图",
            "share.images.poster_label" to "含二维码的海报",
            "share.images.item" to "商品图 {index}",
            // 选择圈的读屏名带勾选状态与分享序号（03 §10.5：圈里画的序号也要读到；设备验收第 1 轮 A2）
            "share.images.check.selected" to "{label}，已选，第 {n} 张分享",
            "share.images.check.unselected" to "{label}，未选",
            "share.images.check.not_ready" to "{label}，{state}，暂时不能选",
            "share.images.open" to "查看大图",
            "share.images.not_ready" to "有图片还没加载出来，请稍后重试或取消勾选",
            // ---- 分享文案（ProductShare-v2、ProductShareEdit-v2、ProductShareEdited-v2、ProductShareEditOverwriteConfirm-v2）
            "share.copy.title" to "分享文案",
            "share.copy.edit" to "编辑文案",
            "share.copy.edit_done" to "完成",
            "share.copy.edit_discard" to "放弃修改",
            "share.copy.edit_continue" to "继续编辑文案",
            "share.copy.edit_close" to "收起",
            "share.copy.editing" to "编辑中",
            "share.copy.includes" to "文案包含",
            "share.copy.required" to "（必选）",
            "share.copy.locked_note" to "编辑时不能改勾选项，点「完成」或「放弃修改」后再改",
            // 08 BR-TEXT-14 表 C 已有、契约还没收的原句；{code_name} 淘宝是「淘口令」，京东、拼多多是「链接」
            "share.copy_text.edited" to "已编辑",
            "share.copy_text.fixed_note" to "{code_name}与价格说明固定接在文案末尾，不能修改或删除",
            "share.code_name.tpwd" to "淘口令",
            "share.code_name.link" to "链接",
            "share.copy.disclaimer" to "可选内容随商品信息变化；文案不含收益金额，好友看到的价格以下单页为准",
            "share.copy.confirm_ok" to "确定",
            "share.copy.confirm_cancel" to "取消",
            // ---- 分享规则、分享订单与底栏
            "share.rule.more" to "完整规则见帮助中心「分享规则」",
            "share.rule.close" to "关闭",
            "share.orders" to "查看分享订单",
            "share.copy_failed" to "复制没有成功，请重试",
            // 08 BR-TEXT-14 表 C 已有、契约还没收的原句（其余保存提示契约已有：share.saved、share.save_images.partial / .failed）
            "share.saving" to "保存中",
            "share.save_images.dedup_all" to "所选图片已保存到相册，没有重复保存",
            "share.save_images.dedup_one" to "这张图片已保存到相册，没有重复保存",
            "share.system_share.copied" to "文案已复制，可在目标应用粘贴",
            "share.editing_blocked" to "正在编辑文案，点「完成」或「放弃修改」后才能复制和分享",
            "share.system_share.unavailable" to "暂时无法打开系统分享，可以先复制文案",
            "share.chooser.title" to "分享到",
            // ---- 大图预览（F4，未定稿的推荐默认）
            "share.preview.close" to "关闭",
            "share.preview.position" to "{current} / {total}",
            // 08 BR-TEXT-14 表 C 已有、契约还没收的原句
            "image_viewer.caption" to "图 {index} · {name} · {state}",
            "image_viewer.order" to "发出去时排第 {n} 张",
            "image_viewer.unselected" to "未选",
            "image_viewer.not_loaded" to "没有加载出来",
            "image_viewer.save_one" to "保存这张",
            "image_viewer.done" to "完成",
            "image_viewer.selected" to "已选",
            "image_viewer.select" to "选择",
        )

    private val TABLE = TextTable({ DRAFTS[it] ?: SearchDraftTexts.DRAFTS[it] })

    /** 契约字典在前，草稿在后；下发的文字先于两者（[TextTable]，BR-TEXT-12）。缺键返回空串。 */
    override fun text(key: String): String = TABLE.text(key)

    /** 填 {变量}；缺变量时用不带变量的那一句，没有那一句就不显示。 */
    override fun format(
        key: String,
        vars: Map<String, String>,
    ): String = TABLE.format(key, vars)
}
