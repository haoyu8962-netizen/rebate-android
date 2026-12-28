package com.couli.feature.search

import android.os.Build
import android.os.SystemClock
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor

/**
 * 只看本搜索框是否正在选字。保留设计系统的字符串输入、光标与迟到回写处理，不保存输入法传入的文字。
 * 界面总则 §3.7：确认候选字的那次回车不能顺带提交，硬键松开或软键的保护期结束后才接收下一次回车。
 */
internal class SearchIme {
    private var connection: InputConnection? = null
    private var ignoreEnterUntil = 0L
    var composing by mutableStateOf(false)
        private set

    fun attach(target: InputConnection): InputConnection {
        // 输入法重启不一定先失焦，必须在交接之前让上一个连接失效。
        blur()
        val current =
            SearchConnection(target, ::canEnter) { active ->
                if (composing && !active) ignoreEnterUntil = SystemClock.uptimeMillis() + ENTER_GUARD_MS
                composing = active
            }
        connection = current
        return current
    }

    fun clear() {
        composing = false
        ignoreEnterUntil = 0L
    }

    fun blur() {
        connection?.closeConnection()
        connection = null
        clear()
    }

    fun canEnter() = !composing && SystemClock.uptimeMillis() >= ignoreEnterUntil

    fun onKey(event: KeyEvent): Boolean {
        if (event.key != Key.Enter && event.key != Key.NumPadEnter) return false
        if (event.type == KeyEventType.KeyUp) ignoreEnterUntil = 0L
        return event.type == KeyEventType.KeyDown && !canEnter()
    }

    private companion object {
        const val ENTER_GUARD_MS = 300L
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SearchImeInput(
    ime: SearchIme,
    content: @Composable () -> Unit,
) {
    val interceptor =
        remember(ime) {
            PlatformTextInputInterceptor { request, next ->
                next.startInputMethod { info -> ime.attach(request.createInputConnection(info)) }
            }
        }
    InterceptPlatformTextInput(interceptor, content)
}

private class SearchConnection(
    target: InputConnection,
    private val canEnter: () -> Boolean,
    private val composition: (Boolean) -> Unit,
) : InputConnectionWrapper(target, false) {
    private var closed = false

    // 在编辑器结束当前组合之前拦住这次搜索键，以免提交候选字时拼音也被留在输入框里。
    override fun performEditorAction(actionCode: Int): Boolean =
        when {
            closed -> false
            actionCode == EditorInfo.IME_ACTION_SEARCH && !canEnter() -> true
            else -> super.performEditorAction(actionCode)
        }

    override fun setComposingText(
        text: CharSequence?,
        newCursorPosition: Int,
    ) = !closed && super.setComposingText(text, newCursorPosition).notifyComposition(composition, !text.isNullOrEmpty())

    override fun setComposingRegion(
        start: Int,
        end: Int,
    ) = !closed && super.setComposingRegion(start, end).notifyComposition(composition, start != end)

    override fun finishComposingText() = !closed && super.finishComposingText().notifyComposition(composition, false)

    override fun commitText(
        text: CharSequence?,
        newCursorPosition: Int,
    ) = !closed && super.commitText(text, newCursorPosition).notifyComposition(composition, false)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun setComposingText(
        text: CharSequence,
        newCursorPosition: Int,
        textAttribute: TextAttribute?,
    ) = !closed && super.setComposingText(text, newCursorPosition, textAttribute).notifyComposition(composition, text.isNotEmpty())

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun setComposingRegion(
        start: Int,
        end: Int,
        textAttribute: TextAttribute?,
    ) = !closed && super.setComposingRegion(start, end, textAttribute).notifyComposition(composition, start != end)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun commitText(
        text: CharSequence,
        newCursorPosition: Int,
        textAttribute: TextAttribute?,
    ) = !closed && super.commitText(text, newCursorPosition, textAttribute).notifyComposition(composition, false)

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun replaceText(
        start: Int,
        end: Int,
        text: CharSequence,
        newCursorPosition: Int,
        textAttribute: TextAttribute?,
    ) = !closed && super.replaceText(start, end, text, newCursorPosition, textAttribute).notifyComposition(composition, false)

    override fun closeConnection() {
        if (closed) return
        closed = true
        composition(false)
        super.closeConnection()
    }
}

private fun Boolean.notifyComposition(
    update: (Boolean) -> Unit,
    active: Boolean,
): Boolean {
    if (this) update(active)
    return this
}
