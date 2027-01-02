package com.couli.app.trade

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.couli.core.designsystem.ProductImageLoader
import com.couli.core.network.RequestSigner
import java.io.File
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.IOException

/**
 * 商品图加载（APP-06a 共性第 22 条，契约 ProductCard.image）：只取 https 图片（不带任何凭据、设备标识或签名头），按显示需要降采样解码，
 * 内存里按位图字节数留最近用过的若干张，下载的文件存在本机磁盘（[ProductImageDisk]），重开 App 不用重新下载。失败、非图片、超大都返回 null
 * （页面显示占位）。同一地址并发只下载、解码一次（[SingleFlight]）；页面离开时协程取消，没有别人在等才取消在途请求。
 *
 * 缓存与在途结果绑定「环境 + 替身许可」（F-X-02，FU-AND-0714 第 1 轮评审 R1-05）：[source] 每次现算（debug / staging 为「当前环境 + Debug 统一闸门
 * 开没开」，Release 恒定）。它一变（例如在 test 用假服务加载过图片后切到 prod），先清空内存缓存，旧的位图不再交出；加载开始时记下它，取回字节后、
 * 解码之后、写缓存之前各核对一次，已变的结果丢弃（不交、不缓存）。磁盘条目的键也带着它；假服务的来源不碰磁盘。
 */
