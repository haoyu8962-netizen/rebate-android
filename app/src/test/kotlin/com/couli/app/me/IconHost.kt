package com.couli.app.me

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import com.couli.app.trade.AppProductImages
import com.couli.app.trade.TestTls
import com.couli.core.network.RequestSigner
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer

/** 发「更多服务」图标的本机 https 服务，加上接它的真实图片加载器。可以把应答或解码扣住，模拟下载途中。 */
internal class IconHost(
    private val context: Context,
    private val hold: Hold = Hold.NOTHING,
) : Closeable {
    enum class Hold { NOTHING, DOWNLOAD, DECODE }

    private val arrived = CountDownLatch(1)
    private val released = CountDownLatch(1)
    private val canceled = CountDownLatch(1)
    private val directory = File(context.cacheDir, "product_images").also { it.deleteRecursively() }
    private val server =
        MockWebServer().apply {
            useHttps(TestTls.server.socketFactory, false)
            dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (hold == Hold.DOWNLOAD) block()
                        return MockResponse()
                            .setHeader("Content-Type", "image/png")
                            .setHeader("Cache-Control", "max-age=86400")
                            .setBody(Buffer().write(BYTES))
                    }
                }
            start(LOOPBACK, 0)
        }

    val images =
        AppProductImages(
            OkHttpClient
                .Builder()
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
                ).build(),
            source = { "test|real" },
            cacheDir = { context.cacheDir },
        ) {
            if (hold == Hold.DECODE) block()
            ImageBitmap(1, 1)
        }

    val sha256 = RequestSigner.sha256Hex(BYTES)
    val url = "https://img.example.test:${server.port}/icon/$sha256.png"

    /** 收到过几次请求。 */
    val requests: Int get() = server.requestCount

    /** 磁盘上的图片文件（不含 OkHttp 自己的日志文件）。 */
    val stored: List<String> get() =
        directory
            .walkTopDown()
            .filter { it.isFile && !it.name.startsWith("journal") }
            .map { it.name }
            .toList()

    private fun block() {
        arrived.countDown()
        released.await(WAIT_SECONDS, TimeUnit.SECONDS)
    }

    /** 已经停在扣住的那一步。 */
    val held: Boolean get() = arrived.count == 0L

    fun release() = released.countDown()

    fun awaitCanceled(): Boolean = canceled.await(CANCEL_SECONDS, TimeUnit.SECONDS)

    override fun close() {
        release()
        server.shutdown()
        directory.deleteRecursively()
    }

    private companion object {
        const val WAIT_SECONDS = 60L
        const val CANCEL_SECONDS = 3L
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val BYTES = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
    }
}
