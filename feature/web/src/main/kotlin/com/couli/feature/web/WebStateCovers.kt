package com.couli.feature.web

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.couliCard
import com.couli.generated.DefaultTexts

private const val SHORT_LINE = 0.55f

private fun text(key: String): String = DefaultTexts.text(key).orEmpty()

/** 盖满内容区的状态画面：不透明，触摸不落到下面的网页。 */
@Composable
internal fun Cover(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier = modifier.fillMaxSize().background(CouliColors.backgroundCanvas).pointerInput(Unit) {}, content = content)
}

/** 主文档加载中：骨架不显示文字，「加载中」只作读屏名（状态目录 UIS-01）。 */
@Composable
internal fun PageSkeleton() {
    Cover(
        Modifier.semantics {
            contentDescription = text("state.loading")
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        Column(
            modifier =
                Modifier
                    .padding(CouliSpacing.space4)
                    .fillMaxWidth()
                    .couliCard()
                    .padding(CouliSpacing.space4),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Skeleton(Modifier.size(CouliSizes.touchTarget).clip(CircleShape))
                Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                    Skeleton(Modifier.fillMaxWidth(SHORT_LINE).height(CouliSpacing.space4))
                    Skeleton(Modifier.fillMaxWidth().height(CouliSpacing.space4))
                }
            }
            Skeleton(Modifier.fillMaxWidth().height(CouliSizes.listThumbnail))
        }
    }
}

/** 断网（[offline]，UIS-05）或页面加载失败，带【重试】。 */
@Composable
internal fun FailureCover(
    offline: Boolean,
    onRetry: () -> Unit,
) {
    Cover {
        ErrorState(
            title = text(if (offline) "net.unavailable" else "h5.load_failed"),
            message = text("net.unavailable.desc").takeIf { offline },
            retry = StateAction(text("state.retry"), primary = true, onClick = onRetry),
            modifier = Modifier.verticalScroll(rememberScrollState()),
        )
    }
}

/** 页面维护中（UIS-11）：出现时播报，带【返回】。 */
@Composable
internal fun MaintenanceCover(onBack: () -> Unit) {
    val title = text("web_page.maintenance")
    ErrorAnnouncement(title, actionFocus = null)
    Cover {
        EmptyState(
            title = title,
            icon = CouliIcons.info,
            action = StateAction(text("web_page.back"), primary = true, onClick = onBack),
            modifier = Modifier.verticalScroll(rememberScrollState()),
        )
    }
}
