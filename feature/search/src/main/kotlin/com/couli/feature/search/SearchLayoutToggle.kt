package com.couli.feature.search

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.ProductCardData
import com.couli.core.designsystem.couliFocusRing
import com.couli.core.designsystem.focusRingVisible
import com.couli.core.designsystem.rememberProductGridColumns

private const val MIN_GRID_WIDTH = 360

/** 系统字号超过这个倍数算大字号：双列、左右并排的输入框和行内按钮都改成上下排。 */
internal const val LARGE_FONT_SCALE = 1.3f
private const val ICON_VIEWPORT = 24f
private const val ICON_STROKE = 1.75f

/** 先扣除列表两侧内边距，再交由商品卡按金额和间距测量。 */
@Composable
internal fun searchGridFits(
    width: Dp,
    cards: List<ProductCardData>,
    texts: SearchTexts,
): Boolean {
    if (cards.isEmpty() || width < MIN_GRID_WIDTH.dp || LocalDensity.current.fontScale > LARGE_FONT_SCALE) return false
    val labelsReady = texts.text(SearchKeys.LAYOUT_GRID).isNotBlank() && texts.text(SearchKeys.LAYOUT_LIST).isNotBlank()
    return labelsReady && rememberProductGridColumns(cards, width - CouliSpacing.space4 * 2, includeSearchAction = true) == 2
}

/** 筛选胶囊先占位，余宽放不下短文案就只画图标。两种外观共用一个按钮和读屏名称。 */
@Composable
internal fun SearchLayoutToggle(
    grid: Boolean,
    texts: SearchTexts,
    onClick: () -> Unit,
) {
    val label = texts.text(if (grid) SearchKeys.LAYOUT_LIST else SearchKeys.LAYOUT_GRID)
    val caption = texts.text(if (grid) SearchKeys.LAYOUT_LIST_SHORT else SearchKeys.LAYOUT_GRID_SHORT)
    val interaction = remember { MutableInteractionSource() }
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().padding(bottom = CouliSpacing.space1),
        contentAlignment = Alignment.CenterEnd,
    ) {
        val style = CouliTypography.caption
        val textWidth = measurer.measure(caption, style, softWrap = false).size.width
        val gap = CouliSpacing.space1
        val inset = CouliSpacing.space4
        val required =
            with(LocalDensity.current) {
                inset.roundToPx() * 2 + CouliSizes.iconSmall.roundToPx() + gap.roundToPx() + textWidth
            }
        val expanded = caption.isNotBlank() && required <= constraints.maxWidth
        Row(
            modifier =
                Modifier
                    .sizeIn(minWidth = CouliSizes.touchTarget, minHeight = CouliSizes.touchTarget)
                    .couliFocusRing(focusRingVisible(interaction), CouliRadius.button)
                    .clip(RoundedCornerShape(CouliRadius.button))
                    .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button, onClick = onClick)
                    .semantics { contentDescription = label }
                    .testTag("search_layout_toggle")
                    .padding(horizontal = inset),
            horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (grid) listIcon else gridIcon,
                contentDescription = null,
                tint = CouliColors.textSecondary,
                modifier = Modifier.size(CouliSizes.iconSmall),
            )
            if (expanded) {
                Text(caption, Modifier.clearAndSetSemantics { }, style = style, color = CouliColors.textSecondary)
            }
        }
    }
}

private val listIcon by lazy { layoutIcon("List", "M3 4h18v6H3ZM3 14h18v6H3Z") }
private val gridIcon by lazy { layoutIcon("Grid", "M3 3h7v7H3ZM14 3h7v7h-7ZM3 14h7v7H3ZM14 14h7v7h-7Z") }

private fun layoutIcon(
    name: String,
    path: String,
): ImageVector =
    ImageVector
        .Builder(name, CouliSizes.iconLarge, CouliSizes.iconLarge, ICON_VIEWPORT, ICON_VIEWPORT)
        .addPath(
            pathData = PathParser().parsePathString(path).toNodes(),
            fill = null,
            stroke = SolidColor(CouliColors.all.getValue("text.primary")),
            strokeLineWidth = ICON_STROKE,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()
