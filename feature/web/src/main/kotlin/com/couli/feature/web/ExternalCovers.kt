package com.couli.feature.web

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliLoading
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.LoadingSize
import com.couli.core.designsystem.StateAction
import com.couli.generated.DefaultTexts

private fun text(key: String): String = DefaultTexts.text(key).orEmpty()

/** 容器自己的一条提示，每次提示是新的一条；[search] 时只有【去搜索】（平台页面被拦，BR-ATTR-29 ②(b)）。 */
internal class ExternalNotice(
    val message: String,
    val search: Boolean = false,
)

/** 第三方页打不开，或第一个地址就是识别不了的商品（[title] 说明是哪一种）：【重试】【关闭】。[retryEnabled] 为 false 时【重试】置灰。 */
@Composable
internal fun ExternalFailureCover(
    title: String,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    retryEnabled: Boolean = true,
) = CenteredCover {
    val retry = StateAction(text("external_page.retry"), enabled = retryEnabled, primary = true, onClick = onRetry)
    ErrorState(title = title, retry = retry)
    CouliButton(text = text("external_page.close"), onClick = onClose, variant = CouliButtonVariant.SECONDARY)
}

/** 第一个地址就是平台页面：没有网页可留，整页只有说明和【去搜索】。 */
@Composable
internal fun ExternalBlockedCover(
    message: String,
    onSearch: () -> Unit,
) {
    ErrorAnnouncement(message, actionFocus = null)
    CenteredCover {
        EmptyState(title = message, icon = CouliIcons.info)
        SearchButton(onSearch)
    }
}

/** 网页里点开下一页，还没显示出来：原来的网页照常看，只在顶上走一条进度。 */
@Composable
internal fun PageProgress() {
    val label = text("state.loading")
    LinearProgressIndicator(
        modifier =
            Modifier.fillMaxWidth().semantics {
                contentDescription = label
                liveRegion = LiveRegionMode.Polite
            },
        color = CouliColors.brandPrimary,
        trackColor = CouliColors.borderSubtle,
    )
}

/** 第一个地址就是商品，正在识别。 */
@Composable
internal fun ExternalRecognizingCover() =
    Cover {
        CouliLoading(description = text("state.loading"), modifier = Modifier.align(Alignment.Center))
    }

/** 平台页面被拦下、商品识别不了、不能下载：盖在网页上方的提示，网页不动。 */
@Composable
internal fun NoticeLayer(
    notice: ExternalNotice,
    onSearch: () -> Unit,
    onDismiss: () -> Unit,
) = LayerSurface {
    Text(text = notice.message, style = CouliTypography.body, color = CouliColors.textPrimary)
    if (notice.search) {
        SearchButton(onSearch, Modifier.align(Alignment.End))
    } else {
        CouliButton(
            text = text("external_page.close"),
            onClick = onDismiss,
            modifier = Modifier.align(Alignment.End),
            variant = CouliButtonVariant.TEXT,
        )
    }
}

/** 点了网页里的商品，正在识别。 */
@Composable
internal fun RecognizingLayer() =
    LayerSurface {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            val label = text("state.loading")
            CouliLoading(description = label, modifier = Modifier.clearAndSetSemantics {}, size = LoadingSize.SMALL)
            Text(text = label, style = CouliTypography.body, color = CouliColors.textPrimary)
        }
    }

// 【去搜索】没有登记专用键，借用找货页的同一句
@Composable
private fun SearchButton(
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) = CouliButton(text = text("agent.search"), onClick = onSearch, modifier = modifier.testTag(EXTERNAL_SEARCH_TAG))

@Composable
private fun CenteredCover(content: @Composable ColumnScope.() -> Unit) =
    Cover {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = CouliSpacing.space6),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }

/** 提示条的底：触摸不落到下面的网页。 */
@Composable
private fun LayerSurface(content: @Composable ColumnScope.() -> Unit) =
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundSurface)
                .pointerInput(Unit) {}
                .padding(CouliSpacing.space4)
                .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        content = content,
    )
