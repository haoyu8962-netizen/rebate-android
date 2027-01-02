package com.couli.feature.trade

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorStateFocus
import com.couli.core.designsystem.ModalFocus
import com.couli.core.designsystem.couliFocusTarget
import kotlinx.coroutines.delay

/**
 * 授权回来焦点放哪（app-auth-manage §6）：点【去授权】后焦点先停在这一行的平台名与状态上（按钮等会儿要让位给「正在确认授权结果」）；取消、
 * 过期、没授权成，回到这一行的【去授权】；授权成功留在原处，那里已经是「已授权」。焦点已经不在这一行就不动。页面重新打开是新的一份，不记得上一次。
 */
@Stable
internal class AuthManageFocus {
    internal class Target {
        val status = FocusRequester()
        val button = FocusRequester()
        var focused = false
    }

    private val targets = AuthManageController.PLATFORMS.associateWith { Target() }

    /** 点过【去授权】的那一行：只有它的状态能拿焦点，平时不多出一个键盘停留点。 */
    private var held by mutableStateOf<String?>(null)

    fun hold(platform: String) {
        held = platform
        targets.getValue(platform).status.requestQuietly()
    }

    /** 授权有了结局：焦点还在这一行才回到【去授权】；没有这个按钮（已授权、已停用）时留在状态上。 */
    fun returnTo(platform: String) {
        val target = targets.getValue(platform)
        if (held == platform && target.focused) target.button.requestQuietly()
    }

    internal fun target(platform: String): Target = targets.getValue(platform)

    /** 点过【去授权】的那一行才能把焦点停在状态上。 */
    internal fun holds(platform: String): Boolean = held == platform

    /** 目标此刻不在界面上时 requestFocus 会抛 IllegalStateException：什么都不做。 */
    private fun FocusRequester.requestQuietly() {
        runCatching { requestFocus() }
    }
}

/** [platform] 那一行的【去授权】。 */
internal fun Modifier.authorizeFocus(
    focus: AuthManageFocus,
    platform: String,
): Modifier = couliFocusTarget(focus.target(platform).button)

/** [platform] 那一行的平台名与状态。 */
internal fun Modifier.statusFocus(
    focus: AuthManageFocus,
    platform: String,
    interactions: MutableInteractionSource,
): Modifier {
    val target = focus.target(platform)
    return onFocusChanged { target.focused = it.hasFocus }
        .focusRequester(target.status)
        .focusProperties { canFocus = focus.holds(platform) }
        .focusable(interactionSource = interactions)
}

/**
 * 一次授权有了结局：读出 [spoken]（没有轻提示时的结果，如「淘宝，已授权」），等它或轻提示 [toast] 读完再把焦点放回去。
 */
@Composable
internal fun AuthReturned(
    returned: AuthManageReturn,
    spoken: String?,
    toast: String?,
    focus: AuthManageFocus,
    onDone: () -> Unit,
) {
    key(returned.id) {
        val words = remember { spoken ?: toast }
        if (spoken != null) ErrorAnnouncement(spoken, null)
        LaunchedEffect(Unit) {
            delay(words?.let(ErrorStateFocus::focusDelayMillis) ?: ModalFocus.RESTORE_DELAY_MILLIS)
            focus.returnTo(returned.platform)
            onDone()
        }
    }
}
