package com.couli.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography

/** 历史胶囊、提示条外观在 SearchVisualParts.kt（只收显示值与 lambda）；其他阶段的页面主体在 SearchStates.kt。 */
@Composable
internal fun SearchInputPage(
    model: SearchViewModel,
    state: SearchSnapshot,
    history: List<String>,
    texts: SearchTexts,
    editor: SearchEditor,
) {
    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        val showNotice = !editor.active && state.notice != null
        if (showNotice) Column(Modifier.padding(CouliSpacing.space4)) { Notices(model, state, texts, pasteButton = false) }
        PasteSlot(model, top = !showNotice)
        SearchInputOptions(model, history, texts, editor, blocked = state.blocked)
    }
}

/** App 给的「粘贴查返利」入口（APP-07）；[top] 时上边距 16（输入态的第一块），否则与上一块之间只留下边距。 */
@Composable
private fun PasteSlot(
    model: SearchViewModel,
    top: Boolean,
) {
    val entry = model.config.pasteEntry ?: return
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(
                    start = CouliSpacing.space4,
                    end = CouliSpacing.space4,
                    top = if (top) CouliSpacing.space4 else CouliSpacing.space0,
                ).testTag(SearchTags.PASTE_ENTRY),
    ) {
        entry()
    }
}

@Composable
private fun SearchInputOptions(
    model: SearchViewModel,
    history: List<String>,
    texts: SearchTexts,
    editor: SearchEditor,
    blocked: Boolean,
) {
    val showHotWords = model.config.showSuggestions
    if (showHotWords && !editor.active) LaunchedEffect(model) { model.suggestions.load() }
    val suggestions by model.suggestions.content.collectAsStateWithLifecycle()
    val input by model.input.collectAsStateWithLifecycle()
    val words = if (showHotWords) suggestions.words else emptyList()
    val historyClick = model::onHistory
    val onWord: (String) -> Unit = { word ->
        if (!blocked) historyClick(word)
    }
    val onHotWord: (String) -> Unit = { word ->
        if (!blocked) model.onHotWord(word)
    }
    if (input.isNotBlank()) {
        val matches = remember(input, history, words) { prefixMatches(input, history, words) }
        SearchMatchList(matches, blocked, onWord, onHotWord)
        return
    }
    HistoryPanel(history, texts, onWord, onClear = model::onClearHistory)
    if (words.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2)) {
        Text(
            texts.text("search.hot_words"),
            style = CouliTextStyles.footnoteSemibold,
            color = CouliColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            words.forEachIndexed { index, word ->
                SearchHistoryCapsule(word, { onHotWord(word) }, Modifier.testTag("search.hot.$index"))
            }
        }
    }
}

/** 搜索历史（SearchTyping-v2）：上 16 左右 16；「搜索历史」14/600 + 右侧【清空】14 链接色；历史词 32 高胶囊（按钮角色，点一下 = 提交这个词）。 */
@Composable
private fun HistoryPanel(
    history: List<String>,
    texts: SearchTexts,
    onWord: (String) -> Unit,
    onClear: () -> Unit,
) {
    if (history.isEmpty()) return
    var pending by remember { mutableStateOf<Any?>(null) }
    DisposableEffect(Unit) { onDispose { pending = null } }
    val dialog = pending
    if (dialog != null) {
        ClearHistoryDialog(texts, onCancel = { if (pending === dialog) pending = null }) {
            if (pending === dialog) {
                pending = null
                onClear()
            }
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = texts.text(SearchKeys.HISTORY_TITLE),
                style = CouliTextStyles.footnoteSemibold,
                color = CouliColors.textPrimary,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            CouliButton(
                text = texts.text(SearchKeys.HISTORY_CLEAR),
                onClick = { pending = Any() },
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                textStyle = CouliTypography.footnote,
                modifier = Modifier.testTag(SearchTags.HISTORY_CLEAR),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            history.forEach { word ->
                SearchHistoryCapsule(
                    word = word,
                    onClick = { onWord(word) },
                    modifier = Modifier.testTag(SearchTags.HISTORY_PREFIX + word),
                )
            }
        }
    }
}
