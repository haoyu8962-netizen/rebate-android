package com.couli.app.shell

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
        // disable() resolves waiting requests with their original result, including on Activity recreation.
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
                openLink =
                    web?.let { appWeb ->
                        { url ->
                            val protocol = appWeb.linkPatterns()?.let { BridgeProtocol(emptySet(), it, emptySet()) }
                            if (protocol?.linkAllowedForBrowser(url) == true) openInBrowser(context, url)
                        }
                    },
            ),
    )
}
