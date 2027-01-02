package com.couli.core.designsystem

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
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

/** 图片放大、还原的读屏动作名（字典给）。 */
@Immutable
data class ImageZoomTexts(
    val zoom: String,
    val reset: String,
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
 * 系统返回与【关闭】都调 [onClose]，关闭后焦点回到 [restoreFocusTo]。[count] 为 0 时不显示。
 * 给了 [zoom] 就能双指缩放、双击放大与还原，放大时左右滑让给拖动；[footer] 是图片下方的内容（图名、操作）。顶栏和 [footer] 各占一行，
 * 图片区夹在中间，放大时也不会垫到它们下面。
 */
@Suppress("LongParameterList") // 外壳、图片、右上操作、缩放与底部内容逐项给，后面几项都有缺省
@Composable
fun ImageViewer(
    count: Int,
    initialIndex: Int,
    onClose: () -> Unit,
    texts: ImageViewerTexts,
    action: (@Composable (index: Int) -> Unit)? = null,
    zoom: ImageZoomTexts? = null,
    footer: (@Composable (index: Int) -> Unit)? = null,
    restoreFocusTo: FocusRequester? = null,
    image: @Composable (index: Int) -> ViewerImage,
) {
    if (count <= 0) return
    RestoreFocusOnDispose(restoreFocusTo)
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val pager = rememberPagerState(initialPage = initialIndex.coerceIn(0, count - 1)) { count }
        Box(modifier = Modifier.fillMaxSize().background(VIEWER_BACKGROUND).testTag(ImageViewerTags.VIEWER)) {
            val current = pager.currentPage
            var zoomed by remember { mutableStateOf(false) }
            Column(Modifier.fillMaxSize()) {
                ViewerBar(texts.close, texts.position(current + 1, count), onClose, action?.let { { it(current) } })
                HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !zoomed) { page ->
                    ViewerPage(image(page), texts, zoom) { if (page == pager.currentPage) zoomed = it }
                }
                if (footer != null) footer(current)
            }
        }
    }
}

/** 顶栏：自己占一行、和底部同一块深色底，图片从它下面开始，浅色的图也不会垫在字下面。 */
@Composable
private fun ViewerBar(
    close: String,
    position: String,
    onClose: () -> Unit,
    action: (@Composable () -> Unit)?,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 【关闭】：系统 IconButton，命中区与读屏框都是 48（读屏名挂在按钮本身，不挂在 24 的图标上）
        IconButton(
            onClick = onClose,
            modifier =
                Modifier
                    .size(CouliSizes.touchTarget)
                    .semantics { contentDescription = close }
                    .testTag(ImageViewerTags.CLOSE),
        ) {
            Icon(CouliIcons.close, contentDescription = null, tint = CouliColors.textInverse)
        }
        Text(
            text = position,
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textInverse,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f).semantics { heading() }.testTag(ImageViewerTags.POSITION),
        )
        if (action != null) action() else Spacer(Modifier.size(CouliSizes.touchTarget))
    }
}

@Composable
private fun ViewerPage(
    image: ViewerImage,
    texts: ImageViewerTexts,
    zoom: ImageZoomTexts?,
    onZoom: (Boolean) -> Unit,
) {
    if (image !is ViewerImage.Ready) SideEffect { onZoom(false) }
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (image) {
            is ViewerImage.Ready -> {
                if (zoom != null) {
                    ZoomableImage(image.bitmap, image.label, zoom, onZoom, doubleTap = true)
                } else {
                    Image(
                        bitmap = image.bitmap,
                        contentDescription = image.label,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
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

/**
 * 能缩放的整图：双指缩放，点一下（[doubleTap] 为 true 时双击）在放大与原大之间切换；拖动按整图适配后的实际尺寸约束，缩回原大时自动回中。
 * 是否放大经 [onZoom] 报出，外面的翻页据此让位。读屏的动作名取 [texts]。
 */
@Suppress("LongParameterList") // 图、读屏名、动作名、回调与两种点法
@Composable
fun ZoomableImage(
    bitmap: ImageBitmap,
    description: String,
    texts: ImageZoomTexts,
    onZoom: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    colorFilter: ColorFilter? = null,
    doubleTap: Boolean = false,
) {
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val fit = minOf(width / bitmap.width, height / bitmap.height)
        var scale by remember(width, height) { mutableFloatStateOf(1f) }
        var offset by remember(width, height) { mutableStateOf(Offset.Zero) }
        val transform =
            rememberTransformableState { zoom, pan, _ ->
                val next = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                val dx = ((bitmap.width * fit * next - width) / 2).coerceAtLeast(0f)
                val dy = ((bitmap.height * fit * next - height) / 2).coerceAtLeast(0f)
                val shifted = offset * (next / scale) + pan
                offset = Offset(shifted.x.coerceIn(-dx, dx), shifted.y.coerceIn(-dy, dy))
                scale = next
            }
        SideEffect { onZoom(scale > 1f) }
        val toggle = {
            scale = if (scale > 1f) 1f else TAP_ZOOM
            offset = Offset.Zero
        }
        val latest by rememberUpdatedState(toggle)
        val action = if (scale > 1f) texts.reset else texts.zoom
        val tap =
            if (doubleTap) {
                Modifier
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { latest() }) }
                    .semantics {
                        onClick(action) {
                            latest()
                            true
                        }
                    }
            } else {
                Modifier.clickable(role = Role.Button, onClickLabel = action, onClick = toggle)
            }
        Image(
            bitmap = bitmap,
            contentDescription = description,
            colorFilter = colorFilter,
            contentScale = ContentScale.Fit,
            modifier =
                Modifier
                    .fillMaxSize()
                    .transformable(state = transform, canPan = { scale > 1f })
                    .then(tap)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
        )
    }
}

private const val TAP_ZOOM = 1.65f
private const val MAX_ZOOM = 4f

/** 黑底，深浅色一致：取主图浮层令牌 color.overlay.on-image（深浅同值的黑色 55%）的不透明版本，不手抄色值。 */
private val VIEWER_BACKGROUND: Color = CouliColors.all.getValue("overlay.on-image").copy(alpha = 1f)
