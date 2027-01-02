package com.couli.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/** 提示条的语气。 */
enum class NoticeTone {
    INFO,
    WARNING,
    ERROR,
    SUCCESS,
}

/**
 * 提示条（组件清单 §3.6 `NoticeBar`；现 `InfoStrip` 的通用版）：图标 + 文字（14），按语气取 status.* 底与字色，
 * 右侧可带文字按钮（如「去绑定」「重新登录」）。状态不只靠颜色（带图标）。
 */
@Composable
fun NoticeBar(
    text: String,
    modifier: Modifier = Modifier,
    tone: NoticeTone = NoticeTone.INFO,
    action: StateAction? = null,
) {
    val (background, content, icon) =
        when (tone) {
            NoticeTone.INFO -> Triple(CouliColors.backgroundMuted, CouliColors.textPrimary, CouliIcons.info)
            NoticeTone.WARNING -> Triple(CouliColors.statusWarningBackground, CouliColors.statusWarningText, CouliIcons.alert)
            NoticeTone.ERROR -> Triple(CouliColors.statusErrorBackground, CouliColors.statusErrorText, CouliIcons.alert)
            NoticeTone.SUCCESS -> Triple(CouliColors.statusSuccessBackground, CouliColors.statusSuccessText, CouliIcons.check)
        }
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(CouliRadius.button))
                .background(background)
                .padding(start = CouliSpacing.space3, end = if (action == null) CouliSpacing.space3 else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(CouliComponentTokens.iconMedium))
        Text(
            text = text,
            style = CouliTypography.footnote,
            color = if (tone == NoticeTone.INFO) CouliColors.textPrimary else content,
            modifier = Modifier.weight(1f).padding(vertical = CouliSpacing.space3),
        )
        if (action != null) {
            CouliButton(text = action.label, onClick = action.onClick, variant = CouliButtonVariant.TEXT, enabled = action.enabled)
        }
    }
}

/** 加载指示的尺寸：小（按钮内、行内）、中（区域居中）。 */
enum class LoadingSize {
    SMALL,
    MEDIUM,
}

/** 加载指示（组件清单 §3.6 `Loading`）：M3 `CircularProgressIndicator`，brand.primary，轨道 brand.subtle；[description] 是读屏「加载中」。 */
@Composable
fun CouliLoading(
    description: String,
    modifier: Modifier = Modifier,
    size: LoadingSize = LoadingSize.MEDIUM,
) {
    CircularProgressIndicator(
        modifier =
            modifier
                .size(if (size == LoadingSize.SMALL) CouliSizes.iconSmall else CouliSpacing.space8)
                .semantics { contentDescription = description },
        color = CouliColors.brandPrimary,
        trackColor = CouliColors.brandSubtle,
        strokeWidth = if (size == LoadingSize.SMALL) CouliSizes.hairline * 2 else CouliSizes.hairline * 3,
    )
}

/** 下拉刷新的指示器（组件清单 §3.6 `PullToRefresh`）：M3 `PullToRefreshDefaults.Indicator`，白底圆 + brand.primary。配 M3 `PullToRefreshBox` 用。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CouliPullToRefreshIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    modifier: Modifier = Modifier,
) {
    PullToRefreshDefaults.Indicator(
        state = state,
        isRefreshing = isRefreshing,
        modifier = modifier,
        containerColor = CouliColors.backgroundSurface,
        color = CouliColors.brandPrimary,
    )
}

/**
 * 系统确认框（组件清单 §3.6 `AlertDialog`，DS-02 新增）：只有标题 + 一两句 + 最多两个按钮的确认（清除缓存、退出登录）。
 * 容器是 M3 `BasicAlertDialog`（系统窗口，返回与点外部关闭），内容 [CouliAlertDialogContent] 按 M3 确认框排版、令牌配色：
 * 按钮为 M3 `TextButton`（brand.emphasis；[destructive] 时确认用 status.error.text）。正文有可点内容（如协议链接）时用 [body] 代替 [message]；
 * 次按钮另有动作时给 [onDismiss]，默认与返回、点外部一样；[confirmTag]、[dismissTag] 是两个按钮的测试标记。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CouliAlertDialog(
    title: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
    dismissText: String? = null,
    destructive: Boolean = false,
    onDismiss: () -> Unit = onDismissRequest,
    confirmTag: String? = null,
    dismissTag: String? = null,
    body: (@Composable () -> Unit)? = null,
    /**
     * 不用系统默认宽度，四周各留 24。有 [body] 时必须这样：默认宽度的窗口每次布局会用两种宽度试排，正文里有句中链接时链接的位置跟着变、又触发
     * 布局，停不下来。
     */
    ownWidth: Boolean = body != null,
) {
    val fontScale = callerFontScale()
    val frame = if (!ownWidth) Modifier else Modifier.safeDrawingPadding().padding(CouliSpacing.space6)
    BasicAlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = frame.then(modifier),
        properties = DialogProperties(usePlatformDefaultWidth = !ownWidth),
    ) {
        WindowFontScale(fontScale) {
            CouliAlertDialogContent(
                title = title,
                confirmText = confirmText,
                onConfirm = onConfirm,
                message = message,
                dismissText = dismissText,
                onDismiss = onDismiss,
                destructive = destructive,
                confirmTag = confirmTag,
                dismissTag = dismissTag,
                body = body,
            )
        }
    }
}

