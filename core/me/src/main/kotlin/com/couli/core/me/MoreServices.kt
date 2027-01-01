package com.couli.core.me

import com.couli.core.router.AppVersion
import com.couli.core.router.RouteNames
import com.couli.core.router.RouteParams
import com.couli.generated.RouteEntry
import com.couli.generated.Routes
import java.net.URI
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** 下发的图标：地址和文件内容的摘要，取图后核对（BR-TEXT-30）。 */
data class MoreServiceIcon(
    val url: String,
    val sha256: String,
)

/** 徽标（BR-TEXT-29）：[text] 为空是红点；[expiresAt] 为空是一直显示。 */
data class MoreServiceBadge(
    val text: String?,
    val expiresAt: Long?,
)

/** 「更多服务」里的一格，已经过时间、版本和去处校验。 */
data class MoreService(
    val title: String,
    val route: String,
    val params: JsonObject,
    val expiresAt: Long,
    val icon: MoreServiceIcon,
    val badge: MoreServiceBadge? = null,
) {
    /** 下一次要改变显示的时刻：徽标到期，或者整格到期。 */
    val nextChangeAt: Long get() = minOf(expiresAt, badge?.expiresAt ?: Long.MAX_VALUE)
}

/** BR-TEXT-28/29/30：人群由服务端筛选；时间、版本、去处在本机再核对一遍。 */
@Suppress("TooManyFunctions") // 每条配置规则一个函数
object MoreServices {
    private const val MAX_ITEMS = 12
    private const val COLUMNS = 4
    private const val MAX_TITLE = 6
    private const val MAX_ICON_URL = 2048
    private const val MAX_BADGE = 2
    private const val MILLIS = 1000L
    private val hash = Regex("[0-9a-f]{64}")
    private val article = Regex("[A-Za-z0-9_-]{1,64}")
    private val keys = setOf("title", "icon", "action", "start_at", "end_at", "badge")
    private val badgeKeys = setOf("kind", "text", "expire_at")

    /**
     * 不给后台配的去处：BR-TEXT-28「不可配清单」（订单、资金、设置、隐私与授权，以及整组「推广与邀请」，比 contracts/home-schema.json 的
     * core_route 多列了组里的分享商品、补填邀请码、邀请的好友和等级）、外部链接（BR-TEXT-30）；同属授权入口的平台授权半屏和 AI 服务同意；
     * 只由系统判断出现的强更页、基本模式页、账号说明和从它进的申诉；登录流程里的两页。
     */
    private val reserved =
        setOf(
            "OrderList",
            "OrderDetail",
            "FindOrder",
            "Wallet",
            "Earnings",
            "Ledger",
            "Withdraw",
            "WithdrawRecords",
            "PayoutAccount",
            "RealName",
            "Reverify",
            "ShareHub",
            "InviteShare",
            "InviteBackfill",
            "ProductShare",
            "InvitedFriends",
            "LevelUpgrade",
            "Settings",
            "PrivacyCenter",
            "DeleteAccount",
            "DataCopy",
            "AuthManage",
            "Agreement",
            "LaborAgreement",
            "AuthSheet",
            "AgentConsent",
            "ForceUpdate",
            "BasicMode",
            "RiskNotice",
            "Appeal",
            "Login",
            "BindPhone",
            RouteNames.EXTERNAL_PAGE,
        )

