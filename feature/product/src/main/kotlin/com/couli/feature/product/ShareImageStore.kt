package com.couli.feature.product

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 取一张分享素材的原始字节（App 给：经 App 的图片客户端取 https 图片；失败为 null）。 */
fun interface ShareImageFetcher {
    suspend fun fetch(url: String): ByteArray?

    /** 取回的字节解不出图：不留在缓存里，重试时重新下载。 */
    suspend fun discard(url: String) = Unit
}

/** 一张素材在本页的状态：[bytes] 是取回的原始字节（显示与交给系统分享的是同一份），[image] 是解码后的显示图。 */
sealed interface ShareImageEntry<out T> {
    data object Loading : ShareImageEntry<Nothing>

    data object Failed : ShareImageEntry<Nothing>

    class Ready<T>(
        val bytes: ByteArray,
        val image: T,
    ) : ShareImageEntry<T>
}

/**
 * 分享页的素材缓存（APP-13s F4 / F6）：页面实例私有，按地址保存取回的原始字节与解码结果。网格、大图预览显示的就是这份字节解出来的图，
 * 交给系统分享时写临时文件的也是这份字节（不另取、不重新编码）。单张失败可重试；页面离开后不再写入。
 * [decode] 由页面给（生产按显示需要降采样解码成 ImageBitmap；单测给假解码）。只在主线程调用。
 */
class ShareImageStore<T>(
    private val fetcher: ShareImageFetcher,
    private val decode: suspend (ByteArray) -> T?,
    private val scope: CoroutineScope,
) {
    private val mutableEntries = MutableStateFlow<Map<String, ShareImageEntry<T>>>(emptyMap())
    val entries: StateFlow<Map<String, ShareImageEntry<T>>> = mutableEntries.asStateFlow()
    private val waiting = mutableMapOf<String, CompletableDeferred<Unit>>()
    private var closed = false

    /** 开始加载这些地址（已在加载或已就绪的不重复）。 */
    fun request(urls: List<String>) {
        urls.distinct().forEach { url -> if (mutableEntries.value[url] == null) load(url) }
    }

    /** 单张重试（只对失败的）。 */
    fun retry(url: String) {
        if (mutableEntries.value[url] is ShareImageEntry.Failed) load(url)
    }

    fun isReady(url: String): Boolean = mutableEntries.value[url] is ShareImageEntry.Ready<*>

    /** 已就绪的原始字节；没有就绪为 null。 */
    fun bytes(url: String): ByteArray? = (mutableEntries.value[url] as? ShareImageEntry.Ready<*>)?.bytes

    /** 等这些地址都有结果（就绪或失败；失败的先重试一次），返回各自的字节（失败为 null），顺序同 [urls]。 */
    suspend fun await(urls: List<String>): List<ByteArray?> {
        urls.forEach { url ->
            when (mutableEntries.value[url]) {
                null -> load(url)
                is ShareImageEntry.Failed -> load(url)
                else -> Unit
            }
        }
        urls.forEach { url -> waiting[url]?.await() }
        return urls.map(::bytes)
    }

    /** 页面离开：之后到达的结果不再写入。 */
    fun close() {
        closed = true
        waiting.values.forEach { it.complete(Unit) }
        waiting.clear()
    }

    private fun load(url: String) {
        if (closed) return
        mutableEntries.value = mutableEntries.value + (url to ShareImageEntry.Loading)
        val done = CompletableDeferred<Unit>()
        waiting[url] = done
        scope.launch {
            val bytes = runCatching { fetcher.fetch(url) }.getOrNull()
            val image = bytes?.let { runCatching { decode(it) }.getOrNull() }
            if (bytes != null && image == null) runCatching { fetcher.discard(url) }
            if (!closed) {
                val entry = if (bytes != null && image != null) ShareImageEntry.Ready(bytes, image) else ShareImageEntry.Failed
                mutableEntries.value = mutableEntries.value + (url to entry)
            }
            if (waiting[url] === done) waiting.remove(url)
            done.complete(Unit)
        }
    }
}
