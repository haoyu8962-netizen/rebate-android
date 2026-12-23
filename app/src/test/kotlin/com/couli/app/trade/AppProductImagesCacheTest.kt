package com.couli.app.trade

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.AndroidMeSystem
import com.couli.core.network.DeviceCredentials
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 商品图的本机缓存（规划/03 §4.3、§12，AC-S1-137）：真实 TLS 的 MockWebServer（磁盘条目按 https 存证书信息，用明文服务测不出这一段）。
 * 每个用例的服务应答由 [respond] 给，请求数看 [requests]。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每条验收一个用例
class AppProductImagesCacheTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val canceled = CountDownLatch(1)

    /** 解码所在的线程名。 */
    private val decodeThreads = CopyOnWriteArraySet<String>()

    @Volatile
    private var respond: (RecordedRequest) -> MockResponse = { cacheable() }

    @Volatile
    private var source = REAL

    private val directory get() = File(context.cacheDir, "product_images")
    private val requests get() = server.requestCount

    @Before
    fun setUp() {
        directory.deleteRecursively()
        server.useHttps(TestTls.server.socketFactory, false)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = respond(request)
            }
        server.start(LOOPBACK, 0)
    }

    @After
    fun tearDown() {
        server.shutdown()
        directory.deleteRecursively()
    }

    private fun http(): OkHttpClient =
        OkHttpClient
            .Builder()
            // 开发机可能开着系统代理，本机域名不能走它
            .proxy(Proxy.NO_PROXY)
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> = listOf(LOOPBACK)
                },
            ).sslSocketFactory(TestTls.client.socketFactory, TestTls.trust)
            .eventListener(
                object : EventListener() {
                    override fun canceled(call: Call) = canceled.countDown()
                },
            ).build()

    private fun loader(
        http: OkHttpClient = http(),
        memoryLimit: Int = MB,
        decode: suspend (ByteArray) -> ImageBitmap? = { ImageBitmap(1, 1) },
    ) = AppProductImages(http, source = { source }, cacheDir = { context.cacheDir }, memoryLimit = memoryLimit) {
        decodeThreads += Thread.currentThread().name
        decode(it)
    }

    private fun url(path: String = "1.png") = "https://$HOST:${server.port}/p/$path"

    private fun image(bytes: ByteArray = PNG): MockResponse =
        MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(bytes))

    private fun cacheable(bytes: ByteArray = PNG): MockResponse = image(bytes).setHeader("Cache-Control", "max-age=86400")

    private fun noStore(bytes: ByteArray = PNG): MockResponse = image(bytes).setHeader("Cache-Control", "no-store")

    /** 磁盘上的图片条目（不含 OkHttp 自己的日志文件）。 */
    private fun entries(): List<File> = directory.listFiles().orEmpty().filterNot { it.name.startsWith("journal") }

    private fun AppProductImages.get(path: String = "1.png") = runBlocking { load(url(path)) }

    // ---------------------------------------------------------------- 磁盘

    @Test
    fun aNewLoaderOnTheSameDirectoryDoesNotDownloadAgain() {
        assertNotNull(loader().get())
        assertEquals(1, requests)

        assertNotNull("冷启动后从磁盘取", loader().get())
        assertEquals("没有第二次请求", 1, requests)
    }

    @Test
    fun theDiskBelongsToTheImageClientOnly() {
        val base = http()
        assertNotNull(loader(base).get())
        assertNull("接口用的客户端没有挂上磁盘缓存", base.cache)
        assertTrue(entries().isNotEmpty())
    }

    @Test
    fun aNoStoreImageIsShownButNeverWritten() {
        respond = { noStore() }
        assertNotNull(loader().get())
        assertEquals(emptyList<File>(), entries())
        assertNotNull(loader().get())
        assertEquals("每次冷启动都重新取", 2, requests)
    }

    @Test
    fun aFailureResponseWithCacheHeadersIsNotRemembered() {
        val failures =
            listOf(
                MockResponse().setResponseCode(404).setHeader("Content-Type", "image/png").setBody("gone"),
                MockResponse().setHeader("Content-Type", "text/html").setBody("busy"),
            )
        failures.forEachIndexed { index, failure ->
            val path = "$index.png"
            respond = { failure.clone().setHeader("Cache-Control", "max-age=86400") }
            val images = loader()
            assertNull(images.get(path))
            respond = { cacheable() }
            assertNotNull("服务恢复后马上能取到", images.get(path))
        }
        assertEquals(failures.size * 2, requests)
    }

    @Test
    fun anImageThatCannotBeDecodedIsFetchedAgain() {
        respond = { cacheable(BROKEN) }
        val images = loader(decode = { bytes -> ImageBitmap(1, 1).takeIf { !bytes.contentEquals(BROKEN) } })
        assertNull(images.get())
        respond = { cacheable() }
        assertNotNull("坏图没有留在磁盘上", images.get())
        assertEquals(2, requests)
    }

    @Test
    fun aFakeServiceSourceNeitherReadsNorWritesTheDisk() {
        assertNotNull(loader().get())
        val written = entries().map { it.name to it.lastModified() }.toSet()
        assertTrue(written.isNotEmpty())

        source = MOCK
        assertNotNull(loader().get())
        assertEquals("没有读真实来源留下的图", 2, requests)
        assertNotNull(loader().get("other.png"))
        assertEquals("没有写", written, entries().map { it.name to it.lastModified() }.toSet())
    }

    @Test
    fun anImageOfTheOldSourceNeverShowsUpInTheNewOne() {
        val images = loader()
        val old = images.get()
        assertNotNull(old)

        source = OTHER_REAL
        val other = images.get()
        assertNotNull(other)
        assertFalse("内存里的旧图不再交出", old === other)
        assertEquals("磁盘里的旧图也不交出", 2, requests)
        assertNotNull(loader().get())
        assertEquals("新来源自己的磁盘条目可用", 2, requests)
    }

    @Test
    fun switchingTheSourceWhileDownloadingDropsTheResult() {
        respond = {
            source = OTHER_REAL
            cacheable()
        }
        val images = loader()
        assertNull(images.get())
        assertEquals(0, images.memoryBytes)
        respond = { cacheable() }
        assertNotNull(images.get())
        assertEquals(2, requests)
    }

    // ---------------------------------------------------------------- 清除缓存（AC-S1-137）

    private object Device : DeviceCredentials {
        override val deviceId: String = "device-fixture-ABC123"
        override val installSecret: String = "install-fixture"
    }

    @Test
    fun clearingTheCacheFreesTheDiskAndTheSameLoaderKeepsWriting() {
        val big = ByteArray(BIG) { it.toByte() }
        respond = { cacheable(big) }
        val images = loader()
        val system = AndroidMeSystem(context, permissions = null, device = Device, images = images)
        assertNotNull(images.get())
        val before = checkNotNull(system.cacheBytes())
        assertTrue("图片计入大小", before >= BIG)

        assertTrue(system.clearCache())

        assertTrue("大小变小", checkNotNull(system.cacheBytes()) < before - BIG / 2)
        assertEquals(emptyList<File>(), entries())
        assertEquals(0, images.memoryBytes)

        assertNotNull("清除后照常加载", images.get())
        assertEquals("重新下载", 2, requests)
        assertTrue("重新写入磁盘", entries().sumOf { it.length() } >= BIG)
        assertNotNull(loader().get())
        assertEquals("清除后写入的条目，重开仍然可用", 2, requests)
    }

    @Test
    fun clearingBeforeAnyImageWasLoadedInThisProcessAlsoFreesTheDisk() {
        assertNotNull(loader().get())
        assertTrue(entries().isNotEmpty())
        assertTrue(AndroidMeSystem(context, permissions = null, device = Device, images = loader()).clearCache())
        assertEquals(emptyList<File>(), entries())
    }

    @Test
    fun aDirectoryRemovedByTheSystemIsRebuilt() {
        val images = loader()
        assertNotNull(images.get())
        // 系统空间不足时会直接删应用的缓存文件
        directory.deleteRecursively()
        assertNotNull(images.get("2.png"))
        assertTrue("目录重新建出", entries().isNotEmpty())

        val perImage = entries().size
        assertNotNull(loader().get("3.png"))
        assertEquals("日志丢了的旧文件不占着空间", perImage, entries().size)
        assertNotNull(loader().get("3.png"))
        assertEquals(3, requests)
    }

    // ---------------------------------------------------------------- 内存

    @Test
    fun memoryIsBoundedByBitmapBytes() {
        // 100 × 100 的 ARGB 位图 40,000 字节，上限放得下两张
        val images = loader(memoryLimit = 100_000, decode = { ImageBitmap(100, 100) })
        respond = { noStore() }
        val first = images.get("a.png")
        assertSame(first, images.get("a.png"))
        assertEquals(40_000, images.memoryBytes)
        images.get("b.png")
        images.get("c.png")
        assertEquals("总字节不超上限", 80_000, images.memoryBytes)
        assertEquals(3, requests)
        images.get("c.png")
        assertEquals("新的还在", 3, requests)
        images.get("a.png")
        assertEquals("最久没用的已淘汰", 4, requests)
    }

    @Test
    fun anImageLargerThanTheLimitIsShownWithoutPushingOthersOut() {
        val images =
            loader(memoryLimit = 50_000, decode = { bytes ->
                if (bytes.size == 1) ImageBitmap(200, 200) else ImageBitmap(100, 100)
            })
        respond = { request -> noStore(if (request.path == "/p/huge.png") ByteArray(1) else PNG) }
        val small = images.get("small.png")
        assertNotNull("照常显示", images.get("huge.png"))
        assertEquals(40_000, images.memoryBytes)
        assertSame("别的图没有被挤掉", small, images.get("small.png"))
    }

    @Test
    fun theMemoryLimitIsAnEighthOfTheHeapUpTo48Megabytes() {
        assertEquals(32 * MB, AppProductImages.memoryLimit(256L * MB))
        assertEquals(48 * MB, AppProductImages.memoryLimit(512L * MB))
        assertEquals(48 * MB, AppProductImages.memoryLimit(Long.MAX_VALUE))
    }

    // ---------------------------------------------------------------- 并发合并

    /** 服务端扣住应答，直到放开 [release]；[arrived] 在收到请求时放开。 */
    private class Held(
        answer: () -> MockResponse,
    ) {
        private val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val respond: (RecordedRequest) -> MockResponse = {
            arrived.countDown()
            release.await(WAIT_SECONDS, TimeUnit.SECONDS)
            answer()
        }

        fun awaitRequest() = assertTrue("请求已到服务端", arrived.await(WAIT_SECONDS, TimeUnit.SECONDS))
    }

    /** 同时发起 [CALLERS] 个加载：UNDISPATCHED 让每一个都先登记为等待者再继续。 */
    private fun CoroutineScope.callers(images: AppProductImages): List<Deferred<ImageBitmap?>> =
        List(CALLERS) { async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { images.load(url()) } }

    @Test
    fun concurrentLoadsOfOneAddressShareOneDownload() {
        val held = Held { noStore() }
        respond = held.respond
        val images = loader()
        runBlocking {
            val loads = callers(images)
            val bytes = async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { images.loadBytes(url()) }
            held.awaitRequest()
            loads.first().cancelAndJoin()
            held.release.countDown()
            val results = loads.drop(1).awaitAll()
            assertNotNull("取消一个不影响其余", results.first())
            results.forEach { assertSame("同一次解码的结果", results.first(), it) }
            assertArrayEquals("分享页取同一地址也并进来", PNG, bytes.await())
        }
        assertEquals(1, requests)
        assertEquals("请求没有被取消", 1L, canceled.count)
    }

    @Test
    fun theRequestIsCanceledOnlyWhenEveryoneGaveUp() {
        val held = Held { cacheable() }
        respond = held.respond
        val images = loader()
        runBlocking {
            val loads = callers(images)
            held.awaitRequest()
            loads.dropLast(1).forEach { it.cancelAndJoin() }
            assertFalse("还有人在等，不取消", canceled.await(SHORT_MILLIS, TimeUnit.MILLISECONDS))
            loads.last().cancelAndJoin()
            assertTrue("全部取消才取消请求", canceled.await(WAIT_SECONDS, TimeUnit.SECONDS))
        }
        held.release.countDown()
        respond = { cacheable() }
        assertNotNull("之后再加载重新请求", images.get())
        assertEquals(2, requests)
    }

    @Test
    fun aFailureReachesEveryCallerAndTheNextLoadRetries() {
        val held = Held { MockResponse().setResponseCode(500) }
        respond = held.respond
        val images = loader()
        runBlocking {
            val loads = callers(images)
            held.awaitRequest()
            held.release.countDown()
            assertEquals(List(CALLERS) { null }, loads.awaitAll())
        }
        assertEquals(1, requests)
        respond = { cacheable() }
        assertNotNull(images.get())
        assertEquals("失败没有被缓存", 2, requests)
    }

    // ---------------------------------------------------------------- 线程、原始字节与默认解码

    @Test
    fun readingAndDecodingStayOffTheCallerThread() {
        val readers = CopyOnWriteArraySet<String>()
        val http =
            http()
                .newBuilder()
                .addInterceptor { chain ->
                    readers += Thread.currentThread().name
                    chain.proceed(chain.request())
                }.build()
        assertNotNull(loader(http).get())
        assertNotNull("第二次走磁盘", loader(http).get())
        assertEquals(1, requests)
        val caller = Thread.currentThread().name
        assertTrue(readers.isNotEmpty() && caller !in readers)
        assertTrue(decodeThreads.isNotEmpty() && caller !in decodeThreads)
    }

    /** 存相册的原图：可用的留在磁盘上、下次不重新下载；超过上限的不留。 */
    @Test
    fun loadOriginalReusesTheDiskButNeverKeepsAnOversizedImage() {
        val big = ByteArray(BIG) { it.toByte() }
        // 不带长度，只能边读边判
        respond = { cacheable(big).removeHeader("Content-Length") }
        val refused = runBlocking { loader().loadOriginal(url(), BIG - 1L) }
        assertEquals(OriginalImage.Failed(OriginalImage.Reason.TOO_LARGE), refused)
        assertEquals(emptyList<File>(), entries())
        repeat(2) { round ->
            val image = runBlocking { loader().loadOriginal(url(), BIG.toLong()) }
            assertTrue("第 ${round + 1} 次：$image，请求 $requests 次", image is OriginalImage.Ready)
        }
        assertEquals("第三次走磁盘", 2, requests)
    }

    @Test
    fun loadBytesKeepsTheFiveMegabyteLimit() {
        val images = loader()
        val allowed = ByteArray(MAX_BYTES)
        respond = { cacheable(allowed) }
        assertArrayEquals(allowed, runBlocking { images.loadBytes(url("ok.png")) })

        val tooLarge = ByteArray(MAX_BYTES + 1)
        respond = { cacheable(tooLarge) }
        assertNull("声明了长度", runBlocking { images.loadBytes(url("large.png")) })
        respond = {
            MockResponse()
                .setHeader("Content-Type", "image/png")
                .setHeader("Cache-Control", "max-age=86400")
                .setChunkedBody(Buffer().write(tooLarge), CHUNK)
        }
        assertNull("没声明长度", runBlocking { images.loadBytes(url("chunked.png")) })

        respond = { cacheable() }
        assertArrayEquals("超大的没有留在磁盘上", PNG, runBlocking { images.loadBytes(url("large.png")) })
        assertArrayEquals(PNG, runBlocking { images.loadBytes(url("chunked.png")) })
        assertEquals("原始字节不进位图缓存", 0, images.memoryBytes)
    }

    @Test
    fun theDefaultDecoderReadsAnImageComingFromTheDisk() {
        val png =
            ByteArrayOutputStream().use {
                Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
                it.toByteArray()
            }
        respond = { cacheable(png) }
        repeat(2) {
            val image = AppProductImages(http(), cacheDir = { context.cacheDir }).get()
            assertEquals(4 to 3, image?.let { shown -> shown.width to shown.height })
        }
        assertEquals("正式包的来源也用磁盘", 1, requests)
    }

    private companion object {
        const val HOST = "img.example.test"
        const val REAL = "test|real"
        const val OTHER_REAL = "prod|real"
        const val MOCK = "test|mock"
        const val CALLERS = 10
        const val WAIT_SECONDS = 10L
        const val SHORT_MILLIS = 300L
        const val MB = 1024 * 1024
        const val MAX_BYTES = 5 * MB
        const val BIG = 200_000
        const val CHUNK = 64 * 1024
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
        val BROKEN = byteArrayOf(0, 1, 2)
    }
}
