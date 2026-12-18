package com.couli.app.share

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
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
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.me.GridCell
import com.couli.core.me.MeDraftTexts
import com.couli.core.me.MeView

/** 首页只读账户预估合计。无单笔摘要时，订单入口不拼接商品、尾号、金额或进度。 */
@Composable
internal fun HomeBenefits(
    actions: List<GridCell>,
    estimate: Long?,
    open: (String) -> Unit,
    orders: (() -> Unit)?,
    inviteReady: Boolean = true,
) {
    val earnings = actions.any { it.route == MeView.EARNINGS }
    val shortcuts = actions.mapNotNull { it.route }.filter { it == HUB || it == "InviteShare" }
    if (orders == null && !earnings && shortcuts.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(bottom = CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        if (orders != null || earnings) {
            EndWrapRow(
                start = {
                    Text(
                        text("home.benefits"),
                        Modifier.semantics { heading() },
                        style = CouliTypography.title,
                        color = CouliColors.textPrimary,
                    )
                },
                end = { if (earnings) EarningsLink { open(MeView.EARNINGS) } },
            )
        }
        if (orders != null) OrderSummary(estimate, orders)
        if (shortcuts.isNotEmpty()) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (shortcuts.size > 1 && !benefitsFit(maxWidth)) {
                    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                        shortcuts.forEach { PromotionTile(it, inviteReady, Modifier.fillMaxWidth(), open) }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                        shortcuts.forEach { PromotionTile(it, inviteReady, Modifier.weight(1f), open) }
                    }
                }
            }
        }
    }
}

@Composable
private fun EarningsLink(onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = CouliSizes.touchTarget).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text("hub.earnings"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textSecondary)
    }
}

@Composable
private fun OrderSummary(
    estimate: Long?,
    orders: () -> Unit,
) {
    val shape = RoundedCornerShape(CouliRadius.card)
    EndWrapRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .border(CouliSizes.hairline, CouliColors.borderSubtle, shape)
                .testTag("home.orders")
                .clickable(role = Role.Button, onClick = orders)
                .padding(CouliSpacing.space3),
        start = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                Icon(CouliIcons.orders, null, tint = CouliColors.brandEmphasis)
                Column {
                    Text(MeDraftTexts.text("me.estimated"), style = CouliTypography.caption, color = CouliColors.textSecondary)
                    WholeNumberText(
                        text = estimate?.let(CouliFormat::money) ?: MeView.MASK,
                        style = CouliTextStyles.amountBody,
                        color = CouliColors.brandEmphasis,
                    )
                }
            }
        },
        end = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text("home.follow"), style = CouliTypography.footnote, color = CouliColors.textPrimary)
                Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textSecondary)
            }
        },
    )
}

@Composable
private fun PromotionTile(
    route: String,
    inviteReady: Boolean,
    modifier: Modifier,
    open: (String) -> Unit,
) {
    val sharing = route == HUB
    val tint = if (sharing) CouliColors.statusSuccessText else CouliColors.brandEmphasis
    val fill = if (sharing) CouliColors.statusSuccessBackground else CouliColors.statusWarningBackground
    Row(
        modifier
            .clip(RoundedCornerShape(CouliRadius.card))
            .background(fill)
            .testTag("home.$route")
            .clickable(role = Role.Button) { open(route) }
            .padding(horizontal = CouliSpacing.space2, vertical = CouliSpacing.space3),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(tileIconSize).background(CouliColors.backgroundSurface, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (sharing) CouliIcons.share else CouliIcons.gift, null, Modifier.size(CouliSizes.iconMedium), tint)
        }
        Column(Modifier.weight(1f)) {
            Text(
                MeDraftTexts.text(if (sharing) "me.grid.share" else "me.grid.invite"),
                style = CouliTextStyles.footnoteSemibold,
                color = CouliColors.textPrimary,
            )
            Text(
                text(promotionNote(route, inviteReady)),
                style = CouliTypography.caption,
                color = CouliColors.textSecondary,
            )
        }
        Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconTiny), tint = CouliColors.textSecondary)
    }
}

/** 没有可用的邀请码时，磁贴不写「分享邀请码」（BR-INV-18）。 */
internal fun promotionNote(
    route: String,
    inviteReady: Boolean,
): String =
    when {
        route == HUB -> "home.share_note"
        inviteReady -> "home.invite_note"
        else -> "home.invite_info"
    }

private val tileIconSize = 36.dp
private const val TILE_GAPS = 4

/** 按真实字号量最长的一行，图标和触控留白不随字体倍增。 */
@Composable
private fun benefitsFit(width: androidx.compose.ui.unit.Dp): Boolean {
    val measure = rememberTextMeasurer()
    val title =
        listOf("me.grid.share", "me.grid.invite").maxOf {
            measure.measure(MeDraftTexts.text(it), CouliTextStyles.footnoteSemibold, softWrap = false).size.width
        }
    val subtitle =
        listOf("home.share_note", "home.invite_note", "home.invite_info").maxOf {
            measure.measure(text(it), CouliTypography.caption, softWrap = false).size.width
        }
    val gap = CouliSpacing.space2
    val available = (width - gap) / 2 - tileIconSize - CouliSizes.iconTiny - gap * TILE_GAPS
    return with(LocalDensity.current) { available.roundToPx() >= maxOf(title, subtitle) }
}
