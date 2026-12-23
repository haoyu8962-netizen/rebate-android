package com.couli.app.trade

import java.io.File
import okhttp3.Cache
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okio.IOException

/**
 * 商品图的磁盘缓存（规划/03 §4.3、§12）：OkHttp 自己的缓存，存不存、存多久听响应头；只挂在图片专用的 [client] 上，接口请求不经过它。
 * 目录在应用缓存目录下，设置页的大小统计与系统的「清除缓存」都算得到它。
 */
internal class ProductImageDisk(
    base: OkHttpClient,
    cacheDir: () -> File,
) {
    val directory: File by lazy { File(cacheDir(), DIRECTORY) }

    private val cache: Cache by lazy {
        // 日志被系统删掉后，剩下的图片文件 OkHttp 既不认也不计入上限，只会白占空间
        if (JOURNALS.none { File(directory, it).exists() }) directory.deleteRecursively()
        Cache(directory, MAX_DISK_BYTES)
    }

    val client: OkHttpClient by lazy {
        base
            .newBuilder()
            .cache(cache)
            .addNetworkInterceptor(::keepImagesOnly)
            .build()
    }

    /**
     * 清空。经 [Cache.evictAll] 而不是直接删目录：OkHttp 一直握着打开的日志文件，目录被删后新写入的条目记不进日志，下次启动就全丢了。
     */
    @Suppress("SwallowedException") // 清不掉只需报失败
    fun clear(): Boolean =
        try {
            cache.evictAll()
            true
        } catch (error: IOException) {
            false
        }

    /** 删掉一个条目（内容读不全、解不出）：否则在它过期前每次都会从磁盘拿到同一份坏数据。 */
    fun drop(key: HttpUrl) {
        runCatching {
            val urls = cache.urls()
            while (urls.hasNext()) if (urls.next() == key.toString()) urls.remove()
        }
    }

    companion object {
        const val DIRECTORY = "product_images"

        /** 工程默认值，03 §12 写明上限待按设备存储实测后定。 */
        private const val MAX_DISK_BYTES = 100L * 1024 * 1024
        private val JOURNALS = listOf("journal", "journal.bkp")

        private const val CACHE_CONTROL = "Cache-Control"
        private const val NO_STORE = "no-store"
        private const val NOT_MODIFIED = 304

        /** 带缓存头的错误页、非图片、超大文件不落盘：失败不缓存，下一次能重试。304 是在确认已有的条目，原样放过。 */
        private fun keepImagesOnly(chain: Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            return if (response.code == NOT_MODIFIED || response.isProductImage()) {
                response
            } else {
                response.newBuilder().header(CACHE_CONTROL, NO_STORE).build()
            }
        }
    }
}
