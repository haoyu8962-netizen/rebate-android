package com.couli.core.designsystem

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.flow.first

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
        value = editing.content,
        onValueChange = editing.onEdit,
        modifier = modifier.then(editing.focusModifier),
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
 * 输入框正在编辑的内容与外部值的对账（不可变，纯逻辑）。[content] 是屏幕上的内容，[seen] 是最近一次看到的外部值，[pending] 是已交给业务、
 * 还没见到回写的输入，按先后排列。[pending] 不空时最后一项就是屏幕上的文字，空时屏幕与外部值相同。
 */
internal data class EditingText(
    val content: TextFieldValue,
    val seen: String = content.text,
    val pending: List<SentText> = emptyList(),
    private val nextId: Long = 0,
) {
    /** 用户改了内容或光标：立即生效。[filter] 是组件自己的过滤（只留数字、截断），过滤后没有变化的不等回写。 */
    fun edited(
        next: TextFieldValue,
        filter: (String) -> String = { it },
    ): EditingText {
        val text = filter(next.text)
        val shown =
            if (text == next.text) {
                next
            } else {
                val cursor = filter(next.text.take(next.selection.max)).length
                TextFieldValue(text, TextRange(cursor.coerceAtMost(text.length)))
            }
        if (text == content.text) return copy(content = shown)
        return copy(content = shown, pending = pending + SentText(nextId, text), nextId = nextId + 1)
    }

    /**
     * 看到外部值：
     * - 与上次相同：没有新消息，保留正在编辑的内容；
     * - 等于某次还没回写的输入：是迟到的回声，只销账，不动屏幕；
     * - 其他值：业务主动改的（清空、恢复草稿、过滤后的结果），立即换上。
     */
    fun observed(
        value: String,
        focused: Boolean,
    ): EditingText {
        val echo = pending.indexOfFirst { it.text == value }
        return when {
            value == seen -> this
            echo >= 0 -> copy(seen = value, pending = pending.drop(echo + 1))
            else -> copy(seen = value).settled(focused)
        }
    }

    /** 不再等回写，以外部值为准（业务拒绝了输入，或改写后与原值相同，都不会有新的回写）。 */
    fun settled(focused: Boolean): EditingText =
        copy(content = if (content.text == seen) content else replaced(seen, focused), pending = emptyList())

    /** 换上外部的文字。正在输入时光标跟着原位置走，对不上就放到末尾；没有焦点时光标位置不变，长文字仍从头显示。 */
    private fun replaced(
        text: String,
        focused: Boolean,
    ): TextFieldValue {
        if (!focused) return TextFieldValue(text, content.selection)
        val before = content.text.take(content.selection.max)
        val after = content.text.drop(content.selection.max)
        val cursor =
            when {
                text.endsWith(after) -> text.length - after.length
                text.startsWith(before) -> before.length
                else -> text.length
            }
        return TextFieldValue(text, TextRange(cursor))
    }
}

/** 本次组合要显示的内容和回调。 */
internal class TextEditing(
    val content: TextFieldValue,
    val onEdit: (TextFieldValue) -> Unit,
    val focusModifier: Modifier,
) {
    val text: String get() = content.text

    /** 组件里的按钮改内容（清除）：与键盘输入走同一条路，当场生效。 */
    fun replace(text: String) = onEdit(TextFieldValue(text, TextRange(text.length)))
}

private class TextEditingHolder(
    initial: String,
) {
    var state by mutableStateOf(EditingText(TextFieldValue(initial)))
    var focused = false

    fun edit(
        next: TextFieldValue,
        filter: (String) -> String,
        onValueChange: (String) -> Unit,
    ) {
        val before = state.content.text
        state = state.edited(next, filter)
        // 被过滤掉的输入也照旧通知业务（撤掉旧错误等），与字符串版 BasicTextField 相同
        if (next.text != before) onValueChange(state.content.text)
    }

    /** 业务一直没有回写最早的那次输入：等过宽限再以外部值为准；正在组字时等这次组字结束，不打断输入法。 */
    suspend fun settleLater() {
        awaitGrace()
        while (state.content.composition != null) {
            snapshotFlow { state.content.composition == null }.first { it }
            awaitGrace()
        }
        state = state.settled(focused)
    }

    /** 同时要求帧数和时长：设备卡顿时一帧就可能超过时长，而回写还排在主线程队列里。 */
    private suspend fun awaitGrace() {
        val start = withFrameNanos { it }
        var frames = 0
        do {
            val now = withFrameNanos { it }
            frames += 1
        } while (frames < GRACE_FRAMES || now - start < GRACE_NANOS)
    }
}

/** 记住正在编辑的内容，并在每次组合时与外部的 [value] 对账。 */
@Composable
internal fun rememberTextEditing(
    value: String,
    onValueChange: (String) -> Unit,
    filter: (String) -> String = { it },
): TextEditing {
    val holder = remember { TextEditingHolder(value) }
    val base = holder.state
    val current = base.observed(value, holder.focused)
    SideEffect { if (holder.state === base) holder.state = current }
    val waiting = current.pending.firstOrNull()?.id
    LaunchedEffect(holder, waiting) { if (waiting != null) holder.settleLater() }
    val focusModifier = remember(holder) { Modifier.onFocusChanged { holder.focused = it.isFocused } }
    // 回调只用这次组合拿到的 onValueChange（页面靠它区分输入来自哪一份渲染）
    return TextEditing(current.content, { next -> holder.edit(next, filter, onValueChange) }, focusModifier)
}

private const val GRACE_FRAMES = 3
private const val GRACE_NANOS = 250_000_000L
