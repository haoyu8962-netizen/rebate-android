package com.couli.app.share

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.couli.app.share.ShareDraftTexts.text
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.ProductThumbnail
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.me.MeDraftTexts
import com.couli.core.me.MeView
import com.couli.core.orders.AmountCellView
import com.couli.core.orders.OrderAmountCells
import com.couli.core.orders.OrderDraftTexts
import com.couli.core.orders.OrderNumberDisplay
import com.couli.core.orders.OrderStatusText
import com.couli.core.orders.OrderSummary
import com.couli.core.orders.OrderTitleImage

/** 首页「我的返利」：标题与右上角入口、一行订单、分享赚和邀请好友（只有一个时占整行）。一样都没有时整段不出。 */
@Composable
internal fun HomeBenefits(
    shortcuts: List<String>,
    link: String?,
    order: HomeOrder,
    hidden: Boolean,
    actions: HomeBenefitsActions,
) {
    val tiles = shortcuts.filter { it == HUB || it == INVITE }
    if (link == null && order == HomeOrder.Missing && tiles.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(bottom = CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        EndWrapRow(
            start = {
                Text(
                    text("home.benefits"),
                    Modifier.semantics { heading() },
                    style = CouliTypography.title,
                    color = CouliColors.textPrimary,
                )
            },
            end = { if (link != null) BenefitsLink(link) { actions.link(link) } },
        )
        OrderRow(order, hidden, actions)
        if (tiles.isNotEmpty()) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (tiles.size > 1 && !tilesFit(maxWidth)) {
                    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                        tiles.forEach { PromotionTile(it, Modifier.fillMaxWidth(), actions.open) }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                        tiles.forEach { PromotionTile(it, Modifier.weight(1f), actions.open) }
                    }
                }
            }
        }
    }
}

internal class HomeBenefitsActions(
    val open: (String) -> Unit,
    val link: (String) -> Unit,
    val order: (String) -> Unit,
    val guide: () -> Unit,
)

@Composable
private fun BenefitsLink(
    route: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier.heightIn(min = CouliSizes.touchTarget).testTag("home.$route").clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text(if (route == MeView.EARNINGS) "hub.earnings" else "home.wallet"),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
        )
        Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textSecondary)
    }
}

@Composable
private fun OrderRow(
    order: HomeOrder,
    hidden: Boolean,
    actions: HomeBenefitsActions,
) {
    val panel =
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CouliRadius.card))
            .background(CouliColors.backgroundMuted)
            .testTag("home.order")
    val inset = Modifier.padding(CouliSpacing.space3)
    when (order) {
        HomeOrder.Missing -> {}

        HomeOrder.Loading -> {
            // 行底本来就是骨架的灰，留出一行的高度就够了
            val loading = OrderDraftTexts.text("order_list.loading")
            Box(panel.semantics { contentDescription = loading }.then(inset).height(orderThumb))
        }

        HomeOrder.Empty -> {
            EndWrapRow(
                modifier = panel.clickable(role = Role.Button, onClick = actions.guide).then(inset),
                start = {
                    OrderLines(text("home.no_order"), text("home.no_order.hint")) {
                        Icon(CouliIcons.info, null, tint = CouliColors.textSecondary)
                    }
                },
                end = { RowArrow() },
            )
        }

        is HomeOrder.Following -> {
            val item = order.item
            EndWrapRow(
                modifier = panel.clickable(role = Role.Button) { actions.order(item.orderId) }.then(inset),
                start = {
                    OrderLines(OrderDraftTexts.text(OrderStatusText.of(item.displayStatus).labelKey), orderSource(item)) {
                        val image = OrderTitleImage.of(item).imageUrl
                        if (image == null) {
                            Icon(CouliIcons.orders, null, tint = CouliColors.textSecondary)
                        } else {
                            ProductThumbnail(label = "", size = orderThumb, imageUrl = image)
                        }
                    }
                },
                end = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OrderAmount(item, hidden)
                        RowArrow()
                    }
                },
            )
        }
    }
}

