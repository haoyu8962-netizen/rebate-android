package com.couli.app.discovery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.couli.app.discovery.DiscoveryDraftTexts.text
import com.couli.app.search.SearchDraftTexts
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.NoticeBar
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.ProductCardList
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.SkeletonProductCard
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.TopTabItem
import com.couli.core.designsystem.TopTabs
import com.couli.core.designsystem.rememberProductGridColumns
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject

/** onLoad 收到新筛选条件时重读第一页，收到带游标的旧页时翻页。原始卡只传给详情，不触发转链。 */
internal data class DiscoveryActions(
    val onBack: () -> Unit,
    val onLoad: (DiscoveryState) -> Unit,
    val onDetail: (JsonObject) -> Unit,
    val purchaseStatus: (String) -> String?,
    val amountHidden: Boolean,
    val blocked: Boolean = false,
    val manager: FavoriteManager? = null,
    val onHome: (() -> Unit)? = null,
)

@Composable
internal fun HotRankPage(
    state: DiscoveryState,
    rankPlatforms: List<String>,
    actions: DiscoveryActions,
) {
    val source = state.source as DiscoverySource.Hot
    val platforms = rankPlatforms.distinct() - state.withdrawnRanks
    val current =
        if (source.platform in platforms) {
            state
        } else {
            DiscoveryState(source, DiscoveryPhase.UNAVAILABLE, withdrawnRanks = state.withdrawnRanks)
        }
    DiscoveryPage(current, actions, "discovery.hot") {
        if (platforms.isNotEmpty()) {
            TopTabs(
                items = platforms.map { TopTabItem(text(ProductCardKeys.platform(it))) },
                selectedIndex = platforms.indexOf(source.platform).coerceAtLeast(0),
                onSelect = { actions.onLoad(DiscoveryState(DiscoverySource.Hot(platforms[it]))) },
                scrollable = true,
            )
        }
        if (current.categories.isNotEmpty()) {
            TopTabs(
                items = listOf(TopTabItem(text("discovery.all"))) + current.categories.map { TopTabItem(it.name) },
                selectedIndex = current.categories.indexOfFirst { it.id == source.category } + 1,
                onSelect = { index ->
                    val category = current.categories.getOrNull(index - 1)?.id
                    actions.onLoad(DiscoveryState(source.copy(category = category), categories = current.categories))
                },
                scrollable = true,
            )
        }
    }
}

@Composable
private fun DiscoveryPage(
    state: DiscoveryState,
    actions: DiscoveryActions,
    title: String,
    tabs: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        NavBar(text(title), text("discovery.back"), actions.onBack) {
            if (state.phase == DiscoveryPhase.READY) {
                CouliButton(
                    text("discovery.refresh"),
                    { actions.onLoad(DiscoveryState(state.source, categories = state.categories)) },
                    enabled = !actions.blocked,
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                )
            }
        }
        tabs()
        key(state.source) {
            DiscoveryItems(state, actions)
        }
    }
}

private const val FAVORITES_MIN_WIDTH = 360
private const val FAVORITES_MAX_FONT = 1.3f
private const val PAGE_END = "discovery.pageEnd"

private val DiscoveryState.showFirstPageFailure: Boolean
    get() = problem == DiscoveryProblem.RANK_UNAVAILABLE || (phase == DiscoveryPhase.ERROR && items.isEmpty())

/** 页脚真正可见才续读；失败后只留手动重试。进入确认框或提交期间停止监听。 */
@Composable
private fun LoadVisiblePage(
    state: DiscoveryState,
    scroll: LazyGridState,
    actions: DiscoveryActions,
    locked: Boolean,
) {
    if (state.phase != DiscoveryPhase.READY || state.nextCursor == null) return
    if (actions.blocked || locked) return
    val load = rememberUpdatedState(actions.onLoad)
    LaunchedEffect(scroll, state) {
        snapshotFlow { scroll.layoutInfo.visibleItemsInfo.any { it.key == PAGE_END } }.first { it }
        load.value(state)
    }
}

