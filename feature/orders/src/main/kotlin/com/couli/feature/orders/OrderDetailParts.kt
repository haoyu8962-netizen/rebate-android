package com.couli.feature.orders

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTextStyles.tabular
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.NumberLine
import com.couli.core.designsystem.ProductThumbnail
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget
import com.couli.core.orders.CreditPeriodText
import com.couli.core.orders.OrderActionButton
import com.couli.core.orders.OrderActionsView
import com.couli.core.orders.OrderAmountCells
import com.couli.core.orders.OrderAppealRecord
import com.couli.core.orders.OrderAppealResult
import com.couli.core.orders.OrderDetail
import com.couli.core.orders.OrderFormat
import com.couli.core.orders.OrderNumberDisplay
import com.couli.core.orders.OrderStatusText
import com.couli.core.orders.OrderTexts
import com.couli.core.orders.OrderTitleImage
import com.couli.core.orders.PriceCompareAnchor
import com.couli.core.orders.ViewProductEntry
import com.couli.core.orders.WhyNoRebateView
import com.couli.generated.DisplayStatus

/** 详情页卡内入口的回调（渲染时由页面带上当时的版本 / 身份构造；执行时只比较，不读最新状态，R3-02）。 */
internal class DetailHandlers(
    val onHelp: () -> Unit,
    val onAppeal: () -> Unit,
    val onAction: (OrderActionButton) -> Unit,
    val onRefresh: () -> Unit,
    val onToggleMask: () -> Unit,
    val onContact: () -> Unit,
)

/** 状态卡要的数据（规则都已在 core:orders 算好，这里只摆）。 */
@Suppress("LongParameterList") // 只读数据逐项给（详情、原因、入口、申诉、卡内按钮、隐藏、禁用期、时钟）
internal class StatusCardModel(
    val detail: OrderDetail,
    val why: WhyNoRebateView,
    /** 「查看说明」挂在哪；没配置帮助文章或不是比价订单为 null。 */
    val help: PriceCompareAnchor?,
    /** 比价说明半屏关闭后焦点回到「查看说明」。 */
    val helpFocus: FocusRequester,
    val actions: OrderActionsView,
    /** 已有结论的最近一次申诉；没有、没取到或处理中为 null。 */
    val appealResult: OrderAppealRecord?,
    /** 卡内按钮（[OrderUi.splitActions] 的卡内部分：reason.action 与【查看流水】，原顺序）。 */
    val cardButtons: List<OrderActionButton>,
    val masked: Boolean,
    val blocked: Boolean,
    val now: Long,
) {
    val status: DisplayStatus get() = detail.summary.displayStatus
    val unknown: Boolean get() = status == DisplayStatus.UNKNOWN

    /** 「入账核对中」的说明后面跟文字入口【联系客服】（BR-TEXT-02 映射表 CREDITING、REVIEWING 两行）；不占按钮名额。 */
    val contact: Boolean get() = status == DisplayStatus.REVIEWING || status == DisplayStatus.CREDITING

    /** 卡内最后一块下面还有按钮。 */
    val hasButtons: Boolean get() = unknown || cardButtons.isNotEmpty()
}

/**
 * 状态卡，从上到下三块（app-order-detail §2「状态区」）：状态（图标 20 + 标题 17/600 heading + 眼睛，分享单上方有小字「分享订单」）→ 金额
 * （[DetailAmounts]）与「比价订单」标识 → 说明。WAITING「预计 {M} 月结算」灰胶囊、DEPOSIT_PAID 提示紧跟金额；其余在分隔线之后依次为：提示、
 * 原因区或差额 / 比价行、申诉块、卡内按钮（1 个描边、2 个首个实心）或未知状态的【刷新】+「查看流水」。
 */