@Suppress("TooManyFunctions") // 取图、存图、磁盘三类入口共用同一套来源核对
class AppProductImages(
    base: OkHttpClient,
    /** 「环境 + 替身许可」的现值（[variantImageSource]；单测注入）。 */
    private val source: () -> String = { RELEASE_SOURCE },
    /** 应用缓存目录（在后台线程取）；不给就只有内存缓存。 */
    cacheDir: (() -> File)? = null,
    /** 内存里位图的总字节上限。 */
    private val memoryLimit: Int = memoryLimit(Runtime.getRuntime().maxMemory()),
    /** 解码（单测替换：模拟解码期间切环境）。 */
    private val decode: suspend (ByteArray) -> ImageBitmap? = ::decodeSampled,
) : ProductImageLoader {
    private val client =
        base
            .newBuilder()
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    private val disk = cacheDir?.let { ProductImageDisk(client, it) }
    private val cache =
        object : LruCache<Key, ImageBitmap>(memoryLimit) {
            override fun sizeOf(
                key: Key,
                value: ImageBitmap,
            ): Int = value.bytes()
        }

    /**
     * 同一地址的在途工作；键带来源，不同来源的请求不合并。[sha256] 非空时取回的字节要先对上它（[loadVerified]），[owner] 是发起时的归属，
     * 不同归属的下载不合并。
     */
    private data class Key(
        val source: String,
        val url: String,
        val sha256: String? = null,
        val owner: Any? = null,
    ) {
        /** 内存里的键：地址和摘要是分开的两项，没核对过的位图不会被当成核对过的交出去。 */
        val memory: Key get() = copy(owner = null)
    }

    /** 页面只是等待者，下载与解码挂在这里（IO 线程）；加载器与进程同寿，不需要关。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloads = SingleFlight<Key, ByteArray?>(scope)
    private val images = SingleFlight<Key, ImageBitmap?>(scope)

    /** 缓存里的位图属于哪一份「环境 + 替身许可」（与 [cache] 同一把锁）。 */
    private var cachedSource: String? = null

    /** 设置页「清除缓存」（APP-12，AC-S1-137）：清掉内存里的图片缓存。 */
    fun clearMemory() = cache.evictAll()

    /** 设置页「清除缓存」：清掉磁盘上的图片（IO 线程）；没有磁盘缓存算成功。 */
    fun clearDisk(): Boolean = disk?.clear() ?: true

    /** 磁盘缓存的目录：由 [clearDisk] 清，不能直接删（见 [ProductImageDisk.clear]）。 */
    val diskDirectory: File? get() = disk?.directory

    /** 内存里位图的总字节数（测试核对上限）。 */
    internal val memoryBytes: Int get() = cache.size()

    /** 现值；读不出按一个不会与任何现值相等的值（不交出、不缓存）。 */
    private fun sourceNow(): String = runCatching(source).getOrDefault(UNKNOWN_SOURCE)

    /** 现值与 [cachedSource] 不同就先清空缓存（切环境、关替身之后旧位图不再交出）。 */
    private fun cacheFor(now: String): LruCache<Key, ImageBitmap> =
        synchronized(cache) {
            if (now != cachedSource) {
                cache.evictAll()
                cachedSource = now
            }
            cache
        }

    @Suppress("ReturnCount") // 非 https、来源未知、命中缓存、取图四个出口
    private suspend fun find(
        url: String,
        sha256: String?,
        owner: () -> Any?,
    ): ImageBitmap? {
        if (!url.startsWith(HTTPS)) return null
        val started = sourceNow()
        if (started == UNKNOWN_SOURCE) return null
        val key = Key(started, url, sha256, owner())
        val valid = { sourceNow() == started && owner() == key.owner }
        cacheFor(started).get(key.memory)?.let { return it }
        return images.run(key) { if (sha256 == null) produce(key, valid) else produceVerified(key, valid) }?.takeIf { valid() }
    }

    override suspend fun load(url: String): ImageBitmap? = find(url, null) { null }

    /**
     * 下发的小图标（「更多服务」、平台标识等，BR-TEXT-24 / 30）：同 [load]，另外核对内容摘要 [sha256]（64 位小写十六进制），对不上按取不到处理，
     * 磁盘上那份也不留。下载不走自动的磁盘缓存，核对、解码都通过才写。[owner] 是此刻的归属（在后台线程读）：途中变了就不交、不缓存。
     * 本端解不开 SVG，不发请求，由页面显示占位图标。
     */
    suspend fun loadVerified(
        url: String,
        sha256: String,
        owner: () -> Any? = { null },
    ): ImageBitmap? = if (url.endsWith(SVG)) null else find(url, sha256, owner)

    /** 查过内存之后、登记之前，上一次下载可能刚好完成。 */
    private fun finished(key: Key): ImageBitmap? = synchronized(cache) { if (cachedSource == key.source) cache.get(key.memory) else null }

    /** 解码之后放进内存；途中来源或归属变了为 false：丢弃，不交、不缓存。 */
    private fun remember(
        key: Key,
        image: ImageBitmap,
        valid: () -> Boolean,
    ): Boolean =
        synchronized(cache) {
            val current = valid() && cachedSource == key.source
            // LruCache 放进一张超过上限的会把别的全挤掉
            if (current && image.bytes() <= memoryLimit) cache.put(key.memory, image)
            current
        }

    /** 不是能用的图：HTTP 缓存里这个地址的那份也不留。 */
    private fun dropStored(key: Key) {
        key.url.toHttpUrlOrNull()?.let { diskFor(key)?.drop(diskKey(key, it)) }
    }

    @Suppress("ReturnCount") // 刚好已有、取不到、来源已变、解不出、成功
    private suspend fun produce(
        key: Key,
        valid: () -> Boolean,
    ): ImageBitmap? {
        finished(key)?.let { return it }
        val bytes = downloads.run(key) { fetch(key) } ?: return null
        // 等待期间（取图在途）环境或替身许可变了：丢弃
        if (!valid()) return null
        val image = decode(bytes)
        if (image == null) dropStored(key)
        return image?.takeIf { remember(key, it, valid) }
    }

    /** 归属已经变了：收回刚放进内存的这一张；别人放的同名的不动。 */
    private fun forget(
        key: Key,
        image: ImageBitmap,
    ) {
        synchronized(cache) { if (cache.get(key.memory) === image) cache.remove(key.memory) }
    }

    private class Icon(
        val bytes: ByteArray,
        /** 从磁盘读到的那一份；刚下载的为 null。 */
        val stored: ProductImageDisk.StoredIcon?,
        /** 刚下载的，而且应答头许可存。 */
        val storable: Boolean,
    )

    /** 磁盘上那份；摘要对不上就删掉，按没有处理。 */
    private fun storedIcon(
        key: Key,
        disk: ProductImageDisk,
        name: String,
    ): Icon? {
        val stored = disk.icon(name) ?: return null
        val intact = RequestSigner.sha256Hex(stored.bytes) == key.sha256
        if (!intact) disk.dropIcon(name, stored)
        return if (intact) Icon(stored.bytes, stored, storable = false) else null
    }

    @Suppress("ReturnCount") // 刚好已有、取不到、来源或归属已变、摘要不对或解不出、解码或写盘期间变了、成功
    private suspend fun produceVerified(
        key: Key,
        valid: () -> Boolean,
    ): ImageBitmap? {
        finished(key)?.let { return it }
        val disk = diskFor(key)
        val name = RequestSigner.sha256Hex("${key.sha256}|${key.source}|${key.url}".toByteArray())
        val icon = disk?.let { storedIcon(key, it, name) } ?: fetchIcon(key) ?: return null
        if (!valid()) return null
        val image = if (RequestSigner.sha256Hex(icon.bytes) == key.sha256) decode(icon.bytes) else null
        if (image == null) {
            icon.stored?.let { disk?.dropIcon(name, it) }
            return null
        }
        if (!remember(key, image, valid)) return null
        if (icon.storable && disk?.keepIcon(name, icon.bytes, valid) == false) {
            forget(key, image)
            return null
        }
        return image
    }

    /**
     * 分享页（APP-13s F4 / F6）：取一张图的原始字节，同一套「只取 https、不带凭据、大小上限」与「环境 + 替身许可」核对（取回后来源变了即丢弃）。
     * 不进位图缓存：分享页自己持有这份字节，显示（页内解码）与交给系统分享用的是同一份。
     */
    @Suppress("ReturnCount") // 非 https、来源未知、取不到、来源已变四个出口
    suspend fun loadBytes(url: String): ByteArray? {
        if (!url.startsWith(HTTPS)) return null
        val started = sourceNow()
        if (started == UNKNOWN_SOURCE) return null
        val key = Key(started, url)
        val bytes = downloads.run(key) { fetch(key) } ?: return null
        return bytes.takeIf { sourceNow() == started }
    }

    /**
     * 存相册用的原图（com.couli.app.gallery.GallerySaver）：同一套「只取 https、不带凭据、不跟随跳转」与「环境 + 替身许可」核对，已在磁盘缓存里的
     * 不重新下载。与 [loadBytes] 的不同：上限由调用方给，取不到时带原因；不与别的等待者合并，也不套客户端的整次超时——由调用方限时，
     * 协程取消即断开请求。
     */
    suspend fun loadOriginal(
        url: String,
        maxBytes: Long,
    ): OriginalImage {
        val started = sourceNow()
        if (!url.startsWith(HTTPS) || started == UNKNOWN_SOURCE) return OriginalImage.Failed(OriginalImage.Reason.UNAVAILABLE)
        val image = exchange(Key(started, url), limited = false, failed = ::originalFailure) { it.original(maxBytes) }
        return image?.takeIf { sourceNow() == started } ?: OriginalImage.Failed(OriginalImage.Reason.UNAVAILABLE)
    }

    /** [loadBytes]、[loadOriginal] 取到的内容不是能用的图：磁盘上那份也不能留，否则过期前每次重试都拿到同一份坏数据。 */
    suspend fun dropBroken(url: String) {
        val key = Key(sourceNow(), url)
        withContext(Dispatchers.IO) { url.toHttpUrlOrNull()?.let { diskFor(key)?.drop(diskKey(key, it)) } }
    }

    /** 只有真实来源用磁盘：认得出是真实的才用，其余（假服务）不读不写。 */
    private fun diskFor(key: Key): ProductImageDisk? =
        disk?.takeIf { key.source == RELEASE_SOURCE || key.source.endsWith(REAL_SOURCE_SUFFIX) }

    /** 磁盘条目的键：地址加来源，切环境后不会交出旧来源的图。只在本机用，不会发出去。 */
    private fun diskKey(
        key: Key,
        url: HttpUrl,
    ): HttpUrl = url.newBuilder().addQueryParameter(SOURCE_PARAMETER, key.source).build()

    private suspend fun fetch(key: Key): ByteArray? =
        exchange(key, limited = true, failed = { null }) { if (it.isProductImage()) it.body.bytesWithinLimit() else null }

    private suspend fun fetchIcon(key: Key): Icon? =
        exchange(key, limited = true, failed = { null }) { response ->
            val bytes = if (response.code == OK && response.isProductImage()) response.body.bytesWithinLimit() else null
            bytes?.let { Icon(it, stored = null, storable = !response.cacheControl.noStore) }
        }

    /** 发一次请求（带摘要的不经过磁盘缓存），[read] 在应答所在的线程读内容；断网、超时、读到一半出错都交给 [failed]。[limited] 为 false 时不套客户端的整次超时。 */
    private suspend fun <T> exchange(
        key: Key,
        limited: Boolean,
        failed: (Throwable) -> T?,
        read: (Response) -> T?,
    ): T? {
        val url = key.url.toHttpUrlOrNull() ?: return null
        val store = if (key.sha256 == null) diskFor(key) else null
        val request = Request.Builder().url(url).get()
        if (store != null) request.cacheUrlOverride(diskKey(key, url))
        val call = (store?.client ?: client).newCall(request.build())
        if (!limited) call.timeout().clearTimeout()
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (continuation.isActive) continuation.resume(failed(e))
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        val image = response.isProductImage()
                        val content = response.use { runCatching { read(it) } }
                        if (!continuation.isActive) return
                        // 是图片却没读全或超大：已经写进磁盘的那份也不能留
                        val unusable = content.getOrNull().let { it == null || it is OriginalImage.Failed }
                        if (image && unusable) store?.drop(diskKey(key, url))
                        continuation.resume(content.getOrElse(failed))
                    }
                },
            )
        }
    }

    companion object {
        /** Release 没有替身：来源恒定。 */
        const val RELEASE_SOURCE = "release"

        /** debug / staging 真实来源（没有走假服务）的后缀（[variantImageSource]）。 */
        const val REAL_SOURCE_SUFFIX = "|real"
        private const val UNKNOWN_SOURCE = "(unknown)"
        private const val HTTPS = "https://"
        private const val SVG = ".svg"
        private const val TIMEOUT_SECONDS = 15L
        private const val SOURCE_PARAMETER = "couli_image_source"

        /** 内存上限取最大堆的八分之一、最多 48MB：工程默认值，03 §12 写明待实测后定。 */
        private const val HEAP_SHARE = 8
        private const val MAX_MEMORY_BYTES = 48L * 1024 * 1024
        private const val MAX_EDGE = 1024

        internal fun memoryLimit(maxHeap: Long): Int = minOf(maxHeap / HEAP_SHARE, MAX_MEMORY_BYTES).toInt()

        private fun ImageBitmap.bytes(): Int = asAndroidBitmap().allocationByteCount

        /** 按显示需要降采样解码（在 Default 上）。 */
        internal suspend fun decodeSampled(bytes: ByteArray): ImageBitmap? =
            withContext(Dispatchers.Default) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= MAX_EDGE || bounds.outHeight / (sample * 2) >= MAX_EDGE) sample *= 2
                BitmapFactory
                    .decodeByteArray(
                        bytes,
                        0,
                        bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )?.asImageBitmap()
            }
    }
}