    /** 一格没有显示的原因（sdui_card_error 的 reason，与首页同名）。 */
    const val BAD_ACTION = "bad_action"
    const val BAD_VALUE = "bad_value"

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement?.number(): Int? = (this as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private fun supports(
        minimum: JsonElement?,
        app: String,
    ): Boolean {
        if (minimum == null) return true
        val required = (minimum as? JsonObject)?.get("android").text()
        return required != null && AppVersion.atLeast(app, required)
    }

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun boundIcon(icon: JsonObject?): MoreServiceIcon? {
        if (icon == null || icon.keys != setOf("url", "sha256")) return null
        val digest = icon["sha256"].text()?.takeIf(hash::matches) ?: return null
        val url = icon["url"].text()?.takeIf { it.length <= MAX_ICON_URL } ?: return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val bound =
            uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null &&
                uri.rawPath.substringAfterLast('/') in setOf("$digest.png", "$digest.svg")
        return if (bound) MoreServiceIcon(url, digest) else null
    }

    // 下发的时间带 +08:00（BR-TEXT-29）；Instant.parse 在 Android 13 及以下只认 Z 结尾，会把带排期的条目全部丢掉
    private fun JsonElement?.instant(): Long? =
        runCatching { OffsetDateTime.parse(text().orEmpty()).toInstant().toEpochMilli() }.getOrNull()

    /** 徽标不合格只去掉徽标，格子照常显示。 */
    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun badge(value: JsonElement?): MoreServiceBadge? {
        val badge = (value as? JsonObject)?.takeIf { badgeKeys.containsAll(it.keys) } ?: return null
        val expires = if ("expire_at" in badge) badge["expire_at"].instant() ?: return null else null
        val text = badge["text"].text()
        return when (badge["kind"].text()) {
            "dot" -> {
                if ("text" in badge) null else MoreServiceBadge(null, expires)
            }

            "text" -> {
                // 数字只来自业务数据，运营位里不能填（含全角数字）
                text
                    ?.takeIf { it.isNotBlank() && it.codePointCount(0, it.length) <= MAX_BADGE && it.none(Char::isISOControl) }
                    ?.takeUnless { it.trim().all(Char::isDigit) }
                    ?.let { MoreServiceBadge(it, expires) }
            }

            else -> {
                null
            }
        }
    }

    private data class Window(
        val from: Long,
        val until: Long,
    )

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun window(
        value: JsonObject,
        parent: Window,
        now: Long,
    ): Window? {
        val start = if ("start_at" in value) value["start_at"].instant() ?: return null else parent.from
        val end = if ("end_at" in value) value["end_at"].instant() ?: return null else parent.until
        if (start < parent.from || end > parent.until || now !in start until end) return null
        return Window(start, end)
    }

    /**
     * 这个去处能不能放进「更多服务」（BR-TEXT-30）：本端已放行（[routes]）、登记的入口含 App 内、不是核心入口、参数符合路由表；
     * 站内网页另由 [webAllowed] 按可信来源核对。渲染前和点击时用同一条判断。
     */
    fun opens(
        route: String,
        params: JsonObject,
        routes: Set<String>,
        webAllowed: (JsonObject) -> Boolean,
    ): Boolean {
        val spec = Routes.spec(route)?.takeIf { route in routes && route !in reserved && RouteEntry.IN_APP in it.entries }
        // 文章编号会拼进网页地址，只收字母、数字、下划线和短横线
        val articleOk = "article_id" !in params || article.matches(params["article_id"].text().orEmpty())
        return spec != null && articleOk && RouteParams.isValid(spec, params) && (route != RouteNames.WEB_PAGE || webAllowed(params))
    }

    private class Checks(
        val routes: Set<String>,
        val webAllowed: (JsonObject) -> Boolean,
        val now: Long,
        val onDrop: (String) -> Unit,
    ) {
        fun drop(reason: String): Nothing? {
            onDrop(reason)
            return null
        }
    }

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun service(
        item: JsonObject,
        section: Window,
        checks: Checks,
    ): MoreService? {
        // 不在排期里是正常情况，不算出错
        val range = window(item, section, checks.now) ?: return null
        val icon = boundIcon(item["icon"] as? JsonObject)
        val title =
            item["title"].text()?.trim()?.takeIf { text ->
                text.codePointCount(0, text.length) in 1..MAX_TITLE && text.none(Char::isISOControl)
            }
        if (item.keys.any { it !in keys } || icon == null || title == null) return checks.drop(BAD_VALUE)
        val action = (item["action"] as? JsonObject)?.takeIf { target -> target.keys.all { it == "route" || it == "params" } }
        val route = action?.get("route").text()
        val params = action?.let { it["params"] ?: JsonObject(emptyMap()) } as? JsonObject
        if (route == null || params == null || !opens(route, params, checks.routes, checks.webAllowed)) return checks.drop(BAD_ACTION)
        return MoreService(title, route, params, range.until, icon, badge(item["badge"]))
    }

    @Suppress("ReturnCount") // 逐项校验，异常配置就地丢弃
    private fun grid(
        section: JsonObject,
        appVersion: String,
    ): JsonArray? {
        if (section["id"].text() != "more_services" || section["type"].text() != "icon_grid") return null
        if (section["version"].number() != 1 || !supports(section["min_app_version"], appVersion)) return null
        val props = (section["props"] ?: JsonObject(emptyMap())) as? JsonObject ?: return null
        if ("columns" in props && props["columns"].number() != COLUMNS) return null
        val source = section["data_source"] as? JsonObject ?: return null
        if (source["kind"].text() != "static") return null
        return (source["items"] as? JsonArray)?.takeIf { it.size in 1..MAX_ITEMS }
    }

    /** [now] 时刻该显示的：到期的格子去掉，徽标到期的只去掉徽标（BR-TEXT-29）。 */
    fun active(
        services: List<MoreService>,
        now: Long,
    ): List<MoreService> =
        services
            .filter { it.expiresAt > now }
            .map { if ((it.badge?.expiresAt ?: Long.MAX_VALUE) > now) it else it.copy(badge = null) }

    /**
     * 从 `me` 页读出「更多服务」。不合格的一格不显示，也不影响别的格；[onDrop] 收到页面版本和原因，不带名称和参数。
     * 有效期（契约 ttl_sec）从 [fetchedAt] 取到这一页时算起；本机时间早于它就算不出过了多久，按失效处理。
     */
    @Suppress("ReturnCount", "LongParameterList") // 逐项校验，异常配置就地丢弃；本端条件逐项传入
    fun read(
        data: JsonElement?,
        routes: Set<String>,
        appVersion: String,
        now: Long,
        webAllowed: (JsonObject) -> Boolean = { false },
        fetchedAt: Long = now,
        onDrop: (pageVersion: Int, reason: String) -> Unit = { _, _ -> },
    ): List<MoreService> {
        val page = data as? JsonObject ?: return emptyList()
        val version = page["version"].number() ?: 0
        if (page["page_key"].text() != "me" || version < 1) return emptyList()
        val ttl = page["ttl_sec"].number()?.takeIf { it > 0 } ?: return emptyList()
        val until = fetchedAt + ttl * MILLIS
        if (now !in fetchedAt until until) return emptyList()
        val section = (page["sections"] as? JsonArray)?.singleOrNull() as? JsonObject ?: return emptyList()
        val items = grid(section, appVersion) ?: return emptyList()
        val range = window(section, Window(Long.MIN_VALUE, Long.MAX_VALUE), now) ?: return emptyList()
        val checks = Checks(routes, webAllowed, now) { reason -> onDrop(version, reason) }
        val services =
            items
                .mapNotNull { row -> if (row is JsonObject) service(row, range, checks) else checks.drop(BAD_VALUE) }
                .distinctBy { it.route to it.params }
                .distinctBy { it.title }
                .map { it.copy(expiresAt = minOf(it.expiresAt, until)) }
        return active(services, now)
    }
}
