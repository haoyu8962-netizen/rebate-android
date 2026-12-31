package com.couli.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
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
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.SkeletonProductCard
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.couliFocusTarget
import com.couli.core.network.ResultSignals

@Composable
internal fun SearchBody(
    model: SearchViewModel,
    state: SearchSnapshot,
    texts: SearchTexts,
    infoFocus: MutableMap<String, FocusRequester>,
    results: SearchResults,
) {
    when (state.phase) {
        SearchPhase.IDLE -> {}

        SearchPhase.LOADING -> {
            Column(
                modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space4),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            ) {
                Notices(state, texts)
                DisabledPasteSlot(model, state)
                repeat(SKELETONS) { SkeletonProductCard(description = texts.text(SearchKeys.LOADING)) }
            }
        }

        SearchPhase.ERROR -> {
            Column(modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space4)) {
                Notices(state, texts)
                DisabledPasteSlot(model, state)
                // SearchError（Q12）：组件库错误态（96 占位 → 17/600 一句 → 实心【重试】min 160×48）；trace6、立即播报一次后焦点到【重试】、
                // 42901 期间置灰均原样（ErrorState 内同一个 ErrorAnnouncement）
                ErrorState(
                    title = errorText(state.error, state.platform, texts),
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
            // SearchDisabled（Q10）：头部只有返回；居中 96 占位 + error.50304.search_disabled（三家都关，平台名回落「该平台」）+ 粘贴入口；无【重试】
            Column(modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space4)) {
                Notices(state, texts)
                EmptyState(
                    title = texts.text(SearchKeys.SEARCH_DISABLED),
                    icon = CouliIcons.info,
                    modifier = Modifier.padding(top = PAGE_STATE_TOP.dp).testTag(SearchTags.UNAVAILABLE),
                )
            }
            // 没有可搜索的平台：「可以粘贴商品链接查返利」（APP-07），在说明下居中（SearchDisabled）
            PasteSlot(model, top = false, centered = true)
        }

        else -> {
            ResultList(model, state, texts, infoFocus, results)
        }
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
            if (state.priceMinFen != null || state.priceMaxFen != null) add(priceChipLabel(state, texts))
        }
    val filtered = conditions.isNotEmpty()
    val title = texts.text(if (filtered) SearchKeys.EMPTY_FILTERED else SearchKeys.EMPTY_TITLE)
    val message =
        if (filtered) {
            val selected = conditions.joinToString(texts.text(SearchKeys.FILTER_SEPARATOR))
            texts.format(SearchKeys.FILTER_CURRENT, mapOf("conditions" to selected))
        } else {
            texts.text(SearchKeys.EMPTY_MESSAGE)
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

/** 搜索关闭（search_disabled）与缓存降级的提示条（结果顶部）。 */
@Composable
internal fun Notices(
    state: SearchSnapshot,
    texts: SearchTexts,
) {
    state.notice?.let { notice ->
        NoticeBar(text = errorText(notice, notice.platform, texts), tag = SearchTags.NOTICE)
    }
    if (state.stale && (state.phase == SearchPhase.CONTENT || state.phase == SearchPhase.EMPTY)) {
        NoticeBar(text = texts.text(SearchKeys.STALE), tag = SearchTags.STALE)
    }
}

/** 提示条（GUIDE §3：圆角 12、内边距 12、14 字、20 图标）：结果顶部，polite 播报；条下 8 与下一块隔开，没有提示时不占高度。 */
@Composable
private fun NoticeBar(
    text: String,
    tag: String,
) {
    SearchNoticeFace(
        text = text,
        modifier =
            Modifier
                .padding(bottom = CouliSpacing.space2)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(tag),
    )
}

/**
 * 错误块（03 §4.2 通用错误态）：一句错误文案（带 trace6）+【重试】。42901 限时禁用期间【重试】置灰（共性第 4 条），到期恢复。
 * 出现即播报、读完后焦点移到【重试】（adaptation-a11y-spec §10「加载失败：立即读，焦点到【重试】，assertive」，03 §10.5，A-R1-09；
 * 与 DesignSystem ErrorState 同一个 [ErrorAnnouncement]）；禁用中的【重试】仍可获得读屏焦点，读出「已停用」。
 */
@Composable
internal fun ErrorBlock(
    message: String,
    retryLabel: String?,
    enabled: Boolean,
    onRetry: () -> Unit,
    tag: String,
    retryTag: String = SearchTags.RETRY,
) {
    val retryFocus = remember { FocusRequester() }
    ErrorAnnouncement(message, retryFocus.takeIf { retryLabel != null })
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = CouliSpacing.space6).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Icon(CouliIcons.alert, contentDescription = null, tint = CouliColors.textSecondary, modifier = Modifier.size(CouliSpacing.space8))
        Text(text = message, style = CouliTypography.body, color = CouliColors.textPrimary)
        if (retryLabel != null) {
            CouliButton(
                text = retryLabel,
                onClick = onRetry,
                variant = CouliButtonVariant.SECONDARY,
                size = CouliButtonSize.COMPACT,
                enabled = enabled,
                modifier = Modifier.couliFocusTarget(retryFocus).testTag(retryTag),
            )
        }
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
