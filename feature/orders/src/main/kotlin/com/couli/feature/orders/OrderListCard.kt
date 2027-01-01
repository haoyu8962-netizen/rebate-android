package com.couli.feature.orders

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.AmountCell
import com.couli.core.designsystem.AmountMask
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTag
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.NumberLine
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.ProductThumbnail
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.orders.OrderAmountCells
import com.couli.core.orders.OrderFormat
import com.couli.core.orders.OrderNumberDisplay
import com.couli.core.orders.OrderStatusText
import com.couli.core.orders.OrderSummary
import com.couli.core.orders.OrderTexts
import com.couli.core.orders.OrderTitleImage

/**
 * 订单卡（稿 orders.self / orders.share）：状态行（图标 + 状态，右侧「比价订单」标识）→ 商品（64 图 + 带平台标签的两行标题、付款时间与件数、
 * 订单号 +【复制】）→ 金额行（返利醒目，实付次要）。整卡一个目标（打开详情），卡内【复制】【重试】是独立目标，点击不穿透。
 */
@Composable
internal fun OrderCard(
    item: OrderSummary,
    texts: OrderTexts,
    masked: Boolean,
    now: Long,
    actions: OrderCardActions,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .clickable(role = Role.Button, onClick = actions.onOpen)
                .padding(CouliSpacing.space4)
                .testTag(OrderTags.CARD_PREFIX + item.orderId),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        StatusLine(item, texts, masked)
        ProductRow(item, texts, now, actions.onCopy)
        AmountLine(item, texts, masked, actions)
    }
}

/** 状态图标 + 状态（颜色只是补充，图标与文字都在）；「比价订单」标识靠右，任何状态都显示，不带入口（BR-TEXT-03）。 */
@Composable
private fun StatusLine(
    item: OrderSummary,
    texts: OrderTexts,
    masked: Boolean,
) {
    val status = OrderStatusText.of(item.displayStatus)
    val tag: @Composable () -> Unit = {
        CouliTag(text = texts.text("order.tag.price_compare"), modifier = Modifier.testTag(OrderTags.PRICE_COMPARE_PREFIX + item.orderId))
    }
    // 「已结算（部分扣回 {z}）」里的金额经共用整段数字件：放不下时图标、标识让行，文字独占整行
    NumberLine(
        modifier = Modifier.fillMaxWidth(),
        gap = CouliSpacing.space2,
        fill = true,
        leading = {
            Icon(
                OrderUi.statusIcon(item.displayStatus),
                contentDescription = null,
                tint = OrderUi.statusColor(item.displayStatus),
                modifier = Modifier.size(CouliSizes.iconSmall),
            )
        },
        trailing = tag.takeIf { item.isPriceCompare == true },
    ) {
        WholeNumberText(
            text = OrderUi.statusLabel(texts, status.labelKey, item.clawbackFen, masked),
            style = CouliTextStyles.footnoteSemibold,
            color = CouliColors.textPrimary,
        )
    }
}

@Composable
private fun ProductRow(
    item: OrderSummary,
    texts: OrderTexts,
    now: Long,
    onCopy: (() -> Unit)?,
) {
    val titleView = OrderTitleImage.of(item)
    Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        if (item.isOtherProduct) {
            OtherProductThumbnail()
        } else {
            ProductThumbnail(label = texts.text("order_list.image_placeholder"), size = THUMB.dp, imageUrl = titleView.imageUrl)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            // 商品名是卡内唯一允许省略的文字（完整名在详情）；平台标签在标题最前，整卡合读时平台名只读一次
            val platform = texts.text("platform.${item.platform}")
            val title = titleView.titleKey?.let(texts::text) ?: titleView.title.orEmpty()
            Box(
                modifier =
                    Modifier
                        .testTag(OrderTags.TITLE_PREFIX + item.orderId)
                        .clearAndSetSemantics { contentDescription = "$platform $title" },
            ) {
                BadgedTitle(
                    platformName = platform,
                    title = title,
                    platformCode = item.platform,
                    color = if (item.isOtherProduct) CouliColors.textSecondary else CouliColors.textPrimary,
                )
            }
            val facts =
                listOfNotNull(
                    OrderFormat.epochMillis(item.paidAt)?.let { CouliFormat.timeListPast(it, now) },
                    item.quantity?.let { texts.format("order_list.quantity", mapOf("n" to it.toString())) },
                )
            if (facts.isNotEmpty()) {
                Text(text = facts.joinToString(FACT_SEPARATOR), style = CouliTextStyles.captionAmount, color = CouliColors.textSecondary)
            }
            OrderNumberInline(
                number = OrderNumberDisplay.of(item),
                texts = texts,
                onCopy = onCopy,
                textTag = OrderTags.ORDER_NO_PREFIX + item.orderId,
                copyTag = OrderTags.COPY_PREFIX + item.orderId,
            )
        }
    }
}

/**
 * 金额行：返利一格醒目（标签 + 20 号数字，颜色随状态），实付 / 已付定金次要；右侧箭头。状态认不出、或平台没给定金时没有这一行。
 * 应显示的金额全部缺失时换成「加载失败」+【重试】（BR-TEXT-10 细则「金额缺失」）；
 * 隐藏打开且有可隐藏的格时照常写遮罩，不出错误块。
 */