/** 系统确认框的内容（单独暴露给目录页与快照直接排版）。按钮放不下时换行；整体超过窗口高度时正文滚动，按钮一直看得到（200% 字号）。 */
@Composable
fun CouliAlertDialogContent(
    title: String,
    confirmText: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
    dismissText: String? = null,
    onDismiss: () -> Unit = {},
    destructive: Boolean = false,
    confirmTag: String? = null,
    dismissTag: String? = null,
    body: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier = modifier.widthIn(max = ALERT_MAX_WIDTH).semantics { paneTitle = title },
        shape = RoundedCornerShape(CouliRadius.panel),
        color = CouliColors.backgroundSurface,
        contentColor = CouliColors.textPrimary,
    ) {
        AlertLayout(
            header = {
                Text(
                    text = title,
                    style = CouliTextStyles.titleSemibold,
                    color = CouliColors.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            },
            body = body ?: message?.let { { Text(text = it, style = CouliTypography.footnote, color = CouliColors.textSecondary) } },
            footer = {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2, Alignment.End),
                ) {
                    if (dismissText != null) AlertButton(dismissText, CouliColors.brandEmphasis, dismissTag, onDismiss)
                    AlertButton(
                        confirmText,
                        if (destructive) CouliColors.statusErrorText else CouliColors.brandEmphasis,
                        confirmTag,
                        onConfirm,
                    )
                }
            },
        )
    }
}

/**
 * 标题、正文、按钮从上到下排，间距 16：高度不够时正文让出高度并滚动。系统确认框的窗口按内容定大小、一次布局会用几种宽度试排，所以这里不能像
 * [ScrollBodyLayout] 那样按约束重新组合（会反复触发布局）。
 */
@Composable
private fun AlertLayout(
    header: @Composable () -> Unit,
    body: (@Composable () -> Unit)?,
    footer: @Composable () -> Unit,
) {
    val scroll = rememberScrollState()
    Layout(
        contents = listOf(header, { if (body != null) Box(Modifier.verticalScroll(scroll)) { body() } }, footer),
        modifier = Modifier.padding(CouliSpacing.space6),
    ) { (headers, bodies, footers), constraints ->
        val gap = CouliSpacing.space4.roundToPx()
        val loose = Constraints(maxWidth = constraints.maxWidth)
        val top = headers.single().measure(loose)
        val bottom = footers.single().measure(loose)
        val middle =
            bodies.singleOrNull()?.let { text ->
                val room = constraints.maxHeight - top.height - bottom.height - gap * 2
                val height = if (constraints.hasBoundedHeight) room.coerceAtLeast(0) else text.maxIntrinsicHeight(constraints.maxWidth)
                text.measure(loose.copy(maxHeight = height))
            }
        val parts = listOfNotNull(top, middle, bottom)
        val width = parts.maxOf { it.width }.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = parts.sumOf { it.height } + gap * (parts.size - 1)
        layout(width, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            parts.forEach { part ->
                part.place(0, y)
                y += part.height + gap
            }
        }
    }
}

@Composable
private fun AlertButton(
    text: String,
    color: Color,
    tag: String?,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick, modifier = if (tag == null) Modifier else Modifier.testTag(tag)) {
        Text(text = text, style = CouliTextStyles.footnoteSemibold, color = color)
    }
}

/** 操作菜单的一项。 */
@Immutable
data class ActionMenuItem(
    val label: String,
    val destructive: Boolean = false,
    /** 几选一的菜单（排序等）给当前项 true、其余 false：当前项打勾，读屏报单选与选中；普通操作菜单不给。 */
    val selected: Boolean? = null,
)

