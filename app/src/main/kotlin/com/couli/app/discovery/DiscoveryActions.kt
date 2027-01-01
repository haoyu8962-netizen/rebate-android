package com.couli.app.discovery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.couli.app.discovery.DiscoveryDraftTexts.text
import com.couli.app.search.SearchDraftTexts
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.MappedProductCard
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.NoticeBar
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.ProductCardList
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.ProductRank
import com.couli.core.designsystem.RebateTagModel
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

/** 点了哪张卡的口径 i：说明全文，和关闭后要还焦点的那个 i。 */
internal class PriceExplanation(
    val lines: List<String>,
    val focus: FocusRequester,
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
                items = platforms.map { TopTabItem(text(ProductCardKeys.platform(it)), platformCode = it) },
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
        NavBar(text(title), text("discovery.back"), actions.onBack)
        tabs()
        Box(Modifier.weight(1f)) {
            DiscoveryRefreshBox(
                state,
                enabled = !actions.blocked,
                onRefresh = { actions.onLoad(DiscoveryState(state.source, categories = state.categories)) },
            ) {
                key(state.source) { DiscoveryItems(state, actions) }
            }
        }
    }
}

private const val FAVORITES_MIN_WIDTH = 360
private const val FAVORITES_MAX_FONT = 1.3f

// 列表变长后，旧的占位页脚既不能充当滚动锚点，也不能触发新一页的续读。
private val DiscoveryState.pageEndKey: String get() = "discovery.pageEnd:${items.size}"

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
        val footer = state.pageEndKey
        snapshotFlow { scroll.layoutInfo.visibleItemsInfo.any { it.key == footer } }.first { it }
        load.value(state)
    }
}

/** 收藏夹放得下时双列；榜单、管理态、窄屏和大字号单列。 */
@Composable
private fun rememberColumns(
    state: DiscoveryState,
    actions: DiscoveryActions,
    edit: FavoriteEdit,
    width: Dp,
): Int {
    val supportsGrid =
        state.source == DiscoverySource.Favorites && !edit.managing && width >= FAVORITES_MIN_WIDTH.dp &&
            LocalDensity.current.fontScale <= FAVORITES_MAX_FONT
    if (!supportsGrid) return 1
    val cards = state.products.map { actions.mapped(it.card).data }
    return rememberProductGridColumns(cards, width - CouliSpacing.space4 * 2, includeSearchAction = true)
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
    var explained by remember { mutableStateOf<PriceExplanation?>(null) }
    LoadVisiblePage(state, scroll, actions, edit.locked)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = rememberColumns(state, actions, edit, maxWidth)
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = scroll,
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(CouliSpacing.space4),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            if (state.channel != null) {
                item(span = { GridItemSpan(maxLineSpan) }) { RankNotice() }
            }
            if (favorites && state.unseen > 0) {
                item(key = "summary", span = { GridItemSpan(maxLineSpan) }) {
                    UnavailableSummary(state, actions, edit)
                }
            }
            itemsIndexed(
                rows,
                key = { index, row -> if (favorites) "favorite:${row.favoriteKey}" else "rank:$index" },
            ) { _, row ->
                if (edit.managing) {
                    FavoriteSelectionRow(row, actions, edit)
                } else {
                    DiscoveryCard(row, actions, grid = columns > 1) { explained = it }
                }
            }
            items(if (actions.blocked) 0 else state.skeletonCount, key = { "skeleton:$it" }) { index ->
                DiscoverySkeleton(first = index == 0, rank = !favorites, grid = columns > 1)
            }
            // 加载时只有骨架，没有页脚：页脚留着会被当成滚动锚点，把新铺的骨架和列表开头推到屏幕外
            if (actions.blocked || state.phase != DiscoveryPhase.LOADING) {
                item(key = state.pageEndKey, span = { GridItemSpan(maxLineSpan) }) { DiscoveryFooter(state, actions, edit.locked) }
            }
            if (rows.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { PriceNotes(rows) }
            }
        }
    }
    explained?.let { PriceExplanationSheet(it) { explained = null } }
}

