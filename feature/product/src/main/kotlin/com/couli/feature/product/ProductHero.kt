package com.couli.feature.product

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTag
import com.couli.core.designsystem.CouliTagTone
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.ProductCardData
import com.couli.core.designsystem.ProductThumbnail
import kotlinx.coroutines.CancellationException

private const val TAP_ZOOM = 1.65f
private const val MAX_ZOOM = 4f
private val IMAGE_OVERLAY = CouliColors.all.getValue("overlay.on-image")
private val DESATURATED = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/**
 * 头图（D2 / D3 / D6）：通栏方框、整图可见（contain，空白处露出占位底色）；下架去色。推广角标（ad_label 原样，BR-TEXT-17，G-D04）固定左上 8，
 * 读屏把角标读在图片名前（合并为一项，角色是图片，点按说明「查看大图」）。图取到后点开全屏看图，两处用同一份图；换图片源时旧图、窗口和缩放一起丢弃。
 */
@Composable
internal fun ProductHero(
    data: ProductCardData,
    description: String,
    grayscale: Boolean,
    texts: ProductTexts,
) {
    val loader = LocalProductImageLoader.current
    val url = data.imageUrl
    key(url, loader) {
        val bitmap by produceState<ImageBitmap?>(initialValue = null) {
            if (loader != null && !url.isNullOrBlank()) {
                value =
                    runCatching { loader.load(url) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
            }
        }
        var showing by remember { mutableStateOf(false) }
        val filter = if (grayscale) DESATURATED else null
        val picture = bitmap
        val view = texts.text("product.image.view")
        val action =
            if (picture == null) {
                Modifier
            } else {
                Modifier.clickable(role = Role.Image, onClickLabel = view) { showing = true }
            }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(HERO_RATIO)
                    .background(CouliColors.backgroundPlaceholder)
                    .testTag("product_hero")
                    .then(action)
                    .semantics(mergeDescendants = true) {
                        role = Role.Image
                        data.adLabel?.let { contentDescription = it }
                    },
        ) {
            if (picture == null) {
                ProductThumbnail(
                    label = data.imageLabel,
                    modifier = Modifier.matchParentSize(),
                    description = description,
                    shape = RectangleShape,
                )
            } else {
                Image(
                    bitmap = picture,
                    contentDescription = description,
                    contentScale = ContentScale.Fit,
                    colorFilter = filter,
                    modifier = Modifier.matchParentSize(),
                )
                // 读屏已有点按说明，这里只给看得见的人
                PreviewLabel(view, Modifier.align(Alignment.BottomEnd).clearAndSetSemantics { })
            }
            data.adLabel?.let {
                CouliTag(
                    text = it,
                    tone = CouliTagTone.OUTLINE,
                    modifier = Modifier.align(Alignment.TopStart).padding(CouliSpacing.space2),
                )
            }
        }
        if (showing && picture != null) {
            ProductImageDialog(picture, description, filter, texts) { showing = false }
        }
    }
}

@Composable
private fun PreviewLabel(
    label: String,
    modifier: Modifier,
) {
    Row(
        modifier =
            modifier
                .padding(end = CouliSpacing.space4, bottom = CouliSpacing.space3)
                .background(IMAGE_OVERLAY, RoundedCornerShape(CouliRadius.pill))
                .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space2),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(CouliIcons.image, contentDescription = null, tint = CouliColors.textInverse, modifier = Modifier.size(CouliSizes.iconSmall))
        Text(label, style = CouliTypography.caption, color = CouliColors.textInverse)
    }
}

/** 系统返回和关闭按钮都只退出预览，详情滚动位置和购买状态保持不变。 */
@Composable
private fun ProductImageDialog(
    picture: ImageBitmap,
    description: String,
    filter: ColorFilter?,
    texts: ProductTexts,
    onClose: () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(IMAGE_OVERLAY.copy(alpha = 1f))
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .testTag("product_image_viewer"),
        ) {
            ZoomableProductImage(picture, description, filter, texts)
            CouliIconButton(
                icon = CouliIcons.close,
                label = texts.text("product.image.close"),
                onClick = onClose,
                tint = CouliColors.textInverse,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(CouliSpacing.space2)
                        .background(IMAGE_OVERLAY, RoundedCornerShape(CouliRadius.pill))
                        .testTag("product_image_close"),
            )
        }
    }
}

/** 按整图适配后的实际尺寸约束拖动，缩回原图时自动回中。 */
@Composable
private fun ZoomableProductImage(
    picture: ImageBitmap,
    description: String,
    filter: ColorFilter?,
    texts: ProductTexts,
) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val fit = minOf(width / picture.width, height / picture.height)
        var scale by remember(width, height) { mutableFloatStateOf(1f) }
        var offset by remember(width, height) { mutableStateOf(Offset.Zero) }
        val transform =
            rememberTransformableState { zoom, pan, _ ->
                val next = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                val dx = ((picture.width * fit * next - width) / 2).coerceAtLeast(0f)
                val dy = ((picture.height * fit * next - height) / 2).coerceAtLeast(0f)
                val shifted = offset * (next / scale) + pan
                offset = Offset(shifted.x.coerceIn(-dx, dx), shifted.y.coerceIn(-dy, dy))
                scale = next
            }
        val action = texts.text(if (scale > 1f) "product.image.reset" else "product.image.zoom")
        Image(
            bitmap = picture,
            contentDescription = description,
            colorFilter = filter,
            contentScale = ContentScale.Fit,
            modifier =
                Modifier
                    .fillMaxSize()
                    .transformable(transform)
                    .clickable(role = Role.Button, onClickLabel = action) {
                        scale = if (scale > 1f) 1f else TAP_ZOOM
                        offset = Offset.Zero
                    }.graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
        )
    }
}
