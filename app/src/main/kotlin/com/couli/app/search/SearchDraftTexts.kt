package com.couli.app.search

import com.couli.feature.product.ProductTexts
import com.couli.feature.search.SearchTexts
import com.couli.generated.DefaultTexts

/**
 * 搜索页与商品详情页里契约 texts.default.json 还没有的文案键（APP-06a rule-gaps：普通搜索空态键、平台名、排序名等未入契约，对应 N-27）。
 * 照设计稿 Search、SearchTyping、SearchEmpty、SearchFilterPrice、SearchDisclaimerNote、Product、A11yHitSearch、A11yFocusProduct 逐字集中
 * 放在这一处；排序名照 BR-PRICE-18。三端同名（iOS / Android / 鸿蒙 SearchDraftTexts）。有键的（error.*、external_page.retry）一律读
 * DefaultTexts，不放这里。价格、返利、购买按钮动词与口径说明的词在 DesignSystem PriceTerms（N-11）。
 *
 * TODO(N-27) 整张表都是「待定稿，不得提审」：契约补键后删除本文件、改读 DefaultTexts；提审前（QA-07）必须替换。
 */
internal object SearchDraftTexts : SearchTexts, ProductTexts {
    /** TODO(N-27) 待定稿，不得提审。键 → 草稿文字。 */
    val DRAFTS: Map<String, String> =
        mapOf(
            // ---- 平台名（contracts/enums/platform.yaml 的显示名未入契约字典）
            "platform.taobao" to "淘宝",
            "platform.jd" to "京东",
            "platform.pdd" to "拼多多",
            "platform.meituan" to "美团",
            "platform.vip" to "唯品会",
            "platform.douyin" to "抖音",
            "platform.eleme" to "饿了么",
            "platform.kuaishou" to "快手",
            "platform.suning" to "苏宁",
            // ---- 卡片（DesignSystem ProductCardMapper）
            "card.disclaimer_button" to "价格与返利说明",
            "card.image_placeholder" to "商品图",
            "card.disclaimer_title" to "价格与返利说明",
            "card.disclaimer_close" to "知道了",
            // 价格不可用（BR-PRICE-01、AC-S1-09「暂时查不到该商品价格」）、取价处的降级提示（BR-PRICE-11）、按钮「稍后再试」（BR-TEXT-14 表 C）
            "card.price_unavailable" to "暂时查不到该商品价格",
            "card.price_stale" to "价格可能已变化，以下单页为准",
            "card.retry_later" to "稍后再试",
            // ---- Search / SearchTyping
            "search.back" to "返回",
            "search.hot_words" to "搜索发现",
            "search.clear" to "清除",
            "search.submit" to "搜索",
            "search.layout.grid" to "切换到双列",
            "search.layout.list" to "切换到单列",
            "search.layout.grid.short" to "切换双列",
            "search.layout.list.short" to "切换列表",
            "search.history.title" to "搜索历史",
            "search.history.clear" to "清空",
            "search.history.clear_confirm.title" to "清空搜索历史？",
            "search.history.clear_confirm.desc" to "清空后不能恢复",
            "search.sort.default" to "综合排序",
            "search.sort.sales_desc" to "销量",
            "search.sort.final_price_asc" to "券后价从低到高",
            "search.sort.rebate_desc" to "返利从高到低",
            // ---- SearchFilterPrice
            "search.filter.coupon" to "只看有券",
            "search.filter.price" to "价格",
            // 两边都填的写法、「当前筛选」里的前缀、半屏标题与空框占位：BR-TEXT-14 还没有键，先照规格例子写
            "search.filter.price_range" to "{min}–{max}",
            "search.filter.price_current" to "券后 {price}",
            "search.filter.sheet.title" to "价格区间",
            "search.filter.sheet.any" to "不限",
            "search.price.at_least" to "{min} 以上",
            "search.price.at_most" to "{max} 以下",
            "search.price.preset.under_20" to "20 以下",
            "search.price.preset.20_50" to "20–50",
            "search.price.preset.50_100" to "50–100",
            "search.price.preset.over_100" to "100 以上",
            "search.price.min_label" to "价格下限",
            "search.price.max_label" to "价格上限",
            // 价格框的读屏名：08 没有单独的键，单位照下面 search.price.note 的「单位元」
            "search.price.field_spoken" to "{label}，单位元",
            "search.price.note" to "按券后价筛选，单位元。只填一边也可以。关闭不保存本次改动",
            "search.price.error.min_gt_max" to "价格下限不能高于价格上限",
            "search.price.error.out_of_range" to "请输入 0.01 到 100000 之间的金额",
            "search.filter.sheet.reset" to "重置",
            "search.filter.sheet.confirm" to "确定",
            // ---- SearchEmpty
            "search.empty.title" to "没有找到相关商品",
            "search.empty.desc" to "换个关键词，或换个平台试试",
            "search.empty.desc_one" to "换个关键词试试",
            "search.empty_filtered.title" to "没有找到符合条件的商品",
            "filter.current" to "当前筛选：{conditions}",
            "filter.separator" to "、",
            "filter.clear" to "清除筛选条件",
            "search.recommend.title" to "看看{platform_name}的其他商品",
            "search.recommend.note" to "{platform_name}推荐商品，不受当前关键词和筛选条件限制",
            // ---- 平台关闭搜索（BR-TEXT-14 表 B 50304.search_disabled）：不提粘贴的那半句，以及说明页的第二句和按钮
            "basic.search.disabled" to "{platform_name}暂不提供搜索",
            "search.unavailable" to "可以粘贴商品链接查返利",
            "search.paste_link" to "粘贴链接查返利",
            // ---- 分页
            "search.loading" to "加载中",
            "search.end" to "没有更多了",
            // ---- 缓存降级（BR-PROD-07 降级表「结果顶部显示」）
            "search.stale_notice" to "价格可能已变化，下单前以平台为准",
            // ---- Product / A11yFocusProduct
            "product.title" to "商品详情",
            "product.back" to "返回",
            "product.ask_ai" to "问问 AI",
            "product.image.view" to "查看大图",
            "product.image.close" to "关闭大图",
            "product.image.zoom" to "放大商品图片",
            "product.image.reset" to "还原商品图片",
            "product.research" to "重新搜索",
            // TODO(N-27) 待契约补键（BR-TEXT-14 表 C）：详情取不到标题时的搜索按钮。
            "btn.search_by_name" to "用商品名搜索",
            // 入账说明（BR-TEXT-04「ProductDetail『确认收货后随联盟月度结算入账』文案（texts，无变量）」、F-PROD-05；契约字典未入键）
            "product.credit_note" to "确认收货后随联盟月度结算入账",
            // BR-TEXT-13 价格历史的读屏模板；接口已有标题、来源和口径，模板与折叠状态暂缺。
            "price_trend.summary" to "自 {start_date} 以来我们记录到的价格：当前 {current}，曾为 {low}",
            "price_trend.expand" to "展开价格走势",
            "price_trend.collapse" to "收起价格走势",
            "price_trend.hint" to "拖动图表或点箭头查看价格",
            "price_trend.previous" to "上一条价格记录",
            "price_trend.next" to "下一条价格记录",
            // 详情的锚点标签、客服与店铺卡（设计稿新增，字典未入键）
            "product.tab.product" to "商品",
            "product.tab.price_trend" to "价格走势",
            "product.tab.shop" to "店铺",
            "product.customer_service" to "客服",
            "product.shop.unavailable" to "平台暂未提供店铺信息",
            // BR-PROD-04 主价带「起」，不另加规格说明
            "product.price_from" to "{amount} 起",
            // BR-TEXT-14 表 C 优惠说明半屏；拼多多的行名加「拼单」（BR-PRICE-04、05）
            "coupon.detail.title" to "优惠说明",
            "coupon.detail.pre_coupon" to "券前价",
            "coupon.detail.pre_coupon.pdd" to "拼单券前价",
            "coupon.detail.coupon" to "优惠券",
            "coupon.detail.final" to "券后",
            "coupon.detail.final.pdd" to "拼单券后",
            "coupon.detail.auto_apply" to "点购买时自动带上这张券。",
            // BR-TEXT-14 表 C 商品图的加载失败与图名
            "image.load_failed" to "图片加载失败",
            "image.tap_retry" to "点一下重试",
            "image.name.main" to "商品主图",
            "image.name.other_n" to "商品图 {n}",
            // BR-TEXT-14 仅向确实可进入收藏夹的用户提示入口。按钮保留短标签。
            "favorite.added.label" to "已收藏",
            "favorite.added.hint" to "已收藏，可在「我的 - 收藏夹」查看",
        )

    private val PLACEHOLDER = Regex("\\{[a-z0-9_]+\\}")

    /** 先取契约字典，再取草稿；带 {变量} 的文案（没有给值）用 fallback。缺键返回空串。 */
    override fun text(key: String): String {
        val raw = DefaultTexts.text(key) ?: DRAFTS[key] ?: DefaultTexts.fallback(key) ?: return ""
        return if (PLACEHOLDER.containsMatchIn(raw)) DefaultTexts.fallback(key) ?: raw.replace(PLACEHOLDER, "") else raw
    }

    /** 填 {变量}；值为空或仍有没填上的变量时用 fallback（BR-TEXT-14：缺变量回退）。 */
    @Suppress("ReturnCount") // 缺键、填完、回落三个出口
    override fun format(
        key: String,
        vars: Map<String, String>,
    ): String {
        var text = DefaultTexts.text(key) ?: DRAFTS[key] ?: return text(key)
        vars.forEach { (name, value) -> if (value.isNotEmpty()) text = text.replace("{$name}", value) }
        if (!PLACEHOLDER.containsMatchIn(text)) return text
        return DefaultTexts.fallback(key) ?: text.replace(PLACEHOLDER, "")
    }
}
