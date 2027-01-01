package com.couli.feature.orders

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFilterChip
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.FilterChipKind
import com.couli.core.designsystem.PageTitleBar
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.TopTabItem
import com.couli.core.designsystem.TopTabs
import com.couli.core.designsystem.couliFocusTarget
import com.couli.core.orders.OrderErrorAction
import com.couli.core.orders.OrderQuery
import com.couli.core.orders.OrderTexts

/*
 * 订单列表头部（稿 orders.self / orders.share）：标题行（金额隐藏的眼睛 + 右上入口）、断网提示条、子 Tab、搜索框、状态 / 平台 / 月份一行筛选。
 * 控件都用共用组件，只在这里拼。
 */

/** 标题行右上的入口：自购「订单帮助」，分享「分享订单说明」；置顶或同步卡里已有「订单帮助」时没有（G-O04，一屏只留一个）。 */
internal enum class TitleEntry {
    HELP,
    SHARE_HELP,
}

/** 标题「我的订单」（heading）+ 金额隐藏的眼睛（管整页金额，不属于筛选）+ 右上入口。 */
@Composable
internal fun TitleRow(
    texts: OrderTexts,
    masked: Boolean,
    entry: TitleEntry?,
    shareHelpFocus: FocusRequester,
    onMask: () -> Unit,
    onEntry: () -> Unit,
) {
    val title = texts.text("order_list.title")
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val iconOnly = helpNeedsIcon(title, texts.text(HELP_ENTRY_KEY), maxWidth)
        PageTitleBar(
            title = title,
            trailing = {
                CouliIconButton(
                    icon = if (masked) CouliIcons.eyeOff else CouliIcons.eye,
                    label = texts.text(if (masked) OrderUi.MASK_SHOW_KEY else OrderUi.MASK_HIDE_KEY),
                    onClick = onMask,
                    tint = CouliColors.textSecondary,
                    modifier = Modifier.testTag(OrderTags.MASK),
                )
                when (entry) {
                    TitleEntry.HELP -> {
                        HelpEntry(texts.text(HELP_ENTRY_KEY), iconOnly, onEntry)
                    }

                    TitleEntry.SHARE_HELP -> {
                        CouliIconButton(
                            icon = CouliIcons.info,
                            label = texts.text(SHARE_HELP_TITLE_KEY),
                            onClick = onEntry,
                            tint = CouliColors.textSecondary,
                            modifier = Modifier.couliFocusTarget(shareHelpFocus).testTag(OrderTags.SHARE_HELP),
                        )
                    }

                    null -> {
                        Unit
                    }
                }
            },
        )
    }
}

/** 「订单帮助」：放得下写字，放不下（窄屏大字号）只留图标，读屏名称不变。 */
@Composable
private fun HelpEntry(
    label: String,
    iconOnly: Boolean,
    onClick: () -> Unit,
) {
    if (iconOnly) {
        CouliIconButton(
            icon = CouliIcons.help,
            label = label,
            onClick = onClick,
            tint = CouliColors.brandEmphasis,
            modifier = Modifier.testTag(OrderTags.FIND_ENTRY),
        )
    } else {
        CouliButton(
            text = label,
            onClick = onClick,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            modifier = Modifier.testTag(OrderTags.FIND_ENTRY),
        )
    }
}

/** 标题、眼睛、「订单帮助」四个字一行放不下（标题栏的高按标题一行算，标题不能折行）。 */
@Composable
private fun helpNeedsIcon(
    title: String,
    label: String,
    width: Dp,
): Boolean {
    val measurer = rememberTextMeasurer()
    return with(LocalDensity.current) {
        val words =
            measurer.measure(title, CouliTextStyles.titleSemibold).size.width +
                measurer.measure(label, CouliTextStyles.footnoteSemibold).size.width
        words + (CouliSizes.touchTarget + CouliSpacing.space4 * TITLE_ROW_INSETS).roundToPx() > width.roundToPx()
    }
}

/**
 * 置顶帮助行（OrdersClaimPinned，G-O04）：`brand.subtle` 浅底圆角整行，帮助图标 20 +「订单帮助」17/600 强调色 + 尾部 ›；整行一个目标
 * （Role.Button，≥48），去向与右上入口相同（Help，不带参数）。画在列表最前面那一项里，随列表滚动，筛选、搜索没有结果时在空态上方。
 */