@Composable
private fun UnavailableSummary(
    state: DiscoveryState,
    actions: DiscoveryActions,
    edit: FavoriteEdit,
) {
    val clear =
        actions.manager?.takeUnless { edit.managing || state.unavailable.isEmpty() }?.let { manager ->
            StateAction(
                text("favorites.no_rebate.clear"),
                enabled = !edit.locked && !actions.blocked && state.phase != DiscoveryPhase.LOADING,
            ) { manager.ask(clearUnavailable = true) }
        }
    NoticeBar(DiscoveryDraftTexts.count("favorites.unavailable.notice", state.unseen), action = clear)
}

private val NO_TAG = RebateTagModel.make("no_rebate", 0L, 0L, loginRequired = false)

private fun paused(status: String?) = status == ProductCardMapper.PURCHASE_NOT_LAUNCHED || status == ProductCardMapper.PURCHASE_MAINTENANCE

/** 平台暂停转链时卡片照常出，按钮换成降级写法，不显示返利（BR-PROD-10）。列数和卡片用同一份结果。 */
private fun DiscoveryActions.mapped(
    card: JsonObject,
    buyEnabled: Boolean = true,
): MappedProductCard {
    val status = purchaseStatus(card.value("platform").orEmpty())
    val mapped = ProductCardMapper.map(card, SearchDraftTexts, buyEnabled = buyEnabled, purchaseStatus = status)
    val data = mapped.data.withAmountHidden(amountHidden || mapped.data.amountHidden)
    return mapped.copy(data = if (paused(status)) data.copy(rebate = NO_TAG) else data)
}

/** 点卡进详情只看认不认得出这件商品，平台暂停转链也能进，详情页自己降级。 */
@Composable
internal fun DiscoveryCard(
    product: DiscoveryItem.Product,
    actions: DiscoveryActions,
    grid: Boolean = false,
    onExplain: (PriceExplanation) -> Unit,
) {
    val platform = product.card.value("platform").orEmpty()
    val hasKey = platform.isNotBlank() && !product.card.value("product_key").isNullOrBlank()
    val canOpen = hasKey && product.card.value("availability") == "ok"
    val open: () -> Unit = { if (canOpen) actions.onDetail(product.card) }
    val mapped = actions.mapped(product.card, buyEnabled = canOpen)
    val infoFocus = remember { FocusRequester() }
    Column(
        modifier = if (canOpen) Modifier.clickable(role = Role.Button, onClick = open) else Modifier,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        ProductCardList(
            data = mapped.data,
            onBuy = open,
            buyState = mapped.buyState,
            retryLaterText = mapped.retryLaterText,
            onInfo = { onExplain(PriceExplanation(mapped.data.disclaimer, infoFocus)) },
            infoFocus = infoFocus,
            grid = grid,
            detailOnly = canOpen && !paused(actions.purchaseStatus(platform)),
            rank =
                product.rank?.let { number ->
                    ProductRank(
                        number = number,
                        spoken = DiscoveryDraftTexts.count("rank.position", number),
                        sales = product.sales?.takeIf(String::isNotBlank)?.let { DiscoveryDraftTexts.sales(platform, it) },
                    )
                },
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

            state.showFirstPageFailure -> {
                FirstPageFailure(state, actions)
            }

            state.phase == DiscoveryPhase.UNAVAILABLE -> {
                FooterText(if (state.source is DiscoverySource.Hot) "discovery.unavailable" else "state.load_failed.title")
            }

            state.phase == DiscoveryPhase.EXPIRED -> {
                FooterText("discovery.expired")
                CouliButton(text("discovery.refresh"), { actions.onLoad(DiscoveryState(state.source)) })
            }

            state.phase == DiscoveryPhase.ERROR -> {
                NextPageFailure(enabled = !locked) { actions.onLoad(state) }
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
internal fun FooterText(key: String) {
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
