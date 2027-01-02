package com.couli.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.ActionMenuItem
import com.couli.core.designsystem.CouliAnchoredMenu
import com.couli.core.designsystem.CouliBasicTextField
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
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.FilterChipKind
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.TopTabItem
import com.couli.core.designsystem.TopTabs
import com.couli.core.designsystem.couliFocusTarget
import com.couli.generated.Sort

@Composable
internal fun SearchBar(
    model: SearchViewModel,
    input: String,
    state: SearchSnapshot,
    texts: SearchTexts,
    editor: SearchEditor,
    cancelEdit: () -> Unit,
    autoFocus: Boolean,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = editor.focus
    val ime = remember(editor) { SearchIme() }
    val backOnly = state.phase == SearchPhase.UNAVAILABLE
    // 只在第一次打开（没有路由 q）时自动聚焦；从详情返回不再弹键盘
    LaunchedEffect(Unit) {
        // 等输入框挂上焦点节点（首帧之后）再聚焦
        withFrameNanos { }
        if (editor.active || (autoFocus && !model.autoFocused)) runCatching { focus.requestFocus() }
        model.autoFocused = true
    }
    val suggestions by model.suggestions.content.collectAsStateWithLifecycle()
    val placeholder = suggestions.placeholder ?: texts.text(SearchKeys.PLACEHOLDER)
    val submit = {
        if (model.onSubmit()) keyboard?.hide()
    }
    val shape = RoundedCornerShape(CouliRadius.button)
    // SearchTyping-v2 / Search-v2 头部：左 4、右 16、上下 4（命中 48 比画板 44 高 4，整行仍 56 高）；返回 → 4 → 搜索框 → 8 →【搜索】
    Row(
        modifier =
            Modifier.fillMaxWidth().padding(
                start = CouliSpacing.space1,
                end = CouliSpacing.space4,
                top = CouliSpacing.space1,
                bottom = CouliSpacing.space1,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val back = if (editor.active) cancelEdit else model.config.actions.onBack
        CouliIconButton(icon = CouliIcons.back, label = texts.text(SearchKeys.BACK), onClick = back)
        if (!backOnly) {
            Spacer(Modifier.size(CouliSpacing.space1))
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = CouliSizes.touchTarget)
                        .border(CouliSizes.hairline, CouliColors.borderControl, shape)
                        .background(CouliColors.backgroundSurface, shape)
                        .padding(start = CouliSpacing.space3),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            ) {
                Icon(
                    CouliIcons.search,
                    contentDescription = null,
                    tint = CouliColors.textSecondary,
                    modifier = Modifier.size(CouliSizes.iconMedium),
                )
                Box(modifier = Modifier.weight(1f).padding(vertical = CouliSpacing.space2)) {
                    if (input.isEmpty()) {
                        // 占位一行、末尾省略（窄屏 / 200% 不把头部撑高；读屏名仍是完整占位，见输入框 contentDescription）
                        Text(
                            text = placeholder,
                            style = CouliTypography.body,
                            color = CouliColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SearchImeInput(ime) {
                        CouliBasicTextField(
                            value = input,
                            onValueChange = model::onInput,
                            singleLine = true,
                            textStyle = CouliTypography.body.copy(color = CouliColors.textPrimary),
                            cursorBrush = SolidColor(CouliColors.textPrimary),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { if (ime.canEnter()) submit() }),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focus)
                                    .onFocusChanged { if (it.isFocused) editor.begin(state) else ime.blur() }
                                    .onPreviewKeyEvent(ime::onKey)
                                    .testTag(SearchTags.INPUT)
                                    .semantics { contentDescription = placeholder },
                        )
                    }
                }
                if (input.isNotEmpty()) {
                    val clear = model::onClear
                    CouliIconButton(
                        icon = CouliIcons.close,
                        label = texts.text(SearchKeys.CLEAR),
                        onClick = {
                            editor.begin(state)
                            ime.clear()
                            clear()
                            focus.requestFocus()
                            keyboard?.show()
                        },
                        tint = CouliColors.textSecondary,
                        iconSize = CouliSizes.iconSmall,
                        modifier = Modifier.testTag(SearchTags.CLEAR),
                    )
                }
            }
            Spacer(Modifier.size(CouliSpacing.space2))
            // 与输入框并列的文字操作，保留独立的 48dp 点击范围。
            CouliButton(
                text = texts.text(SearchKeys.SUBMIT),
                onClick = submit,
                size = CouliButtonSize.COMPACT,
                variant = CouliButtonVariant.TEXT,
                enabled = !state.blocked && !ime.composing,
                textStyle = CouliTextStyles.footnoteSemibold,
                modifier = Modifier.testTag(SearchTags.SUBMIT),
            )
        }
    }
}

