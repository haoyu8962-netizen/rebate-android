package com.couli.core.home

import kotlinx.serialization.json.JsonObject

/**
 * 首页卡片的动作（G05，03 §4.4）：只认 `{route, params?}`，其余字段（url、scheme、js、script、html、deeplink……）一律忽略。
 * 点击时原样交给 Router（入口 in_app），由 Router 按生成的路由表校验名称、since 与 params schema。
 */
data class RouteTarget(
    val route: String,
    val params: JsonObject?,
) {
    /** 交给 Router 的参数（没给为空对象；不注入 spm，G06）。 */
    val routeParams: JsonObject get() = params ?: JsonObject(emptyMap())
}

/**
 * 运营位的起止时间（BR-TEXT-29，契约 `start_at` / `end_at`，section 与条目同形）：含起点、不含终点，没给的一端不限。
 * 服务端已按它过滤一次，客户端按本机时刻再过滤（用缓存的首页时服务端那一次早就过去了）。
 */
data class HomeSchedule(
    val startMs: Long = Long.MIN_VALUE,
    val endMs: Long = Long.MAX_VALUE,
) {
    fun liveAt(nowMs: Long): Boolean = nowMs in startMs until endMs

    /** [nowMs] 之后最近的一个起止时刻（到那一刻显示会变）；没有为 null。 */
    fun nextChangeMs(nowMs: Long): Long? = listOf(startMs, endMs).filter { it > nowMs && it != Long.MAX_VALUE }.minOrNull()

    companion object {
        val ALWAYS = HomeSchedule()

        /** 时间读不懂：不出（和公告条、搜索置顶位同一口径）。 */
        val NEVER = HomeSchedule(Long.MAX_VALUE, Long.MAX_VALUE)
    }
}

/** 首页卡片类型（03 §6.3 卡片注册表；本端只编译这 8 种，未知 type 静默跳过）。 */
object HomeCardType {
    const val BANNER = "banner"
    const val ICON_GRID = "icon_grid"
    const val PRODUCT_SCROLL = "product_scroll"
    const val PRODUCT_GRID = "product_grid"
    const val ACTIVITY_ENTRY = "activity_entry"
    const val NOTICE_BAR = "notice_bar"
    const val FEED_INFINITE = "feed_infinite"
    const val POPUP = "popup"

    val ALL: Set<String> = setOf(BANNER, ICON_GRID, PRODUCT_SCROLL, PRODUCT_GRID, ACTIVITY_ENTRY, NOTICE_BAR, FEED_INFINITE, POPUP)

    /** 每种渲染器支持的最高 section version（G07：本任务都是 1）。 */
    const val MAX_VERSION = 1
}

/** `sdui_card_error.reason` 的代拟取值（G21）：只写原因，不写字段内容。 */
object HomeDropReason {
    const val MISSING_FIELD = "missing_field"
    const val BAD_TYPE = "bad_type"
    const val MISSING_VERSION = "missing_version"
    const val UNSUPPORTED_VERSION = "unsupported_version"
    const val BAD_VALUE = "bad_value"
    const val DUPLICATE_ID = "duplicate_id"
    const val BAD_ACTION = "bad_action"
}

/** 静默跳过（不记事件）的原因。 */
object HomeSkipReason {
    const val UNKNOWN_TYPE = "unknown_type"
    const val MIN_APP_VERSION = "min_app_version"
}

/** 首页图标：网络图（只收 https）或包内资源（`builtin:<名>`，只认 [HomeBuiltinIcons.NAMES]，G17）。 */
sealed interface HomeIcon {
    data class Remote(
        val url: String,
    ) : HomeIcon

    data class Builtin(
        val name: String,
    ) : HomeIcon
}

/** 包内默认用到的内置图标名（G17；代拟写法，只认这 10 个，不放行任何别的协议）。 */
object HomeBuiltinIcons {
    const val PREFIX = "builtin:"
    val NAMES: Set<String> =
        setOf(
            "platform.taobao",
            "platform.jd",
            "platform.pdd",
            "category.supermarket",
            "category.fresh",
            "category.baby",
            "category.beauty",
            "category.household",
            "category.electronics",
            "guide",
        )
}

data class BannerItem(
    val image: String,
    val action: RouteTarget,
    /** 条目级推广标识（非 null 字符串原样显示；条目没有时用卡片级，G22）。 */
    val adLabel: String?,
    val alt: String?,
    val schedule: HomeSchedule = HomeSchedule.ALWAYS,
)

/**
 * 金刚区条目的徽标（契约 `$defs/badge`，BR-TEXT-29）：kind 为 text / dot / none 三种之一。[expireMs] 是 `expire_at` 换成的绝对毫秒（没给为 null）：
 * 本机时刻到点起隐藏徽标、保留条目。dot 只钉解析、首页暂不显示（D10-2998 (b)，红点样式见 FU-AND-HOME-BADGE-DOT）。
 */
