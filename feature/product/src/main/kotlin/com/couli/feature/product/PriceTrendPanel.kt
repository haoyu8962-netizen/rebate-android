package com.couli.feature.product

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.network.ResultSignals
import kotlinx.serialization.json.JsonObject

@Composable
internal fun PriceTrendPanel(
    controller: PriceTrendController,
    config: ProductPageConfig,
    product: JsonObject,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val texts = config.texts
    val ready = state.content as? TrendContent.Ready
    val suffix = ready?.trend?.sourceKey?.removePrefix("price_trend.source") ?: trendSuffix(config.platform, product)
    val reveal = remember { BringIntoViewRequester() }
    // 标题贴近底栏时，展开后让结果进入滚动区。等待真实高度，不因后续配置刷新反复抢走滚动位置。
    LaunchedEffect(state.expanded, state.content) {
        if (state.expanded && state.content != TrendContent.Loading) {
            withFrameNanos { }
            reveal.bringIntoView()
        }
    }
    Column(modifier.fillMaxWidth().couliCard().bringIntoViewRequester(reveal)) {
        TrendHeader(texts.text("price_trend.title$suffix"), state.expanded, texts, controller::toggle)
        if (state.expanded) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = CouliSpacing.space4).padding(bottom = CouliSpacing.space4),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            ) {
                when (val content = state.content) {
                    TrendContent.Consent -> {
                        CouliButton(
                            text = texts.text("privacy.basic_mode.enable"),
                            onClick = { config.priceTrend?.requestConsent?.invoke() },
                            variant = CouliButtonVariant.SECONDARY,
                        )
                    }

                    TrendContent.Loading -> {
                        TrendSkeleton(texts.text("state.loading"))
                    }

                    TrendContent.Empty -> {
                        TrendNote(texts.text("price_trend.empty"))
                    }

                    is TrendContent.Failed -> {
                        TrendError(content, texts, state.blocked, controller::retry)
                    }

                    is TrendContent.Ready -> {
                        val selected = state.selected ?: content.trend.points.lastIndex
                        TrendDetails(
                            content.trend,
                            content.currentFen(product, config.seed),
                            config,
                            selected,
                            controller::select,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrendHeader(
    title: String,
    expanded: Boolean,
    texts: ProductTexts,
    toggle: () -> Unit,
) {
    val action = texts.text(if (expanded) "price_trend.collapse" else "price_trend.expand")
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("product_price_trend")
                .clickable(role = Role.Button, onClickLabel = action, onClick = toggle)
                .heightIn(min = CouliSizes.touchTarget)
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Text(title, Modifier.weight(1f), color = CouliColors.textPrimary, style = CouliTextStyles.bodySemibold)
        Icon(
            CouliIcons.chevronDown,
            null,
            Modifier.size(CouliSizes.iconMedium).rotate(if (expanded) HALF_TURN else 0f),
            tint = CouliColors.textSecondary,
        )
    }
}

@Composable
private fun TrendNote(text: String) {
    Text(text, color = CouliColors.textSecondary, style = CouliTypography.footnote)
}

/** 与展开后的各行同高，加载完图的位置不跳。 */
@Composable
private fun TrendSkeleton(description: String) {
    Column(
        modifier =
            Modifier.fillMaxWidth().testTag(ProductTags.TREND_LOADING).semantics {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
            },
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space6)) {
            repeat(2) {
                Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                    LineBlock(description, CouliTypography.footnote, Modifier.width(CouliSpacing.space16))
                    LineBlock(description, CouliTypography.title, Modifier.width(CouliSpacing.space16))
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Skeleton(Modifier.fillMaxWidth().height(TREND_CHART_HEIGHT))
            LineBlock(description, CouliTypography.caption, Modifier.fillMaxWidth())
        }
        Skeleton(Modifier.fillMaxWidth().height(CouliSizes.touchTarget))
        repeat(NOTE_LINES) { LineBlock(description, CouliTypography.footnote, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun LineBlock(
    sample: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    // 用同一字样的透明文字撑高，字号放大时也与真正的文字一致
    Text(
        text = sample,
        color = Color.Transparent,
        maxLines = 1,
        style = style,
        modifier =
            modifier
                .clip(RoundedCornerShape(CouliRadius.small))
                .background(CouliColors.backgroundMuted)
                .clearAndSetSemantics { },
    )
}

@Composable
private fun TrendError(
    error: TrendContent.Failed,
    texts: ProductTexts,
    blocked: Boolean,
    retry: () -> Unit,
) {
    val vars = mapOf("trace6" to ResultSignals.trace6(error.traceId))
    val transport = transportFailureKeys(error.transportKind)
    val generic = error.key == ProductDetailController.GENERIC_ERROR_KEY
    val text = texts.format(if (generic) transport.message else error.key, vars).ifBlank { texts.text(transport.message) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Box(
            modifier =
                Modifier
                    .size(CouliSpacing.space10)
                    .background(CouliColors.statusWarningBackground, RoundedCornerShape(CouliRadius.small)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(CouliIcons.alert, null, Modifier.size(CouliSizes.iconMedium), tint = CouliColors.statusWarningText)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Column(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
            ) {
                Text(texts.text(transport.title), style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
                TrendNote(ResultSignals.withTrace6(text, error.traceId))
            }
            CouliButton(
                text = texts.text("state.retry"),
                onClick = retry,
                modifier = Modifier.padding(top = CouliSpacing.space2),
                size = CouliButtonSize.COMPACT,
                enabled = !blocked,
            )
        }
    }
}

@Composable
private fun TrendDetails(
    trend: PriceTrend,
    currentFen: Long?,
    config: ProductPageConfig,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val texts = config.texts
    val mode = trend.modeFen
    val now = config.displayClock()
    if (currentFen != null && mode != null) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space6),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            PriceBlock(texts.text("price_trend.current"), currentFen)
            PriceBlock(texts.text("price_trend.mode"), mode)
        }
    }
    // 先读整段摘要，再由下面的两个按钮逐条读
    val summary = currentFen?.let { trend.summary(it, texts) } ?: texts.text(trend.sourceKey)
    Column(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = summary },
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        TrendChart(trend, selected, onSelect)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            AxisLabel(CouliFormat.dateOnly(trend.start.toString(), now))
            AxisLabel(CouliFormat.dateOnly(trend.end.toString(), now))
        }
    }
    TrendStepper(trend, selected, now, texts, onSelect)
    TrendNote(texts.text("price_trend.hint"))
    TrendNote(texts.text(trend.sourceKey))
    if (currentFen != null && mode != null) {
        TrendNote(texts.text(trend.sourceKey.replace("price_trend.source", "price_trend.mode.note")))
    }
}

@Composable
private fun PriceBlock(
    label: String,
    fen: Long,
) {
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        TrendNote(label)
        val spoken = CouliFormat.moneySpoken(fen)
        WholeNumberText(
            text = CouliFormat.money(fen),
            style = CouliTypography.title,
            color = CouliColors.textPrimary,
            textModifier = Modifier.semantics { contentDescription = spoken },
        )
    }
}

@Composable
private fun AxisLabel(text: String) {
    WholeNumberText(text, style = CouliTypography.caption, color = CouliColors.textSecondary)
}

private const val HALF_TURN = 180f

/** 提示、来源、最常见价口径三行说明。 */
private const val NOTE_LINES = 3
