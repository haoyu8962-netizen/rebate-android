package com.couli.app.share

import com.couli.app.search.SearchDraftTexts
import com.couli.feature.product.ProductTexts
import com.couli.generated.DefaultTexts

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
            "home.follow" to "查看订单进度",
            "home.share_note" to "生成推广链接",
            "home.invite_note" to "分享邀请码",
            "home.invite_info" to "查看邀请说明",
            "hub.empty_clip" to "剪贴板中没有可粘贴的文字",
            "hub.refresh" to "刷新收藏",
            "hub.supported" to "可识别",
            "hub.all" to "全部",
            "hub.filter" to "搜索已加载的收藏",
            "hub.no_match" to "已加载的收藏中没有匹配商品",
            "hub.input_tab" to "粘贴链接或口令",
            "hub.show_favorites" to "查看收藏",
            "hub.show_input" to "展开",
            "hub.pick" to "选择",
            "hub.picked" to "已选",
            "hub.title" to "分享好物，赚推广收益",
            "hub.parse" to "识别商品",
            "hub.generate" to "生成分享素材",
            "hub.clear" to "清空",
            "hub.limit" to "一次最多识别 3 件商品，选中一件再生成素材。",
            "hub.dedup" to "已合并重复商品，选择一件继续。",
            "hub.rules" to "分享规则",
            "hub.less" to "收起说明",
            "hub.details" to "分享前可预览文案和图片。好友通过分享链接下单后，可在分享订单查看进度。预估收益需等平台结算，退款可能导致扣回。",
            "hub.orders" to "分享订单",
            "hub.earnings" to "收益看板",
            "hub.error" to "获取失败，请稍后重试",
            "hub.retry" to "重试",
            "hub.loading" to "正在加载…",
            "hub.stale" to "商品状态已变化，请重新选品",
            "hub.invalid" to "此商品已失效或无法分享",
            "hub.full_rules" to "完整规则",
            "hub.more" to "加载更多",
            "hub.unavailable" to "当前无法使用此功能",
            "hub.preview" to "好友看到的内容",
            "hub.preview.hide" to "收起预览",
            "hub.preview.up" to "前移",
            "hub.preview.down" to "后移",
            "backfill.title" to "补填邀请码",
            "backfill.heading" to "补填好友的邀请码",
            "backfill.confirm_title" to "确认邀请人",
            "backfill.confirm" to "确认绑定",
            "backfill.cancel" to "返回修改",
            "backfill.note" to "绑定后不能自行更改。",
            "share.page.title" to "分享商品",
            "share.page.back" to "返回",
            "share.generating" to "正在生成你的分享链接",
            "share.generating.cancel" to "取消",
            "share.failed.dismiss" to "知道了",
            "share.authorize" to "去授权",
            // ---- 预估推广收益提示条（只在本页）
            "share.est_promo.note" to "仅你可见，以平台结算为准",
            // ---- 商品图
            "share.images.title" to "选择素材",
            "share.images.selected" to "已选 {n} / {total}",
            "share.images.select_all" to "全选",
            "share.images.select_none" to "取消全选",
            "share.images.note" to "图片来自平台商品信息；点图片看大图",
            // 08 BR-TEXT-14 表 C 已有、契约还没收的原句
            "share.images.none_selected" to "先选至少 1 张图片，才能保存图片；现在分享只带文案",
            // 没有【保存图片】时（Android 8、9）沿用原来这一句
            "share.images.none_selected.text_only" to "没有选择图片，分享时只发送文案",
            "share.images.poster" to "含二维码",
            "share.images.poster_label" to "含二维码的海报",
            "share.images.item" to "商品图 {index}",
            // 选择圈的读屏名带勾选状态与分享序号（03 §10.5：圈里画的序号也要读到；设备验收第 1 轮 A2）
            "share.images.check.selected" to "{label}，已选，第 {n} 张分享",
            "share.images.check.unselected" to "{label}，未选",
            "share.images.open" to "查看大图",
            "share.images.not_ready" to "有图片还没加载出来，请稍后重试或取消勾选",
            // ---- 分享文案（ProductShare-v2、ProductShareEdit-v2、ProductShareEdited-v2、ProductShareEditOverwriteConfirm-v2）
            "share.copy.title" to "分享文案",
            "share.copy.edit" to "编辑文案",
            "share.copy.edit_done" to "完成",
            "share.copy.edit_cancel" to "取消",
            "share.copy.edited" to "已编辑",
            "share.copy.editing" to "编辑中",
            "share.copy.includes" to "文案包含",
            "share.copy.required" to "（必选）",
            "share.copy.fixed_note" to "口令或链接与价格说明固定接在文案末尾，不能修改或删除",
            "share.copy.locked_note" to "编辑时不能改勾选项，点「完成」或「取消」后再改",
            "share.copy.disclaimer" to "可选内容随商品信息变化；文案不含收益金额，好友看到的价格以下单页为准",
            "share.copy.confirm_ok" to "确定",
            "share.copy.confirm_cancel" to "取消",
            // ---- 口令 / 链接卡与底栏
            "share.tpwd.label" to "淘口令 · 好友复制后打开淘宝下单",
            "share.link.label" to "下单链接 · 好友打开后下单",
            "share.copy_short" to "复制",
            "share.copy_failed" to "复制没有成功，请重试",
            // 08 BR-TEXT-14 表 C 已有、契约还没收的原句（其余保存提示契约已有：share.saved、share.save_images.partial / .failed）
            "share.saving" to "保存中",
            "share.save_images.dedup_all" to "所选图片已保存到相册，没有重复保存",
            "share.editing_blocked" to "正在编辑文案，点「完成」或「取消」后才能复制和分享",
            "share.system_share.unavailable" to "暂时无法打开系统分享，可以先复制文案",
            "share.chooser.title" to "分享到",
            // ---- 大图预览（F4，未定稿的推荐默认）
            "share.preview.close" to "关闭",
            "share.preview.position" to "{current} / {total}",
            "share.preview.failed" to "图片没有加载出来",
        )

    private val PLACEHOLDER = Regex("\\{[a-z0-9_]+\\}")

    private fun raw(key: String): String? = DefaultTexts.text(key) ?: DRAFTS[key] ?: SearchDraftTexts.DRAFTS[key]

    /** 先取契约字典，再取本表与搜索 / 详情草稿表；带 {变量} 的文案（没有给值）用 fallback。缺键返回空串。 */
    override fun text(key: String): String {
        val text = raw(key) ?: DefaultTexts.fallback(key) ?: return ""
        return if (PLACEHOLDER.containsMatchIn(text)) DefaultTexts.fallback(key) ?: text.replace(PLACEHOLDER, "") else text
    }

    /** 填 {变量}；值为空或仍有没填上的变量时用 fallback（BR-TEXT-14：缺变量回退）。 */
    @Suppress("ReturnCount") // 缺键、填完、回落三个出口
    override fun format(
        key: String,
        vars: Map<String, String>,
    ): String {
        var text = raw(key) ?: return text(key)
        vars.forEach { (name, value) -> if (value.isNotEmpty()) text = text.replace("{$name}", value) }
        if (!PLACEHOLDER.containsMatchIn(text)) return text
        return DefaultTexts.fallback(key) ?: text.replace(PLACEHOLDER, "")
    }
}