sealed interface HomeBadge {
    val expireMs: Long?

    /** 本机时刻 [nowMs] 时徽标未到期（`now < expire_at`；没有 expire_at 不过期）。 */
    fun liveAt(nowMs: Long): Boolean = expireMs.let { it == null || nowMs < it }

    data class Text(
        val text: String,
        override val expireMs: Long? = null,
    ) : HomeBadge

    data class Dot(
        override val expireMs: Long? = null,
    ) : HomeBadge

    data class None(
        override val expireMs: Long? = null,
    ) : HomeBadge
}

data class IconItem(
    val icon: HomeIcon,
    val title: String,
    val action: RouteTarget,
    /** 徽标；没给或不合法（含旧的字符串形态）为 null（只丢徽标、保留条目，D10-2998 (a)）。 */
    val badge: HomeBadge?,
    /** 条目级推广标识（G22，同 [BannerItem.adLabel]）。 */
    val adLabel: String? = null,
    val schedule: HomeSchedule = HomeSchedule.ALWAYS,
)

data class ActivityItem(
    val image: String?,
    val title: String?,
    val subtitle: String?,
    val action: RouteTarget,
    /** 条目级推广标识（G22，同 [BannerItem.adLabel]）。 */
    val adLabel: String? = null,
    val schedule: HomeSchedule = HomeSchedule.ALWAYS,
)

/** 弹窗的一个静态条目：[action] 缺失或形状不对为 null（图片不可点）。 */
data class PopupItem(
    val action: RouteTarget?,
    val schedule: HomeSchedule = HomeSchedule.ALWAYS,
)

/** 契约 NoticeItem（04 §6.2，additionalProperties: false）：时刻已在解码阶段换成绝对毫秒。 */
data class NoticeItem(
    val itemId: String,
    val contentVersion: Int,
    val text: String,
    val target: RouteTarget?,
    val closable: Boolean,
    val startMs: Long,
    val endMs: Long?,
)

/** 商品类数据源（G03、G13）：product_pool / union_material，卡片经 listPageSectionItems 自取数（03 §6.2）。 */
data class ProductSource(
    val kind: String,
)

object HomeSourceKind {
    const val STATIC = "static"
    const val API = "api"
    const val PRODUCT_POOL = "product_pool"
    const val UNION_MATERIAL = "union_material"
}

/** 解码成功的一张卡（所有可能出错的计算都在解码阶段完成，视图只做纯展示，03 §6.2 第 2 步）。 */
sealed interface HomeCard {
    val id: String
    val type: String
    val version: Int

    /** 卡片级推广标识（G22；没有为 null）。 */
    val adLabel: String?

    /** 条目数（静态来源的条目；动态来源为 0）。 */
    val itemCount: Int

    /** 整张卡的起止时间（BR-TEXT-29）。 */
    val schedule: HomeSchedule

    /** 静态条目各自的起止时间；没有条目级时间的卡为空（公告条目有自己的一套，见 [NoticeFilter]）。 */
    val itemSchedules: List<HomeSchedule> get() = emptyList()

    data class Banner(
        override val id: String,
        override val version: Int,
        override val adLabel: String?,
        val heightRatio: Double,
        val autoplayMs: Long,
        val items: List<BannerItem>,
        override val schedule: HomeSchedule = HomeSchedule.ALWAYS,
    ) : HomeCard {
        override val type: String get() = HomeCardType.BANNER
        override val itemCount: Int get() = items.size
        override val itemSchedules: List<HomeSchedule> get() = items.map { it.schedule }
    }

    data class IconGrid(
        override val id: String,
        override val version: Int,
        override val adLabel: String?,
        val columns: Int,
        val rows: Int?,
        val items: List<IconItem>,
        override val schedule: HomeSchedule = HomeSchedule.ALWAYS,
    ) : HomeCard {
        override val type: String get() = HomeCardType.ICON_GRID
        override val itemCount: Int get() = items.size
        override val itemSchedules: List<HomeSchedule> get() = items.map { it.schedule }
    }

    data class ProductScroll(
        override val id: String,
        override val version: Int,
        override val adLabel: String?,
        val title: String,
        val moreAction: RouteTarget?,
        val source: ProductSource,
        override val schedule: HomeSchedule = HomeSchedule.ALWAYS,
    ) : HomeCard {
        override val type: String get() = HomeCardType.PRODUCT_SCROLL
        override val itemCount: Int get() = 0
    }

    data class ProductGrid(
        override val id: String,
        override val version: Int,
        override val adLabel: String?,
        val columns: Int,
        val title: String?,
        val source: ProductSource,
        override val schedule: HomeSchedule = HomeSchedule.ALWAYS,
    ) : HomeCard {
        override val type: String get() = HomeCardType.PRODUCT_GRID
        override val itemCount: Int get() = 0
    }