/** 平台切换（android.md「分段」：M3 标签行）：放得下时平分整行；字号放大、窄屏放不下时横滑，选中项自动滚入视口。 */
@Composable
internal fun PlatformTabs(
    state: SearchSnapshot,
    texts: SearchTexts,
    onSelect: (String) -> Unit,
) {
    val items = state.tabs.map { TopTabItem(texts.text(ProductCardKeys.platform(it)), platformCode = it) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widest =
            with(density) {
                items.maxOf { measurer.measure(it.label, CouliTextStyles.bodySemibold, softWrap = false).size.width }.toDp()
            }
        val tab = widest + CouliSizes.iconMedium + CouliSpacing.space1 + CouliSpacing.space4 * 2
        // 字号或宽度变了重新排一次，让选中项回到视口里
        key(density.fontScale, maxWidth) {
            TopTabs(
                items = items,
                selectedIndex = state.tabs.indexOf(state.platform).coerceAtLeast(0),
                onSelect = { onSelect(state.tabs[it]) },
                scrollable = tab * items.size > maxWidth,
                enabled = !state.blocked,
                itemModifier = { Modifier.testTag(SearchTags.TAB_PREFIX + state.tabs[it]) },
            )
        }
    }
}

/**
 * 排序、只看有券、价格（app-search §2「排序 / 筛选」）：三项一行，放不下时后面的整项换到下一行，不截断、不横滑。
 * 价格按钮挂 [priceFocus]（价格半屏关闭后焦点回到这里）。
 */
@Composable
internal fun ConditionRow(
    state: SearchSnapshot,
    texts: SearchTexts,
    priceFocus: FocusRequester,
    onSort: (String) -> Unit,
    onCoupon: () -> Unit,
    onPrice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.padding(start = CouliSpacing.space4, end = CouliSpacing.space2, bottom = CouliSpacing.space1),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        SortMenu(state, texts, onSort)
        CouliFilterChip(
            label = texts.text(SearchKeys.COUPON),
            selected = state.hasCoupon,
            onClick = onCoupon,
            modifier = Modifier.conditionTarget(SearchTags.COUPON),
            enabled = !state.blocked,
        )
        CouliFilterChip(
            label = priceChipLabel(state, texts),
            selected = state.hasPrice,
            onClick = onPrice,
            modifier = Modifier.couliFocusTarget(priceFocus).conditionTarget(SearchTags.PRICE),
            enabled = !state.blocked,
            kind = FilterChipKind.DROPDOWN,
        )
    }
}

/** 排序菜单（契约 SortCode；名称照 BR-PRICE-18、BR-TEXT-14 表 C）：按钮上是当前排序名，菜单里当前项打勾，选了立即重新请求。 */
@Composable
private fun SortMenu(
    state: SearchSnapshot,
    texts: SearchTexts,
    onSort: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        CouliFilterChip(
            label = texts.text(SearchKeys.sort(state.sort)),
            selected = false,
            onClick = { open = true },
            // 按钮上写的就是当前排序，读屏按下拉菜单报，不报「未选中」
            modifier =
                Modifier.conditionTarget(SearchTags.SORT).semantics {
                    role = Role.DropdownList
                    selected = true
                },
            enabled = !state.blocked,
            kind = FilterChipKind.DROPDOWN,
        )
        CouliAnchoredMenu(
            expanded = open && !state.blocked,
            items = Sort.known.map { ActionMenuItem(texts.text(SearchKeys.sort(it.raw)), selected = it.raw == state.sort) },
            onSelect = {
                open = false
                onSort(Sort.known[it].raw)
            },
            onDismissRequest = { open = false },
            itemModifier = { Modifier.testTag(SearchTags.SORT_PREFIX + Sort.known[it].raw) },
        )
    }
}

/** 胶囊画 32 高，点按和读屏的范围都按 48。 */
private fun Modifier.conditionTarget(tag: String): Modifier = semantics(mergeDescendants = true) {}.testTag(tag)

internal val SearchSnapshot.hasPrice: Boolean get() = priceMinFen != null || priceMaxFen != null

/** 价格按钮上的字：没设价格写「价格」，设了写取值（不带「券后」）。 */
internal fun priceChipLabel(
    state: SearchSnapshot,
    texts: SearchTexts,
): String {
    val min = state.priceMinFen?.let(CouliFormat::money)
    val max = state.priceMaxFen?.let(CouliFormat::money)
    return when {
        min != null && max != null -> texts.format(SearchKeys.PRICE_RANGE, mapOf("min" to min, "max" to max))
        min != null -> texts.format(SearchKeys.PRICE_MIN_ONLY, mapOf("min" to min))
        max != null -> texts.format(SearchKeys.PRICE_MAX_ONLY, mapOf("max" to max))
        else -> texts.text(SearchKeys.PRICE)
    }
}

/** 「当前筛选：…」里的价格条件：同一个写法前面加「券后」。 */
internal fun currentPriceLabel(
    state: SearchSnapshot,
    texts: SearchTexts,
): String = texts.format(SearchKeys.PRICE_CURRENT, mapOf("price" to priceChipLabel(state, texts)))
