package com.couli.app.discovery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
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
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.NoticeBar
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.ProductCardList
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.ProductThumbnail
import com.couli.core.designsystem.TopTabItem
import com.couli.core.designsystem.TopTabs
import com.couli.core.designsystem.rememberProductGridColumns
import kotlinx.serialization.json.JsonObject

/** onLoad 收到新筛选条件时重读第一页，收到带游标的旧页时翻页。原始卡只传给详情，不触发转链。 */
internal data class DiscoveryActions(
    val onBack: () -> Unit,
    val onLoad: (DiscoveryState) -> Unit,
    val onDetail: (JsonObject) -> Unit,
    val purchaseStatus: (String) -> String?,
    val amountHidden: Boolean,
    val blocked: Boolean = false,
)

@Composable
internal fun HotRankPage(
    state: DiscoveryState,
    rankPlatforms: List<String>,
    actions: DiscoveryActions,
) {
    val source = state.source as DiscoverySource.Hot
    val platforms = rankPlatforms.distinct()
    val eligible = source.platform in platforms
    val current = if (eligible) state else DiscoveryState(source, DiscoveryPhase.UNAVAILABLE)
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
internal fun FavoritesPage(
    state: DiscoveryState,
    actions: DiscoveryActions,
) {
    require(state.source == DiscoverySource.Favorites)
    DiscoveryPage(state, actions, "me.grid.favorites") {}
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
                    { actions.onLoad(DiscoveryState(state.source)) },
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

@Composable
private fun DiscoveryItems(
    state: DiscoveryState,
    actions: DiscoveryActions,
) {
    val rows = state.items.filterNot { it.hasNoRebate() }
    val skipped = if (state.source == DiscoverySource.Favorites) state.items.size - rows.size else 0
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val supportsGrid =
            state.source == DiscoverySource.Favorites && maxWidth >= FAVORITES_MIN_WIDTH.dp &&
                LocalDensity.current.fontScale <= FAVORITES_MAX_FONT
        val columns =
            if (supportsGrid) {
                val cards =
                    rows.filterIsInstance<DiscoveryItem.Product>().map { item ->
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
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(CouliSpacing.space4),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            if (state.channel != null) {
                item(span = {
                    GridItemSpan(maxLineSpan)
                }) { Text(text("rank.notice"), style = CouliTextStyles.footnoteMedium, color = CouliColors.textSecondary) }
            }
            if (skipped > 0) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    NoticeBar(SearchDraftTexts.format("favorites.no_rebate.notice", mapOf("count" to skipped.toString())))
                }
            }
            itemsIndexed(
                rows,
                span = { _, row -> GridItemSpan(if (row is DiscoveryItem.Invalid) maxLineSpan else 1) },
            ) { _, row ->
                when (row) {
                    is DiscoveryItem.Invalid -> InvalidFavorite(row)
                    is DiscoveryItem.Product -> DiscoveryCard(row, actions, grid = columns > 1)
                }
            }
            if (rows.any { it is DiscoveryItem.Product }) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(text("price_basis.general"), style = CouliTypography.caption, color = CouliColors.textSecondary)
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { DiscoveryFooter(state, actions) }
        }
    }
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
internal fun InvalidFavorite(item: DiscoveryItem.Invalid) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        ProductThumbnail(
            label = text(ProductCardKeys.IMAGE_LABEL),
            size = CouliSizes.listThumbnail,
            imageUrl = item.image,
            grayscale = true,
        )
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            item.title?.let { Text(it, style = CouliTextStyles.bodyMedium, color = CouliColors.textPrimary) }
            Text(text("favorite.invalid_desc"), style = CouliTextStyles.footnoteSemibold, color = CouliColors.textSecondary)
        }
    }
}

private fun DiscoveryState.footerMessage() =
    when (phase) {
        DiscoveryPhase.LOADING -> {
            "discovery.loading"
        }

        DiscoveryPhase.ERROR -> {
            "discovery.error"
        }

        DiscoveryPhase.EXPIRED -> {
            "discovery.expired"
        }

        DiscoveryPhase.UNAVAILABLE -> {
            "discovery.unavailable"
        }

        DiscoveryPhase.READY -> {
            when {
                nextCursor != null -> null
                items.any { !it.hasNoRebate() } -> "discovery.end"
                items.isNotEmpty() && source == DiscoverySource.Favorites -> null
                source == DiscoverySource.Favorites -> "favorites.empty"
                else -> "discovery.empty_rank"
            }
        }
    }

@Composable
private fun DiscoveryFooter(
    state: DiscoveryState,
    actions: DiscoveryActions,
) {
    val message = if (actions.blocked) "error.42901" else state.footerMessage()
    Column(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        message?.let { Text(text(it), style = CouliTextStyles.footnoteMedium, color = CouliColors.textSecondary) }
        if (actions.blocked) return@Column
        when (state.phase) {
            DiscoveryPhase.ERROR -> CouliButton(text("external_page.retry"), { actions.onLoad(state) })
            DiscoveryPhase.EXPIRED -> CouliButton(text("discovery.refresh"), { actions.onLoad(DiscoveryState(state.source)) })
            DiscoveryPhase.READY -> if (state.nextCursor != null) CouliButton(text("discovery.more"), { actions.onLoad(state) })
            else -> Unit
        }
    }
}
