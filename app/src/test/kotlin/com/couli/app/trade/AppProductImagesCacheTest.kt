package com.couli.app.trade

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.AndroidMeSystem
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.RequestSigner
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
import okhttp3.Response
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
import org.junit.Assert.assertNotSame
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

    // ---------------------------------------------------------------- 带摘要的下发图标（BR-TEXT-24 / 30）

    private fun AppProductImages.verified(
        bytes: ByteArray = PNG,
        path: String = "icon.png",
    ) = runBlocking { loadVerified(url(path), RequestSigner.sha256Hex(bytes)) }

    @Test
    fun aVerifiedIconIsShownAndKept() {
        val images = loader()
        val icon = images.verified()
        assertNotNull(icon)
        assertSame(icon, images.verified())
        assertNotNull("重开从磁盘取，照样核对", loader().verified())
        assertEquals(1, requests)
    }

    @Test
    fun anIconThatDoesNotMatchItsDigestIsNeverShown() {
        respond = { cacheable(byteArrayOf(1, 2, 3)) }
        val images = loader()
        assertNotNull("同一地址不核对摘要时能解出来", images.get("icon.png"))
        assertNull("内存里没核对过的那张不能顶替", images.verified())
        assertEquals("对不上的不留在磁盘上", emptyList<File>(), icons())
        val before = requests
        assertNotNull(loader().get("icon.png"))
        assertEquals("同一地址的商品图有自己的一份，不受影响", before, requests)
        respond = { cacheable() }
        assertNotNull("服务恢复后马上能取到", images.verified())
    }

    /** 图标目录里的文件，含还没改名的临时文件。 */
    private fun icons(): List<File> = File(directory, "icons").listFiles().orEmpty().toList()

    /** 磁盘上存好一张图标和同一地址的商品图，然后服务端不再给图。 */
    private fun keepAnIconAndAnOrdinaryImage() {
        val images = loader()
        assertNotNull(images.verified())
        assertNotNull(images.get("icon.png"))
        assertEquals(1, icons().size)
        respond = { MockResponse().setResponseCode(503) }
    }

    private fun assertTheOrdinaryImageIsStillOnTheDisk() {
        val before = requests
        assertNotNull(loader().get("icon.png"))
        assertEquals("商品图从磁盘取，没有重新下载", before, requests)
    }

    /** 磁盘上那份内容变了（摘要对不上）：删掉这个图标文件，别的图片不动；服务恢复后重新取、重新存。 */
    @Test
    fun aDamagedIconFileIsDeletedAndNothingElse() {
        keepAnIconAndAnOrdinaryImage()
        icons().single().writeBytes(BROKEN)
        assertNull(loader().verified())
        assertEquals(emptyList<File>(), icons())
        assertTheOrdinaryImageIsStillOnTheDisk()
        respond = { cacheable() }
        assertNotNull(loader().verified())
        assertArrayEquals(PNG, icons().single().readBytes())
    }

    /** 摘要对得上但解不开：同样只删这个图标文件。 */
    @Test
    fun anIconFileThatCannotBeDecodedIsDeletedAndNothingElse() {
        keepAnIconAndAnOrdinaryImage()
        assertNull(loader(decode = { null }).verified())
        assertEquals(emptyList<File>(), icons())
        assertTheOrdinaryImageIsStillOnTheDisk()
    }

    /** 写进磁盘的那一刻归属变了：不交出，内存和磁盘都不留。 */
    @Test
    fun anIconWhoseOwnerChangesWhileItIsWrittenIsKeptNowhere() {
        val images = loader()
        val changed = AtomicBoolean()
        val icon =
            runBlocking {
                images.loadVerified(url("icon.png"), RequestSigner.sha256Hex(PNG)) {
                    if (icons().isNotEmpty()) changed.set(true)
                    changed.get()
                }
            }
        assertTrue("归属确实在写盘时变了", changed.get())
        assertNull(icon)
        assertEquals(0, images.memoryBytes)
        assertEquals(emptyList<File>(), icons())
    }

    /** 新旧两个身份同时在取同一张图标，旧的写盘时身份已换、新的刚好存完：旧的只收回自己那份，新的内存和磁盘都还在。 */
    @Test
    fun anOlderOwnerNeverRemovesTheIconANewerOwnerJustKept() {
        val arrived = List(2) { CountDownLatch(1) }
        val released = List(2) { CountDownLatch(1) }
        val count = AtomicInteger()
        respond = {
            val order = count.getAndIncrement()
            arrived.getOrNull(order)?.countDown()
            released.getOrNull(order)?.await(WAIT_SECONDS, TimeUnit.SECONDS)
            cacheable()
        }
        val images = loader()
        val sha256 = RequestSigner.sha256Hex(PNG)
        val changed = AtomicBoolean()
        val newerDone = CountDownLatch(1)
        // 旧身份的文件一出现在磁盘上，就让新身份那份做完（写入是串行的话等不到，到点继续）
        val olderOwner = {
            if (icons().isNotEmpty() && changed.compareAndSet(false, true)) {
                released[1].countDown()
                newerDone.await(BODY_SECONDS, TimeUnit.SECONDS)
            }
            if (changed.get()) "user-two" else "user-one"
        }
        runBlocking {
            val older = async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { images.loadVerified(url("icon.png"), sha256, olderOwner) }
            assertTrue(arrived[0].await(WAIT_SECONDS, TimeUnit.SECONDS))
            val newer =
                async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
                    images.loadVerified(url("icon.png"), sha256) { "user-two" }.also { newerDone.countDown() }
                }
            assertTrue(arrived[1].await(WAIT_SECONDS, TimeUnit.SECONDS))
            released[0].countDown()
            assertNull("旧身份的不交出", older.await())
            val kept = newer.await()
            assertNotNull(kept)
            assertEquals("磁盘上是新身份那份", listOf(PNG.toList()), icons().map { it.readBytes().toList() })
            assertSame("内存里也是", kept, images.loadVerified(url("icon.png"), sha256) { "user-two" })
        }
        assertEquals(2, requests)
    }

    /** 每次网络读完、请求结束时，磁盘上有哪些条目。 */
    private fun watched(
        seen: MutableCollection<String>,
        headers: CountDownLatch = CountDownLatch(1),
    ): OkHttpClient =
        http()
            .newBuilder()
            .eventListener(
                object : EventListener() {
                    override fun responseHeadersEnd(
                        call: Call,
                        response: Response,
                    ) = headers.countDown()

                    override fun responseBodyEnd(
                        call: Call,
                        byteCount: Long,
                    ) = look()

                    override fun callEnd(call: Call) = look()

                    private fun look() {
                        seen += entries().map { it.name }
                    }
                },
            ).build()

    @Test
    fun anIconThatFailsItsCheckNeverTouchesTheDisk() {
        respond = { cacheable(byteArrayOf(1, 2, 3)) }
        val seen = CopyOnWriteArraySet<String>()
        assertNull(loader(watched(seen)).verified())
        assertEquals(1, requests)
        assertEquals("没核对过的内容从头到尾都不在磁盘上", emptySet<String>(), seen.toSet())
        assertEquals(emptyList<File>(), entries())
    }

    @Test
    fun anIconStillDownloadingIsNotOnTheDisk() {
        respond = { cacheable().setBodyDelay(BODY_SECONDS, TimeUnit.SECONDS) }
        val headers = CountDownLatch(1)
        val images = loader(watched(CopyOnWriteArraySet(), headers))
        runBlocking {
            val icon =
                async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { images.loadVerified(url("icon.png"), RequestSigner.sha256Hex(PNG)) }
            assertTrue("应答头已到，正文还没到", headers.await(WAIT_SECONDS, TimeUnit.SECONDS))
            Thread.sleep(SHORT_MILLIS)
            assertEquals("这时进程结束也不留下没核对的内容", emptyList<File>(), entries())
            icon.cancelAndJoin()
        }
        Thread.sleep(SHORT_MILLIS)
        assertEquals("中途取消也一样", emptyList<File>(), entries())
        assertEquals(0, images.memoryBytes)
    }

    @Test
    fun anIconDecodedAfterTheSourceChangedIsNotStored() {
        val images =
            loader(decode = {
                source = OTHER_REAL
                ImageBitmap(1, 1)
            })
        assertNull(images.verified())
        assertEquals(0, images.memoryBytes)
        assertEquals(emptyList<File>(), entries())
    }

    /** 商品图照旧落盘，不受同一地址正在下载的图标影响。 */
    @Test
    fun anOrdinaryImageIsStillKeptWhileAnIconOfTheSameAddressDownloads() {
        val held = Held { cacheable() }
        respond = held.respond
        val images = loader()
        runBlocking {
            val icon =
                async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { images.loadVerified(url("icon.png"), RequestSigner.sha256Hex(PNG)) }
            held.awaitRequest()
            val ordinary = async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { images.load(url("icon.png")) }
            held.release.countDown()
            assertNotNull(icon.await())
            assertNotNull(ordinary.await())
        }
        val before = requests
        assertNotNull(loader().get("icon.png"))
        assertEquals("重开从磁盘取", before, requests)
    }

    /** 地址自己带 #摘要 的商品图，和核对过的图标不是同一份。 */
    @Test
    fun anAddressWithAFragmentIsNeverTakenForACheckedIcon() {
        val fragment = "icon.png#" + RequestSigner.sha256Hex(PNG)
        respond = { cacheable(byteArrayOf(1, 2, 3)) }
        val images = loader()
        assertNotNull(images.get(fragment))
        assertNull("没核对过的那张不能当图标用", images.verified())
        respond = { cacheable() }
        assertNotNull(images.verified())
    }

    /** 先核对过图标，再按带 #摘要 的地址取商品图：各取各的。 */
    @Test
    fun aCheckedIconIsNotHandedOutForAnAddressWithAFragment() {
        val images = loader()
        val icon = images.verified()
        assertNotNull(icon)
        val ordinary = images.get("icon.png#" + RequestSigner.sha256Hex(PNG))
        assertNotNull(ordinary)
        assertNotSame(icon, ordinary)
    }

    @Test
    fun aNoStoreIconIsShownButNeverWritten() {
        respond = { noStore() }
        assertNotNull(loader().verified())
        assertEquals(emptyList<File>(), entries())
    }

    /** 先存图标、后第一次用到商品图缓存，图标还在；清除缓存时两样一起删。 */
    @Test
    fun aKeptIconStaysUntilTheCacheIsCleared() {
        val images = loader()
        assertNotNull(images.verified())
        assertNotNull(images.get())
        assertNotNull(loader().verified())
        assertEquals("图标没有重新下载", 2, requests)
        assertTrue(images.clearDisk())
        assertEquals(emptyList<File>(), entries())
    }

    @Test
    fun aMissingIconIsNull() {
        respond = { MockResponse().setResponseCode(404) }
        assertNull(loader().verified())
    }

    /** 合同只认 200：别的 2xx 就算内容对得上也不用。 */
    @Test
    fun onlyAPlain200AnswerIsAnIcon() {
        listOf(201, 203, 206).forEach { code ->
            respond = { cacheable().setResponseCode(code) }
            assertNull("$code", loader().verified())
            assertEquals("$code 不留在磁盘上", emptyList<File>(), icons())
        }
        respond = { cacheable() }
        assertNotNull(loader().verified())
    }

    @Test
    fun anSvgIconIsNotEvenRequested() {
        assertNull(loader().verified(path = "icon.svg"))
        assertEquals(0, requests)
    }

    @Test
    fun anIconRequestCarriesNoIdentity() {
        assertNotNull(loader().verified())
        val sent = checkNotNull(server.takeRequest(WAIT_SECONDS, TimeUnit.SECONDS))
        // 走 HTTP/2 时有冒号开头的伪头，只是请求行
        val names =
            sent.headers
                .names()
                .map { it.lowercase() }
                .filterNot { it.startsWith(":") }
        assertEquals(emptyList<String>(), names - setOf("host", "connection", "accept-encoding", "user-agent"))
        assertTrue(sent.getHeader("User-Agent").orEmpty().startsWith("okhttp/"))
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
        const val BODY_SECONDS = 2L
        const val MB = 1024 * 1024
        const val MAX_BYTES = 5 * MB
        const val BIG = 200_000
        const val CHUNK = 64 * 1024
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
        val BROKEN = byteArrayOf(0, 1, 2)
    }
}
