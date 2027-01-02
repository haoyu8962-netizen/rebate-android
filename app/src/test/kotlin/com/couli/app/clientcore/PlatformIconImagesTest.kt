package com.couli.app.clientcore

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.home.HomeVisualPrivacyStore
import com.couli.app.me.IconHost
import com.couli.app.privacy.AppPrivacy
import com.couli.core.clientcore.BundledConfig
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.RetryScheduler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 平台图标的后台替换图（BR-TEXT-24）：什么时候取、什么时候换上、什么时候撤下。界面没有替换图就画包内图，所以这里只看有没有。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlatformIconImagesTest {
    private val replies = mutableListOf<(ConfigReply) -> Unit>()
    private val config =
        ConfigStore(
            readFile = { null },
            writeFile = {},
            fetcher = { _, done -> replies += done },
            clock = { NOW },
            bundled = BundledConfig.dataJson,
        )

    /** 每次取图的地址；[answer] 定结果。 */
    private val asked = mutableListOf<String>()
    private var answer: suspend (String) -> ImageBitmap? = { ImageBitmap(1, 1) }

    private fun gate(decision: String) =
        AppPrivacy(
            PrivacyGate(HomeVisualPrivacyStore(decision), { NOW }, bundledPolicyVersion = "3").also {
                it.retryScheduler = RetryScheduler { _, _ -> }
                it.withdrawalCleanup = {}
            },
            environmentSettled = { true },
            clock = { NOW },
        ).also { it.coldStart() }

    private fun icons(privacy: AppPrivacy = gate(CONSENTED)) =
        PlatformIconImages(
            config,
            { privacy.collectionConclusion },
            { url, _, _ ->
                asked += url
                answer(url)
            },
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        ).also { it.connect(privacy) }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    /** 缩图在后台线程，等到 [done] 成立。 */
    private fun await(done: () -> Boolean) {
        val until = System.nanoTime() + WAIT_NANOS
        while (!done() && System.nanoTime() < until) {
            idle()
            Thread.sleep(STEP_MS)
        }
        assertTrue("等不到结果", done())
    }

    /** 服务端给出新的配置。 */
    private fun deliver(vararg entries: String) =
        reply(ConfigReply(ConfigReply.OK, """{"platform_icons":{${entries.joinToString(",")}}}""", "e"))

    private fun reply(reply: ConfigReply) {
        config.onForeground()
        replies.removeAt(0)(reply)
        idle()
    }

    private fun url(
        digest: String,
        type: String = "png",
    ) = "https://media.example.test/$digest.$type"

    private fun entry(
        key: String,
        digest: String,
        url: String = url(digest),
    ) = """"$key":{"url":"$url","sha256":"$digest","version":1}"""

    @Test
    fun publishedImagesAreShownAndRestoringTheBuiltInTakesThemDown() {
        val icons = icons()
        deliver(entry("taobao", A), entry("tmall", B))
        await { icons.images.value.keys == setOf("taobao", "tmall") }
        deliver(entry("tmall", B))
        assertEquals("去掉的当场撤下，没变的不重取", setOf("tmall"), icons.images.value.keys)
        assertEquals(listOf(url(A), url(B)), asked)
    }

    @Test
    fun aNewImageReplacesTheOldOneOnlyOnceItIsReady() {
        val icons = icons()
        deliver(entry("jd", A))
        await { "jd" in icons.images.value }
        val ready = CompletableDeferred<ImageBitmap?>()
        answer = { ready.await() }
        deliver(entry("jd", B))
        assertEquals("取回之前用包内图", emptySet<String>(), icons.images.value.keys)
        ready.complete(ImageBitmap(1, 1))
        await { "jd" in icons.images.value }
    }

    @Test
    fun aFailureWaitsForTheNextConfigInsteadOfRetrying() {
        var fail: () -> ImageBitmap? = { null }
        answer = { fail() }
        val icons = icons()
        deliver(entry("pdd", A))
        idle()
        assertEquals(1, asked.size)
        fail = { error("解码出错") }
        reply(ConfigReply(ConfigReply.NOT_MODIFIED, null, null))
        assertEquals("下次拿到配置（没变也算）再试一次", 2, asked.size)
        assertEquals(emptySet<String>(), icons.images.value.keys)
        fail = { ImageBitmap(1, 1) }
        reply(ConfigReply(ConfigReply.NOT_MODIFIED, null, null))
        await { "pdd" in icons.images.value }
    }

    @Test
    fun addressesOutsideTheContractAreNeverFetched() {
        icons()
        deliver(
            entry("taobao", A, "http://media.example.test/$A.png"),
            entry("jd", A, "https://media.example.test/$B.png"),
            entry("pdd", A, "https://user@media.example.test/$A.png"),
            entry("tmall", A, url(A) + "?from=1"),
            entry("alipay", "ABC"),
            entry("no_such_platform", A),
            """"wechat":"${url(A)}"""",
        )
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun nothingIsFetchedUntilThePrivacyPolicyIsAccepted() {
        val privacy = gate("basic_mode")
        val icons = icons(privacy)
        deliver(entry("taobao", A))
        assertEquals(emptyList<String>(), asked)
        privacy.requestFullFunction()
        privacy.agree()
        idle()
        await { "taobao" in icons.images.value }
    }

    @Test
    fun confirmingAWithdrawalStopsDownloadsAndTakesImagesDown() {
        val privacy = gate(CONSENTED)
        val icons = icons(privacy)
        deliver(entry("taobao", A))
        await { "taobao" in icons.images.value }
        val late = CompletableDeferred<ImageBitmap?>()
        answer = { late.await() }
        deliver(entry("taobao", A), entry("jd", B))
        privacy.withdrawConfirmed()
        late.complete(ImageBitmap(1, 1))
        idle()
        assertEquals(emptySet<String>(), icons.images.value.keys)
        deliver(entry("taobao", A))
        assertEquals("撤回之后不再取", 2, asked.size)
    }

    @Test
    fun switchingEnvironmentDropsTheOldImages() {
        val icons = icons()
        deliver(entry("taobao", A))
        await { "taobao" in icons.images.value }
        config.clearForEnvironmentSwitch()
        idle()
        assertEquals(emptySet<String>(), icons.images.value.keys)
    }

    /** 接真实的图片加载器：摘要对得上才换上；解不了的 SVG 不发请求。 */
    @Test
    fun onlyAMatchingDigestIsShown() {
        IconHost(ApplicationProvider.getApplicationContext()).use { host ->
            val privacy = gate(CONSENTED)
            val icons = PlatformIconImages(config, { privacy.collectionConclusion }, host.images::loadVerified).also { it.connect(privacy) }
            val forged = host.url.replace(host.sha256, A)
            deliver(
                entry("taobao", host.sha256, host.url),
                entry("jd", A, forged),
                entry("pdd", A, forged.replace(".png", ".svg")),
            )
            await { "taobao" in icons.images.value && host.requests == 2 }
            idle()
            assertEquals(setOf("taobao"), icons.images.value.keys)
        }
    }

    @Test
    fun largeImagesAreScaledToTheBundledSize() {
        answer = { ImageBitmap(1024, 512) }
        val icons = icons()
        deliver(entry("taobao", A))
        await { "taobao" in icons.images.value }
        val image = icons.images.value.getValue("taobao")
        assertEquals(224 to 112, image.width to image.height)
    }

    private companion object {
        const val CONSENTED = "consented"
        const val NOW = 1_000_000L
        const val STEP_MS = 5L
        const val WAIT_NANOS = 10_000_000_000L
        val A = "a".repeat(64)
        val B = "b".repeat(64)
    }
}