@Composable
internal fun StatusCard(
    texts: OrderTexts,
    model: StatusCardModel,
    handlers: DetailHandlers,
) {
    val summary = model.detail.summary
    val hint = statusHint(texts, model)
    // WAITING 的月份胶囊与 DEPOSIT_PAID 的提示紧跟金额；其余提示进分隔线下
    val topHint = model.status == DisplayStatus.WAITING || model.status == DisplayStatus.DEPOSIT_PAID
    val lowerHint = hint.takeUnless { topHint }
    val appeal = model.actions.appealPendingBlock || model.appealResult != null
    val lower = lowerHint != null || model.why.show || appeal || model.hasButtons
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .padding(CouliSpacing.space4)
                .testTag(OrderTags.DETAIL_STATUS),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            if (summary.isShare) {
                Text(text = texts.text("order_list.tab.share"), style = CouliTypography.caption, color = CouliColors.textSecondary)
            }
            StatusTitleRow(texts, model, handlers.onToggleMask)
            DetailAmounts(texts, summary, model.masked, model.blocked, handlers.onRefresh)
        }
        if (summary.isPriceCompare == true) {
            val help = model.help.takeIf { it == PriceCompareAnchor.TAG }
            // 上面紧挨着金额区的【重试】、下面紧挨着【联系客服】时让出命中区
            val reserve = model.contact || OrderAmountCells.of(summary).allMissing
            PriceCompareRow(texts, help?.let { { HelpLink(texts, model, handlers.onHelp, reserve) } })
        }
        if (topHint && hint != null) {
            if (model.status == DisplayStatus.WAITING) {
                MutedPill(hint)
            } else {
                Text(text = hint, style = CouliTypography.footnote, color = CouliColors.textSecondary)
            }
        }
        if (lower) {
            CouliDivider()
            StatusLower(texts, model, handlers, lowerHint)
        }
    }
}

/** 「查看说明 ›」：先出摘要半屏。全页只出一个，挂在哪由规则层给（[PriceCompareAnchor]）。 */
@Composable
private fun HelpLink(
    texts: OrderTexts,
    model: StatusCardModel,
    onHelp: () -> Unit,
    reserve: Boolean,
) {
    TouchReserve(reserve) {
        LinkButton(
            texts.text("order_detail.view_help"),
            onHelp,
            Modifier.couliFocusTarget(model.helpFocus).testTag(OrderTags.DETAIL_HELP),
            medium = true,
        )
    }
}

/** 提示（WAITING 只在有预计结算月份时「预计 {M} 月结算」，其余按映射表；不变）。 */
private fun statusHint(
    texts: OrderTexts,
    model: StatusCardModel,
): String? {
    val status = model.detail.summary.displayStatus
    val text =
        when (status) {
            DisplayStatus.WAITING -> {
                CreditPeriodText
                    .of(status, model.detail.expectedCreditPeriod, model.now)
                    .monthText
                    ?.let { texts.format(CreditPeriodText.WAITING_KEY, mapOf("credit_period" to it)) }
            }

            else -> {
                OrderStatusText.of(status).hintKey?.let(texts::text)
            }
        }
    return text?.takeIf(String::isNotEmpty)
}