    data class ActivityEntry(
        override val id: String,
        override val version: Int,
        override val adLabel: String?,
        val layout: String?,
        val items: List<ActivityItem>,
        override val schedule: HomeSchedule = HomeSchedule.ALWAYS,
    ) : HomeCard {
        override val type: String get() = HomeCardType.ACTIVITY_ENTRY
        override val itemCount: Int get() = items.size
        override val itemSchedules: List<HomeSchedule> get() = items.map { it.schedule }
    }

    /** 公告条：[apiSource] = true 时条目来自 listArticles(category=notice) 第一页（G10），否则用 [items]（props.items）。 */
    data class NoticeBar(
        override val id: String,
        override val version: Int,
        override val adLabel: String?,
        val scroll: Boolean,
        val apiSource: Boolean,
        val items: List<NoticeItem>,
        override val schedule: HomeSchedule = HomeSchedule.ALWAYS,
    ) : HomeCard {
        override val type: String get() = HomeCardType.NOTICE_BAR
        override val itemCount: Int get() = items.size
    }

    data class FeedInfinite(
        override val id: String,
        override val version: Int,
        override val adLabel: String?,
        val platforms: List<String>,
        val source: ProductSource,
        override val schedule: HomeSchedule = HomeSchedule.ALWAYS,
    ) : HomeCard {
        override val type: String get() = HomeCardType.FEED_INFINITE
        override val itemCount: Int get() = 0
    }

    /** 弹窗（G14）：时间段换成「当天第几分钟」，含起点不含终点；起点必须早于终点（跨零点在解码阶段丢弃）。 */
    data class Popup(
        override val id: String,
        override val version: Int,
        override val adLabel: String?,
        val image: String,
        val dailyMax: Int,
        val windowStartMinute: Int,
        val windowEndMinute: Int,
        val items: List<PopupItem>,
        /** 运营配的读屏名（契约 `props.alt`）；没配或是空白为 null。 */
        val alt: String? = null,
        override val schedule: HomeSchedule = HomeSchedule.ALWAYS,
    ) : HomeCard {
        override val type: String get() = HomeCardType.POPUP
        override val itemCount: Int get() = if (items.firstOrNull()?.action == null) 0 else 1
        override val itemSchedules: List<HomeSchedule> get() = items.map { it.schedule }

        /** [nowMs] 时能不能出：在整张卡的区间内，且条目没有全部过期（没配条目的是纯展示弹窗，只看整张卡）。 */
        fun liveAt(nowMs: Long): Boolean = schedule.liveAt(nowMs) && (items.isEmpty() || items.any { it.schedule.liveAt(nowMs) })

        /** [nowMs] 时点图片去哪：第一个还在区间内的条目。 */
        fun actionAt(nowMs: Long): RouteTarget? = items.firstOrNull { it.schedule.liveAt(nowMs) }?.action
    }
}

/** 静默跳过的一项（未知 type、min_app_version 不满足或缺本端键；不记事件）。 */
data class HomeSkipped(
    val id: String?,
    val reason: String,
)

/** 解码失败丢弃的一项（记 sdui_card_error，G21）。 */
data class HomeDropped(
    val id: String?,
    val type: String?,
    val version: Int?,
    val reason: String,
)

/**
 * 一页解码结果：[valid] = 页面级通过（sections 是数组、version 是正整数，G07）；[kept] 是按服务端顺序保留的卡（含第一个解码成功的弹窗，G14 ③，
 * 其余弹窗静默不用）。[raw] 是原始 JSON（写 LKG 只写它）。
 */
data class HomePage(
    val valid: Boolean,
    val pageKey: String?,
    val version: Int,
    val ttlSec: Int?,
    val kept: List<HomeCard>,
    val skipped: List<HomeSkipped>,
    val dropped: List<HomeDropped>,
    val raw: JsonObject,
) {
    /** 普通卡（不含弹窗），按服务端顺序。 */
    val cards: List<HomeCard> get() = kept.filter { it !is HomeCard.Popup }

    /** 本页的弹窗（第一个解码成功的）；没有为 null。 */
    val popup: HomeCard.Popup? get() = kept.firstNotNullOfOrNull { it as? HomeCard.Popup }

    /** [nowMs] 之后最近的一个起止时刻（区块与静态条目）；没有为 null。 */
    fun nextChangeMs(nowMs: Long): Long? = kept.flatMap { it.itemSchedules + it.schedule }.mapNotNull { it.nextChangeMs(nowMs) }.minOrNull()

    /** 「成功渲染」的前提（G16 ①）：整页通过且至少有一张卡解码成功。 */
    val renderable: Boolean get() = valid && kept.isNotEmpty()
}