/**
 * 操作菜单（组件清单 §3.6 `ActionMenu`，DS-02 新增）：几项里选一个去处、没有说明文字。底部款 = M3 `ModalBottomSheet` + 列表项
 * （[ActionMenuSheetContent]）；锚点款见 [CouliAnchoredMenu]（M3 `DropdownMenu`）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CouliActionMenu(
    items: List<ActionMenuItem>,
    onSelect: (Int) -> Unit,
    onDismissRequest: () -> Unit,
    title: String? = null,
) {
    val fontScale = callerFontScale()
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = CouliRadius.panel, topEnd = CouliRadius.panel),
        containerColor = CouliColors.backgroundSurface,
        scrimColor = CouliColors.overlayScrim,
        dragHandle = { SheetHandle() },
    ) {
        WindowFontScale(fontScale) { ActionMenuSheetContent(items = items, onSelect = onSelect, title = title) }
    }
}

/** 底部操作菜单的内容：可选标题 + 每项一行（48 高、系统水波纹）。 */
@Composable
fun ActionMenuSheetContent(
    items: List<ActionMenuItem>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    Column(modifier = modifier.fillMaxWidth().padding(bottom = CouliSpacing.space4)) {
        if (title != null) {
            Text(
                text = title,
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
                modifier = Modifier.padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
            )
        }
        items.forEachIndexed { index, item -> ActionMenuRow(item) { onSelect(index) } }
    }
}

/**
 * 锚在控件旁的操作菜单：M3 `DropdownMenu`（系统弹出窗）。内容与 [AnchoredMenuContent] 相同。
 */
@Composable
fun CouliAnchoredMenu(
    expanded: Boolean,
    items: List<ActionMenuItem>,
    onSelect: (Int) -> Unit,
    onDismissRequest: () -> Unit,
    /** 挂到第几项上（测试标记等）。 */
    itemModifier: (Int) -> Modifier = { Modifier },
) {
    val fontScale = callerFontScale()
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        containerColor = CouliColors.backgroundSurface,
        shape = RoundedCornerShape(CouliRadius.button),
    ) {
        WindowFontScale(fontScale) {
            items.forEachIndexed { index, item -> ActionMenuRow(item, itemModifier(index)) { onSelect(index) } }
        }
    }
}

/** 锚点菜单的内容（目录页与快照直接排版用；真实弹出见 [CouliAnchoredMenu]）。 */
@Composable
fun AnchoredMenuContent(
    items: List<ActionMenuItem>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.widthIn(min = MENU_MIN_WIDTH),
        shape = RoundedCornerShape(CouliRadius.button),
        color = CouliColors.backgroundSurface,
        shadowElevation = CouliSpacing.space2,
    ) {
        Column(modifier = Modifier.padding(vertical = CouliSpacing.space2)) {
            items.forEachIndexed { index, item -> ActionMenuRow(item) { onSelect(index) } }
        }
    }
}

@Composable
private fun ActionMenuRow(
    item: ActionMenuItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val choice = item.selected
    DropdownMenuItem(
        text = { Text(text = item.label, style = CouliTypography.body) },
        onClick = onClick,
        trailingIcon =
            if (choice == true) {
                { Icon(CouliIcons.check, contentDescription = null, modifier = Modifier.size(CouliSizes.iconMedium)) }
            } else {
                null
            },
        colors =
            MenuDefaults.itemColors(
                textColor =
                    when {
                        item.destructive -> CouliColors.statusErrorText
                        choice == false -> CouliColors.textPrimary
                        else -> CouliColors.brandEmphasis
                    },
                trailingIconColor = CouliColors.brandEmphasis,
            ),
        modifier =
            modifier.fillMaxWidth().then(
                if (choice == null) {
                    Modifier
                } else {
                    Modifier.semantics {
                        role = Role.RadioButton
                        selected = choice
                    }
                },
            ),
    )
}

/** 半屏外观的静态框（目录页展示半屏的「中 / 全高 / 键盘弹起」用）：上两角 24 圆角 surface 底 + 把手。 */
@Composable
fun SheetFrame(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = CouliRadius.panel, topEnd = CouliRadius.panel))
                .background(CouliColors.backgroundSurface),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SheetHandle()
        Box(modifier = Modifier.fillMaxWidth()) { content() }
    }
}

private val ALERT_MAX_WIDTH = 560.dp
private val MENU_MIN_WIDTH = 112.dp

/**
 * 系统窗口（Dialog / ModalBottomSheet / DropdownMenu 的 Popup）在自己的组合里按窗口重设 [LocalDensity]，调用处局部改过的字号
 * （组件目录页的 200% 预览等）带不进去。打开窗口前用 [callerFontScale] 记下调用处字号，窗口内容外包 [WindowFontScale]：
 * 像素密度仍取窗口自己的，只把字号倍数换成调用处的。平时两者相同，等于不变。
 */
@Composable
internal fun callerFontScale(): Float = LocalDensity.current.fontScale

@Composable
internal fun WindowFontScale(
    fontScale: Float,
    content: @Composable () -> Unit,
) {
    val window = LocalDensity.current
    if (window.fontScale == fontScale) {
        content()
    } else {
        CompositionLocalProvider(LocalDensity provides Density(window.density, fontScale), content = content)
    }
}