/** 标题行：图标颜色与金额同一份映射（[OrderUi.statusColor]）；标题已结算类为 `status.success` 文字色，其余主文字；图标装饰（读屏只读标题）。 */
@Composable
private fun StatusTitleRow(
    texts: OrderTexts,
    model: StatusCardModel,
    onToggleMask: () -> Unit,
) {
    val summary = model.detail.summary
    val status = summary.displayStatus
    val settled = OrderUi.settled(status)
    // 判据 1：标题里的扣回金额经共用整段数字件；金额在图标、眼睛之间放不下时两侧让行，标题先独占整行，仍放不下才横滑
    NumberLine(
        gap = CouliSpacing.space2,
        fill = true,
        leading = {
            Icon(
                OrderUi.statusIcon(status),
                contentDescription = null,
                tint = OrderUi.statusColor(status),
                modifier = Modifier.size(CouliSizes.iconMedium).testTag(OrderTags.DETAIL_STATUS_ICON),
            )
        },
        trailing = {
            // 状态认不出时没有金额，也不出眼睛
            if (status != DisplayStatus.UNKNOWN) {
                // 眼睛命中区 48（不撑高标题行：视觉只按图标高参与测量，上下溢出到卡片内边距）；向右移 12 使图标与画板同位（画板按钮 -12 外边距），
                // 命中区右缘仍在卡片内
                CouliIconButton(
                    icon = if (model.masked) CouliIcons.eyeOff else CouliIcons.eye,
                    label = texts.text(if (model.masked) OrderUi.MASK_SHOW_KEY else OrderUi.MASK_HIDE_KEY),
                    onClick = onToggleMask,
                    tint = CouliColors.textSecondary,
                    iconSize = CouliSizes.iconMedium,
                    modifier = Modifier.visualHeight(CouliSizes.iconMedium).offset(x = CouliSpacing.space3).testTag(OrderTags.MASK),
                )
            }
        },
    ) {
        WholeNumberText(
            text = OrderUi.statusLabel(texts, OrderStatusText.of(status).labelKey, summary.clawbackFen, model.masked),
            style = CouliTextStyles.bodySemibold,
            color = if (settled) CouliColors.statusSuccessText else CouliColors.textPrimary,
            textModifier = Modifier.semantics { heading() },
        )
    }
}

/** 分隔线之下：提示（「入账核对中」后面跟【联系客服】）→ 原因区或差额 / 比价行 → 申诉块 → 按钮。 */
@Composable
private fun StatusLower(
    texts: OrderTexts,
    model: StatusCardModel,
    handlers: DetailHandlers,
    hint: String?,
) {
    val why = model.why
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        if (hint != null || why.show) {
            Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                hint?.let { HintLine(texts, model, it, handlers.onContact) }
                if (why.show && why.descKey != null) {
                    ReasonBlock(texts, model, handlers.onHelp)
                } else {
                    InlineReason(texts, model, handlers.onHelp)
                }
            }
        }
        if (model.actions.appealPendingBlock) {
            AppealPendingBlock(texts, handlers.onAppeal)
        } else {
            model.appealResult?.let { AppealResultBlock(texts, it) }
        }
        if (model.unknown) {
            UnknownActions(texts, model, handlers)
        } else if (model.cardButtons.isNotEmpty()) {
            CardButtons(texts, model.cardButtons, handlers.onAction)
        }
    }
}

@Composable
private fun HintLine(
    texts: OrderTexts,
    model: StatusCardModel,
    hint: String,
    onContact: () -> Unit,
) {
    val color = if (model.unknown) CouliColors.textSecondary else CouliColors.textPrimary
    LinkedLine(
        text = hint,
        color = color,
        // 下一行还有「查看说明」时让出命中区
        link =
            if (model.contact) {
                {
                    TouchReserve(model.help == PriceCompareAnchor.REASON || model.hasButtons) {
                        LinkButton(
                            texts.text(OrderUi.CONTACT_KEY),
                            onContact,
                            Modifier.testTag(OrderTags.DETAIL_CONTACT_CS),
                            medium = true,
                            chevron = false,
                        )
                    }
                }
            } else {
                null
            },
    )
}

/**
 * 原因区（INVALID / CLAWED_BACK，AI-09：直接显示，不进 AI）：「为什么没返利？」14/600 heading（CLAWED_BACK 没有）→ 原因标题 14 主文字 → 说明 14 次文字
 * （CLAWED_BACK 说明与「已从余额扣除」用 order_detail.desc_join 拼）；有子原因时写成「标题：子原因」一行，说明见 [reasonDescKeys]。
 */
