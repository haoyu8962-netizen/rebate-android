package com.couli.app.share

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.gallery.GalleryFixtures
import com.couli.app.gallery.MemoryAlbum
import com.couli.app.share.ProductShareHost.Companion.AUTHORIZE
import com.couli.app.share.ProductShareHost.Companion.BIND
import com.couli.app.share.ProductShareHost.Companion.CREATE
import com.couli.app.share.ProductShareHost.Companion.failure
import com.couli.app.share.ProductShareHost.Companion.materials
import com.couli.app.share.ProductShareHost.Companion.offline
import com.couli.app.share.ProductShareHost.Companion.ok
import com.couli.app.share.ProductShareHost.Companion.unauthorized
import com.couli.feature.product.ShareComponentTags
import com.couli.feature.product.ShareTags
import com.couli.feature.trade.AuthStepResult
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 分享商品页进来时默认选的海报和主图（design/specs/app-product-share.md「素材图」D-08、「图片加载中、失败」；BR-TEXT-14 表 C share.images.hint_not_ready：
 * 还没加载好的不能选）：加载好了才算选中，没加载出来的不计数、不保存、不分享。另有轻提示的图标：失败不打勾。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductShareFirstLoadTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductShareHost(rule) }
    private val album = MemoryAlbum()
    private val fetched = ConcurrentLinkedQueue<String>()

    @After fun close() = host.close()

    private fun node(tag: String) = rule.onNodeWithTag(tag)

    private fun tap(tag: String) {
        node(tag).performClick()
        host.settle()
    }

    /** 海报、主图、另一张；[broken] 里的取不到，[held] 里的先等着。 */
    private fun open(
        broken: Set<String> = emptySet(),
        held: Map<String, CompletableDeferred<Unit>> = emptyMap(),
    ) {
        host.album = album
        host.pictures = { url ->
            fetched += url
            held[url]?.await()
            if (url in broken) null else GalleryFixtures.png(COLORS.getValue(url))
        }
        host.server.reply(CREATE, ok(materials(images = listOf(MAIN, OTHER), poster = POSTER)))
        host.open()
    }

    /** 第几张（从 0 起）能勾了。 */
    private fun awaitImages(vararg indexes: Int) =
        indexes.forEach { index ->
            host.waitUntil("第 ${index + 1} 张加载好") {
                rule.onAllNodes(hasTestTag(ShareComponentTags.check(index)) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
        }

    private fun assertSelected(count: Int) = node(ShareTags.SELECTED_COUNT).assertTextEquals("已选 $count / 3")

    /** 存下来的正好是 [urls] 那几张，用的是页面已经取到的，没有再下载。 */
    private fun assertSaves(vararg urls: String) {
        tap(ShareTags.SAVE_IMAGES)
        host.waitUntil("存完了") { host.textCount("已保存 ${urls.size} 张图片到相册") == 1 }
        assertEquals(urls.size, album.saved.size)
        urls.forEachIndexed { i, url -> assertTrue(url, GalleryFixtures.png(COLORS.getValue(url)).contentEquals(album.saved[i].first)) }
        assertNothingFetchedAgain()
    }

    private fun assertNothingFetchedAgain() {
        assertEquals("存图时没有另外下载", emptyList<String>(), host.downloads)
        assertEquals(
            "每张只取过一次",
            setOf(1),
            fetched
                .groupingBy { it }
                .eachCount()
                .values
                .toSet(),
        )
    }

    @Test fun defaultsCountOnlyOnceTheyHaveLoaded() {
        val wait = CompletableDeferred<Unit>()
        open(held = COLORS.keys.associateWith { wait })
        assertSelected(0)
        node(ShareTags.SAVE_IMAGES).assertIsNotEnabled()
        wait.complete(Unit)
        awaitImages(0, 1, 2)
        assertSelected(2)
        node(ShareTags.SAVE_IMAGES).assertIsEnabled()
        assertSaves(POSTER, MAIN)
    }

    @Test fun aMainImageThatFailsAtFirstIsNotSelected() {
        open(broken = setOf(MAIN))
        awaitImages(0, 2)
        assertSelected(1)
        node(ShareComponentTags.check(0)).assertIsOn()
        node(ShareComponentTags.check(1)).assertIsOff().assertIsNotEnabled()
        assertSaves(POSTER)
    }

    @Test fun aPosterThatFailsAtFirstIsNotSelected() {
        open(broken = setOf(POSTER))
        awaitImages(1, 2)
        assertSelected(1)
        node(ShareComponentTags.check(0)).assertIsOff().assertIsNotEnabled()
        node(ShareComponentTags.check(1)).assertIsOn()
        assertSaves(MAIN)
    }

    /** 两张都没加载出来：等于没选图，不能保存；分享只带文案，不再去取图。 */
    @Test fun whenBothFailOnlyTheTextIsShared() {
        open(broken = setOf(POSTER, MAIN))
        awaitImages(2)
        assertSelected(0)
        node(ShareTags.SAVE_IMAGES).assertIsNotEnabled()
        tap(ShareTags.SHARE)
        host.waitUntil("系统分享打开了") { host.panels.size == 1 }
        val send = checkNotNull(host.panels.single().getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals("只有文字", Intent.ACTION_SEND, send.action)
        assertNothingFetchedAgain()
    }

    /** 主图先好、被用户取消；海报后好：主图不会自己又勾上。 */
    @Test fun anImageTheUserUntickedStaysUnticked() {
        val late = CompletableDeferred<Unit>()
        open(held = mapOf(POSTER to late))
        awaitImages(1)
        assertSelected(1)
        node(ShareComponentTags.check(1)).performScrollTo().performClick()
        host.settle()
        assertSelected(0)
        late.complete(Unit)
        awaitImages(0)
        node(ShareComponentTags.check(1)).assertIsOff()
    }

    // ---------------------------------------------------------------- 轻提示的图标

    /** 复制失败、保存失败的提示不带完成的勾；说成功的两句用的是同一个勾。 */
    @Test fun aFailedCopyOrSaveIsNotTickedOff() {
        open()
        awaitImages(0, 1, 2)
        tap(ShareTags.COPY_TEXT)
        val done = mark()
        tap(ShareTags.SHARE)
        assertTrue("成功的提示是同一个图标", alike(done, mark()))
        host.copies = false
        tap(ShareTags.COPY_TEXT)
        assertEquals("复制没有成功，请重试", 1, host.textCount("复制没有成功，请重试"))
        assertTrue("复制失败不打勾", !alike(done, mark()))
        album.fail = true
        tap(ShareTags.SAVE_IMAGES)
        host.waitUntil("保存失败") { host.textCount("图片保存失败，请稍后重试") == 1 }
        assertTrue("保存失败不打勾", !alike(done, mark()))
    }

    /** 授权没完成：被限流、没成功、查不到，都不打勾；之后授权成功、复制好了才是勾。 */
    @Test fun aRateLimitedAuthorizationIsNotTickedOff() =
        authorizationIsNotTickedOff { host.server.reply(BIND, failure(42901, waitMillis = WAIT_MILLIS)) }

    @Test fun aFailedAuthorizationIsNotTickedOff() = authorizationIsNotTickedOff { host.ports.step = AuthStepResult.Failed }

    @Test fun anUnknownAuthorizationIsNotTickedOff() = authorizationIsNotTickedOff { host.server.reply(BIND, offline()) }

    private fun authorizationIsNotTickedOff(goWrong: () -> Unit) {
        val granted = host.ports.step
        goWrong()
        host.server.reply(CREATE, unauthorized())
        host.open()
        host.openSheet()
        host.consent()
        val failed = mark()
        host.ports.step = granted
        Thread.sleep(WAIT_MILLIS)
        host.idleFor(WAIT_MILLIS)
        host.tap(AUTHORIZE)
        host.consent()
        host.assertReady()
        tap(ShareTags.COPY_TEXT)
        assertTrue("授权没完成不打勾", !alike(failed, mark()))
    }

    /** 轻提示左边那个图标画在哪些点上（Robolectric 里 captureToImage 给空白图，用 View.draw 取像素）。 */
    private fun mark(): List<Boolean> {
        val node = node(ShareTags.NOTICE).fetchSemanticsNode()
        val root: RootForTest = checkNotNull(node.root)
        val view = (root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        val box = node.boundsInRoot
        val unit = node.layoutInfo.density.density
        val left = (box.left + ICON_LEFT * unit).toInt()
        val top = (box.center.y - ICON_SIZE * unit / 2).toInt()
        val side = (ICON_SIZE * unit).toInt()
        val plain = bitmap.getPixel(left - 2, box.center.y.toInt())
        return List(side * side) { bitmap.getPixel(left + it % side, top + it / side) != plain }
            .also { points -> assertTrue("提示里有图标", points.any { it }) }
    }

    /** 两个图标画的点大半重合（差一个像素的位移不算不同）。 */
    private fun alike(
        one: List<Boolean>,
        other: List<Boolean>,
    ): Boolean {
        val both = one.indices.count { one[it] && other[it] }
        val any = one.indices.count { one[it] || other[it] }
        return both * 2 > any
    }

    private companion object {
        const val POSTER = "https://img.example.test/poster.png"
        const val MAIN = "https://img.example.test/1.png"
        const val OTHER = "https://img.example.test/2.png"
        val COLORS = mapOf(POSTER to 0xFF2E7D32.toInt(), MAIN to 0xFF3A7AFE.toInt(), OTHER to 0xFFF2994A.toInt())

        /** 限流等待，按真实时钟计。 */
        const val WAIT_MILLIS = 1_000L

        /** 轻提示的内边距与图标大小（dp）。 */
        const val ICON_LEFT = 12f
        const val ICON_SIZE = 20f
    }
}
