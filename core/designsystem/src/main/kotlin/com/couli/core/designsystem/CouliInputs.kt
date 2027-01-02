package com.couli.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 输入框外框的状态色（组件清单 §3.2）：默认 1 border.control；输入中 2 border.active（T2，取代绿色）；错误 1.5 status.error.text；
 * 禁用 / 只读 background.muted 底。
 */
@Composable
private fun fieldBorder(
    focused: Boolean,
    error: Boolean,
    enabled: Boolean,
    readOnly: Boolean,
): BorderStroke =
    when {
        error -> BorderStroke(ERROR_BORDER, CouliColors.statusErrorText)
        !enabled || readOnly -> BorderStroke(CouliSizes.hairline, CouliColors.borderSubtle)
        focused -> BorderStroke(ACTIVE_BORDER, CouliColors.borderActive)
        else -> BorderStroke(CouliSizes.hairline, CouliColors.borderControl)
    }

/**
 * 文本输入框（组件清单 §3.2 `CouliTextField` / `CouliTextArea`）：`BasicTextField` + 组件库外框（最小高 52 = T6，圆角 12）。
 * [placeholder] 是占位；[error] 不为空时红框 + 图标 + 文字（读屏报错误）；[clearLabel] 给了且有内容时右侧带清除（命中区 48）；
 * [maxLength] 给了时下方右侧显示字数。多行用 [singleLine] = false（申诉说明等）。[interactionSource] 供目录页展示输入中态。
 * [showErrorText] 为 false 时 [error] 仍写进错误语义并画红框，但不画下方错误提示行（调用方自己画错误句，如昵称页的可聚焦错误行，APP-12w-a）；
 * [filter] 是输入当场的过滤（框里原来的文字, 改成的文字）→ 该显示的文字：不合格的字不上屏，也可以整段不接受、保持原样。
 * [clearButtonModifier] 挂到右侧清除按钮上（如测试标记），[inputModifier] 挂到真正的输入框上（焦点请求、测试标记）。默认值下外观与行为不变。
 */
@Composable
fun CouliTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    error: String? = null,
    clearLabel: String? = null,
    maxLength: Int? = null,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    accessibilityLabel: String? = null,
    leading: (@Composable () -> Unit)? = null,
    fieldContentType: ContentType? = null,
    interactionSource: MutableInteractionSource? = null,
    showErrorText: Boolean = true,
    clearButtonModifier: Modifier = Modifier,
    multilineMinLines: Int = TEXT_AREA_MIN_LINES,
    mutedSurface: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    inputModifier: Modifier = Modifier,
    filter: (previous: String, next: String) -> String = { _, next -> next },
) {
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val border = fieldBorder(focused, error != null, enabled, readOnly)
    val editable = enabled && !readOnly
    val textColor = if (enabled) CouliColors.textPrimary else CouliColors.textSecondary
    val editing =
        rememberTextEditing(value, onValueChange, filter = { previous, next ->
            filter(previous, next).take(maxLength ?: Int.MAX_VALUE)
        })
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        BasicTextField(
            value = editing.text,
            onValueChange = editing.onEdit,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(inputModifier)
                    .semantics {
                        if (accessibilityLabel != null) contentDescription = accessibilityLabel
                        if (error != null) error(error)
                        if (fieldContentType != null) contentType = fieldContentType
                    },
            enabled = enabled,
            readOnly = readOnly,
            textStyle = CouliTypography.body.copy(color = textColor),
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            minLines = if (singleLine) 1 else multilineMinLines.coerceAtLeast(1),
            interactionSource = interaction,
            cursorBrush = SolidColor(CouliColors.brandPrimary),
            decorationBox = { inner ->
                FieldFrame(
                    inner = inner,
                    showPlaceholder = editing.text.isEmpty() && placeholder != null,
                    placeholder = placeholder.orEmpty(),
                    muted = !editable || mutedSurface,
                    trailing = trailing,
                    border = border,
                    singleLine = singleLine,
                    leading = leading,
                    clearButton =
                        clearLabel?.takeIf { editing.text.isNotEmpty() && editable }?.let { label ->
                            {
                                CouliIconButton(
                                    icon = CouliIcons.close,
                                    label = label,
                                    onClick = { editing.onEdit("") },
                                    modifier = clearButtonModifier,
                                    tint = CouliColors.textSecondary,
                                    iconSize = CouliSizes.iconMedium,
                                )
                            }
                        },
                )
            },
        )
        FieldFooter(error = error?.takeIf { showErrorText }, counter = maxLength?.let { "${editing.text.length}/$it" })
    }
}