@Composable
private fun ReasonBlock(
    texts: OrderTexts,
    model: StatusCardModel,
    onHelp: () -> Unit,
) {
    val why = model.why
    Column(
        modifier = Modifier.fillMaxWidth().testTag(OrderTags.DETAIL_REASON),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        why.headingKey?.let {
            Text(
                text = texts.text(it),
                style = CouliTextStyles.footnoteSemibold,
                color = CouliColors.textPrimary,
                modifier = Modifier.semantics { heading() },
            )
        }
        val title =
            listOfNotNull(why.titleKey, why.subKey).map(texts::text).filter(String::isNotEmpty).joinToString(texts.text(SUB_JOIN_KEY))
        LinkedLine(
            text = title,
            color = CouliColors.textPrimary,
            link =
                if (model.help == PriceCompareAnchor.REASON) {
                    { HelpLink(texts, model, onHelp, reserve = model.hasButtons || model.contact) }
                } else {
                    null
                },
        )
        val desc = reasonDescKeys(why, model.actions.appealClosed).map(texts::text).filter(String::isNotEmpty)
        if (desc.isNotEmpty()) {
            Text(text = desc.joinToString(texts.text(DESC_JOIN_KEY)), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        }
    }
}

/**
 * 原因说明键（BR-TEXT-05）：有子原因时不再写原说明；BLACKLIST 的「如有疑问可提交申诉」在申诉处理中或不能再申诉时不出（与【去申诉】同一条件）；
 * 扣回的「已从余额扣除」一直保留。
 */
private fun reasonDescKeys(
    why: WhyNoRebateView,
    appealClosed: Boolean,
): List<String> {
    val replaced = why.subKey != null || (appealClosed && why.reason == OrderDetailController.APPEALABLE_REASON)
    return listOfNotNull(why.descKey.takeUnless { replaced }, why.extraKey)
}

/**
 * 差额 / 比价行（O25）：比价无返利 hint（BR-TEXT-03 ③，主文字）或 diff 类原因标题（G-O03：差额金额字段契约没有，只显示原因标题，次文字）；
 * 「查看说明 ›」配置了才有，放得下在行尾、放不下换到下一行（不变）。
 */
@Composable
private fun InlineReason(
    texts: OrderTexts,
    model: StatusCardModel,
    onHelp: () -> Unit,
) {
    val why = model.why
    val (inline, color) =
        when {
            why.hintKey != null -> texts.text(why.hintKey!!) to CouliColors.textPrimary
            why.show && why.descKey == null && why.titleKey != null -> texts.text(why.titleKey!!) to CouliColors.textSecondary
            else -> return
        }
    LinkedLine(
        text = inline,
        color = color,
        modifier = Modifier.testTag(OrderTags.DETAIL_REASON),
        link =
            if (model.help == PriceCompareAnchor.REASON) {
                { HelpLink(texts, model, onHelp, reserve = model.hasButtons || model.contact) }
            } else {
                null
            },
    )
}

/** 一句说明 + 行尾的文字入口（没有就只有说明），排法见 [HelpWrapPolicy]。 */
@Composable
private fun LinkedLine(
    text: String,
    color: Color,
    link: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            Text(text = text, style = CouliTypography.footnote, color = color)
            link?.invoke()
        },
        measurePolicy = HelpWrapPolicy,
    )
}

/** 放得下：说明在左、「查看说明 ›」在行尾（Settled-v2）；放不下：「查看说明 ›」换到下一行行首（PriceCompareNoRebate-v2 / Risk-v2）。 */
private val HelpWrapPolicy =
    MeasurePolicy { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val width = constraints.maxWidth
        val link = measurables.getOrNull(1)?.measure(loose)
        if (link == null) {
            val text = measurables[0].measure(loose)
            return@MeasurePolicy layout(width, text.height) { text.placeRelative(0, 0) }
        }
        val gap = CouliSpacing.space3.roundToPx()
        val sameLine = measurables[0].maxIntrinsicWidth(constraints.maxHeight) + gap + link.width <= width
        val text = measurables[0].measure(if (sameLine) loose.copy(maxWidth = width - gap - link.width) else loose)
        if (sameLine) {
            val height = maxOf(text.height, link.height)
            layout(width, height) {
                text.placeRelative(0, (height - text.height) / 2)
                link.placeRelative(width - link.width, (height - link.height) / 2)
            }
        } else {
            val linkY = text.height + CouliSpacing.space1.roundToPx()
            layout(width, linkY + link.height) {
                text.placeRelative(0, 0)
                link.placeRelative(0, linkY)
            }
        }
    }

