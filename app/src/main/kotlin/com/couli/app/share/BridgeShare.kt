package com.couli.app.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.couli.app.gallery.GallerySaver
import com.couli.app.trade.AppProductImages
import com.couli.app.trade.OriginalImage
import com.couli.core.bridge.BridgeCallValidity
import com.couli.core.bridge.BridgeCode
import com.couli.core.bridge.BridgeOutcome
import com.couli.feature.login.InstalledAppProbe
import com.couli.feature.login.OAuthProvider
import com.couli.generated.DefaultTexts
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 桥 share.open（04 §9）：组好要分享的内容交给系统面板 [panel]。链接已过协议层的地址判定（BR-ATTR-29），原样交出；图片按 media.saveImage 同样的
 * 大小与时限逐张下载到分享用的临时缓存目录，不进相册。有一张取不到就整次不分享；[BridgeCallValidity] 失效后停止下载、不弹面板。
 * 日志与返回里不带地址。
 */
class BridgeShare(
    private val context: Context,
    private val panel: SharePanel,
    /** 下载到的内容不是能用的图：不留在缓存里，重试时重新下载。 */
    private val discard: suspend (url: String) -> Unit = {},
    /** 本机装没装微信；判断不了为 null（BR-ID-04 细则「未安装微信时」）。 */
    private val apps: InstalledAppProbe = InstalledAppProbe { null },
    private val download: suspend (url: String, maxBytes: Long) -> OriginalImage,
) {
    suspend fun share(
        channel: String?,
        content: JsonObject,
        validity: BridgeCallValidity,
    ): BridgeOutcome {
        val send = if (content.text("type") == IMAGE) images(content, validity) else link(content)
        if (send == null || !validity.stillValid()) return BridgeOutcome.Fail(BridgeCode.NATIVE_ERROR)
        return when (panel.show(send, wechatNotice(channel))) {
            SharePanelResult.CHOSEN -> BridgeOutcome.Ok(JsonObject(mapOf("shared" to JsonPrimitive(true))))
            SharePanelResult.DISMISSED -> BridgeOutcome.Fail(BridgeCode.CANCELLED)
            SharePanelResult.UNAVAILABLE -> BridgeOutcome.Fail(BridgeCode.NATIVE_ERROR)
        }
    }

    /**
     * 微信直连还没接，指定微信渠道也弹系统面板，由用户在里面选微信。只有确认本机没装微信才提示一次；装了或判断不了都不提示
     * （BR-ID-04 细则「未安装微信时」）。只按包名查一次系统登记，够轻，直接在主线程查。
     */
    private fun wechatNotice(channel: String?): String? =
        if (channel in WECHAT_CHANNELS && apps.installed(OAuthProvider.WECHAT) == false) DefaultTexts.text(WECHAT_UNAVAILABLE) else null

    /** 系统面板只收纯文字：标题、说明、链接各一行。 */
    private fun link(content: JsonObject): Intent {
        val title = content.text("title").orEmpty()
        val lines = listOf(title, content.text("desc").orEmpty(), content.text("url").orEmpty())
        return ShareIntents
            .send(emptyList(), ShareFiles.IMAGE_ANY, lines.filter(String::isNotBlank).joinToString("\n"))
            .putExtra(Intent.EXTRA_TITLE, title)
    }

    private suspend fun images(
        content: JsonObject,
        validity: BridgeCallValidity,
    ): Intent? {
        val urls = (content["images"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
        return withTimeoutOrNull(GallerySaver.BATCH_MILLIS) {
            try {
                fetch(urls, validity)
            } catch (_: IOException) {
                // 缓存目录建不出来或写不进去（多半是空间不足）
                null
            }
        }
    }

    /** 逐张下载、写入，内存里同时只有一张原图；没有全部取到时删掉这一批，返回 null。 */
    private suspend fun fetch(
        urls: List<String>,
        validity: BridgeCallValidity,
    ): Intent? {
        val batch = withContext(Dispatchers.IO) { ShareFiles.newBatch(File(context.cacheDir, ShareFiles.DIR), System.currentTimeMillis()) }
        val uris = mutableListOf<Uri>()
        val types = mutableListOf<String>()
        try {
            for ((index, url) in urls.withIndex()) {
                val bytes = if (validity.stillValid()) picture(url) else null
                if (bytes == null || !validity.stillValid()) break
                uris +=
                    withContext(Dispatchers.IO) {
                        FileProvider.getUriForFile(context, ShareFiles.authority(context), ShareFiles.add(batch, index, bytes))
                    }
                types += ShareFiles.mime(bytes)
            }
        } finally {
            if (uris.size < urls.size) withContext(NonCancellable + Dispatchers.IO) { batch.deleteRecursively() }
        }
        return if (uris.size == urls.size) ShareIntents.send(uris, ShareFiles.commonType(types), "") else null
    }

    /** 一张图的原始字节；取不到、超时、超大或解不出为 null。 */
    private suspend fun picture(url: String): ByteArray? {
        val original = withTimeoutOrNull(GallerySaver.IMAGE_MILLIS) { download(url, GallerySaver.MAX_BYTES) }
        val bytes = (original as? OriginalImage.Ready)?.bytes ?: return null
        val broken = AppProductImages.decodeSampled(bytes) == null
        if (broken) discard(url)
        return bytes.takeUnless { broken }
    }

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private companion object {
        const val IMAGE = "image"
        const val WECHAT_UNAVAILABLE = "share.wechat_unavailable"
        val WECHAT_CHANNELS = setOf("wechat_session", "wechat_timeline")
    }
}