/** 输入框外框：最小高 52、圆角 12、状态描边；禁用 / 只读铺 muted 底；可带前缀与清除（[clearButton] 由调用方组好，给了时右侧不留内边距）。 */
@Composable
private fun FieldFrame(
    inner: @Composable () -> Unit,
    showPlaceholder: Boolean,
    placeholder: String,
    muted: Boolean,
    border: BorderStroke,
    singleLine: Boolean,
    leading: (@Composable () -> Unit)?,
    clearButton: (@Composable () -> Unit)?,
    trailing: (@Composable () -> Unit)?,
) {
    val shape = RoundedCornerShape(CouliRadius.button)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = CouliComponentTokens.fieldMinHeight)
                .clip(shape)
                .background(if (muted) CouliColors.backgroundMuted else CouliColors.backgroundSurface)
                .border(border, shape)
                .padding(start = CouliSpacing.space4, end = if (clearButton != null || trailing != null) 0.dp else CouliSpacing.space4),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
    ) {
        leading?.invoke()
        Box(modifier = Modifier.weight(1f).padding(vertical = CouliSpacing.space3), contentAlignment = Alignment.CenterStart) {
            if (showPlaceholder) Text(text = placeholder, style = CouliTypography.body, color = CouliColors.textSecondary)
            inner()
        }
        clearButton?.invoke()
        if (trailing != null) Box(Modifier.align(Alignment.CenterVertically)) { trailing() }
    }
}

@Composable
private fun FieldFooter(
    error: String?,
    counter: String?,
) {
    if (error == null && counter == null) return
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        if (error != null) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    CouliIcons.alert,
                    contentDescription = null,
                    tint = CouliColors.statusErrorText,
                    modifier = Modifier.padding(top = CouliSpacing.space1 / 2).size(CouliComponentTokens.iconInline),
                )
                Text(text = error, style = CouliTypography.caption, color = CouliColors.statusErrorText)
            }
        } else {
            Box(Modifier.weight(1f))
        }
        if (counter != null) Text(text = counter, style = CouliTextStyles.captionAmount, color = CouliColors.textSecondary)
    }
}

/**
 * 手机号输入（组件清单 §3.2 `PhoneField`）：「+86」前缀 + 分隔线（border.subtle）+ 输入；电话键盘 + 自动填充语义（电话号码），
 * 不预过滤（BR-ID-05）；带清除。[prefix] 为 null 时不画区号和分隔线（登录页，app-login §2）；[accessibilityLabel] 是读屏名称；
 * [inputModifier]、[clearButtonModifier] 分别挂到输入框和清除按钮上。
 */
@Composable
fun PhoneField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    clearLabel: String,
    modifier: Modifier = Modifier,
    prefix: String? = PHONE_PREFIX,
    error: String? = null,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    accessibilityLabel: String? = null,
    imeAction: ImeAction = ImeAction.Next,
    clearButtonModifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
) {
    CouliTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        placeholder = placeholder,
        enabled = enabled,
        error = error,
        clearLabel = clearLabel,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = imeAction),
        accessibilityLabel = accessibilityLabel,
        fieldContentType = ContentType.PhoneNumber,
        interactionSource = interactionSource,
        clearButtonModifier = clearButtonModifier,
        inputModifier = inputModifier,
        leading = prefix?.let { { PhonePrefix(it) } },
    )
}

@Composable
private fun PhonePrefix(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = text, style = CouliTextStyles.bodyMedium, color = CouliColors.textPrimary)
        Box(
            Modifier
                .padding(horizontal = CouliSpacing.space3)
                .width(CouliSizes.hairline)
                .height(CouliSpacing.space5)
                .background(CouliColors.borderSubtle),
        )
    }
}

/**
 * 验证码输入（组件清单 §3.2 `CodeInput`）：一个整串 `BasicTextField`（数字键盘 + 短信验证码自动填充语义），格子在装饰里画：
 * 6 格（格高 56 = T7，间距 space.2，当前格 2 border.active）；[cells] 为 false 时是单框（后台动态码）。
 * [submitting]（输满自动提交中）时置灰不可输入；[error] 时格子红框。下方一行 [message]（「正在登录…」或错误说明）由调用方给文案。
 * [inputModifier] 加在实际输入框（格子款的 `BasicTextField`）上，给调用方挂焦点请求与测试标签（APP-09v-d 二次验证半屏）；默认不变。
 */