/** 申诉的灰底块：和失效原因分开（app-order-detail §2「原因区」）。 */
@Composable
private fun AppealPanel(
    tag: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.button))
                .padding(CouliSpacing.space3)
                .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) { content() }
}

/** 「申诉中」（G08 / O26）：钟表 +「申诉中」→ 说明（不带提交时间，G-O03）→「查看申诉进度 ›」（带这笔订单的申诉页）。 */
@Composable
private fun AppealPendingBlock(
    texts: OrderTexts,
    onProgress: () -> Unit,
) {
    AppealPanel(OrderTags.DETAIL_APPEAL) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Icon(
                CouliIcons.clock,
                contentDescription = null,
                tint = CouliColors.textSecondary,
                modifier = Modifier.size(CouliSizes.iconSmall),
            )
            Text(
                text = texts.text("order_detail.appeal_pending.title"),
                style = CouliTextStyles.footnoteSemibold,
                color = CouliColors.textPrimary,
            )
        }
        Text(text = texts.text("order_detail.appeal_pending.desc"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        LinkButton(texts.text("order_detail.appeal_progress"), onProgress, medium = true)
    }
}

/** 最近一次申诉的结论与处理时间（BR-ID-36；文字与申诉页同一套契约键）；时间读不出时不写那一行。 */
@Composable
private fun AppealResultBlock(
    texts: OrderTexts,
    record: OrderAppealRecord,
) {
    val passed = record.result == OrderAppealResult.REVOKED
    AppealPanel(OrderTags.DETAIL_APPEAL_RESULT) {
        AppealResultRow(
            texts.text("appeal.result.conclusion"),
            texts.text(if (passed) "appeal.result.passed" else "appeal.result.upheld"),
            CouliTextStyles.footnoteSemibold,
        )
        record.closedAt?.let(OrderFormat::minute)?.let {
            AppealResultRow(texts.text("appeal.result.handled_at"), it, CouliTypography.footnote.tabular())
        }
    }
}

@Composable
private fun AppealResultRow(
    label: String,
    value: String,
    style: TextStyle,
) {
    EndWrapRow(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalGap = CouliSpacing.space3,
        verticalGap = CouliSpacing.space0,
        start = { Text(text = label, style = CouliTypography.footnote, color = CouliColors.textSecondary) },
        end = { WholeNumberText(text = value, style = style, color = CouliColors.textPrimary, textAlign = TextAlign.End) },
    )
}

/** [on] 时上下留出文字入口命中区扩展的那一截，挨着的入口、按钮不会抢到对方的命中区；入口自身的大小不变。 */
@Composable
private fun TouchReserve(
    on: Boolean,
    content: @Composable () -> Unit,
) {
    val touch = LocalViewConfiguration.current.minimumTouchTargetSize.height
    Box(modifier = if (on) Modifier.reserveTouch(touch) else Modifier) { content() }
}

/** 内容按原高度摆在中间，上下各多占「最小触控区 − 内容高」的一半。 */
private fun Modifier.reserveTouch(touch: Dp): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val extra = ((touch.roundToPx() - placeable.height + 1) / 2).coerceAtLeast(0)
        layout(placeable.width, placeable.height + extra * 2) { placeable.placeRelative(0, extra) }
    }

/** 卡内按钮（G-O06）：左对齐并排、放不下换行；1 个描边次按钮，2 个时第一个实心主按钮 + 第二个描边（由区域决定，不回写规则数据）。 */
@Composable
private fun CardButtons(
    texts: OrderTexts,
    buttons: List<OrderActionButton>,
    onAction: (OrderActionButton) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        buttons.forEachIndexed { index, button ->
            CardActionButton(
                text = texts.text(actionLabelKey(button)),
                filled = buttons.size > 1 && index == 0,
                onClick = { onAction(button) },
                modifier = Modifier.testTag(OrderTags.DETAIL_ACTION_PREFIX + button.actionRaw),
            )
        }
    }
}