@Composable
internal fun PinnedHelpRow(
    texts: OrderTexts,
    onHelp: () -> Unit,
) {
    val shape = RoundedCornerShape(CouliRadius.card)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = CouliSizes.touchTarget)
                .clip(shape)
                .background(CouliColors.brandSubtle)
                .clickable(role = Role.Button, onClick = onHelp)
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3)
                .testTag(OrderTags.FIND_PINNED),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Icon(
            CouliIcons.help,
            contentDescription = null,
            tint = CouliColors.brandEmphasis,
            modifier = Modifier.size(CouliSizes.iconMedium),
        )
        Text(
            text = texts.text("order_list.find_entry"),
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.brandEmphasis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            CouliIcons.chevron,
            contentDescription = null,
            tint = CouliColors.brandEmphasis,
            modifier = Modifier.size(CouliSizes.iconMedium),
        )
    }
}

/**
 * 「网络不可用，以下为 {time} 的数据」（role=status，礼貌播报；{time} 按 BR-TEXT-11）：警告浅底圆角 12、内边距 12，断网图标 20 + 14 字（警告文字色）；
 * [retry] 给了就在右侧带【重试】，42901 禁用期内置灰。列表与详情共用。
 */
@Composable
internal fun StaleBanner(
    texts: OrderTexts,
    fetchedAt: Long,
    now: Long,
    tag: String = OrderTags.STALE,
    outer: PaddingValues = PaddingValues(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space1),
    retry: StateAction? = null,
    /** 【重试】的测试标记；没给不加。 */
    retryTag: String? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(outer)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(tag)
                .background(CouliColors.statusWarningBackground, RoundedCornerShape(CouliRadius.button))
                .padding(start = CouliSpacing.space3, end = if (retry == null) CouliSpacing.space3 else CouliSpacing.space0),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            CouliIcons.wifiOff,
            contentDescription = null,
            tint = CouliColors.statusWarningText,
            modifier = Modifier.size(CouliSizes.iconMedium),
        )
        Text(
            text = texts.format(OrderErrorAction.STALE_KEY, mapOf("time" to CouliFormat.timeListPast(fetchedAt, now))),
            style = CouliTypography.footnote,
            color = CouliColors.statusWarningText,
            modifier = Modifier.weight(1f).padding(vertical = CouliSpacing.space3),
        )
        if (retry != null) {
            CouliButton(
                text = retry.label,
                onClick = retry.onClick,
                variant = CouliButtonVariant.TEXT,
                enabled = retry.enabled,
                modifier = if (retryTag == null) Modifier else Modifier.testTag(retryTag),
            )
        }
    }
}

/** 子 Tab「自购订单 / 分享订单」。 */
@Composable
internal fun ScopeTabs(
    texts: OrderTexts,
    scope: String,
    onSelect: (String) -> Unit,
) {
    TopTabs(
        items = SCOPES.map { TopTabItem(texts.text("order_list.tab.$it")) },
        selectedIndex = SCOPES.indexOf(scope).coerceAtLeast(0),
        onSelect = { onSelect(SCOPES[it]) },
        modifier = Modifier.testTag(OrderTags.TABS),
    )
}

/** 搜索框（G11）：最多 40 个 Unicode 字符（[OrderQuery.limit] 截）；键盘「搜索」或点叉号才发请求，不边输边搜；42901 禁用期内不可用。 */
@Composable
internal fun OrderSearchField(
    texts: OrderTexts,
    input: String,
    scope: String,
    enabled: Boolean,
    onInput: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
) {
    val focus = LocalFocusManager.current
    // 清空要立即重查（组件自带的叉号只改文字），所以自己放
    val clear: @Composable () -> Unit = {
        CouliIconButton(
            icon = CouliIcons.close,
            label = texts.text("order_list.search.clear_input"),
            onClick = onClear,
            tint = CouliColors.textSecondary,
            iconSize = CouliSizes.iconMedium,
            enabled = enabled,
            modifier = Modifier.testTag(OrderTags.SEARCH_CLEAR),
        )
    }
    CouliTextField(
        value = input,
        onValueChange = onInput,
        placeholder =
            texts.text(if (scope == OrderQuery.SHARE) "order_list.search.placeholder_share" else "order_list.search.placeholder"),
        enabled = enabled,
        accessibilityLabel = texts.text("order_list.search.label"),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions =
            KeyboardActions(
                onSearch = {
                    onSubmit()
                    focus.clearFocus()
                },
            ),
        leading = {
            Icon(
                CouliIcons.search,
                contentDescription = null,
                tint = CouliColors.textSecondary,
                modifier = Modifier.padding(end = CouliSpacing.space2).size(CouliSizes.iconMedium),
            )
        },
        trailing = clear.takeIf { input.isNotEmpty() },
        modifier = Modifier.testTag(OrderTags.SEARCH),
    )
}

