package com.couli.app.gallery

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import com.couli.app.share.ShareFiles
import com.couli.app.trade.AppProductImages
import com.couli.app.trade.OriginalImage
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** 要存的一张：[bytes] 是页面已经取到的同一份原始字节，有就不再下载。 */
class GalleryImage(
    val url: String,
    val bytes: ByteArray? = null,
)

/** 一张的结果（契约 media.saveImage 的 items；规划/04 §9 RA-05）。 */
sealed interface GallerySave {
    data object Saved : GallerySave

    /** [reason] 为 null：下载与校验都过了，写入系统相册没有成功（例如空间不足），契约没有对应的原因码。 */
    data class Failed(
        val reason: GalleryFailure?,
    ) : GallerySave

    /** 中途取消，没有保存。 */
    data object Cancelled : GallerySave
}

/** 契约 media.saveImage items[].reason 里本端会给出的取值。Android 10 起存相册不需要权限，不会出现 permission_denied。 */
enum class GalleryFailure(
    val raw: String,
) {
    TOO_LARGE("too_large"),
    UNSUPPORTED_TYPE("unsupported_type"),
    DECODE_FAILED("decode_failed"),
    DOWNLOAD_FAILED("download_failed"),
    TIMEOUT("timeout"),
}

/** 相册写入口（Android 10 起是 [MediaStoreAlbum]；单测替换）。 */
fun interface GalleryAlbum {
    /**
     * 写一张并对其他应用公开，返回是否成功。中途取消、[active] 变为 false 或写不成时不留半成品。
     * [onSaved] 在公开成功的那一刻调用：协程可能正好在返回途中被取消，调用方以它为准。
     */
    suspend fun write(
        bytes: ByteArray,
        mime: String,
        active: () -> Boolean,
        onSaved: () -> Unit,
    ): Boolean
}

/**
 * 存图到系统相册（规划/03 §4.5「多图保存与分享隔离」，RA-05）：分享商品页的【保存图片】与桥 media.saveImage 共用。
 * - 逐张取图、校验、写入，内存里同时只有一张新下载的原图；只收 https（[AppProductImages.loadOriginal]）；
 * - 单张不超过 10 MiB（规划默认），类型与能否解码都要过；单张与整批都有时限；
 * - 协程取消或调用方的 active 变为 false（换号、离开页面）时停在当前这张，断开下载、删掉半成品，后面的不再开始。
 */