/**
 * 未知状态（G-O08 / OrderDetailUnknown）：描边【刷新】（重取本单，遵守 42901 置灰；渲染时版本 / 身份）+ 卡内按钮画成文字链（规则只给【查看流水】）；
 * 不沿用两按钮主次外观。
 */
@Composable
private fun UnknownActions(
    texts: OrderTexts,
    model: StatusCardModel,
    handlers: DetailHandlers,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        CardActionButton(
            text = texts.text(REFRESH_KEY),
            filled = false,
            enabled = !model.blocked,
            onClick = handlers.onRefresh,
            modifier = Modifier.testTag(OrderTags.DETAIL_REFRESH),
        )
        model.cardButtons.forEach { button ->
            LinkButton(
                text = texts.text(actionLabelKey(button)),
                onClick = { handlers.onAction(button) },
                modifier = Modifier.padding(horizontal = CouliSpacing.space2).testTag(OrderTags.DETAIL_ACTION_PREFIX + button.actionRaw),
                medium = true,
                chevron = false,
            )
        }
    }
}

/**
 * 卡内按钮外观（O27）：视觉高 40（上下 8 + 14/500 文字）、圆角 12、左右 16；实心为主色底白字，描边为白底 1 控件边主文字；命中区 ≥48 由最小触控区
 * 扩展给出（不撑高视觉）。字号放大时随文字增高、不截字。
 */
@Composable
private fun CardActionButton(
    text: String,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(CouliRadius.button)
    val content =
        when {
            !enabled -> CouliColors.buttonPrimaryDisabledText
            filled -> CouliColors.buttonPrimaryDefaultText
            else -> CouliColors.textPrimary
        }
    Box(
        modifier =
            modifier
                .heightIn(min = CouliSpacing.space10)
                .clip(shape)
                .background(if (filled && enabled) CouliColors.buttonPrimaryDefaultBackground else CouliColors.backgroundSurface)
                .then(if (filled && enabled) Modifier else Modifier.border(CouliSizes.hairline, CouliColors.borderControl, shape))
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = CouliTextStyles.footnoteMedium, color = content)
    }
}

/** 文字链（「查看说明 ›」「查看申诉进度 ›」「联系客服」「查看流水」）：14 强调色 + 尾部 16 箭头；视觉只占文字高，命中区 ≥48 由最小触控区扩展给出。 */
@Composable
private fun LinkButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    medium: Boolean = false,
    chevron: Boolean = true,
) {
    Row(
        modifier = modifier.clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Text(
            text = text,
            style = if (medium) CouliTextStyles.footnoteMedium else CouliTypography.footnote,
            color = CouliColors.brandEmphasis,
        )
        if (chevron) {
            Icon(
                CouliIcons.chevron,
                contentDescription = null,
                tint = CouliColors.brandEmphasis,
                modifier = Modifier.size(CouliSpacing.space4),
            )
        }
    }
}

/** 灰胶囊（O23）：最小高 22（随字号增高）、左右 8、圆角满、`background.muted` 底 + 12 次文字。 */
@Composable
private fun MutedPill(text: String) {
    Box(
        modifier =
            Modifier
                .heightIn(min = CouliSizes.tagHeight)
                .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.pill))
                .padding(horizontal = CouliSpacing.space2),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = CouliTypography.caption, color = CouliColors.textSecondary)
    }
}

/**
 * 商品卡（O29）：64 商品图（分享单其他商品为文档图标占位）+ 右列 平台标签与标题同一段 14/500（不限行数、不省略：完整名在详情显示）→ 件数 →
 * 订单号 +【复制】紧随（同列表卡）。「查看商品」是卡底一整行（没有商品标识时整行不出）。
 */
