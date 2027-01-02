package com.couli.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTypography

/*
 * APP-06x-a（搜索与结果高保真第 1 批：SearchTyping-v2、Search-v2、SearchFilterPrice-v2、SearchDisclaimerNote-v2、SearchError、SearchDisabled）
 * 的纯视图件：只收显示值与 lambda，不碰 ViewModel / 执行器 / 配置；回调表达式与 SearchTags 都留在 SearchScreen 的调用处。
 * 命中区一律 48（F-ALL-02，画板 44），视觉尺寸按画板（胶囊 32、下划线 2），不被命中区撑大。
 */

/** 头部 / Tab 行下沿 1px `border.subtle`（Search-v2、SearchTyping-v2 头部整块下沿）。 */
@Composable
internal fun SearchDivider() {
    Box(Modifier.fillMaxWidth().height(CouliSizes.hairline).background(CouliColors.borderSubtle))
}

/**
 * 历史词胶囊（SearchTyping-v2）：视觉 32 高、左右 12、1px `border.subtle`、白底、14 主文字；外层命中 48。
 * 点一下等于提交这个词，读屏为按钮（不是复选，Q09 附）。
 */
@Composable
internal fun SearchHistoryCapsule(
    word: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .heightIn(min = CouliSizes.touchTarget)
                .widthIn(min = CouliSizes.touchTarget)
                .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CapsuleFace(background = CouliColors.backgroundSurface, outline = CouliColors.borderSubtle) {
            Text(text = word, style = CouliTypography.footnote, color = CouliColors.textPrimary)
        }
    }
}

/** 胶囊外观：恰好一层描边外框（视觉 32 高，随字号可长高）。 */
@Composable
private fun CapsuleFace(
    background: Color,
    outline: Color,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(CouliRadius.pill)
    Row(
        modifier =
            Modifier
                .heightIn(min = CAPSULE_HEIGHT.dp)
                .background(background, shape)
                .border(CouliSizes.hairline, outline, shape)
                .padding(horizontal = CouliSpacing.space3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        content()
    }
}

/**
 * 提示条（GUIDE §3 提示条：圆角 12、内边距 12、14 字、20 图标、左对齐顶对齐；缓存降级用警示色）。
 * polite 播报与标记由调用方挂在 [modifier] 上。
 */
@Composable
internal fun SearchNoticeFace(
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(CouliColors.statusWarningBackground, RoundedCornerShape(CouliRadius.button))
                .padding(CouliSpacing.space3),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            CouliIcons.info,
            contentDescription = null,
            tint = CouliColors.statusWarningText,
            modifier = Modifier.size(CouliSizes.iconMedium),
        )
        Text(text = text, style = CouliTypography.footnote, color = CouliColors.statusWarningText, modifier = Modifier.weight(1f))
    }
}

/**
 * 价格半屏的一个输入框：标签在框上方，没填写「不限」，只收数字和一个小数点。[spokenLabel] 是读屏名，比标签多一个单位。
 * [error] 不为空时标红，读屏把原因和这个框连起来；看得见的那一句由半屏画在两个框下面。
 */
@Composable
internal fun SearchPriceField(
    value: String,
    label: String,
    spokenLabel: String,
    placeholder: String,
    tag: String,
    error: String?,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        Text(text = label, style = CouliTypography.caption, color = CouliColors.textSecondary)
        CouliTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.priceFrameCenterLine(),
            placeholder = placeholder,
            error = error,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            accessibilityLabel = spokenLabel,
            showErrorText = false,
            inputModifier = Modifier.testTag(tag),
            filter = PriceInput::edit,
        )
    }
}

/**
 * 价格框外框的垂直中线：挂在 [SearchPriceField] 的输入框外框上，随标签与输入字号一起变化。
 * 同一行里两栏用 `alignBy(SearchPriceFrameCenter)`，横杠用自身中线对齐它，不按固定偏移推算。
 */
internal val SearchPriceFrameCenter = HorizontalAlignmentLine { old, _ -> old }

private fun Modifier.priceFrameCenterLine(): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height, mapOf(SearchPriceFrameCenter to placeable.height / 2)) { placeable.place(0, 0) }
    }

/** 价格两栏之间的「–」（画板 aria-hidden）：纯装饰，清除语义；按自身中线与两栏输入框外框中线 [SearchPriceFrameCenter] 对齐。 */
@Composable
internal fun RowScope.SearchPriceDash(text: String) {
    Text(
        text = text,
        style = CouliTypography.body,
        color = CouliColors.textSecondary,
        modifier = Modifier.alignBy { it.measuredHeight / 2 }.clearAndSetSemantics {},
    )
}

/** 口径说明半屏正文（SearchDisclaimerNote-v2）：每句 14 主文字，句间 8。 */
@Composable
internal fun SearchDisclaimerLines(lines: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        lines.forEach { line -> Text(text = line, style = CouliTypography.footnote, color = CouliColors.textPrimary) }
    }
}

private const val CAPSULE_HEIGHT = 32
