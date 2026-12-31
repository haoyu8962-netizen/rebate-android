package com.couli.feature.orders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.PlatformIcon
import com.couli.core.designsystem.PlatformIconSize
import com.couli.core.orders.OrderMonthOptions
import com.couli.core.orders.OrderPlatformOptions
import com.couli.core.orders.OrderQuery
import com.couli.core.orders.OrderTexts

/*
 * 状态 / 平台 / 月份半屏（稿 orders.status / orders.platform / orders.month）与「分享订单说明」半屏（稿 orders.shareHelp）：
 * 系统半屏（CouliSheet：令牌遮罩、窗口内接续字号）；选项行 ≥48、项间 1 分隔线；选中 17/600 强调色 + 右侧圆圈对勾；平台项前 20 官方图标（装饰，读屏只读平台名一次）。单选语义与焦点回原按钮不变。
 */

@Composable
internal fun StatusSheet(
    texts: OrderTexts,
    selected: String,
    restore: FocusRequester,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    CouliSheet(
        title = texts.text("order_list.filter.status_title"),
        onDismissRequest = onDismiss,
        restoreFocusTo = restore,
        closeLabel = texts.text(CLOSE_KEY),
    ) {
        OptionList {
            OrderQuery.GROUPS.forEach { group ->
                RadioOption(texts.text("order_status_group.$group"), selected == group, OrderTags.GROUP_PREFIX + group) { onChoose(group) }
                CouliDivider()
            }
        }
    }
}

/** 「分享订单说明」：看不到订单时先查什么，再不行就【联系客服】（来源是订单列表）。 */
@Composable
internal fun ShareHelpSheet(
    texts: OrderTexts,
    restore: FocusRequester,
    onContact: () -> Unit,
    onDismiss: () -> Unit,
) {
    CouliSheet(
        title = texts.text(SHARE_HELP_TITLE_KEY),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OrderTags.SHARE_HELP_SHEET),
        restoreFocusTo = restore,
        closeLabel = texts.text(CLOSE_KEY),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            listOf("order_list.share_help.scope", "order_list.share_help.missing").forEach {
                Text(text = texts.text(it), style = CouliTypography.footnote, color = CouliColors.textSecondary)
            }
            CouliButton(
                text = texts.text(OrderUi.CONTACT_KEY),
                onClick = onContact,
                variant = CouliButtonVariant.SECONDARY,
                modifier = Modifier.fillMaxWidth().testTag(OrderTags.CONTACT_CS),
            )
        }
    }
}

@Composable
internal fun PlatformSheet(
    texts: OrderTexts,
    selected: String?,
    restore: FocusRequester,
    onChoose: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    CouliSheet(
        title = texts.text("order_list.filter.platform"),
        onDismissRequest = onDismiss,
        restoreFocusTo = restore,
        closeLabel = texts.text(CLOSE_KEY),
    ) {
        OptionList {
            RadioOption(
                texts.text("order_list.filter.all_platforms"),
                selected == null,
                OrderTags.FILTER_OPTION_PREFIX + ALL_OPTION,
            ) { onChoose(null) }
            OrderPlatformOptions.platforms.forEach { platform ->
                CouliDivider()
                RadioOption(
                    texts.text("platform.$platform"),
                    selected == platform,
                    OrderTags.FILTER_OPTION_PREFIX + platform,
                    leading = { PlatformIcon(platform, size = PlatformIconSize.SELECT) },
                ) { onChoose(platform) }
            }
            CouliDivider()
        }
    }
}

@Composable
internal fun MonthSheet(
    texts: OrderTexts,
    selected: String?,
    earliestVisibleDate: String?,
    now: Long,
    restore: FocusRequester,
    onChoose: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    CouliSheet(
        title = texts.text("order_list.filter.month"),
        onDismissRequest = onDismiss,
        restoreFocusTo = restore,
        closeLabel = texts.text(CLOSE_KEY),
    ) {
        Text(text = texts.text("order_list.filter.month_note"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        OptionList {
            RadioOption(
                texts.text("order_list.filter.all_months"),
                selected == null,
                OrderTags.FILTER_OPTION_PREFIX + ALL_OPTION,
            ) { onChoose(null) }
            OrderMonthOptions.months(earliestVisibleDate, now).forEach { month ->
                CouliDivider()
                RadioOption(monthText(texts, month), selected == month, OrderTags.FILTER_OPTION_PREFIX + month) { onChoose(month) }
            }
            CouliDivider()
        }
    }
}

/** 选项组：项间不留空隙（分隔线贴着选项）。 */
@Composable
private fun OptionList(content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) { content() }
}

/** 半屏里的单选项（Role.RadioButton + selected，命中区 48）；[leading] 为装饰图标（平台 20 官方图），与文字间距 8。 */
@Composable
private fun RadioOption(
    label: String,
    selected: Boolean,
    tag: String,
    leading: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = CouliSizes.touchTarget)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .padding(vertical = CouliSpacing.space2)
                .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        leading?.invoke()
        Text(
            text = label,
            style = if (selected) CouliTextStyles.bodySemibold else CouliTypography.body,
            color = if (selected) CouliColors.brandEmphasis else CouliColors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                CouliIcons.check,
                contentDescription = null,
                tint = CouliColors.brandEmphasis,
                modifier = Modifier.size(CouliSizes.iconMedium),
            )
        }
    }
}

private const val ALL_OPTION = "all"
private const val CLOSE_KEY = "order_list.filter.close"