@Composable
internal fun DiscoveryItems(
    state: DiscoveryState,
    actions: DiscoveryActions,
    modifier: Modifier = Modifier,
    edit: FavoriteEdit = FavoriteEdit(),
) {
    val rows = state.products
    val favorites = state.source == DiscoverySource.Favorites
    val scroll = rememberLazyGridState()
    LoadVisiblePage(state, scroll, actions, edit.locked)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val supportsGrid =
            favorites && !edit.managing && maxWidth >= FAVORITES_MIN_WIDTH.dp &&
                LocalDensity.current.fontScale <= FAVORITES_MAX_FONT
        val columns =
            if (supportsGrid) {
                val cards =
                    rows.map { item ->
                        val platform = item.card.value("platform").orEmpty()
                        val mapped = ProductCardMapper.map(item.card, SearchDraftTexts, purchaseStatus = actions.purchaseStatus(platform))
                        mapped.data.withAmountHidden(actions.amountHidden || mapped.data.amountHidden)
                    }
                rememberProductGridColumns(cards, maxWidth - CouliSpacing.space4 * 2, includeSearchAction = true)
            } else {
                1
            }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = scroll,
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(CouliSpacing.space4),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            if (state.channel != null) {
                item(span = {
                    GridItemSpan(maxLineSpan)
                }) { Text(text("rank.notice"), style = CouliTextStyles.footnoteMedium, color = CouliColors.textSecondary) }
            }
            if (favorites && state.unavailable.isNotEmpty()) {
                item(key = "summary", span = { GridItemSpan(maxLineSpan) }) {
                    UnavailableSummary(state, actions, edit)
                }
            }
            itemsIndexed(
                rows,
                key = { index, row -> if (favorites) "favorite:${row.favoriteKey}" else "rank:$index" },
            ) { _, row ->
                if (edit.managing) FavoriteSelectionRow(row, actions, edit) else DiscoveryCard(row, actions, grid = columns > 1)
            }
            item(key = PAGE_END, span = { GridItemSpan(maxLineSpan) }) { DiscoveryFooter(state, actions, edit.locked) }
            if (rows.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                        Text(text("price_basis.general"), style = CouliTypography.caption, color = CouliColors.textSecondary)
                        Text(text("rebate_estimate"), style = CouliTypography.caption, color = CouliColors.textSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun UnavailableSummary(
    state: DiscoveryState,
    actions: DiscoveryActions,
    edit: FavoriteEdit,
) {
    val clear =
        actions.manager?.takeUnless { edit.managing }?.let { manager ->
            StateAction(
                text("favorites.no_rebate.clear"),
                enabled = !edit.locked && !actions.blocked && state.phase != DiscoveryPhase.LOADING,
            ) { manager.ask(clearUnavailable = true) }
        }
    NoticeBar(DiscoveryDraftTexts.count("favorites.unavailable.notice", state.unavailable.size), action = clear)
}

@Composable
internal fun DiscoveryCard(
    product: DiscoveryItem.Product,
    actions: DiscoveryActions,
    grid: Boolean = false,
) {
    val platform = product.card.value("platform").orEmpty()
    val hasKey = platform.isNotBlank() && !product.card.value("product_key").isNullOrBlank()
    val status = actions.purchaseStatus(platform)
    val live = status != ProductCardMapper.PURCHASE_NOT_LAUNCHED && status != ProductCardMapper.PURCHASE_MAINTENANCE
    val canOpen = hasKey && live && product.card.value("availability") == "ok"
    val open: () -> Unit = { if (canOpen) actions.onDetail(product.card) }
    val mapped =
        ProductCardMapper.map(
            product.card,
            SearchDraftTexts,
            buyEnabled = canOpen,
            purchaseStatus = status,
        )
    Column(
        modifier = if (canOpen) Modifier.clickable(role = Role.Button, onClick = open) else Modifier,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        product.rank?.let { rank ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            ) {
                Text(rank.toString(), color = CouliColors.brandPrimary, style = CouliTextStyles.amountList)
                product.sales?.takeIf { it.isNotBlank() }?.let {
                    Text(DiscoveryDraftTexts.sales(platform, it), style = CouliTextStyles.footnoteMedium, color = CouliColors.textSecondary)
                }
            }
        }
        ProductCardList(
            data = mapped.data,
            onBuy = open,
            buyState = mapped.buyState,
            retryLaterText = mapped.retryLaterText,
            amountHidden = actions.amountHidden || mapped.data.amountHidden,
            grid = grid,
            detailOnly = canOpen,
            statusLabel = text("error.30141").takeIf { product.card.value("availability") == "off_shelf" },
        )
    }
}

@Composable
private fun DiscoveryFooter(
    state: DiscoveryState,
    actions: DiscoveryActions,
    locked: Boolean,
) {
    Column(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        when {
            actions.blocked -> {
                FooterText("error.42901")
            }

            state.phase == DiscoveryPhase.LOADING -> {
                if (state.source is DiscoverySource.Hot) {
                    Skeleton(Modifier.fillMaxWidth().height(CouliSpacing.space4))
                }
                SkeletonProductCard(text("discovery.loading"))
            }

            state.showFirstPageFailure -> {
                FirstPageFailure(state, actions)
            }

            state.phase == DiscoveryPhase.UNAVAILABLE -> {
                val source = state.source
                if (source is DiscoverySource.Hot && source.platform in state.withdrawnRanks) {
                    EmptyState(rankUnavailable(source))
                } else {
                    FooterText(if (source is DiscoverySource.Hot) "discovery.unavailable" else "state.load_failed.title")
                }
            }

            state.phase == DiscoveryPhase.EXPIRED -> {
                FooterText("discovery.expired")
                CouliButton(text("discovery.refresh"), { actions.onLoad(DiscoveryState(state.source)) })
            }

            state.phase == DiscoveryPhase.ERROR -> {
                FooterText("state.load_failed.title")
                CouliButton(text("state.retry"), { actions.onLoad(state) }, enabled = !locked)
            }

            state.nextCursor != null -> {
                FooterText("discovery.loading")
            }

            state.products.isNotEmpty() -> {
                FooterText("list.no_more")
            }

            state.source is DiscoverySource.Hot -> {
                EmptyRank(state.source, state.categories, actions)
            }

            state.items.isEmpty() -> {
                EmptyState(
                    text("favorites.empty"),
                    message = text("favorites.empty_hint"),
                    icon = CouliIcons.star,
                    action = actions.onHome?.let { StateAction(text("favorites.go_home"), primary = true, onClick = it) },
                )
            }
        }
    }
}

@Composable
private fun FirstPageFailure(
    state: DiscoveryState,
    actions: DiscoveryActions,
) {
    val title =
        when {
            state.problem == DiscoveryProblem.OFFLINE -> {
                text("net.unavailable")
            }

            state.problem == DiscoveryProblem.RANK_UNAVAILABLE && state.source is DiscoverySource.Hot -> {
                rankUnavailable(state.source)
            }

            else -> {
                text("state.load_failed.title")
            }
        }
    ErrorState(
        title = title,
        retry = StateAction(text("state.retry")) { actions.onLoad(state) },
        message = text("net.unavailable.desc").takeIf { state.problem == DiscoveryProblem.OFFLINE },
    )
}

private fun rankUnavailable(source: DiscoverySource.Hot): String =
    SearchDraftTexts.format("error.50304.rank_unavailable", mapOf("platform_name" to text(ProductCardKeys.platform(source.platform))))

@Composable
private fun FooterText(key: String) {
    Text(text(key), style = CouliTextStyles.footnoteMedium, color = CouliColors.textSecondary)
}

@Composable
private fun EmptyRank(
    source: DiscoverySource.Hot,
    categories: List<RankCategory>,
    actions: DiscoveryActions,
) {
    val all =
        source.category?.let {
            StateAction(text("rank.empty.all_categories")) {
                actions.onLoad(DiscoveryState(source.copy(category = null), categories = categories))
            }
        }
    EmptyState(text("rank.empty.title"), message = text("rank.empty.desc"), action = all)
}
