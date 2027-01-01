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
 *
 * 带摘要的图标（[icon]、[keepIcon]）不走上面这份缓存，单独放一个子目录：由加载器在核对通过之后自己写。
 */
internal class ProductImageDisk(
    base: OkHttpClient,
    cacheDir: () -> File,
    /** 把图标内容写进临时文件（单测替换：写到一半出错、写得慢）。 */
    private val write: (File, ByteArray) -> Unit = File::writeBytes,
) {
    val directory: File by lazy { File(cacheDir(), DIRECTORY) }

    private val cache: Cache by lazy {
        // 日志被系统删掉后，剩下的图片文件 OkHttp 既不认也不计入上限，只会白占空间
        if (JOURNALS.none { File(directory, it).exists() }) {
            val leftovers = directory.listFiles().orEmpty().filter { it.name != ICONS }
            leftovers.forEach(File::deleteRecursively)
        }
        Cache(directory, MAX_DISK_BYTES)
    }

    private val icons: File get() = File(directory, ICONS)

    /** 图标的读、写、改名、淘汰、删除一次只做一件。 */
    private val iconLock = Any()

    /** 每个名字最近一次写入是第几次写；这次启动之后没写过的为 0。与 [iconLock] 同一把锁。 */
    private val iconWrites = HashMap<String, Int>()
    private var writeCount = 0

    /** 从磁盘读到的一份图标；[write] 认的是哪一次写入的，内容相同、重新写过的也算另一份。 */
    class StoredIcon internal constructor(
        val bytes: ByteArray,
        internal val write: Int,
    )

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
            synchronized(iconLock) { icons.deleteRecursively() }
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

    /** 存过的图标；没有、读不出为 null。用之前照样要核对摘要。 */
    fun icon(name: String): StoredIcon? =
        synchronized(iconLock) {
            runCatching {
                File(icons, name).takeIf(File::isFile)?.let { file ->
                    file.setLastModified(System.currentTimeMillis())
                    StoredIcon(file.readBytes(), iconWrites[name] ?: 0)
                }
            }.getOrNull()
        }

    /**
     * 存一张核对过的图标：先写临时文件再改名，不会留下半张；总量超了从最久没用的删起。[valid] 是这份归属还作不作数：改名前、后各核对一次，
     * 不作数就不留自己写的这份（别人先存好的同名图标不动），返回 false。写不下只是没存上，不算失效。
     */
    fun keepIcon(
        name: String,
        bytes: ByteArray,
        valid: () -> Boolean = { true },
    ): Boolean =
        synchronized(iconLock) {
            runCatching {
                icons.mkdirs()
                val file = File(icons, name)
                val part = File.createTempFile(name, null, icons)
                try {
                    write(part, bytes)
                    val kept = valid() && part.renameTo(file)
                    if (kept) {
                        iconWrites[name] = ++writeCount
                        evictIcons()
                    }
                    valid().also { if (kept && !it) file.delete() }
                } finally {
                    part.delete()
                }
            }.getOrElse { valid() }
        }

    private fun evictIcons() {
        icons.listFiles().orEmpty().sortedByDescending(File::lastModified).fold(0L) { total, file ->
            (total + file.length()).also { if (it > MAX_ICON_BYTES) file.delete() }
        }
    }

    /** 删掉读出来发现不能用的那份图标 [read]；读完之后有人重新写过（哪怕内容一样）就不动。 */
    fun dropIcon(
        name: String,
        read: StoredIcon,
    ) {
        synchronized(iconLock) {
            if ((iconWrites[name] ?: 0) == read.write) runCatching { File(icons, name).delete() }
        }
    }

    companion object {
        const val DIRECTORY = "product_images"

        /** 工程默认值，03 §12 写明上限待按设备存储实测后定。 */
        private const val MAX_DISK_BYTES = 100L * 1024 * 1024
        private const val ICONS = "icons"

        /** 图标每张几 KB，工程默认值。 */
        private const val MAX_ICON_BYTES = 10L * 1024 * 1024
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
