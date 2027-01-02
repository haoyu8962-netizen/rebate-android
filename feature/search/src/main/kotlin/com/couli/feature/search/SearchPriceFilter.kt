package com.couli.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFilterChip
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography

/**
 * 价格半屏（app-search §2「排序 / 筛选」）：价格下限 – 价格上限（元，最多两位小数，只填一边也可以）、四个快捷档位、重置 / 确定。
 * 点【确定】才生效；填错时标红对应的框、在框下面写原因，留在半屏、不清空、不发请求。42901 限流期间【确定】置灰，到期恢复。
 * 未提交的输入在 ViewModel 的 [PriceDraft] 里，配置重建不丢（03 §10.4，A-R1-07）。关闭（按钮、遮罩、返回）后焦点回价格按钮。
 */
@Composable
internal fun PriceFilterSheet(
    model: SearchViewModel,
    texts: SearchTexts,
    priceFocus: FocusRequester,
) {
    val draft by model.priceDraft.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    CouliSheet(
        title = texts.text(SearchKeys.SHEET_TITLE),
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
                    enabled = !state.blocked,
                    modifier = Modifier.weight(1f).testTag(SearchTags.PRICE_CONFIRM),
                )
            }
        },
    ) {
        PriceFields(draft, texts, model::onPriceMin, model::onPriceMax)
        draft.issue?.let { issue ->
            Text(
                text = texts.text(issue.textKey),
                style = CouliTypography.caption,
                color = CouliColors.statusErrorText,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(SearchTags.PRICE_ERROR),
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            PricePreset.entries.forEach { preset ->
                CouliFilterChip(
                    label = texts.text(preset.textKey),
                    selected = preset.matches(draft),
                    onClick = { model.onPricePreset(preset) },
                    modifier = Modifier.testTag(SearchTags.PRICE_PRESET_PREFIX + preset.name),
                )
            }
        }
        Text(text = texts.text(SearchKeys.SHEET_NOTE), style = CouliTypography.caption, color = CouliColors.textSecondary)
    }
}

/** 两个价格框：平常左右并排；字号放大后半行放不下一个完整金额，改成上下排。 */
@Composable
private fun PriceFields(
    draft: PriceDraft,
    texts: SearchTexts,
    onMin: (String) -> Unit,
    onMax: (String) -> Unit,
) {
    val issue = draft.issue
    val reason = issue?.let { texts.text(it.textKey) }
    val field: @Composable (Boolean, Modifier) -> Unit = { lower, modifier ->
        val label = texts.text(if (lower) SearchKeys.SHEET_MIN else SearchKeys.SHEET_MAX)
        SearchPriceField(
            value = if (lower) draft.min else draft.max,
            label = label,
            spokenLabel = texts.format(SearchKeys.SHEET_FIELD_SPOKEN, mapOf("label" to label)),
            placeholder = texts.text(SearchKeys.SHEET_ANY),
            tag = if (lower) SearchTags.PRICE_MIN else SearchTags.PRICE_MAX,
            error = reason?.takeIf { if (lower) issue.min else issue.max },
            onChange = if (lower) onMin else onMax,
            modifier = modifier,
        )
    }
    if (LocalDensity.current.fontScale > LARGE_FONT_SCALE) {
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            field(true, Modifier)
            field(false, Modifier)
        }
    } else {
        // 两栏按输入框外框中线对齐，横杠按自身中线对齐同一条线
        Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            val frame = Modifier.weight(1f).alignBy(SearchPriceFrameCenter)
            field(true, frame)
            SearchPriceDash("–")
            field(false, frame)
        }
    }
}
