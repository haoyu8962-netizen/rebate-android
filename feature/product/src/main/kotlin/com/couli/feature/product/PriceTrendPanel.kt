package com.couli.feature.product

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.network.ResultSignals
import java.math.BigInteger
import kotlinx.serialization.json.JsonObject

@Composable
internal fun PriceTrendPanel(
    controller: PriceTrendController,
    config: ProductPageConfig,
    product: JsonObject,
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
    Column(Modifier.fillMaxWidth().couliCard().bringIntoViewRequester(reveal)) {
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
                        TrendNote(texts.text("state.loading"))
                    }

                    TrendContent.Empty -> {
                        TrendNote(texts.text("price_trend.empty"))
                    }

                    is TrendContent.Failed -> {
                        TrendError(content, texts, state.blocked, controller::retry)
                    }

                    is TrendContent.Ready -> {
                        TrendDetails(content.trend, content.detailFen ?: product.amountFen("final_price_fen"), config)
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
        Icon(CouliIcons.trend, null, Modifier.size(CouliSizes.iconMedium), tint = CouliColors.brandEmphasis)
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

@Composable
private fun TrendError(
    error: TrendContent.Failed,
    texts: ProductTexts,
    blocked: Boolean,
    retry: () -> Unit,
) {
    val vars = mapOf("trace6" to ResultSignals.trace6(error.traceId))
    val offline = error.key == "net.unavailable"
    val generic = error.key == ProductDetailController.GENERIC_ERROR_KEY
    val title = if (offline) error.key else "state.load_failed.title"
    val body =
        if (offline) {
            "net.unavailable.desc"
        } else if (generic) {
            "state.load_failed.desc"
        } else {
            error.key
        }
    val text = texts.format(body, vars).ifBlank { texts.text("state.load_failed.desc") }
    Text(texts.text(title), style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
    TrendNote(ResultSignals.withTrace6(text, error.traceId))
    CouliButton(
        text = texts.text("state.retry"),
        onClick = retry,
        variant = CouliButtonVariant.TEXT,
        enabled = !blocked,
    )
}

@Composable
private fun TrendDetails(
    trend: PriceTrend,
    currentFen: Long?,
    config: ProductPageConfig,
) {
    val texts = config.texts
    val mode = trend.modeFen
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
    val summary = currentFen?.let { trend.summary(it, texts) } ?: texts.text(trend.sourceKey)
    TrendPlot(trend, summary, config.displayClock())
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
private fun TrendPlot(
    trend: PriceTrend,
    summary: String,
    now: Long,
) {
    val line = CouliColors.brandPrimary
    val grid = CouliColors.borderSubtle
    val thickness = CouliSizes.hairline
    val height = CouliSpacing.space16 * 2
    Column(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = summary },
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            val flat = trend.highFen == trend.lowFen
            // 纵轴再长也只占一个图高的宽度，数字整段可滑，给折线留出绘图空间。
            Column(
                Modifier.height(height).widthIn(max = height),
                verticalArrangement = if (flat) Arrangement.Center else Arrangement.SpaceBetween,
            ) {
                AxisLabel(CouliFormat.money(trend.highFen))
                if (!flat) AxisLabel(CouliFormat.money(trend.lowFen))
            }
            Canvas(
                Modifier
                    .weight(1f)
                    .height(height)
                    .padding(horizontal = CouliSpacing.space1, vertical = CouliSpacing.space3)
                    .testTag("product_price_curve"),
            ) {
                val stroke = thickness.toPx()
                for (row in 0..2) {
                    val y = size.height * row / 2
                    drawLine(grid, Offset(0f, y), Offset(size.width, y), stroke)
                }
                val first = trend.start.toEpochDay()
                val days = (trend.end.toEpochDay() - first).toInt()
                var last: Offset? = null
                for (price in trend.points) {
                    val x = size.width * (price.day.toEpochDay() - first).toInt() / days
                    val point = Offset(x, size.height * trend.verticalRatio(price.fen))
                    last?.let { drawLine(line, it, point, stroke * 2, StrokeCap.Round) }
                    drawCircle(line, stroke * DOT_RADIUS, point)
                    last = point
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            AxisLabel(CouliFormat.dateOnly(trend.start.toString(), now))
            AxisLabel(CouliFormat.dateOnly(trend.end.toString(), now))
        }
    }
}

@Composable
private fun AxisLabel(text: String) {
    WholeNumberText(text, style = CouliTypography.caption, color = CouliColors.textSecondary)
}

/** 先以整数计算归一化纵坐标，避免大额相乘溢出。只将绘图坐标转为 Float。 */
internal fun PriceTrend.verticalRatio(fen: Long): Float {
    if (highFen == lowFen) return 0.5f
    val delta = BigInteger.valueOf(highFen - fen)
    val coordinate = delta.shiftLeft(COORDINATE_BITS).divide(BigInteger.valueOf(highFen - lowFen))
    return coordinate.toInt().toFloat() / (1 shl COORDINATE_BITS)
}

private const val COORDINATE_BITS = 16
private const val HALF_TURN = 180f
private const val DOT_RADIUS = 3
