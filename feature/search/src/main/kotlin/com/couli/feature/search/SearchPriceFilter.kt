package com.couli.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography

/**
 * 价格区间面板（SearchFilterPrice）：最低价 – 最高价（元，最多两位小数）、按券后价筛选、重置 / 确定；不合法在面板内提示，不发请求。
 * 未提交的输入在 ViewModel 的 [PriceDraft] 里，配置重建不丢（03 §10.4，A-R1-07）。
 */
@Composable
internal fun PriceFilterSheet(
    model: SearchViewModel,
    texts: SearchTexts,
    priceFocus: FocusRequester,
) {
    val draft by model.priceDraft.collectAsStateWithLifecycle()
    // SearchFilterPrice-v2：标题 + 右上关闭；「最低价」「最高价」12 标签在框上方；关闭（按钮、遮罩、返回）后焦点回【价格区间】胶囊
    CouliSheet(
        title = texts.text(SearchKeys.PRICE),
        onDismissRequest = model::dismissOverlay,
        restoreFocusTo = priceFocus,
        closeLabel = texts.text(SearchKeys.CLOSE),
        actions = {
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                CouliButton(
                    text = texts.text(SearchKeys.SHEET_RESET),
                    onClick = model::resetPriceDraft,
                    variant = CouliButtonVariant.SECONDARY,
                    modifier = Modifier.weight(1f).testTag(SearchTags.PRICE_RESET),
                )
                CouliButton(
                    text = texts.text(SearchKeys.SHEET_CONFIRM),
                    onClick = { model.applyPriceDraft() },
                    modifier = Modifier.weight(1f).testTag(SearchTags.PRICE_CONFIRM),
                )
            }
        },
    ) {
        // 两栏按输入框外框中线对齐，横杠按自身中线对齐同一条线（S2-5：不再用固定偏移，200% 下仍居中）
        Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            val frame = Modifier.weight(1f).alignBy(SearchPriceFrameCenter)
            SearchPriceField(draft.min, texts.text(SearchKeys.SHEET_MIN), SearchTags.PRICE_MIN, model::onPriceMin, frame)
            SearchPriceDash("–")
            SearchPriceField(draft.max, texts.text(SearchKeys.SHEET_MAX), SearchTags.PRICE_MAX, model::onPriceMax, frame)
        }
        Text(text = texts.text(SearchKeys.SHEET_NOTE), style = CouliTypography.caption, color = CouliColors.textSecondary)
        if (draft.invalid) {
            Text(
                text = texts.text(SearchKeys.SHEET_INVALID),
                style = CouliTypography.caption,
                color = CouliColors.statusErrorText,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}
