package com.couli.feature.me

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.EntryBadge
import com.couli.core.designsystem.EntryItem
import com.couli.core.me.MoreService
import com.couli.core.me.MoreServiceIcon
import com.couli.core.me.MoreServices
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ResultSignals
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * 「更多服务」的读取（BR-TEXT-28 / 29 / 30），每次进入「我的」一份，身份固定：
 * - 先显示本机上次存下的（同一环境、同一账号的同一次登录，重新校验过），新结果回来再替换；资料刷新时已显示的格子留着，不先清空；
 * - 拉取失败、为空、全部不合格：不显示下发的格子，只剩内置的，不提示；服务端说没有这一页（[NO_PAGE]）或为空时缓存也删掉；
 * - 有效期（契约 ttl_sec）从取到那一刻算起，再进来、刷新资料都不重新起算；
 * - 到期的格子和徽标当场消失，不等下一次拉取。
 */
@Suppress("TooManyFunctions") // 读取、缓存、到期与点击共用同一份身份核对
internal class MoreServicesFeed(
    private val deps: MeDeps,
    private val identity: MeIdentity,
) {
    private var owner: CallOwnership? = null
    private var request: Job? = null
    private var expiry: Job? = null
    private var revision: Long? = null
    private var closed = false

    /** 资料已经在（从下一页返回、切回本 Tab）时一开始就带上缓存，页面不先少一截再补回来。 */
    val items = MutableStateFlow(if (deps.env.moreServicesEnabled() && allowed()) cached() else emptyList())

    /** 还是这个账号，资料已读到，也没有被强更或受限会话拦住。 */
    private fun allowed(): Boolean {
        val snapshot = deps.repo.state.value
        return !closed && identity.member && identity.current(deps.env) && deps.api.epochs() == identity.epochs &&
            !deps.env.forceUpdateContext() && deps.env.sessionScope() != MeTabController.DELETION_ONLY &&
            snapshot.identity == identity && snapshot.me != null
    }

    private fun current(): Boolean = allowed() && deps.repo.state.value.version == revision

    private fun cancelRequest() {
        owner?.let(deps.api::cancelOwned)
        owner = null
        request?.cancel()
        request = null
    }

    fun close() {
        closed = true
        revision = null
        cancelRequest()
        show(emptyList())
    }

    @Suppress("ReturnCount") // 不用读、不许读、限流中三个出口
    fun load(version: Long) {
        val eligible = identity.member && deps.env.moreServicesEnabled()
        if (closed || version == revision || !eligible) return
        cancelRequest()
        revision = version
        if (!current()) return show(emptyList())
        // 已经在显示的接着原来的计时，不重新起算
        if (expiry?.isActive == true) {
            items.value = MoreServices.active(items.value, deps.clock())
        } else {
            show(items.value.ifEmpty { cached() })
        }
        if (deps.gates.read.active) return
        val call = CallOwnership(identity.epochs) { current() && revision == version }
        owner = call
        request =
            deps.service.launch {
                val response =
                    deps.api.send(
                        ApiCall(
                            "getPage",
                            pathParams = mapOf("page_key" to "me"),
                            ownership = call,
                            expectedAccount = identity.account,
                        ),
                    )
                if (owner !== call || !current()) return@launch
                owner = null
                val disable = ResultSignals.disableMillis(response)
                if (disable > 0) deps.gates.read.start(disable)
                show(settle(response))
            }
    }

    /** 这次应答里该显示的；缓存跟着换成新的，服务端说现在没有就删掉，别的失败不动它。 */
    private fun settle(response: ApiResult): List<MoreService> {
        val page = (response as? ApiResult.Success)?.data
        val fetchedAt = deps.clock()
        val services = page?.let { read(it, fetchedAt, deps.env::serviceDropped) }.orEmpty()
        when {
            services.isNotEmpty() -> store(page.toString(), fetchedAt)
            page != null || (response as? ApiResult.Failure)?.code == NO_PAGE -> clearStored()
        }
        return services
    }

    private fun read(
        page: JsonElement,
        fetchedAt: Long,
        onDrop: (Int, String) -> Unit = { _, _ -> },
    ): List<MoreService> =
        MoreServices.read(
            page,
            deps.env.availableRoutes(),
            deps.env.appVersion(),
            deps.clock(),
            deps.env::webPageAllowed,
            fetchedAt,
            onDrop,
        )

    @Suppress("ReturnCount") // 没有缓存、没有取到时刻各一个出口
    private fun cached(): List<MoreService> {
        val text = deps.env.servicesOwner(identity)?.let { deps.local?.services(it) } ?: return emptyList()
        val fetchedAt = deps.local?.servicesFetchedAt() ?: return emptyList()
        return runCatching { Json.parseToJsonElement(text) }.getOrNull()?.let { read(it, fetchedAt) }.orEmpty()
    }

    // 存储层删不掉时记「待清理」并抛错：没清掉之前读不出旧内容，下次读写先补删，页面照常
    private fun store(
        page: String,
        fetchedAt: Long,
    ) {
        val key = deps.env.servicesOwner(identity) ?: return
        runCatching { deps.local?.saveServices(key, page, fetchedAt) }
    }

    private fun clearStored() {
        runCatching { deps.local?.clearServices() }
    }

    /** 换成 [services]，并在每个到期时刻更新。 */
    private fun show(services: List<MoreService>) {
        expiry?.cancel()
        items.value = MoreServices.active(services, deps.clock())
        if (items.value.isEmpty()) return
        expiry =
            deps.service.launch {
                // 只往前走：显示期间本机时间往回调，不多等
                var reached = deps.clock()
                while (items.value.isNotEmpty()) {
                    val at = items.value.minOf { it.nextChangeAt }
                    delay(at - reached)
                    reached = maxOf(at, deps.clock())
                    items.value = if (allowed()) MoreServices.active(items.value, reached) else emptyList()
                }
            }
    }

    suspend fun image(icon: MoreServiceIcon): ImageBitmap? = if (allowed()) deps.env.verifiedImage(icon.url, icon.sha256) else null

    /** 点击时再核对一次：还在显示、没到期、去处仍然放行；之后照常过 Router 的守卫。 */
    fun open(service: MoreService) {
        val shown = items.value.any { it.copy(badge = null) == service.copy(badge = null) }
        if (!current() || !shown || deps.clock() >= service.expiresAt) return
        if (MoreServices.opens(service.route, service.params, deps.env.availableRoutes(), deps.env::webPageAllowed)) {
            deps.env.open(service.route, service.params)
        }
    }

    private companion object {
        /** 页面不存在、没有已发布的版本，或没有给这次请求的版本（契约 getPage）。 */
        const val NO_PAGE = 30701
    }
}

