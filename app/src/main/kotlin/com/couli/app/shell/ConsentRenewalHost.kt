package com.couli.app.shell

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.privacy.ConsentRenewalCoordinator
import com.couli.app.privacy.ConsentRenewalState
import com.couli.app.web.AppWeb
import com.couli.app.web.openInBrowser
import com.couli.core.bridge.BridgeProtocol

@Composable
internal fun ConsentRenewalHost(
    coordinator: ConsentRenewalCoordinator,
    state: ConsentRenewalState,
    web: AppWeb?,
) {
    DisposableEffect(coordinator) {
        coordinator.enable()
        // 最后一个宿主离开时，等待中的请求才按原来的结果结束。
        onDispose { coordinator.disable() }
    }
    val declining by coordinator.declining.collectAsStateWithLifecycle()
    val context = LocalContext.current
    ConsentRenewalDialog(
        state = state,
        declining = declining,
        actions =
            ConsentRenewalActions(
                agree = { if (coordinator.state.value === state) coordinator.agree() },
                decline = coordinator::decline,
                retry = coordinator::retry,
                backFromDecline = coordinator::backFromDecline,
                confirmDecline = coordinator::confirmDecline,
                openLink = web?.let { appWeb -> { url -> openArticleLink(context, appWeb, url) } },
            ),
    )
}

/** 协议正文里的链接（补同意弹窗、包内协议页共用）：过了链接形态表才交给系统浏览器，过不了什么都不做。 */
internal fun openArticleLink(
    context: Context,
    web: AppWeb,
    url: String,
) {
    val protocol = web.linkPatterns()?.let { BridgeProtocol(emptySet(), it, emptySet()) }
    if (protocol?.linkAllowedForBrowser(url) == true) openInBrowser(context, url)
}
