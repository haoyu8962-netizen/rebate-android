package com.couli.feature.login

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.coerceIn
import kotlinx.coroutines.flow.StateFlow

/**
 * 盖在验证码格上的透明输入框（登录页、绑手机页共用），格子由页面画。系统剪贴板粘贴和拖放先经过 [CodeDropIn]，不是完整的码就到不了页面；
 * 其余（输入法、自动填充）都按键入处理，把选区算进去，告诉页面这次放进来的是哪一段（[CodeEdit]）。放进去之后框里留的就是 [source]
 * 此刻的验证码，不等组合回写。页面自己清空验证码时框跟着变。
 *
 * [locked] 为真时改不动内容，但输入框还是启用的、键盘不收（登录页提交中）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun <S> CodeTextField(
    source: StateFlow<S>,
    code: (S) -> String,
    onEdit: (CodeEdit) -> Unit,
    keyboardOptions: KeyboardOptions,
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
    locked: (S) -> Boolean = { false },
) {
    // 不用 rememberTextFieldState：它会把验证码写进系统保存状态
    val field = remember(source) { TextFieldState(code(source.value)) }
    val currentCode by rememberUpdatedState(code)
    val currentOnEdit by rememberUpdatedState(onEdit)
    val currentLocked by rememberUpdatedState(locked)
    val rule =
        remember(source) {
            InputTransformation {
                val before = originalText.toString()
                val raw = asCharSequence().toString()
                if (raw == before) return@InputTransformation
                if (currentLocked(source.value)) {
                    revertAllChanges()
                    return@InputTransformation
                }
                currentOnEdit(CodeEdit(raw, inserted(before, raw)))
                keep(currentCode(source.value), before, raw)
            }
        }
    val dropIn =
        remember(source, field) {
            CodeDropIn(field) { digits ->
                if (currentLocked(source.value)) return@CodeDropIn
                currentOnEdit(CodeEdit(raw = digits, inserted = digits))
                field.setTextAndPlaceCursorAtEnd(currentCode(source.value))
            }
        }
    LaunchedEffect(source, field) {
        source.collect {
            val now = currentCode(source.value)
            if (field.text.toString() != now) field.setTextAndPlaceCursorAtEnd(now)
        }
    }
    BasicTextField( // couli-style-disable-line couli-style/design-system-required -- 组件库的输入框不给选区和内容来源，分不清键入与粘贴
        state = field,
        modifier = modifier.contentReceiver(dropIn),
        inputTransformation = rule,
        textStyle = TextStyle(color = Color.Transparent),
        keyboardOptions = keyboardOptions,
        lineLimits = TextFieldLineLimits.SingleLine,
        interactionSource = interactionSource,
        cursorBrush = SolidColor(Color.Transparent),
    )
}

/**
 * 系统剪贴板粘贴（长按菜单、读屏、Ctrl+V、输入法的粘贴键）和拖放的入口：取出的数字正好六位才交给 [onCode]，其余丢掉，框里的内容和光标不变。
 * 输入法送来的图片等（Source.Keyboard）不归这里管，原样交回。
 */
@OptIn(ExperimentalFoundationApi::class)
private class CodeDropIn(
    private val field: TextFieldState,
    private val onCode: (String) -> Unit,
) : ReceiveContentListener {
    private var beforeDrag: TextRange? = null

    override fun onDragEnter() {
        if (beforeDrag == null) beforeDrag = field.selection
    }

    override fun onDragEnd() = restoreCursor()

    override fun onReceive(transferableContent: TransferableContent): TransferableContent? {
        if (transferableContent.source == TransferableContent.Source.Keyboard) return transferableContent
        val clip = transferableContent.clipEntry.clipData
        val digits = CodeInput.digitsOf((0 until clip.itemCount).joinToString("\n") { clip.getItemAt(it).text ?: "" })
        if (digits.length == CodeInput.LENGTH) {
            beforeDrag = null
            onCode(digits)
        } else {
            restoreCursor()
        }
        return null
    }

    /** 拖动经过时系统把光标移到手指下面；没有放进来就放回原处。 */
    private fun restoreCursor() {
        beforeDrag?.let { field.edit { selection = it.coerceIn(0, length) } }
        beforeDrag = null
    }
}

/**
 * 框里改成页面留下的 [kept]。只是去掉了空格等：光标留在原来那几位数字后面，接着键入的不会跑到末尾；整串换掉的：光标放末尾；
 * 没有采用的：内容和光标都不变。
 */
@OptIn(ExperimentalFoundationApi::class)
private fun TextFieldBuffer.keep(
    kept: String,
    before: String,
    raw: String,
) {
    if (kept == raw) return
    val digitsBeforeCursor = CodeInput.digitsOf(raw.take(selection.end)).length
    if (kept == before) revertAllChanges() else replace(0, length, kept)
    when {
        kept == CodeInput.digitsOf(raw) -> selection = TextRange(digitsBeforeCursor)
        kept != before -> placeCursorAtEnd()
    }
}

/** 这次放进来的一段：自动填充、组字整段改写是整串换掉；键入是换掉原来选中的部分；对不上（退格等）按前后内容比。 */
@OptIn(ExperimentalFoundationApi::class)
private fun TextFieldBuffer.inserted(
    before: String,
    raw: String,
): String {
    val replacesAll =
        changes.changeCount == 1 && changes.getOriginalRange(0) == TextRange(0, before.length) &&
            changes.getRange(0) == TextRange(0, raw.length)
    if (replacesAll) return raw
    val head = before.take(originalSelection.min)
    val tail = before.drop(originalSelection.max)
    val fits = raw.length >= head.length + tail.length && raw.startsWith(head) && raw.endsWith(tail)
    return if (fits) raw.substring(head.length, raw.length - tail.length) else CodeEdit.between(before, raw).inserted
}
