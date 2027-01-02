package com.couli.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.NoticeBar
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.SkeletonProductCard
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.couliFocusTarget
import com.couli.core.designsystem.rememberSkeletonVisible
import com.couli.core.network.ResultSignals

@Composable
internal fun SearchBody(
    model: SearchViewModel,
    state: SearchSnapshot,
    texts: SearchTexts,
    infoFocus: MutableMap<String, FocusRequester>,
    results: SearchResults,
) {
    val skipping = state.skippingEmptyPages()
    LaunchedEffect(skipping, state.shownSeq) { if (skipping) model.controller.loadMore() }
    val loading = state.phase == SearchPhase.LOADING || skipping
    val skeleton = rememberSkeletonVisible(loading)
    if (loading || skeleton) {
        SearchLoading(model, state, texts, skeleton)
        return
    }
    when (state.phase) {
        SearchPhase.IDLE -> {}

        SearchPhase.ERROR -> {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(CouliSpacing.space4)) {
                Notices(model, state, texts)
                // 标题说没加载出来，说明句说原因（错误码的句子附追踪号）；立即播报一次后焦点到【重试】，42901 期间置灰（ErrorState）
                ErrorState(
                    title = texts.text(state.error?.titleKey ?: SearchKeys.LOAD_FAILED),
                    message = errorText(state.error, state.platform, texts),
                    retry =
                        StateAction(
                            label = texts.text(SearchKeys.RETRY),
                            enabled = !state.blocked,
                            primary = true,
                            onClick = { model.controller.retry() },
                        ),
                    modifier = Modifier.padding(top = PAGE_STATE_TOP.dp).testTag(SearchTags.ERROR),
                    actionModifier = Modifier.widthIn(min = RETRY_MIN_WIDTH.dp).testTag(SearchTags.RETRY),
                )
            }
        }

        SearchPhase.UNAVAILABLE -> {
            // 三家都关：头部只有返回，这里说明并给粘贴入口（不能粘贴时两样都不提），没有【重试】
            val paste = model.config.pasteAction?.invoke()
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(CouliSpacing.space4)) {
                EmptyState(
                    title = texts.format(SearchKeys.SEARCH_DISABLED_ONLY, emptyMap()),
                    message = paste?.let { texts.text(SearchKeys.PASTE_NOTE) },
                    action = paste?.let { StateAction(texts.text(SearchKeys.PASTE_LINK), enabled = it.enabled, onClick = it.onClick) },
                    modifier = Modifier.padding(top = PAGE_STATE_TOP.dp).testTag(SearchTags.UNAVAILABLE),
                )
            }
        }

        else -> {
            ResultList(model, state, texts, infoFocus, results)
        }
    }
}

/** 到现在一张能显示的都没有、联盟又还有下一页：接着取，还不能说「没有找到」，照首次加载显示。 */
private fun SearchSnapshot.skippingEmptyPages(): Boolean =
    phase == SearchPhase.EMPTY && fallbackItems.isEmpty() && !endReached && loadMoreError == null && !blocked

/** 首次加载：[skeleton] 为 true 才画骨架（很快就回来的请求留空，不闪一下）。 */
@Composable
private fun SearchLoading(
    model: SearchViewModel,
    state: SearchSnapshot,
    texts: SearchTexts,
    skeleton: Boolean,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Notices(model, state, texts)
        if (skeleton) repeat(SKELETONS) { SkeletonProductCard(description = texts.text(SearchKeys.LOADING)) }
    }
}

@Composable
internal fun EmptySearchResults(
    state: SearchSnapshot,
    texts: SearchTexts,
    onEdit: () -> Unit,
    onClearFilters: () -> Unit,
) {
    val conditions =
        buildList {
            if (state.hasCoupon) add(texts.text(SearchKeys.COUPON))
            if (state.hasPrice) add(currentPriceLabel(state, texts))
        }
    val filtered = conditions.isNotEmpty()
    val title = texts.text(if (filtered) SearchKeys.EMPTY_FILTERED else SearchKeys.EMPTY_TITLE)
    val message =
        if (filtered) {
            val selected = conditions.joinToString(texts.text(SearchKeys.FILTER_SEPARATOR))
            texts.format(SearchKeys.FILTER_CURRENT, mapOf("conditions" to selected))
        } else {
            // 只有一家能搜时没有别的平台可换
            texts.text(if (state.tabs.size > 1) SearchKeys.EMPTY_MESSAGE else SearchKeys.EMPTY_MESSAGE_ONE)
        }
    val action =
        if (filtered) {
            StateAction(texts.text(SearchKeys.FILTER_CLEAR), enabled = !state.blocked, onClick = onClearFilters)
        } else {
            StateAction(texts.text(SearchKeys.SEARCH_AGAIN), onClick = onEdit)
        }
    val modifier = Modifier.testTag(SearchTags.EMPTY)
    if (state.fallbackItems.isEmpty()) {
        EmptyState(title = title, message = message, action = action, modifier = modifier)
    } else {
        // 推荐区与空结果共用首屏，省去空态插图，让首行两张商品卡的操作都可见。
        Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            Text(title, Modifier.semantics { heading() }, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
            Text(message, style = CouliTypography.footnote, color = CouliColors.textSecondary)
            CouliButton(action.label, action.onClick, enabled = action.enabled, variant = CouliButtonVariant.SECONDARY)
        }
    }
}

