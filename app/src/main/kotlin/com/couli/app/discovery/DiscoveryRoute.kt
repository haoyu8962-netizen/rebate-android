package com.couli.app.discovery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.canViewProduct
import com.couli.app.clipboard.unbuyableCode
import com.couli.app.me.AppMe
import com.couli.app.routing.RouteDestination
import com.couli.core.network.CallOwnership
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val HOT_RANK = "HotRankList"
internal const val FAVORITES = "Favorites"

/** 榜源完全由服务端给出，空榜不借用搜索或首页商品。平台暂停转链时榜单照常看，只有卡上的按钮降级（BR-PROD-10）。 */
internal fun availableRanks(data: JsonObject?): List<String> {
    val features = data?.get("features") as? JsonObject
    val sources = features?.get("rank_platforms") as? JsonArray
    return sources
        .orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { code -> code.isString }?.content }
        .distinct()
        .filter { it in setOf("taobao", "jd", "pdd") }
}

@Suppress("LongParameterList") // 会话的来源逐项
internal class DiscoverySession(
    private val deps: MeDeps,
    private val identity: MeIdentity,
    private val channels: List<String>,
    initial: DiscoverySource,
    resumed: DiscoveryState? = null,
    details: AppProductFavorites? = null,
    /** 这次使用里已经知道买不了的商品（BR-PRICE-14）：收起它的卡。 */
    private val unbuyable: (FavoriteKey) -> Boolean = { false },
) {
    private val api = deps.api
    private val reader = DiscoveryReader(api, channels.toSet(), identity.account, deps.gates.discovery, unbuyable)
    private val route = if (initial == DiscoverySource.Favorites) FAVORITES else HOT_RANK

    @Volatile private var closed = false

    @Volatile private var owner: CallOwnership? = null
    var state by mutableStateOf((resumed ?: DiscoveryState(initial)).collapse(unbuyable))
        private set
    var generation by mutableStateOf(0)
        private set
    var listRevision = details?.revision?.value ?: 0L
        private set
    val favorites =
        if (initial == DiscoverySource.Favorites) {
            FavoriteManager(
                deps,
                identity,
                page = { state.takeIf { permitted(it.source) } },
                removed = { keys ->
                    state = state.copy(items = state.items.filterNot { it.favoriteKey in keys })
                    details?.removed(keys)
                },
                finished = ::afterRemoval,
            )
        } else {
            null
        }

    /** 停在本页时又知道了一件买不了的商品：它的卡也收起。 */
    fun collapseUnbuyable() {
        val next = state.collapse(unbuyable)
        if (closed || next === state) return
        state = next
        favorites?.keep(next.products.mapNotNullTo(mutableSetOf()) { it.favoriteKey })
        if (next.products.isEmpty()) favorites?.manage(false)
    }

    /** 只重读列表，不替换管理器。确认框、删除在途、选中态或限流结束后再处理晚到的详情变更。 */
    fun refreshFavorites(revision: Long) {
        if (favorites == null || revision == listRevision) return
        val before = generation
        load(DiscoveryState(DiscoverySource.Favorites))
        if (generation != before) listRevision = revision
    }

    private fun afterRemoval() {
        if (state.phase == DiscoveryPhase.READY && state.products.isEmpty() && state.nextCursor != null) load(state)
    }

    private fun permitted(source: DiscoverySource): Boolean {
        val allowed =
            when (source) {
                DiscoverySource.Favorites -> route == FAVORITES && identity.member
                is DiscoverySource.Hot -> route == HOT_RANK && source.platform in channels && source.platform !in state.withdrawnRanks
            }
        return !closed && allowed && identity.current(deps.env) && deps.env.sessionScope() != "deletion_only" &&
            route in deps.env.availableRoutes()
    }

    fun load(next: DiscoveryState) {
        val edit = favorites?.edit?.value
        if (!permitted(next.source) || edit?.locked == true || deps.gates.discovery.active) return
        val invalid = next !== state && (next.items.isNotEmpty() || next.nextCursor != null || edit?.managing == true)
        if (invalid || (next === state && state.phase == DiscoveryPhase.LOADING)) return
        if (next !== state) favorites?.manage(false)
        cancel()
        state = next.copy(phase = DiscoveryPhase.LOADING, problem = null, withdrawnRanks = state.withdrawnRanks)
        generation++
    }

    suspend fun fetch() {
        if (closed) return
        val page = state
        if (!permitted(page.source)) {
            state = DiscoveryState(page.source, DiscoveryPhase.UNAVAILABLE)
            favorites?.manage(false)
            return
        }
        val version = generation
        val call = CallOwnership(api.epochs()) { !closed && generation == version && identity.current(deps.env) }
        owner = call
        val result = reader.read(page, call) { owner === call && permitted(page.source) }
        if (owner === call) {
            owner = null
            state = if (permitted(page.source)) afterWithdrawal(result) else DiscoveryState(page.source, DiscoveryPhase.UNAVAILABLE)
            if (state.products.isEmpty()) favorites?.manage(false)
        }
    }

    /** 服务端撤掉当前频道时，连同旧类目、游标一起丢弃。所有频道都撤掉就停在不可用态。 */
    private fun afterWithdrawal(result: DiscoveryState): DiscoveryState {
        val source = result.source
        if (source !is DiscoverySource.Hot || source.platform !in result.withdrawnRanks) return result
        return channels.firstOrNull { it !in result.withdrawnRanks }?.let { next ->
            generation++
            DiscoveryState(DiscoverySource.Hot(next), withdrawnRanks = result.withdrawnRanks)
        } ?: result
    }

    fun open(
        card: JsonObject,
        board: AppClipboard,
    ): Boolean {
        val fromPage = state.products.any { it.card === card }
        val edit = favorites?.edit?.value
        if (edit?.managing == true || edit?.locked == true) return false
        val available = fromPage && permitted(state.source) && board.canViewProduct(card)
        val opened = available && board.openDetail(card)
        // 导航动画还会保留本页几帧。详情已打开时立即作废旧翻页，不让迟到的结果改动返回位置。
        if (opened) close()
        return opened
    }

    private fun cancel() {
        val old = owner
        owner = null
        old?.let(api::cancelOwned)
    }

    fun close() {
        closed = true
        cancel()
    }
}

