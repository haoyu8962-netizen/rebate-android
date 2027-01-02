package com.couli.feature.product

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.RectangleShape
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
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.ImageZoomTexts
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.ProductCardData
import com.couli.core.designsystem.ProductThumbnail
import com.couli.core.designsystem.ZoomableImage

internal val IMAGE_OVERLAY = CouliColors.all.getValue("overlay.on-image")
private val DESATURATED = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/** 推广标识固定在左上角，读屏先读标识。全屏和详情共用图片，打开大图不重复加载。 */
@Composable
internal fun ProductHero(
    data: ProductCardData,
    urls: List<String>,
    grayscale: Boolean,
    texts: ProductTexts,
) {
    val pager = rememberGalleryPager(urls.size)
    val page = pager.currentPage.coerceAtMost(urls.lastIndex.coerceAtLeast(0))
    val pictures = galleryPictures(urls, page)
    var showing by remember { mutableStateOf(false) }
    val filter = if (grayscale) DESATURATED else null
    val view = texts.text("product.image.view")
    val canOpen = pictures[page] is GalleryPicture.Loaded
    val action = if (canOpen) Modifier.clickable(role = Role.Image, onClickLabel = view) { showing = true } else Modifier
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .aspectRatio(HERO_RATIO)
                .background(CouliColors.backgroundPlaceholder)
                .testTag("product_hero")
                .then(action)
                .semantics(mergeDescendants = true) {
                    // 取不到图时由那一格自己读成重试按钮
                    if (pictures[page] !is GalleryPicture.Failed) role = Role.Image
                    data.adLabel?.let { contentDescription = it }
                },
    ) {
        if (showing) {
            HeroPicture(pictures[page], data.imageLabel, pictureName(page, texts), filter, texts)
        } else {
            ProductGallery(pager, texts, Modifier.matchParentSize()) { index, _ ->
                HeroPicture(pictures[index], data.imageLabel, pictureName(index, texts), filter, texts)
            }
        }
        if (canOpen) {
            val corner = if (urls.size > 1) Alignment.BottomStart else Alignment.BottomEnd
            PreviewLabel(view, Modifier.align(corner).clearAndSetSemantics { })
        }
        data.adLabel?.let {
            CouliTag(
                text = it,
                tone = CouliTagTone.OUTLINE,
                modifier = Modifier.align(Alignment.TopStart).padding(CouliSpacing.space2),
            )
        }
    }
    if (showing) {
        val close = {
            // 翻页动画没停稳就关闭时，偏移会留在共用的 Pager 里，详情的头图会停在两张之间
            pager.requestScrollToPage(pager.currentPage)
            showing = false
        }
        ProductImageDialog(texts, onClose = close) {
            ProductGallery(pager, texts, Modifier.fillMaxSize()) { index, onZoom ->
                val picture = pictures[index]
                val name = pictureName(index, texts)
                if (picture is GalleryPicture.Loaded) {
                    key(picture) { ZoomableImage(picture.bitmap, name, zoomTexts(texts), onZoom, colorFilter = filter) }
                } else {
                    SideEffect { onZoom(false) }
                    HeroPicture(picture, data.imageLabel, name, filter, texts)
                }
            }
        }
    }
}

@Composable
private fun HeroPicture(
    picture: GalleryPicture?,
    label: String,
    description: String,
    filter: ColorFilter?,
    texts: ProductTexts,
) {
    when (picture) {
        is GalleryPicture.Loaded -> {
            Image(
                bitmap = picture.bitmap,
                contentDescription = description,
                contentScale = ContentScale.Fit,
                colorFilter = filter,
                modifier = Modifier.fillMaxSize(),
            )
        }

        is GalleryPicture.Failed -> {
            FailedPicture(description, texts, picture.retry)
        }

        else -> {
            ProductThumbnail(label = label, modifier = Modifier.fillMaxSize(), description = description, shape = RectangleShape)
        }
    }
}

/** 取不到的那一格：整格可点，只重取这一张。 */
@Composable
private fun FailedPicture(
    description: String,
    texts: ProductTexts,
    retry: () -> Unit,
) {
    val failed = texts.text("image.load_failed")
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CouliColors.backgroundPlaceholder)
                .testTag("product_image_retry")
                .clickable(role = Role.Button, onClickLabel = texts.text("state.retry"), onClick = retry)
                .semantics { contentDescription = description + PriceTerms.SPOKEN_PAUSE + failed }
                .padding(CouliSpacing.space4),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2, Alignment.CenterVertically),
    ) {
        Icon(CouliIcons.image, contentDescription = null, tint = CouliColors.textSecondary, modifier = Modifier.size(CouliSizes.iconLarge))
        Text(failed, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
        Text(texts.text("image.tap_retry"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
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
                .padding(horizontal = CouliSpacing.space4)
                .padding(bottom = CouliSpacing.space3)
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
    texts: ProductTexts,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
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
            content()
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

internal fun zoomTexts(texts: ProductTexts) = ImageZoomTexts(texts.text("product.image.zoom"), texts.text("product.image.reset"))