@Composable
internal fun ProductCard(
    texts: OrderTexts,
    detail: OrderDetail,
    onViewProduct: () -> Unit,
    onCopy: () -> Unit,
) {
    val summary = detail.summary
    val titleView = OrderTitleImage.of(summary)
    val title = titleView.titleKey?.let(texts::text) ?: titleView.title.orEmpty()
    Column(modifier = Modifier.fillMaxWidth().couliCard().clip(RoundedCornerShape(CouliRadius.card))) {
        Row(modifier = Modifier.padding(CouliSpacing.space4), horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            if (summary.isOtherProduct) {
                OtherProductThumbnail()
            } else {
                ProductThumbnail(label = texts.text("order_list.image_placeholder"), size = THUMB.dp, imageUrl = titleView.imageUrl)
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                BadgedTitle(
                    platformName = texts.text("platform.${summary.platform}"),
                    title = title,
                    style = CouliTextStyles.footnoteMedium,
                    maxLines = Int.MAX_VALUE,
                    platformCode = summary.platform,
                )
                summary.quantity?.let {
                    Text(
                        text = texts.format("order_list.quantity", mapOf("n" to it.toString())),
                        style = CouliTextStyles.captionAmount,
                        color = CouliColors.textSecondary,
                    )
                }
                OrderNumberInline(
                    number = OrderNumberDisplay.of(summary),
                    texts = texts,
                    onCopy = onCopy,
                    textTag = OrderTags.DETAIL_ORDER_NO,
                    copyTag = OrderTags.DETAIL_COPY,
                )
            }
        }
        if (ViewProductEntry.of(detail) != null) {
            CouliDivider(modifier = Modifier.padding(horizontal = CouliSpacing.space4))
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onViewProduct)
                        .heightIn(min = CouliSizes.touchTarget)
                        .testTag(OrderTags.DETAIL_VIEW_PRODUCT)
                        .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = texts.text("order_detail.view_product"),
                    style = CouliTypography.footnote,
                    color = CouliColors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    CouliIcons.chevron,
                    contentDescription = null,
                    tint = CouliColors.textSecondary,
                    modifier = Modifier.size(CouliSizes.iconMedium),
                )
            }
        }
    }
}

/** 时间线后的整行入口，图标和尾部箭头只作装饰；[note] 是名称下面的一句小字。 */
@Composable
internal fun DetailEntryRow(
    label: String,
    icon: ImageVector,
    tag: String,
    note: String? = null,
    onClick: () -> Unit,
) {
    // 内边距放在内层 Row：整卡的布局坐标与读屏 / 命中边界一致（r1 S2-3 的整卡安全区检查按布局坐标量）；外观不变
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .clip(RoundedCornerShape(CouliRadius.card))
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = CouliSizes.touchTarget)
                .testTag(tag),
        contentAlignment = Alignment.CenterStart,
    ) { DetailEntryContent(label, icon, note) }
}

@Composable
private fun DetailEntryContent(
    label: String,
    icon: ImageVector,
    note: String?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Box(
            modifier = Modifier.size(CouliSpacing.space8).background(CouliColors.brandSubtle, RoundedCornerShape(CouliRadius.small)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = CouliColors.brandEmphasis,
                modifier = Modifier.size(CouliSizes.iconMedium),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = CouliTextStyles.bodyMedium, color = CouliColors.textPrimary)
            note?.let { Text(text = it, style = CouliTypography.caption, color = CouliColors.textSecondary) }
        }
        Icon(
            CouliIcons.chevron,
            contentDescription = null,
            tint = CouliColors.textSecondary,
            modifier = Modifier.size(CouliSizes.iconMedium),
        )
    }
}

private const val SUB_JOIN_KEY = "order_detail.reason_sub_join"
private const val DESC_JOIN_KEY = "order_detail.desc_join"
private const val REFRESH_KEY = "order_detail.refresh"
private const val THUMB = 64