@Composable
internal fun DiscoveryRoute(
    page: RouteDestination,
    me: AppMe,
    board: AppClipboard,
    details: AppProductFavorites? = null,
    back: () -> Unit,
) {
    val identity by me.identity.collectAsStateWithLifecycle()
    val hidden =
        me.mask
            ?.hidden
            ?.collectAsStateWithLifecycle()
            ?.value ?: false
    DiscoveryContent(page, me.deps, identity, board, hidden, details, back)
}

@Composable
internal fun DiscoveryContent(
    page: RouteDestination,
    deps: MeDeps,
    identity: MeIdentity,
    board: AppClipboard,
    hidden: Boolean,
    details: AppProductFavorites? = null,
    back: () -> Unit,
) {
    val blocked by deps.gates.discovery.blocked
        .collectAsStateWithLifecycle()
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    val status = remember(board, version) { { platform: String -> board.purchaseStatus(platform) } }
    val platforms = if (page.name == HOT_RANK) currentRankPlatforms(deps.env.configData()) else emptyList()
    val history = viewModel { DiscoveryReturn() }
    // 从详情返回时，只有收藏记录实际变动才放弃旧列表。浏览、登录取消和请求失败不跳回页首。
    val revision = details?.revision?.collectAsStateWithLifecycle()?.value ?: 0L
    val unbuyable = remember(board) { { key: FavoriteKey -> board.unbuyableCode(key.platform, key.productKey) != null } }
    val session = rememberDiscoverySession(page, deps, identity, platforms, history, details, revision, unbuyable)
    // 识别结果会盖在本页上：记下来之后，下面这张卡也跟着收起
    val found by board.result.collectAsStateWithLifecycle()
    LaunchedEffect(session, found) { session.collapseUnbuyable() }
    val edit =
        session.favorites
            ?.edit
            ?.collectAsStateWithLifecycle()
            ?.value
    LaunchedEffect(session, revision, edit?.locked, edit?.managing, blocked) {
        session.refreshFavorites(revision)
    }
    // 导航恢复 LazyGridState 需要前后相同的组合键。读写会话离页就作废，不能用它做键。
    key(page, identity) {
        val actions =
            DiscoveryActions(
                back,
                session::load,
                { card -> if (session.open(card, board)) history.save(page, identity, session.state, session.listRevision) },
                status,
                hidden,
                blocked,
                manager = session.favorites,
                onHome = { deps.env.open("Home") },
            )
        if (page.name == FAVORITES) {
            FavoritesPage(session.state, actions)
        } else {
            HotRankPage(session.state, platforms, actions)
        }
    }
}

/** 榜源变化时重读榜单；平台购买状态变化只更新卡片，留在原来的平台和位置。收藏也只更新卡片，不因配置刷新而丢失勾选、删除锁和待重试的批次。 */
@Composable
@Suppress("LongParameterList") // 会话的来源逐项
internal fun rememberDiscoverySession(
    page: RouteDestination,
    deps: MeDeps,
    identity: MeIdentity,
    platforms: List<String>,
    history: DiscoveryReturn? = null,
    details: AppProductFavorites? = null,
    revision: Long = 0L,
    unbuyable: (FavoriteKey) -> Boolean = { false },
): DiscoverySession {
    val rank = platforms.takeIf { page.name == HOT_RANK }
    val allowed = page.name in deps.env.availableRoutes() && deps.env.sessionScope() != "deletion_only"
    val session =
        remember(page, deps, identity, rank, allowed, history, details) {
            val resumed = history?.take(page, deps, identity, platforms, revision)
            if (rank == null) {
                DiscoverySession(deps, identity, emptyList(), DiscoverySource.Favorites, resumed, details, unbuyable)
            } else {
                val requested = runCatching { (Json.parseToJsonElement(page.paramsJson) as? JsonObject)?.value("platform") }.getOrNull()
                val initial = DiscoverySource.Hot(requested?.takeIf { it in platforms } ?: platforms.firstOrNull().orEmpty())
                DiscoverySession(deps, identity, platforms, initial, resumed, unbuyable = unbuyable)
            }
        }
    DisposableEffect(session) { onDispose { session.close() } }
    LaunchedEffect(session, session.generation) {
        if (session.state.phase == DiscoveryPhase.LOADING) session.fetch()
    }
    return session
}
