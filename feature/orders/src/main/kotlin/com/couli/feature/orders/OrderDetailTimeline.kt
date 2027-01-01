package com.couli.feature.orders

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import com.couli.core.designsystem.AmountMask
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.orders.OrderDetail
import com.couli.core.orders.OrderTexts
import com.couli.core.orders.OrderTimelineView
import com.couli.core.orders.TimelineRow
import com.couli.generated.DisplayStatus
import com.couli.generated.OrderTimelineNode

/**
 * 时间线（BR-TEXT-02「时间线」）：标题「订单进度」，每个节点一行，名称在左、时间在右，放不下时时间整段换到下一行靠右。五种点见 [NodeKind]；
 * 节点间 1 竖线。已扣回、部分扣回的订单在节点下多一行入账或扣回金额。读屏为列表，未发生读「未发生」、现在停在的读「当前」，装饰圆点不读。
 */
@Composable
internal fun TimelineCard(
    texts: OrderTexts,
    detail: OrderDetail,
    now: Long,
    masked: Boolean,
) {
    val status = detail.summary.displayStatus
    val rows = OrderTimelineView.of(status, detail.timeline, now)
    if (rows.isEmpty()) return
    val current = currentNode(status, rows)
    val mask = OrderUi.mask(texts, masked)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .padding(CouliSpacing.space4)
                .semantics { collectionInfo = CollectionInfo(rowCount = rows.size, columnCount = 1) }
                .testTag(OrderTags.DETAIL_TIMELINE),
    ) {
        Text(
            text = texts.text("order_detail.timeline"),
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textPrimary,
            modifier = Modifier.padding(bottom = CouliSpacing.space3).semantics { heading() },
        )
        rows.forEachIndexed { index, row ->
            TimelineNodeRow(texts, row, nodeKind(status, row, current = index == current), mask, index, last = index == rows.lastIndex)
        }
    }
}

@Suppress("LongParameterList") // 一行的内容、点的种类、隐藏与位置逐项给
@Composable
private fun TimelineNodeRow(
    texts: OrderTexts,
    row: TimelineRow,
    kind: NodeKind,
    mask: AmountMask,
    index: Int,
    last: Boolean,
) {
    val state =
        when {
            // 等待结算的「预计 {M} 月结算」既没发生又是现在等着的一步：画成当前，也读「当前」（app-order-detail §6 V-3）
            kind == NodeKind.CURRENT -> texts.text("order_timeline.current")

            row.grey -> texts.text("order_timeline.not_happened")

            else -> null
        }
    val stop = stopColors(kind)
    val dotArea = with(LocalDensity.current) { CouliTypography.footnote.lineHeight.toDp() }
    val line = CouliColors.borderSubtle
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .drawBehind { if (!last) drawConnector(line, dotArea) }
                .semantics(mergeDescendants = true) {
                    collectionItemInfo = CollectionItemInfo(rowIndex = index, rowSpan = 1, columnIndex = 0, columnSpan = 1)
                    state?.let { stateDescription = it }
                },
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        TimelineRail(kind, stop, dotArea)
        Column(modifier = Modifier.weight(1f).padding(bottom = if (last) CouliSpacing.space0 else CouliSpacing.space4)) {
            EndWrapRow(
                verticalGap = CouliSpacing.space0,
                start = {
                    Text(
                        text = timelineLabel(texts, row),
                        style = if (stop == null) CouliTypography.footnote else CouliTextStyles.footnoteSemibold,
                        color = stop?.dot ?: if (kind == NodeKind.FUTURE) CouliColors.textSecondary else CouliColors.textPrimary,
                    )
                },
                end = {
                    row.time?.let { WholeNumberText(text = it, style = CouliTextStyles.captionAmount, color = CouliColors.textSecondary) }
                },
            )
            row.amountKey?.let { TimelineAmount(texts, it, mask) }
        }
    }
}

/**
 * 节点下面的一行金额（「入账 {amount}」「扣回 {amount}」）：整段不断、不缩字。隐藏时写遮罩、读「金额已隐藏」；没有金额时写「—」、读「暂时取不到」。
 * TODO(N-31) 订单详情接口还没有入账金额、扣回金额两个字段，现在一律按缺失写；契约补上后在这里取值，不用 actual_fen、clawback_fen、est_rebate_fen 顶替。
 */
@Composable
private fun TimelineAmount(
    texts: OrderTexts,
    key: String,
    mask: AmountMask,
) {
    val label = texts.format(key, emptyMap()).trim()
    val spoken = label + PriceTerms.SPOKEN_PAUSE + if (mask.hidden) mask.spoken else texts.text(OrderUi.MISSING_SPOKEN_KEY)
    WholeNumberText(
        text = texts.format(key, mapOf("amount" to if (mask.hidden) mask.mask else OrderUi.MISSING)),
        style = CouliTextStyles.captionAmount,
        color = CouliColors.textSecondary,
        modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
    )
}