@Composable
fun CodeInput(
    value: String,
    onValueChange: (String) -> Unit,
    accessibilityLabel: String,
    modifier: Modifier = Modifier,
    length: Int = CODE_LENGTH,
    cells: Boolean = true,
    enabled: Boolean = true,
    submitting: Boolean = false,
    error: Boolean = false,
    message: String? = null,
    interactionSource: MutableInteractionSource? = null,
    inputModifier: Modifier = Modifier,
) {
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val active = enabled && !submitting
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        if (cells) {
            val editing = rememberTextEditing(value, onValueChange, filter = { _, next -> next.filter(Char::isDigit).take(length) })
            BasicTextField(
                value = editing.text,
                onValueChange = editing.onEdit,
                modifier =
                    Modifier.fillMaxWidth().then(inputModifier).semantics {
                        contentDescription = accessibilityLabel
                        contentType = ContentType.SmsOtpCode
                    },
                enabled = active,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                interactionSource = interaction,
                textStyle = CouliTypography.heading.copy(color = Color.Transparent),
                cursorBrush = SolidColor(Color.Transparent),
                decorationBox = { inner ->
                    Box {
                        // 真正的输入框藏在格子下面（光标与文字透明），格子只负责显示
                        Box(Modifier.matchParentSize()) { inner() }
                        CodeCellRow(value = editing.text, length = length, focused = focused && active, error = error, enabled = active)
                    }
                },
            )
        } else {
            CouliTextField(
                value = value,
                onValueChange = { next -> onValueChange(next.filter(Char::isDigit).take(length)) },
                enabled = active,
                accessibilityLabel = accessibilityLabel,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                fieldContentType = ContentType.SmsOtpCode,
                error = if (error) message else null,
                interactionSource = interaction,
            )
        }
        if (message != null && (cells || !error)) {
            Text(
                text = message,
                style = CouliTypography.footnote,
                color = if (error) CouliColors.statusErrorText else CouliColors.textSecondary,
            )
        }
    }
}

/**
 * 一排验证码格，只画不收输入。[CodeInput] 用它；页面自己在上面盖输入框时（登录页要分清键入与粘贴）也用它，样子就是同一份。
 * [cellMinHeight] 是格高下限，[cellModifier] 按序号挂到每一格（如测试标记）。
 */
