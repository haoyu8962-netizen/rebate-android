package com.couli.feature.product

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.LocalProductImageLoader
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

private const val MAX_IMAGES = 9

internal fun galleryUrls(
    product: JsonObject,
    fallback: String?,
): List<String> =
    (product["images"] as? JsonArray)
        .orEmpty()
        .asSequence()
        .mapNotNull { (it as? JsonObject)?.textOf("url")?.trim() }
        .filter { it.startsWith("https://") && runCatching { URI(it).host }.getOrNull() != null }
        .distinct()
        .take(MAX_IMAGES)
        .toList()
        .ifEmpty { listOfNotNull(fallback) }

/** 一张图此刻的样子。[Failed.retry] 只重取这一张。 */
internal sealed interface GalleryPicture {
    data object Loading : GalleryPicture

    class Loaded(
        val bitmap: ImageBitmap,
    ) : GalleryPicture

    class Failed(
        val retry: () -> Unit,
    ) : GalleryPicture
}

/** 图名（BR-TEXT-14 `image.name.*`）：接口只分得出主图和其余的商品图。 */
internal fun pictureName(
    index: Int,
    texts: ProductTexts,
): String = if (index == 0) texts.text("image.name.main") else texts.format("image.name.other_n", mapOf("n" to (index + 1).toString()))

/** 预取只跟着当前页走，不随 Pager 额外布局的页数增加。窗口外的位图和加载协程随组合释放。没有加载器或没有地址的不在结果里。 */
@Composable
internal fun galleryPictures(
    urls: List<String>,
    page: Int,
): Map<Int, GalleryPicture> {
    val loader = LocalProductImageLoader.current ?: return emptyMap()
    val pictures = mutableMapOf<Int, GalleryPicture>()
    for (index in maxOf(0, page - 1)..minOf(urls.lastIndex, page + 1)) {
        val url = urls[index]
        key(url, loader) {
            val selected by rememberUpdatedState(index == page)
            var retries by remember { mutableIntStateOf(0) }
            val picture by produceState<GalleryPicture>(GalleryPicture.Loading) {
                var attempted = false
                snapshotFlow { selected to retries }.collect { (visible, _) ->
                    // 预取失败的图第一次滑到时就重取，不必等滑走再回来；停在这一页时由用户点一下重试
                    if (!attempted || (visible && value is GalleryPicture.Failed)) {
                        attempted = true
                        value = GalleryPicture.Loading
                        value =
                            runCatching { loader.load(url) }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrNull()
                                ?.let(GalleryPicture::Loaded) ?: GalleryPicture.Failed { retries += 1 }
                    }
                }
            }
            pictures[index] = picture
        }
    }
    return pictures
}

@Composable
internal fun rememberGalleryPager(count: Int): PagerState {
    val pager = rememberPagerState { count.coerceAtLeast(1) }
    LaunchedEffect(count) {
        val last = (count - 1).coerceAtLeast(0)
        if (pager.currentPage > last) pager.requestScrollToPage(last)
    }
    return pager
}

/** 详情和全屏轮流使用同一个 Pager，另一侧只画静态图，避免两套页码互相追赶。 */
@Composable
internal fun ProductGallery(
    pager: PagerState,
    texts: ProductTexts,
    modifier: Modifier = Modifier,
    content: @Composable (index: Int, onZoom: (Boolean) -> Unit) -> Unit,
) {
    val page = pager.currentPage.coerceIn(0, pager.pageCount - 1)
    var zoomed by remember(page) { mutableStateOf(false) }
    Box(modifier) {
        if (pager.pageCount == 1) {
            content(0) {}
        } else {
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = !zoomed,
            ) { index ->
                content(index) { if (index == page) zoomed = it }
            }
            val vars = mapOf("index" to (page + 1).toString(), "total" to pager.pageCount.toString())
            val spoken = texts.format("product.gallery.position.a11y", vars)
            Text(
                text = texts.format("product.gallery.position", vars),
                style = CouliTypography.caption,
                color = CouliColors.textInverse,
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = CouliSpacing.space4, bottom = CouliSpacing.space3)
                        .background(IMAGE_OVERLAY, RoundedCornerShape(CouliRadius.pill))
                        .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space2)
                        .clearAndSetSemantics {
                            contentDescription = spoken
                            liveRegion = LiveRegionMode.Polite
                        },
            )
        }
    }
}
