package com.couli.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliBasicTextField
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.couliCard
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

/** 有效平台平分卡片宽度。平台较多或字号放大时允许横滑，选中项自动滚入视口。 */
@Composable
internal fun PlatformTabs(
    state: SearchSnapshot,
    texts: SearchTexts,
    onSelect: (String) -> Unit,
) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space1)
            .couliCard()
            .padding(CouliSpacing.space1),
    ) {
        val minimum = maxWidth / state.tabs.size.coerceAtLeast(1)
        val viewport = with(density) { maxWidth.roundToPx() }
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll).selectableGroup()) {
            state.tabs.forEach { platform ->
                SearchPlatformTab(
                    platform = platform,
                    name = texts.text(ProductCardKeys.platform(platform)),
                    selected = platform == state.platform,
                    enabled = !state.blocked,
                    onClick = { onSelect(platform) },
                    modifier = Modifier.widthIn(min = minimum).testTag(SearchTags.TAB_PREFIX + platform),
                    revealKey = viewport,
                )
            }
        }
    }
}

/** 四个排序（契约 SortCode；名称照 BR-PRICE-18；Search-v2 14/21、左右 16、项间 20）：窄屏横滑，选中项随选中值 / 尺寸变化滚入视口。 */
@Composable
internal fun SortRow(
    state: SearchSnapshot,
    texts: SearchTexts,
    onSelect: (String) -> Unit,
) {
    var viewport by remember { mutableIntStateOf(0) }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .onSizeChanged { viewport = it.width }
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = CouliSpacing.space4)
                .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(SORT_GAP.dp),
    ) {
        Sort.known.forEach { sort ->
            SearchSortItem(
                label = texts.text(SearchKeys.sort(sort.raw)),
                selected = sort.raw == state.sort,
                enabled = !state.blocked,
                onClick = { onSelect(sort.raw) },
                modifier = Modifier.testTag(SearchTags.SORT_PREFIX + sort.raw),
                revealKey = viewport,
            )
        }
    }
}

/**
 * 筛选行（Search-v2：左右 16、下 8、间距 8；画板 / brief §4.5「筛选行横滑」）：【只看有券】与【价格区间】两个胶囊不换行，超宽（长价格区间、200%）时横滑；
 * 价格胶囊挂 [priceFocus]（价格半屏关闭后回到这里）。
 */
@Composable
internal fun FilterRow(
    state: SearchSnapshot,
    texts: SearchTexts,
    priceFocus: FocusRequester,
    onCoupon: () -> Unit,
    onPrice: () -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier =
            modifier
                .horizontalScroll(rememberScrollState())
                .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, bottom = CouliSpacing.space1),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchFilterCapsule(
            label = texts.text(SearchKeys.COUPON),
            selected = state.hasCoupon,
            enabled = !state.blocked,
            onClick = onCoupon,
            modifier = Modifier.testTag(SearchTags.COUPON),
        )
        SearchFilterCapsule(
            label = priceChipLabel(state, texts),
            selected = state.priceMinFen != null || state.priceMaxFen != null,
            enabled = !state.blocked,
            onClick = onPrice,
            modifier = Modifier.couliFocusTarget(priceFocus).testTag(SearchTags.PRICE),
            trailing = true,
        )
    }
}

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

private const val SORT_GAP = 20
