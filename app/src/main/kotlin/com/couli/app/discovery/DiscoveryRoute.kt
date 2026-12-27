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
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.canViewProduct
import com.couli.app.me.AppMe
import com.couli.app.routing.RouteDestination
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.network.CallOwnership
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val HOT_RANK = "HotRankList"
internal const val FAVORITES = "Favorites"

/** 榜源完全由服务端给出，空榜不借用搜索或首页商品。 */
internal fun availableRanks(
    data: JsonObject?,
    status: (String) -> String?,
): List<String> {
    val features = data?.get("features") as? JsonObject
    val sources = features?.get("rank_platforms") as? JsonArray
    return sources
        .orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { code -> code.isString }?.content }
        .distinct()
        .filter { it in setOf("taobao", "jd", "pdd") && status(it) == ProductCardMapper.PURCHASE_ON }
}

internal class DiscoverySession(
    private val deps: MeDeps,
    private val identity: MeIdentity,
    private val channels: List<String>,
    initial: DiscoverySource,
) {
    private val api = deps.api
    private val reader = DiscoveryReader(api, channels.toSet(), identity.account, deps.gates.discovery)
    private val route = if (initial == DiscoverySource.Favorites) FAVORITES else HOT_RANK

    @Volatile private var closed = false

    @Volatile private var owner: CallOwnership? = null
    var state by mutableStateOf(DiscoveryState(initial))
        private set
    var generation by mutableStateOf(0)
        private set
    val favorites =
        if (initial == DiscoverySource.Favorites) {
            FavoriteManager(
                deps,
                identity,
                page = { state.takeIf { permitted(it.source) } },
                removed = { keys -> state = state.copy(items = state.items.filterNot { it.favoriteKey in keys }) },
                finished = ::afterRemoval,
            )
        } else {
            null
        }

    private fun afterRemoval() {
        if (state.phase == DiscoveryPhase.READY && state.products.isEmpty() && state.nextCursor != null) load(state)
    }

    private fun permitted(source: DiscoverySource): Boolean {
        val allowed =
            when (source) {
                DiscoverySource.Favorites -> route == FAVORITES && identity.member
                is DiscoverySource.Hot -> route == HOT_RANK && source.platform in channels
            }
        return !closed && allowed && identity.current(deps.env) && deps.env.sessionScope() != "deletion_only" &&
            route in deps.env.availableRoutes()
    }

    fun load(next: DiscoveryState) {
        val edit = favorites?.edit?.value
        if (!permitted(next.source) || edit?.locked == true || deps.gates.discovery.active) return
        val invalid = next !== state && (next.items.isNotEmpty() || next.nextCursor != null || edit?.managing == true)
        if (invalid || (next === state && state.phase == DiscoveryPhase.LOADING)) return
        cancel()
        state = next.copy(phase = DiscoveryPhase.LOADING)
        generation++
    }

    suspend fun fetch() {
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
            state = if (permitted(page.source)) result else DiscoveryState(page.source, DiscoveryPhase.UNAVAILABLE)
            if (state.products.isEmpty()) favorites?.manage(false)
        }
    }

    fun open(
        card: JsonObject,
        board: AppClipboard,
    ) {
        val fromPage = state.products.any { it.card === card }
        val edit = favorites?.edit?.value
        if (edit?.managing == true || edit?.locked == true) return
        if (fromPage && permitted(state.source) && board.canViewProduct(card)) board.openDetail(card)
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
    back: () -> Unit,
) {
    val identity by me.identity.collectAsStateWithLifecycle()
    val blocked by me.deps.gates.discovery.blocked
        .collectAsStateWithLifecycle()
    val hidden =
        me.mask
            ?.hidden
            ?.collectAsStateWithLifecycle()
            ?.value ?: false
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    val platforms = availableRanks(me.deps.env.configData(), board.purchaseStatus)
    val requested =
        remember(page) {
            runCatching { (Json.parseToJsonElement(page.paramsJson) as? JsonObject)?.value("platform") }.getOrNull()
        }
    key(identity, version, platforms, page) {
        val session =
            remember {
                val initial =
                    if (page.name == FAVORITES) {
                        DiscoverySource.Favorites
                    } else {
                        DiscoverySource.Hot(requested ?: platforms.firstOrNull().orEmpty())
                    }
                DiscoverySession(me.deps, identity, platforms, initial)
            }
        DisposableEffect(session) { onDispose { session.close() } }
        LaunchedEffect(session.generation) { session.fetch() }
        val actions =
            DiscoveryActions(
                back,
                session::load,
                { session.open(it, board) },
                board.purchaseStatus,
                hidden,
                blocked,
                manager = session.favorites,
                onHome = { me.deps.env.open("Home") },
            )
        if (page.name == FAVORITES) {
            FavoritesPage(session.state, actions)
        } else {
            HotRankPage(session.state, platforms, actions)
        }
    }
}