class GallerySaver(
    /** 相册写入口；此系统版本要另外申请权限才能写时为 null（Android 8、9，要不要加存储权限待负责人定）。 */
    private val album: GalleryAlbum?,
    private val download: suspend (url: String, maxBytes: Long) -> OriginalImage,
    private val decode: suspend (ByteArray) -> ImageBitmap? = AppProductImages::decodeSampled,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    /** 下载到的内容不是能用的图：不留在缓存里，重试时重新下载。 */
    private val discard: suspend (url: String) -> Unit = {},
) {
    /** 本机能不能存。为 false 时分享页不显示【保存图片】，桥不声明 media.saveImage。 */
    val supported: Boolean get() = album != null

    /**
     * 逐张保存 [images]，每张有结果就调一次 [onResult]（下标同 [images]，可能在后台线程）。没有调到的那几张是中途取消的——
     * 本方法被取消时，已经存成功的也都报过了。
     */
    suspend fun save(
        images: List<GalleryImage>,
        active: () -> Boolean = { true },
        onResult: (index: Int, result: GallerySave) -> Unit,
    ) {
        val deadline = clock() + BATCH_MILLIS
        for ((index, image) in images.withIndex()) {
            if (!active()) break
            var saved = false
            val result =
                withTimeoutOrNull(minOf(IMAGE_MILLIS, deadline - clock())) {
                    saveOne(image, active) {
                        saved = true
                        onResult(index, GallerySave.Saved)
                    }
                } ?: GallerySave.Failed(GalleryFailure.TIMEOUT)
            // 已经公开的以相册为准（刚好在公开之后超时或取消也算存成）；失败要在仍然有效时才算失败，否则是中途取消
            if (!saved && active()) onResult(index, result)
        }
    }

    @Suppress("ReturnCount") // 写不了、取不到、超大、类型不对、解不出、写入结果各一个出口
    private suspend fun saveOne(
        image: GalleryImage,
        active: () -> Boolean,
        onSaved: () -> Unit,
    ): GallerySave {
        val target = album ?: return GallerySave.Failed(null)
        val bytes =
            image.bytes ?: when (val original = download(image.url, MAX_BYTES)) {
                is OriginalImage.Ready -> original.bytes
                is OriginalImage.Failed -> return GallerySave.Failed(original.reason.toFailure())
            }
        if (bytes.size > MAX_BYTES) return GallerySave.Failed(GalleryFailure.TOO_LARGE)
        val mime = mimeOf(bytes)
        if (mime == null || decode(bytes) == null) {
            if (image.bytes == null) discard(image.url)
            // 文件头认得出是图片、系统却读不出来，是坏图；否则根本不是支持的类型
            val foreign = mime == null && ShareFiles.mime(bytes) == ShareFiles.IMAGE_ANY
            return GallerySave.Failed(if (foreign) GalleryFailure.UNSUPPORTED_TYPE else GalleryFailure.DECODE_FAILED)
        }
        return if (target.write(bytes, mime, active, onSaved)) GallerySave.Saved else GallerySave.Failed(null)
    }

    companion object {
        /** 单张上限（规划/03 §4.5 默认值）。 */
        const val MAX_BYTES = 10L * 1024 * 1024

        /** 单张与整批的时限：规划要求有上限、没有写数值，这里是工程默认值。 */
        const val IMAGE_MILLIS = 30_000L
        const val BATCH_MILLIS = 120_000L

        /** 系统按内容认出的图片类型；认不出为 null。 */
        private fun mimeOf(bytes: ByteArray): String? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            return bounds.outMimeType?.takeIf { bounds.outWidth > 0 && bounds.outHeight > 0 }
        }

        private fun OriginalImage.Reason.toFailure(): GalleryFailure =
            when (this) {
                OriginalImage.Reason.UNAVAILABLE -> GalleryFailure.DOWNLOAD_FAILED
                OriginalImage.Reason.TIMEOUT -> GalleryFailure.TIMEOUT
                OriginalImage.Reason.TOO_LARGE -> GalleryFailure.TOO_LARGE
                OriginalImage.Reason.NOT_IMAGE -> GalleryFailure.UNSUPPORTED_TYPE
            }
    }
}

/** 桥 media.saveImage：全部存完再汇总。 */
internal suspend fun GallerySaver.saveForBridge(
    urls: List<String>,
    active: () -> Boolean,
): JsonObject {
    val results = arrayOfNulls<GallerySave>(urls.size)
    save(urls.map { GalleryImage(it) }, active) { index, result -> results[index] = result }
    return bridgeResult(results.map { it ?: GallerySave.Cancelled })
}

/** 契约 media.saveImage 的 result：三个计数都从逐张结果数出来，必然与 items 对得上。 */
private fun bridgeResult(results: List<GallerySave>): JsonObject =
    buildJsonObject {
        put("total", results.size)
        put("succeeded", results.count { it is GallerySave.Saved })
        put("failed", results.count { it is GallerySave.Failed })
        put("cancelled", results.count { it is GallerySave.Cancelled })
        putJsonArray("items") {
            results.forEachIndexed { index, result ->
                addJsonObject {
                    put("index", index)
                    put("status", result.status())
                    (result as? GallerySave.Failed)?.reason?.let { put("reason", it.raw) }
                }
            }
        }
    }

private fun GallerySave.status(): String =
    when (this) {
        GallerySave.Saved -> "saved"
        is GallerySave.Failed -> "failed"
        GallerySave.Cancelled -> "cancelled"
    }
