package com.couli.app.discovery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.couli.app.discovery.DiscoveryDraftTexts.text
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliPullToRefreshIndicator
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.DisclaimerKeys
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.couliCard

/**
 * 口径说明半屏，版式同搜索页：标题、右上关闭、全部说明行、通栏描边【知道了】。遮罩、系统返回、关闭和【知道了】是同一个动作，
 * 关闭后焦点回到点的那个 i。搜索页以后也可以改用它。
 */
@Composable
internal fun PriceExplanationSheet(
    explanation: PriceExplanation,
    onDismiss: () -> Unit,
) {
    CouliSheet(
        title = text(ProductCardKeys.DISCLAIMER_TITLE),
        onDismissRequest = onDismiss,
        restoreFocusTo = explanation.focus,
        closeLabel = text("external_page.close"),
        actions = {
            CouliButton(
                text = text(ProductCardKeys.DISCLAIMER_CLOSE),
                onClick = onDismiss,
                variant = CouliButtonVariant.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            explanation.lines.forEach { Text(it, style = CouliTypography.footnote, color = CouliColors.textPrimary) }
        }
    }
}

/** 下拉刷新。只有用户拉下来才转圈，数据回来再收起；限流等不能刷新的时候松手就收起，不发请求。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiscoveryRefreshBox(
    state: DiscoveryState,
    enabled: Boolean,
    onRefresh: () -> Unit,
    content: @Composable () -> Unit,
) {
    val loading = state.phase == DiscoveryPhase.LOADING
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(pulled, loading) { if (!loading) pulled = false }
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = pulled,
        onRefresh = {
            pulled = true
            if (enabled && !(loading && state.items.isEmpty())) onRefresh()
        },
        modifier = Modifier.fillMaxSize(),
        state = pull,
        indicator = { CouliPullToRefreshIndicator(pull, pulled, Modifier.align(Alignment.TopCenter)) },
    ) { content() }
}

private const val FIRST_PAGE_SKELETONS = 4

/** 首屏铺几张，翻页时末尾一张。 */
internal val DiscoveryState.skeletonCount: Int
    get() =
        when {
            phase != DiscoveryPhase.LOADING -> 0
            products.isEmpty() -> FIRST_PAGE_SKELETONS
            else -> 1
        }

private const val LINE_LONG = 0.7f
private const val LINE_SHORT = 0.4f

/** 与列表卡同形：榜单多一条销量行，双列时图片在上；一组里只有第一张读「正在加载」。 */
@Composable
internal fun DiscoverySkeleton(
    first: Boolean,
    rank: Boolean,
    grid: Boolean,
) {
    val spoken = text("discovery.loading")
    val semantics =
        if (first) {
            Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = spoken
            }
        } else {
            Modifier.clearAndSetSemantics { }
        }
    Column(Modifier.fillMaxWidth().couliCard().then(semantics)) {
        if (grid) Skeleton(Modifier.fillMaxWidth().aspectRatio(1f))
        Column(
            Modifier.padding(if (grid) CouliSpacing.space2 else CouliSpacing.space3),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                if (!grid) Skeleton(Modifier.size(CouliSizes.listThumbnail))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                    Skeleton(Modifier.fillMaxWidth().height(CouliSpacing.space4))
                    Skeleton(Modifier.fillMaxWidth(LINE_LONG).height(CouliSpacing.space4))
                    if (rank) Skeleton(Modifier.fillMaxWidth(LINE_SHORT).height(CouliSpacing.space3))
                    Skeleton(Modifier.fillMaxWidth(LINE_SHORT).height(CouliSpacing.space6))
                }
            }
            val button = CouliSizes.listThumbnail - CouliSpacing.space2
            Skeleton(Modifier.align(Alignment.End).width(button).height(CouliSpacing.space8 + CouliSpacing.space1))
        }
    }
}

/** 榜单说明：前面的 i 只是图标，不能点。 */
@Composable
internal fun RankNotice() {
    Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1), verticalAlignment = Alignment.CenterVertically) {
        Icon(CouliIcons.info, contentDescription = null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textSecondary)
        Text(text("rank.notice"), style = CouliTextStyles.footnoteMedium, color = CouliColors.textSecondary)
    }
}

/** 列表末尾的价格口径和返利口径，每屏一次。价格那一句按各卡下发的 disclaimer_keys 选，没有显示价格的卡就不出（BR-PRICE-03）。 */
@Composable
internal fun PriceNotes(products: List<DiscoveryItem.Product>) {
    val priced = products.map { it.card }.filterNot(ProductCardMapper::priceUnavailable)
    val basis = DisclaimerKeys.listFooterPriceKey(priced.map(ProductCardMapper::disclaimerKeys))
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        listOfNotNull(basis, DisclaimerKeys.REBATE_ESTIMATE).forEach {
            Text(text(it), style = CouliTypography.caption, color = CouliColors.textSecondary)
        }
    }
}

/** 下一页没取到：一行字加【重试】，已加载的不动。 */
@Composable
internal fun NextPageFailure(
    enabled: Boolean,
    onRetry: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1, Alignment.CenterHorizontally),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        FooterText("state.load_failed.title")
        CouliButton(text("state.retry"), onRetry, enabled = enabled, variant = CouliButtonVariant.TEXT, size = CouliButtonSize.COMPACT)
    }
}
