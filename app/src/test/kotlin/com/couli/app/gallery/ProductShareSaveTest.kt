package com.couli.app.gallery

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.RouteDestination
import com.couli.app.share.AppShare
import com.couli.app.share.PromotionFixture
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.app.trade.OriginalImage
import com.couli.core.clientcore.ClientEvent
import com.couli.feature.product.ProductShareScreen
import com.couli.feature.product.ShareComponentTags
import com.couli.feature.product.ShareHandoff
import com.couli.feature.product.ShareTags
import com.github.takahirom.roborazzi.captureRoboImage
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 分享商品页的【保存图片】（F-SHARE-12，08 BR-TEXT-14 表 C share.save_images）与分步埋点（03 §4.7 RA-06），走真实 AppShare 接线：
 * 按实际存成的张数提示、0 张不说已保存、进行中不重复、同一次进页不重复存、离开即停；埋点只有动作与结果。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每条规则一个用例，另有三种外观截图
class ProductShareSaveTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }
    private val album = MemoryAlbum()
    private val events = mutableListOf<ClientEvent>()
    private val copied = mutableListOf<String>()
    private var account: String? = "u1"
    private var handedOff = true
    private lateinit var share: AppShare
    private var visible by mutableStateOf(true)

    @After fun close() = host.close()

    private fun open(
        album: GalleryAlbum? = this.album,
        dark: Boolean = false,
        fontScale: Float = 1f,
        images: suspend (String) -> ByteArray? = { GalleryFixtures.png(if (it == IMG1) BLUE else ORANGE) },
    ) {
        host.start("ShareHub")
        host.api.reply = { MeVisualFixtures.ok(json(MATERIALS)) }
        share =
            AppShare(
                host.api,
                host.clipboard.routing,
                { account },
                images,
                { copied.add(it) },
                available = { true },
                gallery = GallerySaver(album, { _, _ -> OriginalImage.Failed(OriginalImage.Reason.UNAVAILABLE) }),
                track = { events += it },
            )
        val page = RouteDestination("ProductShare", """{"platform":"taobao","product_key":"tb:7"}""", false)
        val config = checkNotNull(share.config(page, "entry", ShareHandoff { handedOff }, {}, {}))
        host.show(dark, fontScale) { if (visible) ProductShareScreen(config) }
        // 默认选中的图加载好了才算选中
        repeat(IMAGE_COUNT, ::awaitImage)
    }

    private fun awaitImage(index: Int) =
        settle { rule.onAllNodes(hasTestTag(ShareComponentTags.check(index)) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }

    /** 取图、解码在别的线程上，等到页面不再变。 */
    private fun settle(done: () -> Boolean = { true }) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        repeat(SETTLE_ROUNDS) {
            Thread.sleep(ROUND_MILLIS)
            rule.waitForIdle()
        }
        while (!done() && System.nanoTime() < deadline) {
            Thread.sleep(ROUND_MILLIS)
            rule.waitForIdle()
        }
        assertTrue(done())
    }

    private fun save() = rule.onNodeWithTag(ShareTags.SAVE_IMAGES)

    /** 图加载好了才能勾。 */
    private fun toggle(index: Int) {
        awaitImage(index)
        rule.onNodeWithTag(ShareComponentTags.check(index)).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun named(name: String) = events.filter { it.name == name }.map { event -> event.fields.mapValues { it.value.content } }

    private fun counts(
        total: Int,
        succeeded: Int,
        failed: Int,
        cancelled: Int,
    ) = mapOf("total" to total, "succeeded" to succeeded, "failed" to failed, "cancelled" to cancelled).mapValues { it.value.toString() }

    @Test
    fun savesTheSelectedImagesOnceAndSaysHowMany() {
        rule.mainClock.autoAdvance = true
        open()
        toggle(1)
        save().performClick()
        settle { named(SAVE_EVENT).size == 1 }
        rule.onNodeWithText("已保存 2 张图片到相册").assertExists()
        assertEquals("存的是页面上那两张", 2, album.saved.size)

        // 再点：同一次进页已经存过，不再写
        save().performClick()
        settle()
        rule.onNodeWithText("所选图片已保存到相册，没有重复保存").assertExists()
        assertEquals(2, album.saved.size)
        assertEquals("没有开始保存就不记", listOf(counts(2, 2, 0, 0)), named(SAVE_EVENT))
    }

    @Test
    fun onlyNewImagesAreSavedTheSecondTime() {
        open()
        save().performClick()
        settle { album.saved.size == 1 }
        toggle(1)
        save().performClick()
        settle { named(SAVE_EVENT).size == 2 }
        assertEquals(2, album.saved.size)
        assertFalse("第二次存的是另一张", album.saved[0].first.contentEquals(album.saved[1].first))
        assertEquals(List(2) { counts(1, 1, 0, 0) }, named(SAVE_EVENT))
    }

    @Test
    fun nothingSavedIsNeverReportedAsSaved() {
        album.fail = true
        open()
        save().performClick()
        settle { named(SAVE_EVENT).size == 1 }
        rule.onNodeWithText("图片保存失败，请稍后重试").assertExists()
        listOf(ShareTags.COPY_ONLY, ShareTags.COPY_TEXT, ShareTags.SHARE, ShareTags.SAVE_IMAGES).forEach {
            rule.onNodeWithTag(it).assertIsEnabled()
        }
        assertEquals(listOf(counts(1, 0, 1, 0)), named(SAVE_EVENT))
        // 失败的不算存过，可以再存
        album.fail = false
        save().performClick()
        settle { album.saved.size == 1 }
        rule.onNodeWithText("已保存 1 张图片到相册").assertExists()
    }

    @Test
    fun aPartialSaveSaysTheRealCount() {
        open()
        toggle(1)
        var writes = 0
        album.before = { album.fail = ++writes == 2 }
        save().performClick()
        settle { named(SAVE_EVENT).size == 1 }
        rule.onNodeWithText("已保存 1/2 张图片，其余保存失败").assertExists()
        assertEquals(listOf(counts(2, 1, 1, 0)), named(SAVE_EVENT))
    }

    @Test
    fun tapsWhileSavingDoNothingAndLeavingStopsIt() {
        val gate = CompletableDeferred<Unit>()
        var started = 0
        album.before = {
            started += 1
            gate.await()
        }
        open()
        toggle(1)
        save().performClick()
        settle { started == 1 }
        save().assertIsNotEnabled().assertTextEquals("保存中")
        save().performClick()
        // 其余三个也不能点（design/specs/app-product-share.md「操作」）
        val others = listOf(ShareTags.COPY_ONLY, ShareTags.COPY_TEXT, ShareTags.SHARE)
        others.forEach { rule.onNodeWithTag(it).assertIsNotEnabled().performClick() }
        settle()
        assertEquals(1, started)
        assertTrue(copied.isEmpty())
        assertTrue(named("share_handoff").isEmpty())

        rule.runOnUiThread { share.followBackStackIds(setOf("other")) }
        settle { named(SAVE_EVENT).size == 1 }
        gate.complete(Unit)
        settle()
        assertTrue(album.saved.isEmpty())
        assertEquals("第二张没有开始", 1, started)
        assertEquals(listOf(counts(2, 0, 0, 2)), named(SAVE_EVENT))
        assertEquals(listOf(mapOf("stage" to "save_images")), named("share_cancel"))
        rule.onNodeWithTag(ShareTags.NOTICE).assertDoesNotExist()
    }

    /** 「保存中」比「保存图片」短一个字：不能因此改排法，点下去按钮跳位置。 */
    @Test
    @Config(qualifiers = "w412dp-h1600dp-xhdpi")
    fun theBottomBarKeepsItsLayoutWhileSaving() {
        val gate = CompletableDeferred<Unit>()
        var started = 0
        album.before = {
            started += 1
            gate.await()
        }
        open(fontScale = 1.3f)
        val tags = listOf(ShareTags.COPY_ONLY, ShareTags.COPY_TEXT, ShareTags.SAVE_IMAGES, ShareTags.SHARE)

        fun bounds() = tags.map { rule.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
        val before = bounds()
        save().performClick()
        settle { started == 1 }
        save().assertTextEquals("保存中")
        assertEquals(before, bounds())
        gate.complete(Unit)
        settle { named(SAVE_EVENT).size == 1 }
        assertEquals(before, bounds())
    }

    @Test
    fun noImageSelectedOrEditingDisablesIt() {
        open()
        save().assertIsEnabled()
        toggle(0)
        save().assertIsNotEnabled()
        rule.onNodeWithText("先选至少 1 张图片，才能保存图片；现在分享只带文案").assertExists()
        toggle(0)
        rule.onNodeWithTag(ShareTags.EDIT).performScrollTo().performClick()
        save().assertIsNotEnabled()
    }

    /** Android 8、9：没有这个按钮，说明里也不提保存。 */
    @Test
    fun withoutAnAlbumThereIsNoButton() {
        open(album = null)
        save().assertDoesNotExist()
        toggle(0)
        rule.onNodeWithText("没有选择图片，分享时只发送文案").assertExists()
    }

    @Test
    fun eachStepIsTrackedWithoutAnyContent() {
        open()
        rule.onNodeWithTag(ShareTags.COPY_ONLY).performClick()
        rule.onNodeWithTag(ShareTags.COPY_TEXT).performClick()
        rule.onNodeWithTag(ShareTags.SHARE).performClick()
        settle { named("share_handoff").size == 1 }
        handedOff = false
        rule.onNodeWithTag(ShareTags.SHARE).performClick()
        settle { named("share_handoff").size == 2 }
        save().performClick()
        settle { named(SAVE_EVENT).size == 1 }
        assertEquals(listOf(mapOf("result" to "success")), named("share_generate"))
        assertEquals(listOf(mapOf("kind" to "tpwd_only"), mapOf("kind" to "full_text")), named("share_copy"))
        assertEquals(
            listOf("handed_off", "failed").map { mapOf("handoff_channel" to "system", "result" to it) },
            named("share_handoff"),
        )
        assertEquals("两次复制，加上每次【分享】先复制一遍", 4, copied.size)
        // 没有在途步骤时离开，不记取消
        rule.runOnUiThread { share.followBackStackIds(setOf("other")) }
        settle()
        assertTrue(named("share_cancel").isEmpty())
        assertEquals(setOf("ProductShare"), events.map { it.page }.toSet())
        val sent = events.joinToString { "${it.fields} ${it.spm} ${it.traceId}" }
        listOf("http", "￥", "复古", "79", "link-1", "tb:7").forEach { assertFalse("埋点里不能有「$it」", it in sent) }
    }

    @Test
    fun afterAnAccountChangeNothingIsSavedOrTracked() {
        open()
        val before = events.size
        account = "u2"
        save().performClick()
        settle()
        assertTrue(album.saved.isEmpty())
        assertEquals(before, events.size)
        rule.onNodeWithTag(ShareTags.NOTICE).assertDoesNotExist()
    }

    @Test fun light() = snapshot("ProductShareSave-light")

    @Test fun dark() = snapshot("ProductShareSave-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2600dp-xhdpi")
    fun font200() = snapshot("ProductShareSave-font200-w390", fontScale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi")
    fun narrow() = snapshot("ProductShareSave-w320")

    private fun snapshot(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        open(dark = dark, fontScale = fontScale)
        save().assertTextContains("保存图片")
        rule.onRoot().captureRoboImage("src/test/snapshots/promo-v/$name.png")
    }

    private companion object {
        const val SAVE_EVENT = "share_save_images"
        const val IMAGE_COUNT = 2
        const val WAIT_SECONDS = 10L
        const val SETTLE_ROUNDS = 6
        const val ROUND_MILLIS = 20L
        const val BLUE = 0xFF3A7AFE.toInt()
        const val ORANGE = 0xFFF2994A.toInt()
        const val IMG1 = "https://img.example.test/1.png"
        const val IMG2 = "https://img.example.test/2.png"
        const val MATERIALS =
            """{"link_id":"link-1","share_url":"https://share.example.test/s/1","tpwd":"￥AbCd123￥","poster_url":null,
            "images":[{"url":"$IMG1"},{"url":"$IMG2"}],
            "copy":{"default_text":"复古蓝牙音箱\n券后 ¥79.00 · 12-17 取价\n口令 ￥AbCd123￥\n价格以下单页为准",
            "parts":{"title":"复古蓝牙音箱","price_line":"券后 ¥79.00 · 12-17 取价","pre_coupon_line":"券前价 ¥89.00",
            "coupon_line":"券面额 ¥10.00","tpwd_line":"口令 ￥AbCd123￥","link_line":null},
            "include_default":["title","price_line","tpwd_line"]},
            "est_promo":{"rebate_min_fen":234,"rebate_max_fen":234,"rebate_basis":"normal"},"quoted_at":"2026-12-17T09:30:00+08:00"}"""
    }
}
