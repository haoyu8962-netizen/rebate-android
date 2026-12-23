package com.couli.app.gallery

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.trade.AppProductImages
import com.couli.app.trade.OriginalImage
import com.couli.app.trade.TestTls
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 存图部件（规划/03 §4.5、04 §9 RA-05）：只收 https、单张上限、类型与解码校验、单张与整批时限、取消、逐张结果与桥汇总。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GallerySaverTest {
    @get:Rule val folder = TemporaryFolder()
    private val album = MemoryAlbum()
    private val png = GalleryFixtures.png()
    private var server: MockWebServer? = null

    @After
    fun close() {
        server?.shutdown()
    }

    private fun saver(
        album: GalleryAlbum? = this.album,
        clock: () -> Long = { 0L },
        // 虚拟时间的用例不能等别的线程解码（时限会先走完）；走真实服务的用例用真实解码
        decode: suspend (ByteArray) -> ImageBitmap? = { ImageBitmap(1, 1) },
        download: suspend (String, Long) -> OriginalImage = { _, _ -> OriginalImage.Ready(png) },
    ) = GallerySaver(album, download, decode, clock)

    /** 真实下载与真实解码。 */
    private fun saver(loader: AppProductImages) = GallerySaver(album, loader::loadOriginal, discard = loader::dropOriginal)

    private suspend fun GallerySaver.results(images: List<GalleryImage>): Map<Int, GallerySave> =
        linkedMapOf<Int, GallerySave>().also { all -> save(images) { index, result -> check(all.put(index, result) == null) } }

    private fun images(count: Int) = List(count) { GalleryImage("https://img.example.test/$it.png") }

    // ---------------------------------------------------------------- 下载（真实客户端 + 本机 TLS 服务）

    /** 各路径的应答；路径不在表里为 404。 */
    private fun serve(vararg replies: Pair<String, MockResponse>): AppProductImages = serve(replies.toMap())

    private fun serve(
        table: Map<String, MockResponse>,
        cacheDir: File? = null,
    ): AppProductImages {
        val local =
            MockWebServer().apply {
                useHttps(TestTls.server.socketFactory, false)
                dispatcher =
                    object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest) = table[request.path] ?: MockResponse().setResponseCode(404)
                    }
                start(LOOPBACK, 0)
            }
        server = local
        val http =
            OkHttpClient
                .Builder()
                .proxy(Proxy.NO_PROXY)
                .dns(
                    object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> = listOf(LOOPBACK)
                    },
                ).sslSocketFactory(TestTls.client.socketFactory, TestTls.trust)
                .build()
        return if (cacheDir == null) {
            AppProductImages(http, source = { "prod" })
        } else {
            AppProductImages(http, source = { "prod|real" }, cacheDir = { cacheDir })
        }
    }

    private fun body(
        bytes: ByteArray,
        type: String = "image/png",
    ) = MockResponse().setHeader("Content-Type", type).setBody(Buffer().write(bytes))

    private fun url(path: String) = "https://img.example.test:${checkNotNull(server).port}$path"

    @Test
    fun eachImageGetsItsOwnResultAndOnlyGoodOnesReachTheAlbum() =
        runBlocking {
            val big = png + ByteArray(GallerySaver.MAX_BYTES.toInt())
            val loader =
                serve(
                    "/ok" to body(png),
                    "/big" to body(big),
                    "/unsized" to body(big).removeHeader("Content-Length"),
                    "/page" to body(GalleryFixtures.NOT_AN_IMAGE, "text/html"),
                    "/fake" to body(GalleryFixtures.NOT_AN_IMAGE),
                    "/broken" to body(GalleryFixtures.BROKEN_PNG),
                    "/moved" to MockResponse().setResponseCode(302).setHeader("Location", "/ok"),
                    "/cut" to body(png).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
                )
            val expected =
                listOf(
                    "/ok" to GallerySave.Saved,
                    "/big" to GallerySave.Failed(GalleryFailure.TOO_LARGE),
                    "/unsized" to GallerySave.Failed(GalleryFailure.TOO_LARGE),
                    "/page" to GallerySave.Failed(GalleryFailure.UNSUPPORTED_TYPE),
                    "/fake" to GallerySave.Failed(GalleryFailure.UNSUPPORTED_TYPE),
                    "/broken" to GallerySave.Failed(GalleryFailure.DECODE_FAILED),
                    "/moved" to GallerySave.Failed(GalleryFailure.DOWNLOAD_FAILED),
                    "/cut" to GallerySave.Failed(GalleryFailure.DOWNLOAD_FAILED),
                    "/none" to GallerySave.Failed(GalleryFailure.DOWNLOAD_FAILED),
                )
            val results = saver(loader).results(expected.map { GalleryImage(url(it.first)) })
            assertEquals(expected.map { it.second }, results.values.toList())
            assertArrayEquals("存的是原始字节", png, album.saved.single().first)
            assertEquals("image/png", album.saved.single().second)
        }

    @Test
    fun anImageBetweenTheDisplayAndTheSaveLimitCanStillBeSaved() =
        runBlocking {
            val six = png + ByteArray(6 * 1024 * 1024)
            val loader = serve("/six" to body(six))
            assertEquals(
                listOf(GallerySave.Saved),
                saver(loader).results(listOf(GalleryImage(url("/six")))).values.toList(),
            )
        }

    /** 坏内容带着可缓存的应答头：不能留在磁盘上，服务器恢复后重试要拿到新的。 */
    @Test
    fun aBadImageIsNotKeptInTheCacheForTheNextTry() =
        runBlocking {
            listOf(GalleryFixtures.BROKEN_PNG, GalleryFixtures.NOT_AN_IMAGE).forEachIndexed { index, bad ->
                fun cacheable(bytes: ByteArray) = body(bytes).setHeader("Cache-Control", "max-age=3600")
                val table = mutableMapOf("/it" to cacheable(bad))
                val saver = saver(serve(table, folder.newFolder()))
                val images = listOf(GalleryImage(url("/it")))
                assertTrue(saver.results(images).values.single() is GallerySave.Failed)
                table["/it"] = cacheable(png)
                assertEquals("第 $index 种坏内容", GallerySave.Saved, saver.results(images).values.single())
                // 好图照常留着，不重新下载
                assertEquals(GallerySave.Saved, saver.results(images).values.single())
                assertEquals(2, checkNotNull(server).requestCount)
                checkNotNull(server).shutdown()
            }
        }

    @Test
    fun plainHttpIsNeverRequested() =
        runBlocking {
            val loader = serve("/ok" to body(png))
            val results = saver(loader).results(listOf(GalleryImage(url("/ok").replace("https", "http"))))
            assertEquals(GallerySave.Failed(GalleryFailure.DOWNLOAD_FAILED), results.values.single())
            assertEquals(0, checkNotNull(server).requestCount)
        }

    @Test
    fun cancellingStopsTheDownload() =
        runBlocking {
            val loader = serve("/slow" to body(png).setBodyDelay(1, TimeUnit.HOURS))
            val seen = mutableListOf<Int>()
            val job =
                launch { saver(loader).save(listOf(GalleryImage(url("/slow")))) { index, _ -> seen += index } }
            checkNotNull(server).let { while (it.requestCount == 0) delay(5) }
            job.cancel()
            job.join()
            assertTrue(seen.isEmpty())
            assertTrue(album.saved.isEmpty())
        }

    // ---------------------------------------------------------------- 时限、取消、失败

    @Test
    fun bytesThePageAlreadyHasAreNotDownloadedAgain() =
        runTest {
            val results = saver { _, _ -> error("不该下载") }.results(listOf(GalleryImage("https://img.example.test/1.png", png)))
            assertEquals(GallerySave.Saved, results.values.single())
        }

    @Test
    fun aSlowImageTimesOutAndTheNextOneIsStillSaved() =
        runTest {
            val saver =
                saver(clock = { currentTime }) { url, _ ->
                    if (url.endsWith("/0.png")) awaitCancellation()
                    OriginalImage.Ready(png)
                }
            val results = saver.results(images(2))
            assertEquals(listOf(GallerySave.Failed(GalleryFailure.TIMEOUT), GallerySave.Saved), results.values.toList())
            assertEquals(GallerySaver.IMAGE_MILLIS, currentTime)
        }

    @Test
    fun theWholeBatchHasALimitToo() =
        runTest {
            val results = saver(clock = { currentTime }) { _, _ -> awaitCancellation() }.results(images(9))
            assertEquals(List(9) { GallerySave.Failed(GalleryFailure.TIMEOUT) }, results.values.toList())
            assertEquals(GallerySaver.BATCH_MILLIS, currentTime)
        }

    @Test
    fun aWriteFailureIsAFailureWithoutAPermissionReason() =
        runTest {
            album.fail = true
            assertEquals(GallerySave.Failed(null), saver().results(images(1)).values.single())
        }

    @Test
    fun cancellingKeepsWhatWasSavedAndNeverStartsTheRest() =
        runTest {
            val second = CompletableDeferred<Unit>()
            val seen = linkedMapOf<Int, GallerySave>()
            val asked = mutableListOf<String>()
            val saver =
                saver { url, _ ->
                    asked += url
                    if (asked.size == 2) second.await()
                    OriginalImage.Ready(png)
                }
            val job = launch { saver.save(images(3)) { index, result -> seen[index] = result } }
            runCurrent()
            assertEquals("第二张正在取", 2, asked.size)
            job.cancel()
            job.join()
            assertEquals(mapOf<Int, GallerySave>(0 to GallerySave.Saved), seen)
            assertEquals(1, album.saved.size)
            assertEquals(2, asked.size)
        }

    // ---------------------------------------------------------------- 桥汇总（契约 media.saveImage result）

    private fun JsonObject.count(name: String) = getValue(name).jsonPrimitive.int

    private fun JsonObject.statuses() =
        getValue("items").jsonArray.map {
            it.jsonObject
                .getValue("status")
                .jsonPrimitive.content
        }

    private fun assertAddsUp(
        result: JsonObject,
        total: Int,
    ) {
        assertEquals(setOf("total", "succeeded", "failed", "cancelled", "items"), result.keys)
        assertEquals(total, result.count("total"))
        assertEquals(total, result.count("succeeded") + result.count("failed") + result.count("cancelled"))
        val items = result.getValue("items").jsonArray.map { it.jsonObject }
        assertEquals((0 until total).toList(), items.map { it.count("index") })
        assertEquals(result.count("succeeded"), result.statuses().count { it == "saved" })
        assertEquals(result.count("failed"), result.statuses().count { it == "failed" })
        assertEquals(result.count("cancelled"), result.statuses().count { it == "cancelled" })
        assertTrue("reason 只跟着失败", items.none { "reason" in it && it.getValue("status").jsonPrimitive.content != "failed" })
    }

    @Test
    fun theBridgeSummaryAddsUp() =
        runTest {
            val urls = List(4) { "https://img.example.test/$it.png" }
            var live = true
            val saver =
                saver { url, _ ->
                    when (url) {
                        urls[1] -> {
                            OriginalImage.Failed(OriginalImage.Reason.TOO_LARGE)
                        }

                        // 第三张取图期间失效（换号、离开页面）
                        urls[2] -> {
                            live = false
                            OriginalImage.Ready(png)
                        }

                        else -> {
                            OriginalImage.Ready(png)
                        }
                    }
                }
            val result = saver.saveForBridge(urls) { live }
            assertAddsUp(result, 4)
            assertEquals(listOf("saved", "failed", "cancelled", "cancelled"), result.statuses())
            val failed = result.getValue("items").jsonArray[1].jsonObject
            assertEquals("too_large", failed.getValue("reason").jsonPrimitive.content)
            assertEquals("失效后没有再写相册", 1, album.saved.size)
        }

    @Test
    fun aWriteFailureHasNoReasonInTheBridgeSummary() =
        runTest {
            album.fail = true
            val result = saver().saveForBridge(listOf("https://img.example.test/1.png")) { true }
            assertAddsUp(result, 1)
            assertEquals(
                setOf("index", "status"),
                result
                    .getValue("items")
                    .jsonArray
                    .single()
                    .jsonObject.keys,
            )
        }

    @Test
    fun withoutAnAlbumNothingIsSupportedOrDownloaded() =
        runTest {
            val saver = saver(album = null) { _, _ -> error("不该下载") }
            assertFalse(saver.supported)
            assertEquals(GallerySave.Failed(null), saver.results(images(1)).values.single())
        }

    private companion object {
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }
}
