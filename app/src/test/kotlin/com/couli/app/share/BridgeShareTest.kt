package com.couli.app.share

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.gallery.GalleryFixtures
import com.couli.app.gallery.GallerySaver
import com.couli.app.login.AndroidInstalledAppProbe
import com.couli.app.trade.OriginalImage
import com.couli.app.web.Fx24BridgeFixture
import com.couli.feature.login.InstalledAppProbe
import com.couli.generated.DefaultTexts
import java.io.File
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLog

/**
 * 桥 share.open 从真实宿主走到分享面板（规划/04 §9、BR-ATTR-29「桥方法不留没有归因的打开入口」、BR-ID-04「未安装微信时」）：只放行规则允许的地址；
 * 用户选了应用才算分享；关面板 90004；指定微信时改弹系统面板，确认没装微信才提示一次；图片下载期间换号、撤回同意、页面关闭都停下。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BridgeShareTest {
    private class Shown(
        val send: Intent,
        val notice: String?,
        val images: List<ByteArray>,
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val shown = mutableListOf<Shown>()
    private var panelAnswer = CompletableDeferred(SharePanelResult.CHOSEN)
    private val downloads = mutableListOf<Pair<String, Long>>()
    private var downloadAnswer: suspend (String) -> OriginalImage = { OriginalImage.Ready(images.getValue(it)) }
    private val images by lazy {
        mapOf(
            IMAGE_A to GalleryFixtures.png(RED),
            IMAGE_B to GalleryFixtures.png(BLUE),
            IMAGE_C to GalleryFixtures.png(),
        )
    }

    private val panel =
        SharePanel { send, notice ->
            shown += Shown(send, notice, streams(send).map(::read))
            panelAnswer.await()
        }

    /** 换成真实的系统面板；null 时用上面的替身。 */
    private var systemPanel: SharePanel? = null
    private var apps = wechat(installed = null)
    private var fixture: Fx24BridgeFixture? = null
    private val bridge: Fx24BridgeFixture
        get() =
            fixture ?: Fx24BridgeFixture(
                extraConfig = LINK_PATTERNS,
                share =
                    BridgeShare(context, systemPanel ?: panel, apps = { apps.installed(it) }) { url, maxBytes ->
                        downloads += url to maxBytes
                        downloadAnswer(url)
                    },
            ).also {
                fixture = it
                it.start()
            }

    /** FileProvider 按 authority 在进程里记住目录；每条用例的缓存目录不同，先清掉上一条记下的。 */
    @Before
    fun forgetProviderRoots() {
        val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        (cache.get(null) as MutableMap<*, *>).clear()
    }

    @After
    fun close() {
        fixture?.close()
    }

    @Test
    fun anInviteLinkGoesToTheSystemPanelAndCountsOnlyOnceAnAppIsChosen() {
        assertTrue(METHOD in bridge.host.declaredMethods)
        panelAnswer = CompletableDeferred()
        val pending = bridge.beginCall(METHOD, link(INVITE, channel = "system"))
        pumpUntil { shown.isNotEmpty() }
        assertEquals("弹出一次面板", 1, shown.size)
        val send = shown.single().send
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        val text = send.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertTrue("链接原样", INVITE in text)
        assertTrue(
            "带上标题",
            TITLE in text || TITLE == send.getStringExtra(Intent.EXTRA_SUBJECT) || TITLE == send.getStringExtra(Intent.EXTRA_TITLE),
        )
        assertEquals("用系统渠道时不提示没装微信", null, shown.single().notice)
        assertFalse("面板弹出来还不算分享了", pending.hasReply)
        panelAnswer.complete(SharePanelResult.CHOSEN)
        val reply = pending.awaitReply()
        assertEquals(0, reply.code())
        assertEquals("""{"shared":true}""", reply.getValue("data").toString())
        assertTrue(downloads.isEmpty())
    }

    @Test
    fun closingThePanelAnswers90004AndSharingAgainWorks() {
        panelAnswer = CompletableDeferred(SharePanelResult.DISMISSED)
        assertEquals(90004, bridge.call(METHOD, link(INVITE)).code())
        panelAnswer = CompletableDeferred(SharePanelResult.CHOSEN)
        assertEquals(0, bridge.call(METHOD, link(INVITE)).code())
        assertEquals(2, shown.size)
    }

    @Test
    fun aPanelThatCannotOpenIsAnErrorNotACancelOrASuccess() {
        panelAnswer = CompletableDeferred(SharePanelResult.UNAVAILABLE)
        val reply = bridge.call(METHOD, link(INVITE))
        assertEquals(90500, reply.code())
        assertFalse("shared" in reply.toString())
    }

    /** 没装微信：不报错，改弹系统面板，提示一次。 */
    @Test
    fun aWechatChannelFallsBackToThePanelWithOneHint() {
        apps = wechat(installed = false)
        val hint = checkNotNull(DefaultTexts.text("share.wechat_unavailable"))
        for (channel in listOf("wechat_session", "wechat_timeline")) {
            shown.clear()
            assertEquals(channel, 0, bridge.call(METHOD, link(INVITE, channel)).code())
            assertEquals(channel, listOf<String?>(hint), shown.map { it.notice })
        }
        panelAnswer = CompletableDeferred(SharePanelResult.DISMISSED)
        assertEquals("关掉改弹的面板同样是取消", 90004, bridge.call(METHOD, link(INVITE, "wechat_session")).code())
    }

    /** 装了微信、或判断不了：同样弹系统面板（里面可以选微信），不说没装。 */
    @Test
    fun aWechatChannelSaysNothingWhenWechatIsInstalledOrUnknown() {
        val notices =
            listOf(true, null).flatMap { installed ->
                apps = wechat(installed)
                listOf("wechat_session", "wechat_timeline").map { channel ->
                    shown.clear()
                    assertEquals("$channel, installed=$installed", 0, bridge.call(METHOD, link(INVITE, channel)).code())
                    "$channel, installed=$installed" to shown.single().notice
                }
            }
        assertEquals("不提示没装微信", emptyList<Any>(), notices.filter { it.second != null })
    }

    @Test
    fun otherChannelsNeverMentionWechat() {
        apps = wechat(installed = false)
        for (channel in listOf("system", null)) {
            shown.clear()
            assertEquals("$channel", 0, bridge.call(METHOD, link(INVITE, channel)).code())
            assertNull("$channel", shown.single().notice)
        }
    }

    /** 装没装以系统里登记的包为准；每次分享按当时的情况判断。 */
    @Test
    fun theHintFollowsWhatTheSystemSaysIsInstalled() {
        apps = AndroidInstalledAppProbe(context, mapOf(WECHAT to listOf(WECHAT_PACKAGE)))
        assertEquals(0, bridge.call(METHOD, link(INVITE, "wechat_session")).code())
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = WECHAT_PACKAGE })
        assertEquals(0, bridge.call(METHOD, link(INVITE, "wechat_session")).code())
        assertEquals(listOf(DefaultTexts.text("share.wechat_unavailable"), null), shown.map { it.notice })
    }

    /** 图片下完时主页面已经不在前台：不弹面板，网页收到一次失败，回到前台后也不再有别的结果。 */
    @Test
    fun aMainPageThatLeftTheFrontWhilePicturesDownloadGetsOneError() {
        val page = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        systemPanel = AndroidSharePanel { page.get() }
        val picture = CompletableDeferred<OriginalImage>()
        downloadAnswer = { picture.await() }
        val pending = bridge.beginCall(METHOD, pictures(IMAGE_A))
        pumpUntil { downloads.isNotEmpty() }
        assertEquals("前提：已经开始下载", 1, downloads.size)
        page.pause()
        picture.complete(OriginalImage.Ready(images.getValue(IMAGE_A)))
        pumpUntil { pending.hasReply || shadowOf(page.get()).peekNextStartedActivity() != null }
        assertNull("不弹面板", shadowOf(page.get()).nextStartedActivity)
        assertEquals(90500, pending.awaitReply().code())
        page.resume()
        shadowOf(Looper.getMainLooper()).idleFor(PANEL_SECONDS, TimeUnit.SECONDS)
        assertEquals("只回一次", 90500, pending.awaitReply().code())
        assertNull(shadowOf(page.get()).nextStartedActivity)
    }

    @Test
    fun onlyAllowedLinksReachThePanel() {
        val allowed =
            listOf(
                INVITE,
                "https://SHARE.example.test/i/ABC234",
                "https://share.example.test:443/i/ABC234",
                "https://share.example.test/0f8fad5b-d9cb-469f-a165-70867728950e",
                "https://example.com/about?from=help",
            )
        for (url in allowed) {
            shown.clear()
            assertEquals(url, 0, bridge.call(METHOD, link(url)).code())
            assertTrue(
                url,
                url in
                    shown
                        .single()
                        .send
                        .getStringExtra(Intent.EXTRA_TEXT)
                        .orEmpty(),
            )
        }
    }

    @Test
    fun platformLinksAndOtherPagesOnTheShareDomainNeverReachThePanel() {
        val refused =
            listOf(
                "https://taobao.example.test/",
                "https://TAOBAO.example.test/",
                "https://taobao.example.test./",
                "https://taobao.example.test:443/",
                "https://promo.example.test/%67o/offer",
                "https://share.example.test@taobao.example.test/i/ABC234",
                "https://share.example.test/",
                "https://share.example.test/r?u=https://example.com/",
                "https://share.example.test/i/abc234",
                "https://share.example.test/i/ABC234/more",
                "https://share.example.test:8443/i/ABC234",
            )
        for (url in refused) {
            val reply = bridge.call(METHOD, link(url))
            assertEquals(url, 90403, reply.code())
        }
        assertEquals("不是 https 的在参数这一步就拒绝", 90002, bridge.call(METHOD, link("http://example.com/about")).code())
        assertTrue(shown.isEmpty())
    }

    @Test
    fun picturesGoInOrderWithTheirOriginalBytes() {
        assertEquals(0, bridge.call(METHOD, pictures(IMAGE_B, IMAGE_A)).code())
        assertEquals(listOf(IMAGE_B, IMAGE_A), downloads.map { it.first })
        assertEquals("和存图同样的大小上限", setOf(GallerySaver.MAX_BYTES), downloads.map { it.second }.toSet())
        val panel = shown.single()
        assertEquals("image/png", panel.send.type)
        assertTrue("读权限交给对方应用", panel.send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(2, panel.images.size)
        assertArrayEquals(images.getValue(IMAGE_B), panel.images[0])
        assertArrayEquals(images.getValue(IMAGE_A), panel.images[1])
        assertTrue("没有文案", panel.send.getStringExtra(Intent.EXTRA_TEXT).isNullOrEmpty())
    }

    @Test
    fun aPictureThatCannotBeFetchedOpensNothingAndRetryingWorks() {
        val failures =
            listOf(
                OriginalImage.Reason.UNAVAILABLE,
                OriginalImage.Reason.TIMEOUT,
                OriginalImage.Reason.TOO_LARGE,
                OriginalImage.Reason.NOT_IMAGE,
            )
        for (reason in failures) {
            downloadAnswer = { OriginalImage.Failed(reason) }
            val reply = bridge.call(METHOD, pictures(IMAGE_A))
            assertNotEquals("$reason", 0, reply.code())
            assertNotEquals("$reason：不是用户取消的", 90004, reply.code())
        }
        assertEquals("前提：真的去取过图", failures.size, downloads.size)
        downloadAnswer = { OriginalImage.Ready(GalleryFixtures.NOT_AN_IMAGE) }
        assertNotEquals("内容不是图片", 0, bridge.call(METHOD, pictures(IMAGE_A)).code())
        assertTrue(shown.isEmpty())
        downloadAnswer = { OriginalImage.Ready(images.getValue(it)) }
        assertEquals(0, bridge.call(METHOD, pictures(IMAGE_A)).code())
        assertEquals(1, shown.size)
    }

    /** 缓存目录建不出来（如存储已满）：同样回 90500、不弹面板，也没有异常漏到主线程（会让 App 退出）。 */
    @Test
    fun aCacheFolderThatCannotBeCreatedIsAnErrorAndNothingEscapes() {
        val folder = File(context.cacheDir, ShareFiles.DIR)
        folder.deleteRecursively()
        assertTrue("前提：同名的普通文件占住位置", folder.createNewFile())
        val escaped = Collections.synchronizedList(mutableListOf<Throwable>())
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> escaped += error }
        try {
            assertEquals(90500, bridge.call(METHOD, pictures(IMAGE_A)).code())
            bridge.pump()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
        assertEquals("没有未捕获的异常", emptyList<Throwable>(), escaped.toList())
        assertTrue(shown.isEmpty())
        assertTrue(folder.delete())
        assertEquals("能写之后可以重试", 0, bridge.call(METHOD, pictures(IMAGE_A)).code())
        assertEquals(1, shown.size)
    }

    @Test
    fun aDownloadThatNeverEndsStopsAtTheTimeLimit() {
        downloadAnswer = { CompletableDeferred<OriginalImage>().await() }
        val pending = bridge.beginCall(METHOD, pictures(IMAGE_A))
        pumpUntil { downloads.isNotEmpty() }
        assertEquals("前提：已经开始下载", 1, downloads.size)
        assertFalse(pending.hasReply)
        shadowOf(Looper.getMainLooper()).idleFor(GallerySaver.BATCH_MILLIS + 1_000L, TimeUnit.MILLISECONDS)
        assertNotEquals(0, pending.awaitReply().code())
        assertTrue(shown.isEmpty())
    }

    @Test
    fun switchingAccountWhilePicturesDownloadStopsEverything() = stopsWhile { bridge.clearSession() }

    @Test
    fun withdrawingConsentWhilePicturesDownloadStopsEverything() = stopsWhile { bridge.withdrawConsent() }

    @Test
    fun closingThePageWhilePicturesDownloadStopsEverything() = stopsWhile { bridge.host.invalidate() }

    private fun stopsWhile(change: () -> Unit) {
        val first = CompletableDeferred<OriginalImage>()
        downloadAnswer = { first.await() }
        val pending = bridge.beginCall(METHOD, pictures(IMAGE_A, IMAGE_B, IMAGE_C))
        pumpUntil { downloads.isNotEmpty() }
        assertEquals("前提：第一张在下载", listOf(IMAGE_A), downloads.map { it.first })
        change()
        first.complete(OriginalImage.Ready(images.getValue(IMAGE_A)))
        assertEquals(90500, pending.awaitReply().code())
        assertEquals("后面的不再下载", listOf(IMAGE_A), downloads.map { it.first })
        assertTrue("不弹面板", shown.isEmpty())
    }

    @Test
    fun choosingAnAppAfterTheAccountChangedIsNotReportedToTheOldPage() {
        panelAnswer = CompletableDeferred()
        val pending = bridge.beginCall(METHOD, link(INVITE))
        pumpUntil { shown.isNotEmpty() }
        assertEquals("前提：面板已弹出", 1, shown.size)
        bridge.clearSession()
        panelAnswer.complete(SharePanelResult.CHOSEN)
        val reply = pending.awaitReply()
        assertEquals(90500, reply.code())
        assertFalse("shared" in reply.toString())
    }

    @Test
    fun guestsCannotShare() {
        bridge.clearSession()
        assertEquals(90401, bridge.call(METHOD, link(INVITE)).code())
        assertTrue(shown.isEmpty())
    }

    /** 回给网页的数据、日志和埋点里都没有完整地址（查询参数可能带票据）。 */
    @Test
    fun addressesNeverLeakIntoRepliesLogsOrEvents() {
        ShadowLog.clear()
        val secret = "ticket-7f3a"
        val picture = "https://img.example.test/a.png?sign=$secret"
        val replies =
            listOf(
                bridge.call(METHOD, link("https://example.com/about?t=$secret")),
                bridge.call(METHOD, link("https://taobao.example.test/?t=$secret")),
                run {
                    downloadAnswer = { OriginalImage.Failed(OriginalImage.Reason.UNAVAILABLE) }
                    bridge.call(METHOD, pictures(picture))
                },
            )
        assertEquals("前提：放行、拒绝都走到了", listOf(0, 90403), replies.take(2).map { it.code() })
        assertFalse(replies.any { secret in it.toString() })
        assertFalse(bridge.trackedEvents().any { secret in it.toString() })
        assertFalse(ShadowLog.getLogs().any { secret in it.msg.orEmpty() || secret in it.throwable?.message.orEmpty() })
    }

    private fun wechat(installed: Boolean?) = InstalledAppProbe { app -> installed.takeIf { app == WECHAT } }

    private fun link(
        url: String,
        channel: String? = null,
    ): JsonObject =
        buildJsonObject {
            channel?.let { put("channel", it) }
            put(
                "content",
                buildJsonObject {
                    put("type", "link")
                    put("url", url)
                    put("title", TITLE)
                },
            )
        }

    private fun pictures(vararg urls: String): JsonObject =
        buildJsonObject {
            put(
                "content",
                buildJsonObject {
                    put("type", "image")
                    put("images", JsonArray(urls.map(::JsonPrimitive)))
                },
            )
        }

    /** 准备内容可能在后台线程，等到 [ready] 或超时为止。 */
    private fun pumpUntil(ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        bridge.pump()
        while (!ready() && System.nanoTime() < deadline) {
            Thread.sleep(POLL_MILLIS)
            bridge.pump()
        }
    }

    private fun JsonObject.code(): Int = getValue("code").jsonPrimitive.int

    private fun read(uri: Uri): ByteArray = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }

    private fun streams(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (intent.action == Intent.ACTION_SEND) {
                listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            } else {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            }
        } else {
            error("只在 Android 16 的替身上跑")
        }

    private companion object {
        const val METHOD = "share.open"
        const val WAIT_SECONDS = 5L
        const val POLL_MILLIS = 10L

        /** 比面板「没弹出来」的时限长。 */
        const val PANEL_SECONDS = 15L

        /** contracts/apps.json sdk_queries 的 source_sdk。 */
        const val WECHAT = "wechat"
        const val WECHAT_PACKAGE = "com.example.wechat"
        const val INVITE = "https://share.example.test/i/ABC234"
        const val TITLE = "invite-title"
        const val IMAGE_A = "https://img.example.test/a.png"
        const val IMAGE_B = "https://img.example.test/b.png"
        const val IMAGE_C = "https://img.example.test/c.png"
        const val RED = 0xFFCC2200.toInt()
        const val BLUE = 0xFF0022CC.toInt()
        val LINK_PATTERNS: JsonObject =
            Json
                .parseToJsonElement(
                    """{"link_patterns":{"version":"t","rules":[
                    {"platform":"taobao","category":"union_host","hosts":["taobao.example.test"],"path_patterns":[]},
                    {"platform":"taobao","category":"promo","hosts":["promo.example.test"],"path_patterns":["/go/*"]}]}}""",
                ).jsonObject
    }
}