/** 五种点（app-order-detail §2「时间线」）：走过的、现在停在的（橙）、已结算（绿）、失效或扣回（红）、没发生的（空心）。 */
private enum class NodeKind {
    DONE,
    CURRENT,
    SETTLED,
    FAILED,
    FUTURE,
}

private val FAILED_NODES = setOf(OrderTimelineNode.INVALID, OrderTimelineNode.CLAWED_BACK, OrderTimelineNode.PART_CLAWED_BACK)

private fun nodeKind(
    status: DisplayStatus,
    row: TimelineRow,
    current: Boolean,
): NodeKind =
    when {
        !current -> if (row.grey) NodeKind.FUTURE else NodeKind.DONE

        row.node in FAILED_NODES -> NodeKind.FAILED

        row.node == OrderTimelineNode.CREDITED -> NodeKind.SETTLED

        // 已经结束的订单缺了收尾节点：停下的那一步只算走过，不标成正在进行
        status in ENDED_STATUSES -> NodeKind.DONE

        else -> NodeKind.CURRENT
    }

/**
 * 当前节点（按画板）：只在状态本身落在时间线某节点上时标——WAITING 为等待联盟结算的那一行（有没有预计月份都一样），PAID / DEPOSIT_PAID / 已结算 / 部分扣回 / 已扣回 /
 * 已失效为最后一个已发生的节点；售后处理中、入账核对中、本单无返利、未知状态不标（RightsPending / Reviewing / PriceCompareNoRebate / Unknown）。
 */
private fun currentNode(
    status: DisplayStatus,
    rows: List<TimelineRow>,
): Int {
    val awaited = if (status == DisplayStatus.WAITING) rows.indexOfFirst { it.node == OrderTimelineNode.CREDIT_EXPECTED } else -1
    return when {
        status !in OPEN_STATUSES && status !in ENDED_STATUSES -> -1
        awaited >= 0 -> awaited
        else -> rows.indexOfLast { !it.grey }
    }
}

private val OPEN_STATUSES = setOf(DisplayStatus.PAID, DisplayStatus.DEPOSIT_PAID, DisplayStatus.WAITING)

private val ENDED_STATUSES =
    setOf(DisplayStatus.CREDITED, DisplayStatus.CREDITED_PART_CLAWED, DisplayStatus.CLAWED_BACK, DisplayStatus.INVALID)

private class NodeColors(
    val dot: Color,
    val ring: Color,
)

/** 停在的那一步（进行中、已结算、失效或扣回）的点与外环；其余为 null。 */
@Composable
private fun stopColors(kind: NodeKind): NodeColors? =
    when (kind) {
        NodeKind.CURRENT -> NodeColors(CouliColors.rebateText, CouliColors.brandSubtle)
        NodeKind.SETTLED -> NodeColors(CouliColors.statusSuccessText, CouliColors.statusSuccessBackground)
        NodeKind.FAILED -> NodeColors(CouliColors.statusErrorText, CouliColors.statusErrorBackground)
        NodeKind.DONE, NodeKind.FUTURE -> null
    }

/** 非末节点：圆点下面接一条竖线到下一节点，长度跟着这一行的实际高度走。 */
private fun DrawScope.drawConnector(
    color: Color,
    from: Dp,
) {
    val width = CouliSizes.hairline.toPx()
    val left = (CouliSpacing.space4.toPx() - width) / 2
    drawRect(color, topLeft = Offset(left, from.toPx()), size = Size(width, size.height - from.toPx()))
}

/** 轨道：圆点居中在名称首行高度内（停在的那一步 16 外环 + 8 点，其余 8 点）。 */
@Composable
private fun TimelineRail(
    kind: NodeKind,
    stop: NodeColors?,
    dotArea: Dp,
) {
    Box(modifier = Modifier.width(CouliSpacing.space4).height(dotArea), contentAlignment = Alignment.Center) {
        when {
            stop != null -> {
                Box(
                    modifier = Modifier.size(CouliSpacing.space4).background(stop.ring, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(modifier = Modifier.size(CouliSpacing.space2).background(stop.dot, CircleShape))
                }
            }

            kind == NodeKind.DONE -> {
                Box(modifier = Modifier.size(CouliSpacing.space2).background(CouliColors.textSecondary, CircleShape))
            }

            else -> {
                Box(
                    modifier =
                        Modifier
                            .size(CouliSpacing.space2)
                            .background(CouliColors.backgroundSurface, CircleShape)
                            .border(CouliSizes.hairline, CouliColors.borderControl, CircleShape),
                )
            }
        }
    }
}

/** 节点名：带 {time} 的契约键（付定金 / 付尾款）只取名称，时间单独写；credit_expected 按 G16。 */
private fun timelineLabel(
    texts: OrderTexts,
    row: TimelineRow,
): String =
    if (row.node == OrderTimelineNode.CREDIT_EXPECTED && row.monthText != null) {
        texts.format("order_timeline.credit_expected_month", mapOf("credit_period" to row.monthText!!))
    } else {
        texts.format(row.labelKey, emptyMap()).trim()
    }
