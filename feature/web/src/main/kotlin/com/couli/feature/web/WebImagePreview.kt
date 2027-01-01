package com.couli.feature.web

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import com.couli.core.designsystem.ImageViewer
import com.couli.core.designsystem.ImageViewerTexts
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.ProductImageLoader
import com.couli.core.designsystem.ViewerImage
import com.couli.generated.DefaultTexts
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

/** 网页要看的一组大图（media.previewImage）；每次调用是新的一份，同样的参数再来一次也重新打开。 */
internal class WebImagePreview(
    val urls: List<String>,
    val index: Int,
)

/** 网页的全屏看图：图经 App 的图片加载器取（与商品图同一个，只取 https、不带登录信息）；哪张失败重试哪张。 */
@Composable
internal fun WebImagePreviewDialog(
    preview: WebImagePreview,
    onClose: () -> Unit,
) {
    val loader = LocalProductImageLoader.current
    val total = preview.urls.size
    ImageViewer(
        count = total,
        initialIndex = preview.index,
        onClose = onClose,
        texts =
            ImageViewerTexts(
                close = text("external_page.close"),
                position = { current, count -> positioned("product.gallery.position", current, count) },
                failed = text("state.load_failed.title"),
                retry = text("state.retry"),
                loading = text("state.loading"),
            ),
    ) { index -> loadImage(loader, preview.urls[index], positioned("product.gallery.position.a11y", index + 1, total)) }
}

@Composable
private fun loadImage(
    loader: ProductImageLoader?,
    url: String,
    label: String,
): ViewerImage {
    var attempt by remember(url) { mutableIntStateOf(0) }
    val image by produceState<ViewerImage>(ViewerImage.Loading, loader, url, attempt) {
        value = ViewerImage.Loading
        val bitmap = loader?.loadOrNull(url)
        value = if (bitmap != null) ViewerImage.Ready(bitmap, label) else ViewerImage.Failed { attempt += 1 }
    }
    return image
}

@Suppress("TooGenericExceptionCaught") // 加载器由 App 给，取不到都按失败态显示；取消照常抛出
private suspend fun ProductImageLoader.loadOrNull(url: String) =
    try {
        load(url)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

/**
 * 网页区域内底部还要让开的高度（dp，即网页的 CSS 像素）：系统底部安全区里容器自己没有让开的那一段。[padding] 是容器此刻的留白
 * （[trustedWebInsets]），键盘弹起时它已超过导航条，剩 0。
 */
internal fun uncoveredBottom(
    safeDrawing: WindowInsets,
    padding: WindowInsets,
    density: Density,
): Int = ((safeDrawing.getBottom(density) - padding.getBottom(density)).coerceAtLeast(0) / density.density).roundToInt()

private fun positioned(
    key: String,
    index: Int,
    total: Int,
): String = text(key).replace("{index}", index.toString()).replace("{total}", total.toString())

private fun text(key: String): String = DefaultTexts.text(key).orEmpty()
