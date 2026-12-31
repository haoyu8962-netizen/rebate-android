package com.couli.feature.product

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.Dp
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.WholeNumberText
import java.math.BigInteger

/** 图高，加载骨架用同一个值。 */
internal val TREND_CHART_HEIGHT: Dp = CouliSpacing.space16 * 2

/**
 * 阶梯线加空心点，选中的一条实心带光圈。整块图都能点、能横向拖；竖向滑动仍归页面滚动。
 * 图本身不进读屏，摘要与逐条读法由外层给。
 */
@Composable
internal fun TrendChart(
    trend: PriceTrend,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val line = CouliColors.brandPrimary
    val halo = line.copy(alpha = HALO_ALPHA)
    val surface = CouliColors.backgroundSurface
    val grid = CouliColors.borderSubtle
    val select by rememberUpdatedState(onSelect)
    val inset = CouliSpacing.space3
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(TREND_CHART_HEIGHT)
            .testTag("product_price_curve")
            .pointerInput(trend) {
                val edge = inset.toPx()
                detectTapGestures { select(trend.nearest((it.x - edge) / (size.width - edge * 2))) }
            }.pointerInput(trend) {
                val edge = inset.toPx()
                detectHorizontalDragGestures(
                    onDragStart = { select(trend.nearest((it.x - edge) / (size.width - edge * 2))) },
                ) { change, _ ->
                    change.consume()
                    select(trend.nearest((change.position.x - edge) / (size.width - edge * 2)))
                }
            }.padding(inset),
    ) {
        val stroke = CouliSizes.hairline.toPx()
        val dashes = PathEffect.dashPathEffect(floatArrayOf(stroke * DASH, stroke * DASH))
        for (row in 0..2) {
            val y = size.height * row / 2
            drawLine(grid, Offset(0f, y), Offset(size.width, y), stroke, pathEffect = dashes)
        }
        val first = trend.start.toEpochDay()
        val days = (trend.end.toEpochDay() - first).toFloat()
        val places =
            trend.points.map {
                Offset(size.width * (it.day.toEpochDay() - first) / days, size.height * trend.verticalRatio(it.fen))
            }
        places.zipWithNext { from, to ->
            // 价格保持到下一条记录那天才变
            val corner = Offset(to.x, from.y)
            drawLine(line, from, corner, stroke * 2, StrokeCap.Round)
            drawLine(line, corner, to, stroke * 2, StrokeCap.Round)
        }
        places.forEach { place ->
            drawCircle(line, stroke * DOT_RADIUS, place)
            drawCircle(surface, stroke * DOT_HOLE, place)
        }
        places.getOrNull(selected)?.let {
            drawCircle(halo, stroke * HALO_RADIUS, it)
            drawCircle(line, stroke * SELECTED_RADIUS, it)
        }
    }
}

/** 「‹ 日期 价格 ›」：按钮每次走一条记录，到头变灰。换了一条由读屏读出日期和价格。 */
@Composable
internal fun TrendStepper(
    trend: PriceTrend,
    selected: Int,
    now: Long,
    texts: ProductTexts,
    onSelect: (Int) -> Unit,
) {
    val point = trend.points[selected]
    val day = CouliFormat.dateOnly(point.day.toString(), now)
    val spoken = "$day${PriceTerms.SPOKEN_PAUSE}${CouliFormat.moneySpoken(point.fen)}"
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        StepButton(CouliIcons.back, texts.text("price_trend.previous"), "product_trend_previous", selected > 0) { onSelect(selected - 1) }
        FlowRow(
            modifier =
                Modifier.weight(1f).testTag("product_trend_selected").clearAndSetSemantics {
                    contentDescription = spoken
                    liveRegion = LiveRegionMode.Polite
                },
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3, Alignment.CenterHorizontally),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            WholeNumberText(day, style = CouliTypography.footnote, color = CouliColors.textSecondary)
            WholeNumberText(CouliFormat.money(point.fen), style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
        }
        StepButton(CouliIcons.chevron, texts.text("price_trend.next"), "product_trend_next", selected < trend.points.lastIndex) {
            onSelect(selected + 1)
        }
    }
}

@Composable
private fun StepButton(
    icon: ImageVector,
    label: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    CouliIconButton(
        icon = icon,
        label = label,
        onClick = onClick,
        modifier = Modifier.testTag(tag).border(CouliSizes.hairline, CouliColors.borderSubtle, CircleShape),
        tint = if (enabled) CouliColors.textPrimary else CouliColors.buttonPrimaryDisabledText,
        iconSize = CouliSizes.iconMedium,
        enabled = enabled,
    )
}

/** 先以整数计算归一化纵坐标，避免大额相乘溢出。只将绘图坐标转为 Float。 */
internal fun PriceTrend.verticalRatio(fen: Long): Float {
    if (highFen == lowFen) return 0.5f
    val delta = BigInteger.valueOf(highFen - fen)
    val coordinate = delta.shiftLeft(COORDINATE_BITS).divide(BigInteger.valueOf(highFen - lowFen))
    return coordinate.toInt().toFloat() / (1 shl COORDINATE_BITS)
}

private const val COORDINATE_BITS = 16
private const val DASH = 4
private const val DOT_RADIUS = 3f
private const val DOT_HOLE = 1.5f
private const val HALO_RADIUS = 9f
private const val HALO_ALPHA = 0.24f
private const val SELECTED_RADIUS = 4f