@Composable
fun CodeCellRow(
    value: String,
    modifier: Modifier = Modifier,
    length: Int = CODE_LENGTH,
    focused: Boolean = false,
    error: Boolean = false,
    enabled: Boolean = true,
    cellMinHeight: Dp = CouliComponentTokens.codeCellHeight,
    cellModifier: (Int) -> Modifier = { Modifier },
) {
    val shape = RoundedCornerShape(CouliRadius.button)
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        repeat(length) { index ->
            val current = focused && index == value.length.coerceAtMost(length - 1)
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .then(cellModifier(index))
                        .heightIn(min = cellMinHeight)
                        .clip(shape)
                        .background(if (enabled) CouliColors.backgroundSurface else CouliColors.backgroundMuted)
                        .border(fieldBorder(current, error, enabled = true, readOnly = false), shape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = value.getOrNull(index)?.toString().orEmpty(),
                    style = CouliTypography.heading,
                    color = if (enabled) CouliColors.textPrimary else CouliColors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** 验证码下方一行：「收不到验证码？」+ 倒计时（[countdown] 不为空）或【重新获取】（是否可点只看发码冷却）。 */
@Composable
fun CodeResendRow(
    hint: String,
    resendText: String,
    onResend: () -> Unit,
    modifier: Modifier = Modifier,
    countdown: String? = null,
) {
    FlowRow(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Text(
            text = hint,
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        if (countdown != null && sendCodeAsButton()) {
            // 200% 下倒计时也用禁用的描边按钮（Role.Button + 不可用状态，≥48），字号沿用 captionAmount 令牌
            SendCodeButton(text = countdown, onClick = {}, textStyle = CouliTextStyles.captionAmount, enabled = false)
        } else if (countdown != null) {
            Text(
                text = countdown,
                style = CouliTextStyles.captionAmount,
                color = CouliColors.textSecondary,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        } else if (sendCodeAsButton()) {
            SendCodeButton(text = resendText, onClick = onResend, textStyle = CouliTextStyles.bodySemibold)
        } else {
            CouliButton(text = resendText, onClick = onResend, variant = CouliButtonVariant.TEXT)
        }
    }
}

/**
 * 发码入口（获取验证码 / N 秒后重新获取 / 重新获取）在 200% 字号下改成有描边的按钮外观（FU-AND-ADAPT-CHECK ①，D10-1223 第 4 条）：
 * 大字号下光文字链接看不出是按钮；默认字号仍是各页原来的右对齐链接色文字（调用方保留原分支）。
 */
@Composable
fun sendCodeAsButton(): Boolean = LocalDensity.current.fontScale >= CouliAlpha.LARGE_FONT_SCALE

/**
 * 200% 下的发码按钮：描边按钮（圆角 12、1px border.control 描边，可点 / 禁用都画描边，禁用只把文字换成次文字色），按钮语义、命中区 ≥48；
 * 文字样式由调用方给（沿用各页原令牌，不缩字），可点时文字 text.link。绑号、换号、短信登录、二次验证、[CodeResendRow] 共用这一个。
 */
@Composable
fun SendCodeButton(
    text: String,
    onClick: () -> Unit,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(CouliRadius.button)
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = CouliSizes.touchTarget, minHeight = CouliSizes.touchTarget)
                .couliFocusRing(focusRingVisible(interaction), CouliRadius.button)
                .clip(shape)
                .border(CouliSizes.hairline, CouliColors.borderControl, shape)
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        contentAlignment = Alignment.Center,
    ) {
        // 排版宽 = 内容宽（放不下时按可用宽折行），文字落在自身框内（与改前倒计时文字的 width(IntrinsicSize.Max) 一致）
        Text(
            text = text,
            style = textStyle,
            color = if (enabled) CouliColors.textLink else CouliColors.textSecondary,
            modifier = Modifier.width(IntrinsicSize.Max),
        )
    }
}

/**
 * 搜索框（组件清单 §3.2 `SearchField`）：输入款 = `BasicTextField` + 搜索键（ImeAction.Search）+ 清除；高 44 视觉、命中 48。
 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    clearLabel: String,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
) {
    CouliTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        placeholder = placeholder,
        clearLabel = clearLabel,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        interactionSource = interactionSource,
        leading = {
            Icon(
                CouliIcons.search,
                contentDescription = null,
                tint = CouliColors.textSecondary,
                modifier = Modifier.padding(end = CouliSpacing.space2).size(CouliSizes.iconMedium),
            )
        },
    )
}

/** 首页的搜索入口（假输入框，点了进搜索页）：整块是一个按钮，读屏「搜索，按钮」。 */
@Composable
fun SearchEntry(
    placeholder: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
) {
    val shape = RoundedCornerShape(CouliRadius.button)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = CouliSizes.touchTarget)
                .clip(shape)
                .background(CouliColors.backgroundSurface)
                .border(CouliSizes.hairline, CouliColors.borderControl, shape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(),
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Icon(
            CouliIcons.search,
            contentDescription = null,
            tint = CouliColors.textSecondary,
            modifier = Modifier.size(CouliSizes.iconMedium),
        )
        Text(
            text = placeholder,
            style = CouliTypography.body,
            color = CouliColors.textSecondary,
            maxLines = if (singleLine) 1 else Int.MAX_VALUE,
            overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip,
        )
    }
}

/**
 * 粘贴按钮（组件清单 §3.2 `PasteButton`）：Android 没有系统粘贴控件，用次按钮 + 剪贴板（调用方读 `ClipboardManager`，BR-ID-16）。
 */
@Composable
fun PasteButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    CouliButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        variant = CouliButtonVariant.SECONDARY,
        size = CouliButtonSize.COMPACT,
        enabled = enabled,
        leadingIcon = CouliIcons.copy,
    )
}

private val ACTIVE_BORDER: Dp = 2.dp
private val ERROR_BORDER: Dp = 1.5.dp
private const val TEXT_AREA_MIN_LINES = 4
private const val CODE_LENGTH = 6
private const val PHONE_PREFIX = "+86"

/**
 * 没有外框的输入框：参数同 `BasicTextField` 的字符串版，页面自己画外框时用它，不直接用 `BasicTextField`。
 *
 * 字符串版 `BasicTextField` 要求回调之后马上拿到新值；页面的值经 StateFlow 回写会晚一拍，快速输入时旧值被写回，光标和文字就错位。
 * 这里由输入框自己拿着正在编辑的内容，外部值只用来对账（规则见 [EditingText]）。[CouliTextField]、[CodeInput] 用的是同一套。
 */
