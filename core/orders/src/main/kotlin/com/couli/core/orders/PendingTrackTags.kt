package com.couli.core.orders

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliToast
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.couliCard
import kotlinx.coroutines.delay

/** 待跟单卡的测试标记。 */
object PendingTrackTags {
    const val CARD = "pending_track_card"
    const val CLOSE = "pending_track_close"
    const val CLAIM = "pending_track_claim"
    const val NOTIFY = "pending_track_notify"
    const val NOTIFY_ROW = "pending_track_notify_row"
    const val TOAST = "pending_track_toast"
}

/**
 * 待跟单卡区（设计稿 ProductPendingTrack / ProductPendingTrackDecided）：每张卡白底圆角 16，钟表图标 +「订单同步中」17/600 + 说明（{platform_name}
 * 取平台名）；右上关闭（读屏带平台名，几张卡能分清，命中区 48）；show_claim_entry 时出「订单帮助」；通知行（分隔线 + 铃铛 + perm.push.card_hint
 * +【开启通知】）只在 [PendingTrackCardView.notificationRow] 时出现（最多一张卡有）。卡片是一个区域（paneTitle 为标题）。42901 禁用、在途、只读时关闭按钮不可点。
 * [onOrderHelp] 经 Router 打开 Help（App 给）。
 */
@Composable
fun PendingTrackCards(
    service: PendingTrackService,
    texts: OrderTexts,
    onOrderHelp: () -> Unit,
    modifier: Modifier = Modifier,
    readonly: Boolean = false,
    state: PendingTrackState = service.state.collectAsStateWithLifecycle().value,
) {
    val toast = state.toastKey
    // 渲染时取出普通值（APP-09 共性第 63 条）：回调只用这份票据，执行时不读最新状态
    val ticket = state.ticket
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        // 多个平台同时给入口时只在第一张符合条件的卡上显示，关闭后顺延。
        val helpCard = state.cards.firstOrNull { it.claimEntry }
        state.cards.forEach { card ->
            PendingTrackCard(
                card = card,
                texts = texts,
                closeEnabled = !state.blocked && !readonly && card.key !in state.busy,
                onClose = { service.dismiss(card, ticket) },
                onOrderHelp = onOrderHelp.takeIf { card === helpCard },
                onNotify = { service.requestNotification(card, ticket) },
            )
        }
        if (toast != null) {
            LaunchedEffect(state.toastId) {
                delay(TOAST_MILLIS)
                service.consumeToast()
            }
            // 错误提示经统一的错误消息生成（带 trace6；APP-08 共性第 8、9 条）
            val message = state.toastError?.let { OrderErrorAction.message(texts, it) } ?: texts.text(toast)
            CouliToast(
                message = message,
                icon = CouliIcons.alert,
                announcementId = state.toastId,
                modifier = Modifier.testTag(PendingTrackTags.TOAST),
            )
        }
    }
}

@Composable
private fun PendingTrackCard(
    card: PendingTrackCardView,
    texts: OrderTexts,
    closeEnabled: Boolean,
    onClose: () -> Unit,
    onOrderHelp: (() -> Unit)?,
    onNotify: () -> Unit,
) {
    val title = texts.text(PendingTrackService.TITLE_KEY)
    val platformName = mapOf("platform_name" to texts.text("platform.${card.platform}"))
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .semantics { paneTitle = title }
                .testTag(PendingTrackTags.CARD),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space4),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            Row(
                modifier = Modifier.padding(end = CouliSpacing.space8),
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    CouliIcons.clock,
                    contentDescription = null,
                    tint = CouliColors.textSecondary,
                    modifier = Modifier.size(CouliSizes.iconMedium),
                )
                Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                    Text(
                        text = title,
                        style = CouliTextStyles.bodySemibold,
                        color = CouliColors.textPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = texts.format(PendingTrackService.DESC_KEY, platformName),
                        style = CouliTypography.footnote,
                        color = CouliColors.textSecondary,
                    )
                }
            }
            if (onOrderHelp != null) OrderHelpLink(texts.text(PendingTrackService.HELP_KEY), onOrderHelp)
            if (card.notificationRow) NotificationRow(texts, onNotify)
        }
        CouliIconButton(
            icon = CouliIcons.close,
            // 图标按钮不能没有读屏名：不认识的平台读不带平台名的说法
            label = texts.format(PendingTrackService.CLOSE_KEY, platformName).ifEmpty { texts.text(PendingTrackService.CLOSE_KEY) },
            onClick = onClose,
            tint = CouliColors.textSecondary,
            iconSize = CouliSizes.iconMedium,
            enabled = closeEnabled,
            modifier = Modifier.align(Alignment.TopEnd).testTag(PendingTrackTags.CLOSE),
        )
    }
}

/**
 * 「订单帮助 ›」（ProductPendingTrackClaim）：强调色文字 + 尾部箭头，整块一个按钮（Role.Button），视觉贴合文字、命中区 ≥ 48。
 * 与说明左对齐（左侧不留按钮内边距）。
 */
@Composable
private fun OrderHelpLink(
    text: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .defaultMinSize(minHeight = CouliSizes.touchTarget)
                .clip(RoundedCornerShape(CouliRadius.small))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(start = CouliSizes.iconMedium + CouliSpacing.space2, end = CouliSpacing.space2)
                .testTag(PendingTrackTags.CLAIM),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = CouliTextStyles.footnoteSemibold,
            color = CouliColors.textLink,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(CouliIcons.chevron, contentDescription = null, tint = CouliColors.textLink, modifier = Modifier.size(CouliSizes.iconSmall))
    }
}

/** 通知行（BR-ID-13 细则「通知权限的申请时机」）：铃铛、说明与浅色的【开启通知】同一行；窄屏或大字号放不下时按钮换到下一行右对齐。 */
@Composable
private fun NotificationRow(
    texts: OrderTexts,
    onNotify: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth().height(CouliSizes.hairline).background(CouliColors.borderSubtle))
    FlowRow(
        modifier = Modifier.fillMaxWidth().testTag(PendingTrackTags.NOTIFY_ROW),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).widthIn(min = NOTIFY_HINT_MIN_WIDTH.dp),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                CouliIcons.bell,
                contentDescription = null,
                tint = CouliColors.textSecondary,
                modifier = Modifier.size(CouliSizes.iconMedium),
            )
            Text(
                text = texts.text(PendingTrackService.HINT_KEY),
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
                modifier = Modifier.weight(1f),
            )
        }
        FilledTonalButton(
            onClick = onNotify,
            modifier = Modifier.heightIn(min = CouliSizes.touchTarget).testTag(PendingTrackTags.NOTIFY),
            shape = RoundedCornerShape(CouliRadius.button),
            colors =
                ButtonDefaults.filledTonalButtonColors(
                    containerColor = CouliColors.brandSubtle,
                    contentColor = CouliColors.brandEmphasis,
                ),
            contentPadding = PaddingValues(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        ) {
            Text(text = texts.text(PendingTrackService.CTA_KEY), style = CouliTextStyles.footnoteSemibold)
        }
    }
}

/** 铃铛加说明至少留这么宽，再窄就把按钮换到下一行。 */
private const val NOTIFY_HINT_MIN_WIDTH = 188

private const val TOAST_MILLIS = 2_000L