/** 头部会打开半屏的四个按钮各自的焦点（半屏关闭后回到原按钮）。 */
internal class HeaderFocus {
    val status = FocusRequester()
    val platform = FocusRequester()
    val month = FocusRequester()
    val shareHelp = FocusRequester()
}

/** 状态、平台、月份一行：选中后直接写选中的值并高亮；放不下时换行，不横滑裁掉。 */
@Composable
internal fun FilterRow(
    texts: OrderTexts,
    state: OrderListSnapshot,
    sheet: OrderSheet?,
    focus: HeaderFocus,
    onSheet: (OrderSheet) -> Unit,
) {
    val labels = filterLabels(texts, state)
    FlowRow(
        modifier = Modifier.fillMaxWidth().testTag(OrderTags.FILTERS),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        FilterButton(
            labels.status,
            texts.text("order_list.filter.status"),
            sheet == OrderSheet.STATUS,
            !state.blocked,
            focus.status,
            OrderTags.FILTER_STATUS,
        ) {
            onSheet(OrderSheet.STATUS)
        }
        FilterButton(
            labels.platform,
            texts.text("order_list.filter.platform"),
            sheet == OrderSheet.PLATFORM,
            !state.blocked,
            focus.platform,
            OrderTags.FILTER_PLATFORM,
        ) {
            onSheet(OrderSheet.PLATFORM)
        }
        FilterButton(
            labels.month,
            texts.text("order_list.filter.month"),
            sheet == OrderSheet.MONTH,
            !state.blocked,
            focus.month,
            OrderTags.FILTER_MONTH,
        ) {
            onSheet(OrderSheet.MONTH)
        }
    }
}

/** 各筛选项选中的值（没选为 null）；筛选按钮与「当前筛选：…」用同一份。 */
internal class FilterLabels(
    val status: String?,
    val platform: String?,
    val month: String?,
) {
    /** 按页面上的顺序。 */
    val active: List<String> get() = listOfNotNull(status, platform, month)
}

internal fun filterLabels(
    texts: OrderTexts,
    state: OrderListSnapshot,
): FilterLabels =
    FilterLabels(
        status =
            state.conditions.group
                .takeIf { it != OrderQuery.ALL }
                ?.let { texts.text("order_status_group.$it") },
        platform = state.conditions.platform?.let { texts.text("platform.$it") },
        month = state.conditions.month?.let { monthText(texts, it) },
    )

@Suppress("LongParameterList") // 选中的值、没选时的字、展开、可用、焦点、标记逐项给
@Composable
private fun FilterButton(
    value: String?,
    idle: String,
    expanded: Boolean,
    enabled: Boolean,
    focus: FocusRequester,
    tag: String,
    onClick: () -> Unit,
) {
    CouliFilterChip(
        label = value ?: idle,
        selected = value != null,
        onClick = onClick,
        enabled = enabled,
        kind = FilterChipKind.DROPDOWN,
        modifier =
            Modifier
                .couliFocusTarget(focus)
                .semantics {
                    role = Role.DropdownList
                    if (expanded) collapse { true } else expand { true }
                }.testTag(tag),
    )
}

/** 「2026 年 10 月」。 */
internal fun monthText(
    texts: OrderTexts,
    month: String,
): String =
    texts.format(
        "order_list.filter.month_item",
        mapOf(
            "year" to month.take(YEAR_LENGTH),
            "month" to month.takeLast(2).trimStart('0'),
        ),
    )

/**
 * 只按 [visible] 高参与父布局的测量（不足时按内容实高），子项照常按自身大小（如 48 的图标按钮）测量、居中摆放，多出的部分上下溢出——命中区、
 * 水波纹与语义不变，视觉行不被 48 撑高（§9 风险 1）。
 */
internal fun Modifier.visualHeight(visible: Dp): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val height = minOf(placeable.height, visible.roundToPx()).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(placeable.width, height) { placeable.place(0, (height - placeable.height) / 2) }
    }

private const val YEAR_LENGTH = 4
private const val HELP_ENTRY_KEY = "order_list.find_entry"
internal const val SHARE_HELP_TITLE_KEY = "order_list.share_help.title"
private val SCOPES = listOf(OrderQuery.SELF, OrderQuery.SHARE)

/** 标题行里按 16 计的留白份数：标题左侧、标题与图标之间、文字按钮左右内边距。 */
private const val TITLE_ROW_INSETS = 4