/** 「淘宝订单尾号 1201」：本人自购单的单号本来就完整显示，这里只取末 4 位方便对单；没有合法单号时只写平台。 */
private fun orderSource(item: OrderSummary): String {
    val platform = OrderDraftTexts.text("platform.${item.platform}")
    val number = OrderNumberDisplay.of(item).takeIf { it.copyable }?.text ?: return platform
    return platform + OrderDraftTexts.format("ledger.line.order_tail", mapOf("tail" to number.takeLast(ORDER_TAIL)))
}

@Composable
private fun OrderLines(
    title: String,
    note: String,
    leading: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        Box(Modifier.size(orderThumb), contentAlignment = Alignment.Center) { leading() }
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Text(title, style = CouliTextStyles.footnoteSemibold, color = CouliColors.textPrimary)
            WholeNumberText(note, style = CouliTypography.caption, color = CouliColors.textSecondary)
        }
    }
}

/** 首页只写预估返利：有没有这一格只看状态（BR-TEXT-02 映射表），已付定金和不在预估中的订单整格不出，也不拿别的金额顶上。 */
internal fun homeEstimate(item: OrderSummary): AmountCellView? =
    OrderAmountCells.of(item).right?.takeIf { it.labelKey == OrderAmountCells.EST_KEY }

/** 金额缺失写「—」、读「预估返，暂时取不到」；隐藏打开时一律写遮罩，颜色也不透露有没有金额（BR-TEXT-10 细则「金额缺失」）。 */
@Composable
private fun OrderAmount(
    item: OrderSummary,
    hidden: Boolean,
) {
    val cell = homeEstimate(item) ?: return
    val fen = cell.fen
    val label = OrderDraftTexts.text(cell.labelKey)
    val (value, spoken) =
        when {
            hidden -> OrderAmountCells.MASK to OrderDraftTexts.text("amount_mask.hidden_spoken")
            fen == null -> MISSING to OrderDraftTexts.text("state.value_missing.a11y")
            else -> CouliFormat.money(fen) to CouliFormat.moneySpoken(fen)
        }
    WholeNumberText(
        text = "$label $value",
        style = CouliTextStyles.footnoteSemibold,
        color = if (fen == null && !hidden) CouliColors.textSecondary else CouliColors.brandEmphasis,
        textModifier = Modifier.semantics { contentDescription = label + PriceTerms.SPOKEN_PAUSE + spoken },
    )
}

@Composable
private fun RowArrow() = Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textSecondary)

@Composable
private fun PromotionTile(
    route: String,
    modifier: Modifier,
    open: (String) -> Unit,
) {
    val sharing = route == HUB
    Row(
        modifier
            .clip(RoundedCornerShape(CouliRadius.card))
            .background(CouliColors.backgroundMuted)
            .testTag("home.$route")
            .clickable(role = Role.Button) { open(route) }
            .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space2),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(tileIconSize).background(CouliColors.backgroundSurface, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                if (sharing) CouliIcons.share else CouliIcons.gift,
                null,
                Modifier.size(CouliSizes.iconMedium),
                CouliColors.textPrimary,
            )
        }
        Text(
            tileName(route),
            Modifier.weight(1f),
            style = CouliTextStyles.footnoteSemibold,
            color = CouliColors.textPrimary,
        )
        RowArrow()
    }
}

private fun tileName(route: String): String = MeDraftTexts.text(if (route == HUB) "me.grid.share" else "me.grid.invite")

private val orderThumb = 44.dp
private val tileIconSize = 36.dp
private const val ORDER_TAIL = 4
private const val MISSING = "—" // 金额缺失的占位是格式规则，不进字典
private const val TILE_GAPS = 5

/** 按真实字号量名字，图标和触控留白不随字体倍增。 */
@Composable
private fun tilesFit(width: Dp): Boolean {
    val measure = rememberTextMeasurer()
    val name = listOf(HUB, INVITE).maxOf { measure.measure(tileName(it), CouliTextStyles.footnoteSemibold, softWrap = false).size.width }
    val gap = CouliSpacing.space2
    val available = (width - gap) / 2 - tileIconSize - CouliSizes.iconSmall - gap * TILE_GAPS
    return with(LocalDensity.current) { available.roundToPx() >= name }
}