/**
 * 结果顶部的提示，没有时不占高度：平台关闭搜索的说明带【粘贴链接查返利】（[pasteButton] 为 false 时页面自己另有粘贴入口），缓存降级的说明。
 * 平台关闭不是出错，不带追踪号。
 */
@Composable
internal fun Notices(
    model: SearchViewModel,
    state: SearchSnapshot,
    texts: SearchTexts,
    pasteButton: Boolean = true,
) {
    state.notice?.let { DisabledNotice(it, texts, model.config.pasteAction?.invoke(), pasteButton) }
    if (state.stale && (state.phase == SearchPhase.CONTENT || state.phase == SearchPhase.EMPTY)) {
        SearchNoticeFace(text = texts.text(SearchKeys.STALE), modifier = Modifier.notice(SearchTags.STALE))
    }
}

/** 某个平台关了搜索、已经换到别的平台：一条中性说明，粘贴是条上的文字操作；大字号时操作放到下一行，不挤说明。 */
@Composable
private fun DisabledNotice(
    notice: SearchResultView,
    texts: SearchTexts,
    paste: SearchPasteAction?,
    pasteButton: Boolean,
) {
    val name = notice.platform?.let { texts.text(ProductCardKeys.platform(it)) }.orEmpty()
    val key = if (paste == null) SearchKeys.SEARCH_DISABLED_ONLY else SearchKeys.SEARCH_DISABLED
    val text = texts.format(key, mapOf(SearchKeys.PLATFORM_NAME to name))
    val action =
        paste?.takeIf { pasteButton }?.let { StateAction(texts.text(SearchKeys.PASTE_LINK), enabled = it.enabled, onClick = it.onClick) }
    if (action != null && LocalDensity.current.fontScale > LARGE_FONT_SCALE) {
        Column(modifier = Modifier.notice(SearchTags.NOTICE)) {
            NoticeBar(text = text)
            CouliButton(text = action.label, onClick = action.onClick, variant = CouliButtonVariant.TEXT, enabled = action.enabled)
        }
    } else {
        NoticeBar(text = text, modifier = Modifier.notice(SearchTags.NOTICE), action = action)
    }
}

/** 条下 8 与下一块隔开，出现时礼貌播报。 */
private fun Modifier.notice(tag: String): Modifier =
    padding(bottom = CouliSpacing.space2)
        .semantics { liveRegion = LiveRegionMode.Polite }
        .testTag(tag)

/**
 * 翻页失败的末行（app-search §2「空、出错、翻页」）：一句「加载失败」加【重试】，已加载的不动。
 * 出现即播报，读完后焦点移到【重试】（adaptation-a11y-spec §10；与 [ErrorState] 同一个 [ErrorAnnouncement]）；42901 期间置灰，到期恢复。
 */
@Composable
internal fun LoadMoreFailed(
    texts: SearchTexts,
    enabled: Boolean,
    onRetry: () -> Unit,
) {
    val message = texts.text(SearchKeys.LOAD_FAILED)
    val retryFocus = remember { FocusRequester() }
    ErrorAnnouncement(message, retryFocus)
    Row(modifier = Modifier.testTag(SearchTags.LOAD_MORE_ERROR), verticalAlignment = Alignment.CenterVertically) {
        Text(text = message, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        CouliButton(
            text = texts.text(SearchKeys.RETRY),
            onClick = onRetry,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            enabled = enabled,
            modifier = Modifier.couliFocusTarget(retryFocus).testTag(SearchTags.RETRY),
        )
    }
}

/**
 * 错误文案（03 §4.2、BR-TEXT-14）：error.<code>[.<reason>]；{platform_name} 用平台显示名，{trace6} 用服务端 trace_id 后 6 位（共性第 6 条）。
 * 没有键、或键的文字为空时用通用失败键。追踪编号统一由 [ResultSignals.withTrace6] 附上（共性第 12 条，A-R1-03）：键里没有 {trace6}
 * 占位符的（50304、search_disabled、42901…）也带，已经带上的不重复；只有确实没有 trace_id 时不带编号。
 */
internal fun errorText(
    error: SearchResultView?,
    currentPlatform: String?,
    texts: SearchTexts,
): String {
    if (error == null) return ""
    val platform = error.platform ?: currentPlatform
    val vars =
        mapOf(
            SearchKeys.PLATFORM_NAME to platform?.let { texts.text(ProductCardKeys.platform(it)) }.orEmpty(),
            SearchKeys.TRACE6 to ResultSignals.trace6(error.traceId),
        )
    val text = texts.format(error.textKey ?: SearchKeys.GENERIC_ERROR, vars).ifEmpty { texts.format(SearchKeys.GENERIC_ERROR, vars) }
    return ResultSignals.withTrace6(text, error.traceId)
}

private const val SKELETONS = 3

/** 页面级错误 / 三家都关的状态块离头部的距离（SearchError、SearchDisabled 上 96：外层 16 + 状态块自身 24 + 这里 56）。 */
private const val PAGE_STATE_TOP = 56

/** 页面级【重试】最小宽（SearchError：min 160 × 48）。 */
private const val RETRY_MIN_WIDTH = 160