private const val IMAGE = "image"
private const val OK = 200
private const val MAX_BYTES = 5L * 1024 * 1024

/** 可用的商品图应答：成功、是图片、声明的长度不超上限。 */
internal fun Response.isProductImage(): Boolean = isSuccessful && body.contentType()?.type == IMAGE && body.contentLength() <= MAX_BYTES

/** 读出全部字节；没声明长度的读过上限就停，返回 null。 */
private fun ResponseBody.bytesWithinLimit(limit: Long = MAX_BYTES): ByteArray? = if (source().request(limit + 1)) null else bytes()

/** 取原图的结果（[AppProductImages.loadOriginal]）。 */
sealed interface OriginalImage {
    class Ready(
        val bytes: ByteArray,
    ) : OriginalImage

    data class Failed(
        val reason: Reason,
    ) : OriginalImage

    enum class Reason {
        /** 不是 https、断网、服务端拒绝、读到一半出错，或等待期间切了环境。 */
        UNAVAILABLE,

        /** 连接或读取太久没有动静。 */
        TIMEOUT,

        /** 声明的长度或实际内容超过上限。 */
        TOO_LARGE,

        /** 应答不是图片。 */
        NOT_IMAGE,
    }
}

private fun Response.original(limit: Long): OriginalImage =
    when {
        !isSuccessful -> OriginalImage.Failed(OriginalImage.Reason.UNAVAILABLE)
        body.contentType()?.type != IMAGE -> OriginalImage.Failed(OriginalImage.Reason.NOT_IMAGE)
        body.contentLength() > limit -> OriginalImage.Failed(OriginalImage.Reason.TOO_LARGE)
        else -> body.bytesWithinLimit(limit)?.let(OriginalImage::Ready) ?: OriginalImage.Failed(OriginalImage.Reason.TOO_LARGE)
    }

/** OkHttp 的连接 / 读取超时都是 InterruptedIOException。 */
private fun originalFailure(error: Throwable): OriginalImage =
    OriginalImage.Failed(if (error is InterruptedIOException) OriginalImage.Reason.TIMEOUT else OriginalImage.Reason.UNAVAILABLE)