@Composable
fun CouliBasicTextField(
    value: String,
    onValueChange: (String) -> Unit,
    cursorBrush: Brush,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    textStyle: TextStyle = TextStyle.Default,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
) {
    val editing = rememberTextEditing(value, onValueChange)
    BasicTextField(
        value = editing.text,
        onValueChange = editing.onEdit,
        modifier = modifier,
        enabled = enabled,
        textStyle = textStyle,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        interactionSource = interactionSource,
        cursorBrush = cursorBrush,
    )
}

/** 交给业务、还没见到回写的一次输入。[id] 递增，用来分清内容相同的两次输入。 */
internal data class SentText(
    val id: Long,
    val text: String,
)

/**
 * 输入框正在编辑的文字与外部值的对账（不可变，纯逻辑）。[text] 是屏幕上的文字，[seen] 是最近一次看到的外部值，[pending] 是已交给业务、
 * 还没见到回写的输入，按先后排列。[pending] 不空时最后一项就是屏幕上的文字，空时屏幕与外部值相同。
 */
internal data class EditingText(
    val text: String,
    val seen: String = text,
    val pending: List<SentText> = emptyList(),
    private val nextId: Long = 0,
) {
    /** 用户改了文字：立即生效。没有变化（组件自己过滤掉了）时不等回写。 */
    fun edited(next: String): EditingText =
        if (next == text) this else copy(text = next, pending = pending + SentText(nextId, next), nextId = nextId + 1)

    /**
     * 看到外部值：
     * - 与上次相同：没有新消息，保留正在编辑的文字；
     * - 等于某次还没回写的输入：是迟到的回声，只销账，不动屏幕；
     * - 其他值：业务主动改的（清空、恢复草稿、过滤后的结果），立即换上。
     */
    fun observed(value: String): EditingText {
        val echo = pending.indexOfFirst { it.text == value }
        return when {
            value == seen -> this
            echo >= 0 -> copy(seen = value, pending = pending.drop(echo + 1))
            else -> copy(seen = value).settled()
        }
    }

    /** 不再等回写，以外部值为准（业务拒绝了输入，或改写后与原值相同，都不会有新的回写）。 */
    fun settled(): EditingText = copy(text = seen, pending = emptyList())
}

/** 本次组合要显示的文字和回调；组件里的按钮（清除）也走 [onEdit]，当场生效。 */
internal class TextEditing(
    val text: String,
    val onEdit: (String) -> Unit,
)

private class TextEditingHolder(
    initial: String,
) {
    var state by mutableStateOf(EditingText(initial))

    /** 业务一直没有回写 [newest] 及之前的输入：等过宽限再以外部值为准；恰好在到期时又有新输入，留给它自己的计时。同时要求帧数和时长：设备卡顿时一帧就可能超过时长，而回写还在排队。 */
    suspend fun settleLater(newest: Long) {
        val start = withFrameNanos { it }
        var frames = 0
        do {
            val now = withFrameNanos { it }
            frames += 1
        } while (frames < GRACE_FRAMES || now - start < GRACE_NANOS)
        if (state.pending.lastOrNull()?.id == newest) state = state.settled()
    }
}

/**
 * 记住正在编辑的文字，并在每次组合时与外部的 [value] 对账。[filter] 是组件自己的过滤（只留数字、截断；参数是屏幕上原来的文字和
 * 改成的文字），当场生效。
 *
 * 配字符串版 `BasicTextField` 用，不用 `TextFieldValue` 版：后者把新内容与上次组合时的内容比较，相同就不回调，
 * 卡顿时「输错一个字马上退格」落在同一帧里，退格会丢。
 */
@Composable
internal fun rememberTextEditing(
    value: String,
    onValueChange: (String) -> Unit,
    filter: (previous: String, next: String) -> String = { _, next -> next },
): TextEditing {
    val holder = remember { TextEditingHolder(value) }
    val base = holder.state
    val current = base.observed(value)
    SideEffect { if (holder.state === base) holder.state = current }
    // 又有输入、或有回写销了账，都重新计时：刚输入的字不会跟着更早的那次一起退回
    val oldest = current.pending.firstOrNull()?.id
    val newest = current.pending.lastOrNull()?.id
    LaunchedEffect(holder, oldest, newest) { if (newest != null) holder.settleLater(newest) }
    // 回调只用这次组合拿到的 onValueChange（页面靠它区分输入来自哪一份渲染）；被过滤掉的输入也通知业务（撤掉旧错误等）
    return TextEditing(current.text) { next ->
        val text = filter(holder.state.text, next)
        holder.state = holder.state.edited(text)
        onValueChange(text)
    }
}

private const val GRACE_FRAMES = 3
private const val GRACE_NANOS = 250_000_000L
