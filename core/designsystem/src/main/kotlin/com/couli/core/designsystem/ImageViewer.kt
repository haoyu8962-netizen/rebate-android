package com.couli.core.designsystem

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** 大图预览里一张图此刻的样子。 */
sealed interface ViewerImage {
    data object Loading : ViewerImage

    /** 已解码的图；[label] 是读屏名称。 */
    data class Ready(
        val bitmap: ImageBitmap,
        val label: String,
    ) : ViewerImage

    /** 没有加载出来；点【重试】调 [onRetry]。 */
    data class Failed(
        val onRetry: () -> Unit,
    ) : ViewerImage
}

/** 大图预览的文字（字典给）。 */
@Immutable
data class ImageViewerTexts(
    val close: String,
    /** 顶部居中「k / N」。 */
    val position: (current: Int, total: Int) -> String,
    val failed: String,
    val retry: String,
    val loading: String,
)

/** 测试与冒烟用的标记。 */
object ImageViewerTags {
    const val VIEWER = "share_viewer"
    const val CLOSE = "share_viewer_close"
    const val POSITION = "share_viewer_position"
    const val RETRY = "share_viewer_retry"
}

/**
 * 全屏看图：系统全屏窗口（[Dialog]，不压栈、不改页面的滚动与状态）黑底；左上【关闭】，顶部居中「k / N」，左右滑切换，从 [initialIndex]（0 起，
 * 超出时取最近的一张）开始。[image] 给第几张此刻的样子；[action] 是右上角的可选操作（分享页的选择圈），不给时留同样宽的空位，「k / N」仍居中。
 * 系统返回与【关闭】都调 [onClose]。[count] 为 0 时不显示。
 */
@Composable
fun ImageViewer(
    count: Int,
    initialIndex: Int,
    onClose: () -> Unit,
    texts: ImageViewerTexts,
    action: (@Composable (index: Int) -> Unit)? = null,
    image: @Composable (index: Int) -> ViewerImage,
) {
    if (count <= 0) return
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val pager = rememberPagerState(initialPage = initialIndex.coerceIn(0, count - 1)) { count }
        Box(modifier = Modifier.fillMaxSize().background(VIEWER_BACKGROUND).testTag(ImageViewerTags.VIEWER)) {
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page -> ViewerPage(image(page), texts) }
            val current = pager.currentPage
            Row(
                modifier = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = CouliSpacing.space2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 【关闭】：系统 IconButton，命中区与读屏框都是 48（读屏名挂在按钮本身，不挂在 24 的图标上）
                IconButton(
                    onClick = onClose,
                    modifier =
                        Modifier
                            .size(CouliSizes.touchTarget)
                            .semantics { contentDescription = texts.close }
                            .testTag(ImageViewerTags.CLOSE),
                ) {
                    Icon(CouliIcons.close, contentDescription = null, tint = CouliColors.textInverse)
                }
                Text(
                    text = texts.position(current + 1, count),
                    style = CouliTextStyles.bodySemibold,
                    color = CouliColors.textInverse,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).semantics { heading() }.testTag(ImageViewerTags.POSITION),
                )
                if (action != null) action(current) else Spacer(Modifier.size(CouliSizes.touchTarget))
            }
        }
    }
}

@Composable
private fun ViewerPage(
    image: ViewerImage,
    texts: ImageViewerTexts,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (image) {
            is ViewerImage.Ready -> {
                Image(
                    bitmap = image.bitmap,
                    contentDescription = image.label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            is ViewerImage.Failed -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                ) {
                    Icon(
                        CouliIcons.image,
                        contentDescription = null,
                        tint = CouliColors.textInverse,
                        modifier = Modifier.size(CouliSizes.iconLarge),
                    )
                    Text(text = texts.failed, style = CouliTypography.footnote, color = CouliColors.textInverse)
                    CouliButton(
                        text = texts.retry,
                        onClick = image.onRetry,
                        variant = CouliButtonVariant.SECONDARY,
                        size = CouliButtonSize.COMPACT,
                        modifier = Modifier.testTag(ImageViewerTags.RETRY),
                    )
                }
            }

            ViewerImage.Loading -> {
                CouliLoading(description = texts.loading)
            }
        }
    }
}

/** 黑底，深浅色一致：取主图浮层令牌 color.overlay.on-image（深浅同值的黑色 55%）的不透明版本，不手抄色值。 */
private val VIEWER_BACKGROUND: Color = CouliColors.all.getValue("overlay.on-image").copy(alpha = 1f)
