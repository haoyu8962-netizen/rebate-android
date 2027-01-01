package com.couli.feature.orders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import com.couli.core.designsystem.AmountCell
import com.couli.core.designsystem.AmountMask
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTag
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTextStyles.tabular
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.orders.OrderAmountCells
import com.couli.core.orders.OrderSummary
import com.couli.core.orders.OrderTexts

/**
 * 状态卡的金额区：返利类金额一行 28/700，颜色跟状态走（[OrderUi.statusColor]）；实付金额、已付定金是下面一行次要小字。应显示的金额全部缺失时整块换成
 * 「加载失败」+【重试】（只重取，其余内容照常），隐藏打开且有可隐藏的格时照常写遮罩（BR-TEXT-10 细则「金额缺失」）。一格都没有时什么都不画。
 */
@Composable
internal fun DetailAmounts(
    texts: OrderTexts,
    summary: OrderSummary,
    masked: Boolean,
    blocked: Boolean,
    onRetry: () -> Unit,
) {
    val view = OrderAmountCells.of(summary)
    if (view.showsError(masked)) {
        DetailAmountError(texts, blocked, onRetry)
        return
    }
    val rebate = OrderUi.cell(texts, view.right)
    val paid = OrderUi.cell(texts, view.left)
    if (rebate == null && paid == null) return
    val mask = OrderUi.mask(texts, masked)
    Column(
        modifier = Modifier.fillMaxWidth().testTag(OrderTags.DETAIL_AMOUNTS),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        rebate?.let {
            // 缺失的「—」与 ¥0 不是到手的返利，不用醒目色；隐藏打开时照用，不让颜色透露有没有金额
            val plain = (view.right?.fen ?: 0L) == 0L && !masked
            val color = if (plain) CouliColors.textSecondary else OrderUi.statusColor(summary.displayStatus)
            AmountRow(it, mask, CouliTextStyles.amountHeading, color)
        }
        paid?.let { AmountRow(it, mask, CouliTypography.footnote.tabular(), CouliColors.textSecondary) }
    }
}

/** 「标签 金额」一行：金额整段不断、不缩字，与标签放不下时整段换到下一行；读屏把两者读成一句。 */
@Composable
private fun AmountRow(
    cell: AmountCell,
    mask: AmountMask,
    style: TextStyle,
    color: Color,
) {
    val hidden = mask.hidden && cell.isAmount
    val spoken = if (hidden) cell.label + PriceTerms.SPOKEN_PAUSE + mask.spoken else cell.spoken
    FlowRow(
        modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Text(text = cell.label, style = style, color = color, modifier = Modifier.alignByBaseline())
        WholeNumberText(
            text = if (hidden) mask.mask else cell.value,
            style = style,
            color = color,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

@Composable
private fun DetailAmountError(
    texts: OrderTexts,
    blocked: Boolean,
    onRetry: () -> Unit,
) {
    EndWrapRow(
        // 上面标题行的眼睛按钮命中区向下溢出：让出一格，不与【重试】的命中区重叠
        modifier = Modifier.fillMaxWidth().padding(top = CouliSpacing.space1).testTag(OrderTags.DETAIL_AMOUNT_ERROR),
        start = {
            Text(text = texts.text(OrderUi.LOAD_FAILED_KEY), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        },
        end = {
            CouliButton(
                text = texts.text(OrderUi.RETRY_KEY),
                onClick = onRetry,
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                enabled = !blocked,
                modifier = Modifier.testTag(OrderTags.DETAIL_AMOUNT_RETRY),
            )
        },
    )
}

/** 「比价订单」标识（任何状态都显示，BR-TEXT-03）；[help] 给了就在旁边跟「查看说明」。 */
@Composable
internal fun PriceCompareRow(
    texts: OrderTexts,
    help: (@Composable () -> Unit)?,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        CouliTag(text = texts.text("order.tag.price_compare"), modifier = Modifier.testTag(OrderTags.DETAIL_PRICE_COMPARE))
        help?.invoke()
    }
}

/** 比价说明的摘要半屏（BR-TEXT-03 细则「比价说明入口」）：说明一段 +【查看完整说明】进帮助文章；关闭后焦点回到「查看说明」。 */
@Composable
internal fun PriceCompareSheet(
    texts: OrderTexts,
    restore: FocusRequester,
    onArticle: () -> Unit,
    onDismiss: () -> Unit,
) {
    CouliSheet(
        title = texts.text("order_detail.price_compare.summary_title"),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OrderTags.DETAIL_PRICE_COMPARE_SHEET),
        restoreFocusTo = restore,
        closeLabel = texts.text("order_list.filter.close"),
        actions = {
            CouliButton(
                text = texts.text("order_detail.price_compare.view_article"),
                onClick = onArticle,
                variant = CouliButtonVariant.SECONDARY,
                modifier = Modifier.fillMaxWidth().testTag(OrderTags.DETAIL_PRICE_COMPARE_ARTICLE),
            )
        },
    ) {
        Text(
            text = texts.text("order_detail.price_compare.summary_body"),
            style = CouliTypography.footnote,
            color = CouliColors.textPrimary,
        )
    }
}
