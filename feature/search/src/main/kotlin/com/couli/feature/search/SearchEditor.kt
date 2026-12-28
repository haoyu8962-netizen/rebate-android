package com.couli.feature.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.couli.core.designsystem.CouliAlertDialog
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliTypography

/** 改词只切换输入层；词、排序、筛选和当前请求继续归原结果页管理。 */
internal class SearchEditor(
    private val manager: FocusManager,
    editing: MutableState<Boolean>,
) {
    val focus = FocusRequester()
    var active by editing
        private set

    fun begin(state: SearchSnapshot) {
        if (state.phase != SearchPhase.IDLE && state.phase != SearchPhase.UNAVAILABLE) active = true
    }

    fun finish() {
        manager.clearFocus()
        active = false
    }
}

@Composable
internal fun rememberSearchEditor(phase: String): SearchEditor {
    val manager = LocalFocusManager.current
    val editing = rememberSaveable { mutableStateOf(false) }
    val editor = remember(manager) { SearchEditor(manager, editing) }
    LaunchedEffect(phase) {
        if (editor.active && (phase == SearchPhase.UNAVAILABLE || phase == SearchPhase.IDLE)) editor.finish()
    }
    return editor
}

@Composable
internal fun SearchMatchList(
    matches: List<SearchMatch>,
    blocked: Boolean,
    onHistory: (String) -> Unit,
    onHotWord: (String) -> Unit,
) {
    if (matches.isEmpty()) return
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        matches.forEach { match ->
            val select = if (match.fromHistory) onHistory else onHotWord
            ListItem(
                headlineContent = { Text(match.word, style = CouliTypography.body) },
                leadingContent = {
                    Icon(
                        if (match.fromHistory) CouliIcons.clock else CouliIcons.search,
                        contentDescription = null,
                        modifier = Modifier.size(CouliSizes.iconMedium),
                        tint = CouliColors.textSecondary,
                    )
                },
                modifier =
                    Modifier.fillMaxWidth().clickable(enabled = !blocked, role = Role.Button) {
                        select(match.word)
                    },
            )
        }
    }
}

@Composable
internal fun ClearHistoryDialog(
    texts: SearchTexts,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    CouliAlertDialog(
        onDismissRequest = onCancel,
        title = texts.text(SearchKeys.CLEAR_TITLE),
        message = texts.text(SearchKeys.CLEAR_DESCRIPTION),
        dismissText = stringResource(android.R.string.cancel),
        confirmText = texts.text(SearchKeys.HISTORY_CLEAR),
        destructive = true,
        onConfirm = onConfirm,
    )
}