@Composable
private fun AmountLine(
    item: OrderSummary,
    texts: OrderTexts,
    masked: Boolean,
    actions: OrderCardActions,
) {
    val view = OrderAmountCells.of(item)
    if (view.showsError(masked)) {
        AmountError(item.orderId, texts, actions)
        return
    }
    val rebate = OrderUi.cell(texts, view.right)
    val paid = OrderUi.cell(texts, view.left)
    if (rebate == null && paid == null) return
    val mask = OrderUi.mask(texts, masked)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        FlowRow(
            modifier = Modifier.weight(1f).testTag(OrderTags.AMOUNTS_PREFIX + item.orderId),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            // 缺失的「—」不是返利，不用醒目色；隐藏打开时照用，不让颜色透露有没有金额
            val tint = if (view.right?.fen == null && !masked) CouliColors.textSecondary else OrderUi.statusColor(item.displayStatus)
            rebate?.let { AmountText(it, mask, tint, prominent = true, Modifier.align(Alignment.Bottom)) }
            paid?.let { AmountText(it, mask, CouliColors.textSecondary, prominent = false, Modifier.align(Alignment.Bottom)) }
        }
        Icon(
            CouliIcons.chevron,
            contentDescription = null,
            tint = CouliColors.textSecondary,
            modifier = Modifier.size(CouliSizes.iconMedium),
        )
    }
}

/** 「标签 金额」一段：金额整段不断、不缩字；读屏读「预估返，1.35 元」/「…，金额已隐藏」/「…，暂时取不到」。 */
@Composable
private fun AmountText(
    cell: AmountCell,
    mask: AmountMask,
    color: Color,
    prominent: Boolean,
    modifier: Modifier,
) {
    // 隐藏打开时可隐藏的格换成遮罩，读屏读「…，金额已隐藏」
    val hidden = mask.hidden && cell.isAmount
    val value = if (hidden) mask.mask else cell.value
    val spoken = if (hidden) cell.label + PriceTerms.SPOKEN_PAUSE + mask.spoken else cell.spoken
    val text =
        buildAnnotatedString {
            append(cell.label)
            append(' ')
            if (prominent) withStyle(CouliTextStyles.amountTitle.toSpanStyle()) { append(value) } else append(value)
        }
    WholeNumberText(
        text = text,
        style = if (prominent) CouliTextStyles.footnoteSemibold else CouliTextStyles.captionAmount,
        color = color,
        modifier = modifier,
        textModifier = Modifier.semantics { contentDescription = spoken },
    )
}

@Composable
private fun AmountError(
    orderId: String,
    texts: OrderTexts,
    actions: OrderCardActions,
) {
    EndWrapRow(
        modifier = Modifier.fillMaxWidth(),
        start = {
            Text(
                text = texts.text(OrderUi.LOAD_FAILED_KEY),
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
                modifier = Modifier.testTag(OrderTags.AMOUNT_ERROR_PREFIX + orderId),
            )
        },
        end = {
            CouliButton(
                text = texts.text(OrderUi.RETRY_KEY),
                onClick = actions.onRetryAmounts,
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                enabled = actions.retryEnabled,
                modifier = Modifier.testTag(OrderTags.AMOUNT_RETRY_PREFIX + orderId),
            )
        },
    )
}

/** 分享单「好友购买的其他商品」的占位（OrdersShare-v2 / OrderDetailShare-v2）：占位底 + 文档图标（装饰），不写「商品图」。列表卡与详情共用。 */
@Composable
internal fun OtherProductThumbnail() {
    Box(
        modifier =
            Modifier
                .size(THUMB.dp)
                .clip(RoundedCornerShape(CouliRadius.small))
                .background(CouliColors.backgroundPlaceholder)
                .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Icon(CouliIcons.orders, contentDescription = null, tint = CouliColors.textSecondary, modifier = Modifier.size(CouliSizes.iconLarge))
    }
}

/** 列表骨架（与订单卡同形）：状态行、64 图 + 标题两行与两行小字、金额行；读屏「加载中」，不画可见文字。 */
@Composable
internal fun SkeletonOrderCard(
    texts: OrderTexts,
    modifier: Modifier = Modifier,
) {
    val loading = texts.text(OrderUi.LOADING_KEY)
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .couliCard()
                .padding(CouliSpacing.space4)
                .semantics { contentDescription = loading }
                .testTag(OrderTags.SKELETON),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Skeleton(Modifier.size(width = SKELETON_STATUS.dp, height = CouliSpacing.space4))
        Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            Skeleton(Modifier.size(THUMB.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                Skeleton(Modifier.fillMaxWidth().height(CouliSpacing.space4))
                Skeleton(Modifier.fillMaxWidth(SKELETON_TITLE).height(CouliSpacing.space4))
                Skeleton(Modifier.size(width = SKELETON_TIME.dp, height = SKELETON_LINE.dp))
                Skeleton(Modifier.fillMaxWidth(SKELETON_NUMBER).height(SKELETON_LINE.dp))
            }
        }
        Skeleton(Modifier.size(width = SKELETON_AMOUNT.dp, height = CouliSizes.tagHeight))
    }
}

private const val THUMB = 64
private const val FACT_SEPARATOR = " · "
private const val SKELETON_STATUS = 112
private const val SKELETON_TIME = 96
private const val SKELETON_AMOUNT = 144
private const val SKELETON_LINE = 14
private const val SKELETON_TITLE = 0.6f
private const val SKELETON_NUMBER = 0.8f
