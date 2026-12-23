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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextStyle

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

    /** 业务一直没有回写最早的那次输入：等过宽限再以外部值为准。同时要求帧数和时长：设备卡顿时一帧就可能超过时长，而回写还在排队。 */
    suspend fun settleLater() {
        val start = withFrameNanos { it }
        var frames = 0
        do {
            val now = withFrameNanos { it }
            frames += 1
        } while (frames < GRACE_FRAMES || now - start < GRACE_NANOS)
        state = state.settled()
    }
}

/**
 * 记住正在编辑的文字，并在每次组合时与外部的 [value] 对账。[filter] 是组件自己的过滤（只留数字、截断），当场生效。
 *
 * 配字符串版 `BasicTextField` 用，不用 `TextFieldValue` 版：后者把新内容与上次组合时的内容比较，相同就不回调，
 * 卡顿时「输错一个字马上退格」落在同一帧里，退格会丢。
 */
@Composable
internal fun rememberTextEditing(
    value: String,
    onValueChange: (String) -> Unit,
    filter: (String) -> String = { it },
): TextEditing {
    val holder = remember { TextEditingHolder(value) }
    val base = holder.state
    val current = base.observed(value)
    SideEffect { if (holder.state === base) holder.state = current }
    val waiting = current.pending.firstOrNull()?.id
    LaunchedEffect(holder, waiting) { if (waiting != null) holder.settleLater() }
    // 回调只用这次组合拿到的 onValueChange（页面靠它区分输入来自哪一份渲染）；被过滤掉的输入也通知业务（撤掉旧错误等）
    return TextEditing(current.text) { next ->
        val text = filter(next)
        holder.state = holder.state.edited(text)
        onValueChange(text)
    }
}

private const val GRACE_FRAMES = 3
private const val GRACE_NANOS = 250_000_000L