@Composable
internal fun moreServiceItems(
    feed: MoreServicesFeed,
    snapshot: MeSnapshot,
    labels: Set<String>,
): List<EntryItem> {
    val services by feed.items.collectAsStateWithLifecycle()
    if (snapshot.me == null || snapshot.phase != MeSnapshot.CONTENT) return emptyList()
    LaunchedEffect(feed, snapshot.version) { feed.load(snapshot.version) }
    return services.filterNot { it.title in labels || (it.route == "Help" && it.params.isEmpty()) }.map { item ->
        key(item.title) {
            EntryItem(
                icon = placeholder(item.route),
                label = item.title,
                image = serviceImage(feed, item.icon),
                badge = item.badge?.let { EntryBadge(it.text) },
            ) { feed.open(item) }
        }
    }
}

/** 下发图没回来、取不到或摘要对不上时的占位图标；名称和点击不受影响。 */
private fun placeholder(route: String) =
    when (route) {
        "Search" -> CouliIcons.search
        "Help" -> CouliIcons.help
        "Notice", "Messages" -> CouliIcons.bell
        "WebPage" -> CouliIcons.link
        else -> CouliIcons.document
    }

@Composable
private fun serviceImage(
    feed: MoreServicesFeed,
    icon: MoreServiceIcon,
): ImageBitmap? {
    var image by remember(icon) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(feed, icon) {
        // 换一次进入会再取一遍：已经有图就不用再取，也不闪回占位
        if (image != null) return@LaunchedEffect
        val loaded = runCatching { feed.image(icon) }.getOrNull()
        if (isActive) image = loaded
    }
    return image
}
