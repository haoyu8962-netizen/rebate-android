package com.couli.app.share

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.gallery.GalleryFixtures
import com.couli.app.gallery.GallerySaver
import com.couli.app.gallery.MemoryAlbum
import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.RouteDestination
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.app.trade.OriginalImage
import com.couli.core.designsystem.ModalFocus
import com.couli.core.network.ApiResult
import com.couli.feature.product.ProductShareScreen
import com.couli.feature.product.ShareComponentTags
import com.couli.feature.product.ShareHandoff
import com.couli.feature.product.SharePart
import com.couli.feature.product.ShareTags
import com.couli.generated.DefaultTexts
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 分享商品页生成之后的操作（BR-TEXT-14 表 C、BR-TEXT-20 细则；design/specs/app-product-share.md），走真实 AppShare 接线：
 * 选图只认加载好的、大图里看图勾图存图、编辑文案收起与放弃、规则与分享订单的去处。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每条规则一个用例，另有几种画面的截图
class ProductSharePageTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }
    private val album = MemoryAlbum()
    private val copied = mutableListOf<String>()
    private val broken = mutableSetOf<String>()

    /** 图换成竖版白底的。 */
    private var poster = false
    private val fetched = mutableListOf<String>()
    private val went = mutableListOf<String>()

    @After fun close() = host.close()

    @Suppress("LongParameterList") // 一种画面的各项取值
    private fun open(
        dark: Boolean = false,
        fontScale: Float = 1f,
        reply: ApiResult = MeVisualFixtures.ok(json(MATERIALS)),
        product: String? = null,
        help: Boolean = true,
        orders: Boolean = true,
    ) {
        host.start("ShareHub")
        host.api.reply = { reply }
        val share =
            AppShare(
                host.api,
                host.clipboard.routing,
                { "u1" },
                { url ->
                    fetched += url
                    when {
                        url in broken -> null
                        poster -> whitePoster()
                        else -> GalleryFixtures.png(if (url == IMG1) BLUE else ORANGE)
                    }
                },
                { copied.add(it) },
                available = { true },
                gallery = GallerySaver(album, { _, _ -> OriginalImage.Failed(OriginalImage.Reason.UNAVAILABLE) }),
            )
        val page = RouteDestination("ProductShare", """{"platform":"taobao","product_key":"tb:7"}""", false)
        if (product != null) rule.runOnUiThread { share.openFromDetail("taobao", "tb:7", json(product)) }
        val config =
            share.config(
                page,
                "entry",
                ShareHandoff { true },
                { went += "back" },
                { went += "help" }.takeIf { help },
                { went += "orders" }.takeIf { orders },
            )
        host.show(dark, fontScale) { ProductShareScreen(checkNotNull(config)) }
        settle()
    }

    /** 取图、解码在别的线程上，等到 [done]。 */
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

    private fun node(tag: String) = rule.onNodeWithTag(tag)

    private fun field() = rule.onNode(hasSetTextAction())

    private fun tap(tag: String) {
        node(tag).performClick()
        rule.waitForIdle()
    }

    private fun scrollAndTap(tag: String) {
        node(tag).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** 第 [index] 张加载好了（能勾）。 */
    private fun awaitTile(index: Int) =
        settle { rule.onAllNodes(hasTestTag(ShareComponentTags.check(index)) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }

    // ---------------------------------------------------------------- 商品摘要

    /** 预售、规格不确定的说明写在摘要里（BR-PRICE-22、BR-PROD-04），不进发出去的文案；普通商品没有。 */
    @Test
    fun presaleAndSpecNotesStayInTheSummary() {
        open(product = card().replaceFirst("{", """{"is_presale":true,"price_spec_hint":"spec_uncertain","""))
        rule.onNodeWithText(PRESALE_NOTE).assertExists()
        rule.onNodeWithText(SPEC_NOTE).assertExists()
        tap(ShareTags.COPY_TEXT)
        assertTrue(copied.single().let { PRESALE_NOTE !in it && SPEC_NOTE !in it })
    }

    @Test
    fun anOrdinaryProductHasNoExtraNotes() {
        open(product = card())
        rule.onNodeWithText(PRESALE_NOTE).assertDoesNotExist()
        rule.onNodeWithText(SPEC_NOTE).assertDoesNotExist()
    }

    /** 起价商品的价格带「起」（BR-PROD-04），写法和商品详情一样；不再加规格说明，也不改服务端给的文案。 */
    @Test
    fun aStartingPriceSaysSoInTheSummaryOnly() {
        open(product = hinted("\"price_from\""))
        rule.onNodeWithText("¥46.78 起", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("券后 46.78 元 起").assertExists()
        rule.onNodeWithText(SPEC_NOTE).assertDoesNotExist()
        tap(ShareTags.COPY_TEXT)
        assertTrue(copied.single(), "券后 ¥79.00 · 12-17 取价" in copied.single().lines())
    }

    /** 生成失败时摘要还在，同样带「起」。 */
    @Test
    fun aStartingPriceSaysSoWhenGeneratingFailed() {
        open(reply = ProductShareHost.failure(FAILED), product = hinted("\"price_from\""))
        rule.onNodeWithText("¥46.78 起", useUnmergedTree = true).assertExists()
    }

    /** 规格不确定、没有标记、不认识的标记都不写「起」。 */
    @Test
    fun anUncertainSpecIsNotAStartingPrice() = notAStartingPrice("\"spec_uncertain\"")

    @Test
    fun aMissingHintIsNotAStartingPrice() = notAStartingPrice("null")

    @Test
    fun anUnknownHintIsNotAStartingPrice() = notAStartingPrice("\"something_new\"")

    private fun notAStartingPrice(hint: String) {
        open(product = hinted(hint))
        rule.onNodeWithText("¥46.78", useUnmergedTree = true).assertExists()
        rule.onAllNodes(textMatcher(" 起", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }

    /** 没有价格时不单独冒出一个「起」。 */
    @Test
    fun aStartingPriceWithoutAPriceShowsNoAmount() {
        open(product = hinted("\"price_from\"", final = "null"))
        rule.onAllNodes(textMatcher("起", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }

    /** 标题前的标签和详情一样：天猫店铺写「天猫」，其余写平台名（BR-TEXT-14 表 C `platform.tag.*`、BR-PROD-10）。 */
    @Test
    fun aTmallProductIsLabelledTmall() = tagged("\"tmall\"", shown = "天猫", absent = "淘宝")

    @Test
    fun aTaobaoShopIsLabelledTaobao() = tagged("\"taobao\"", shown = "淘宝", absent = "天猫")

    @Test
    fun anUnknownShopIsLabelledWithThePlatform() = tagged("null", shown = "淘宝", absent = "天猫")

    private fun tagged(
        shop: String,
        shown: String,
        absent: String,
    ) {
        open(product = card().replaceFirst("{", """{"shop_type":$shop,"""))
        rule.onNodeWithText(shown, useUnmergedTree = true).assertExists()
        rule.onNodeWithText(absent, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun hinted(
        hint: String,
        final: String = "4678",
    ) = card()
        .replace("\"price_fen\":8900", "\"price_fen\":5678")
        .replace("\"final_price_fen\":7900", "\"final_price_fen\":$final")
        .replaceFirst("{", """{"price_spec_hint":$hint,""")

    // ---------------------------------------------------------------- 选图

    /** 没加载出来的不能勾，【全选】也不带上它；点它只重取这一张，取到了就能勾。 */
    @Test
    fun onlyLoadedImagesCanBeSelectedAndAFailedOneLoadsAgain() {
        broken += IMG2
        open()
        awaitTile(2)
        node(ShareComponentTags.check(1)).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("还没加载好的图片暂时不能选", substring = true).assertExists()
        node(ShareTags.SELECT_ALL).assertTextContains("全选")
        scrollAndTap(ShareTags.SELECT_ALL)
        node(ShareTags.SELECTED_COUNT).assertTextEquals("已选 2 / 3")
        node(ShareTags.SELECT_ALL).assertTextContains("取消全选")

        broken.clear()
        fetched.clear()
        scrollAndTap(ShareComponentTags.tile(1))
        awaitTile(1)
        assertEquals(listOf(IMG2), fetched)
        node(ShareComponentTags.VIEWER).assertDoesNotExist()
        scrollAndTap(ShareComponentTags.check(1))
        node(ShareTags.SELECTED_COUNT).assertTextEquals("已选 3 / 3")
        rule.onNodeWithText("还没加载好的图片暂时不能选", substring = true).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 大图

    /** 大图：写着第几张、图名、发出去排第几；这里勾的就是页面上的选择；【保存这张】只存眼前这张，存过不再存。 */
    @Test
    fun theViewerNamesTicksAndSavesTheShownImage() {
        open()
        awaitTile(1)
        scrollAndTap(ShareComponentTags.tile(1))
        node(ShareComponentTags.VIEWER_CAPTION).assertTextEquals("图 2 · 商品图 · 未选")
        tap(ShareComponentTags.VIEWER_CHECK)
        node(ShareComponentTags.VIEWER_CAPTION).assertTextEquals("图 2 · 商品图 · 发出去时排第 2 张")

        tap(ShareComponentTags.VIEWER_SAVE)
        settle { album.saved.size == 1 && noticeShown() }
        rule.onNodeWithText("已保存 1 张图片到相册").assertIsDisplayed()
        settle { isEnabled(ShareComponentTags.VIEWER_SAVE) }
        tap(ShareComponentTags.VIEWER_SAVE)
        settle()
        rule.onNodeWithText("这张图片已保存到相册，没有重复保存").assertIsDisplayed()
        assertEquals(1, album.saved.size)

        tap(ShareComponentTags.VIEWER_DONE)
        node(ShareComponentTags.VIEWER).assertDoesNotExist()
        node(ShareTags.SELECTED_COUNT).assertTextEquals("已选 2 / 3")
    }

    /** 大图关掉后，焦点回到点开它的那一格；【完成】【关闭】一样。 */
    @Test
    fun closingTheViewerReturnsFocusToTheTile() {
        open()
        awaitTile(2)
        listOf(1 to ShareComponentTags.VIEWER_DONE, 2 to ShareComponentTags.VIEWER_CLOSE).forEach { (index, close) ->
            scrollAndTap(ShareComponentTags.tile(index))
            node(ShareComponentTags.tile(index)).assertIsNotFocused()
            tap(close)
            node(ShareComponentTags.VIEWER).assertDoesNotExist()
            val wait = ModalFocus.RESTORE_DELAY_MILLIS + FOCUS_SLACK_MILLIS
            rule.mainClock.advanceTimeBy(wait)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(wait))
            rule.waitForIdle()
            node(ShareComponentTags.tile(index)).assertIsFocused()
        }
    }

    private fun noticeShown() = rule.onAllNodes(hasTestTag(ShareTags.NOTICE)).fetchSemanticsNodes().isNotEmpty()

    private fun isEnabled(tag: String) = rule.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()

    // ---------------------------------------------------------------- 文案

    /** 收起时草稿还在：复制、保存、分享都暂停，主按钮换成【继续编辑文案】；接着改完才生效。 */
    @Test
    fun aCollapsedDraftWaitsUntilItIsFinished() {
        open()
        scrollAndTap(ShareTags.EDIT)
        rule.onNodeWithText("淘口令与价格说明固定接在文案末尾，不能修改或删除").assertExists()
        field().performTextReplacement("自己写的一句")
        rule.onNodeWithContentDescription("收起").performClick()
        rule.waitForIdle()
        node(ShareTags.EDIT_FIELD).assertDoesNotExist()
        node(ShareTags.SHARE).assertDoesNotExist()
        listOf(ShareTags.COPY_ONLY, ShareTags.COPY_TEXT, ShareTags.SAVE_IMAGES).forEach { node(it).assertIsNotEnabled() }
        node(ShareTags.part(SharePart.TITLE)).assertIsNotEnabled()
        node(ShareTags.COPY_BOX).assert(textMatcher("自己写的一句", substring = true).not())

        tap(ShareTags.EDIT_CONTINUE)
        field().assertTextContains("自己写的一句")
        tap(ShareTags.EDIT_DONE)
        node(ShareTags.COPY_BOX).assertTextContains("自己写的一句", substring = true)
        rule.onNodeWithText("已编辑").assertExists()
        tap(ShareTags.COPY_TEXT)
        assertEquals(1, copied.size)
        assertTrue("口令和价格说明还在末尾", copied.single().startsWith("自己写的一句\n口令 ￥AbCd123￥\n"))
    }

    /** 【放弃修改】回到上一次完成的文案。 */
    @Test
    fun discardingReturnsToTheLastFinishedText() {
        open()
        scrollAndTap(ShareTags.EDIT)
        field().performTextReplacement("第一次")
        tap(ShareTags.EDIT_DONE)
        scrollAndTap(ShareTags.EDIT)
        field().performTextReplacement("第二次")
        tap(ShareTags.EDIT_CANCEL)
        node(ShareTags.COPY_BOX).assertTextContains("第一次", substring = true)
        node(ShareTags.SHARE).assertIsEnabled()
    }

    /** 点【分享】先复制，并说一声（BR-TEXT-14 表 C share.system_share.copied）；Android 13 起系统自己也会提示，照样说。 */
    @Test
    fun sharingSaysTheTextWasCopied() {
        open()
        tap(ShareTags.SHARE)
        assertEquals(1, copied.size)
        rule.onNodeWithText("文案已复制，可在目标应用粘贴").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 提示的位置

    /** 轻提示在底栏上方，不盖住商品摘要，也不盖住按钮（界面规则 V-2）。 */
    @Test
    fun theNoticeSitsAboveTheBottomBar() {
        open(product = card())
        tap(ShareTags.COPY_TEXT)
        val notice = node(ShareTags.NOTICE).fetchSemanticsNode().boundsInRoot
        val promo = node(ShareTags.EST_PROMO).fetchSemanticsNode().boundsInRoot
        val first = node(ShareTags.COPY_ONLY).fetchSemanticsNode().boundsInRoot
        assertTrue("在商品摘要下面", notice.top >= promo.bottom)
        assertTrue("在底栏按钮上面", notice.bottom <= first.top)
    }

    // ---------------------------------------------------------------- 大字号、窄屏

    /** 320 宽、200% 字号：两个按钮并排放不下就各占一行，同宽，字都在一行里。 */
    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun sideBySideButtonsStackWhenTheyDoNotFit() {
        RuntimeEnvironment.setFontScale(2f)
        open(fontScale = 2f)
        awaitTile(0)
        assertStacked(ShareTags.COPY_TEXT, ShareTags.COPY_ONLY)
        scrollAndTap(ShareComponentTags.tile(0))
        assertStacked(ShareComponentTags.VIEWER_DONE, ShareComponentTags.VIEWER_SAVE)
        tap(ShareComponentTags.VIEWER_DONE)
        scrollAndTap(ShareTags.EDIT)
        assertStacked(ShareTags.EDIT_DONE, ShareTags.EDIT_CANCEL)
    }

    /** 320 宽、标准字号：底栏两个复制按钮放得下，还是并排、等高，【复制文案】在右。 */
    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun theCopyButtonsStaySideBySideWhenTheyFit() {
        open()
        val left = node(ShareTags.COPY_ONLY).fetchSemanticsNode().boundsInRoot
        val right = node(ShareTags.COPY_TEXT).fetchSemanticsNode().boundsInRoot
        assertTrue("并排", left.right <= right.left)
        assertEquals("同一行", left.top, right.top, 1f)
        assertEquals("同高", left.height, right.height, 1f)
    }

    private fun assertStacked(
        above: String,
        below: String,
    ) {
        val upper = node(above).fetchSemanticsNode().boundsInRoot
        val lower = node(below).fetchSemanticsNode().boundsInRoot
        assertTrue("$above 在 $below 上面", upper.bottom <= lower.top)
        assertEquals("同宽", upper.width, lower.width, 1f)
        assertEquals("同高", upper.height, lower.height, 1f)
    }

    // ---------------------------------------------------------------- 规则与订单

    @Test
    fun theRulesSheetExplainsAndLeadsToTheFullRules() {
        open()
        scrollAndTap(ShareTags.RULES)
        rule.onNodeWithText(checkNotNull(DefaultTexts.text("share_hub.rule_note"))).assertIsDisplayed()
        tap(ShareTags.RULE_MORE)
        assertEquals(listOf("help"), went)
        node(ShareTags.RULE_MORE).assertDoesNotExist()
        scrollAndTap(ShareTags.ORDERS)
        assertEquals(listOf("help", "orders"), went)
    }

    /** 帮助中心没配这篇、此刻去不了订单页时，不留点了没反应的字。 */
    @Test
    fun withoutDestinationsThereAreNoLinks() {
        open(help = false, orders = false)
        node(ShareTags.ORDERS).assertDoesNotExist()
        scrollAndTap(ShareTags.RULES)
        node(ShareTags.RULE_MORE).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 画面

    @Test fun editorLight() = editor("ProductShare-edit-light")

    @Test fun editorDark() = editor("ProductShare-edit-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun editorFont200() = editor("ProductShare-edit-font200-w320", fontScale = 2f)

    private fun editor(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        open(dark, fontScale)
        awaitTile(1)
        node(ShareTags.EDIT).performSemanticsAction(SemanticsActions.OnClick)
        capture(name)
    }

    @Test
    fun draftLight() {
        open()
        awaitTile(1)
        scrollAndTap(ShareTags.EDIT)
        field().performTextReplacement("自己写的一句")
        rule.onNodeWithContentDescription("收起").performClick()
        capture("ProductShare-draft-light")
    }

    @Test fun viewerLight() = viewer("ProductShare-viewer-light")

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun viewerFont200() = viewer("ProductShare-viewer-font200-w320", fontScale = 2f)

    private fun viewer(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        // 大图是另一个窗口，跟系统字号走
        RuntimeEnvironment.setFontScale(fontScale)
        open(dark, fontScale)
        awaitTile(0)
        scrollAndTap(ShareComponentTags.tile(0))
        node(ShareComponentTags.VIEWER_CAPTION).assertIsDisplayed()
        capture(name)
    }

    /** 竖版白底的图：顶栏、底栏在图外面，看得清。 */
    @Test
    fun viewerPosterLight() {
        poster = true
        viewer("ProductShare-viewer-poster-light")
    }

    @Test
    fun viewerPosterDark() {
        poster = true
        viewer("ProductShare-viewer-poster-dark", dark = true)
    }

    /** 放大之后也一样。 */
    @Test
    fun viewerPosterZoomedLight() {
        poster = true
        open()
        awaitTile(0)
        scrollAndTap(ShareComponentTags.tile(0))
        val picture = hasContentDescription("商品图 1") and hasAnyAncestor(hasTestTag(ShareComponentTags.VIEWER))
        rule.onNode(picture).performTouchInput { doubleClick() }
        capture("ProductShare-viewer-poster-zoomed-light")
    }

    /** 一张没加载出来。 */
    @Test
    @Config(qualifiers = "w390dp-h1400dp-xhdpi")
    fun imageFailedLight() {
        broken += IMG2
        open(product = card())
        awaitTile(2)
        capture("ProductShare-image-failed-light")
    }

    @Test
    fun rulesLight() {
        open()
        awaitTile(1)
        scrollAndTap(ShareTags.RULES)
        capture("ProductShare-rules-light")
    }

    @Test fun needsAuthorizationLight() = failed("ProductShare-auth-light", AUTH)

    @Test fun needsAuthorizationDark() = failed("ProductShare-auth-dark", AUTH, dark = true)

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xhdpi")
    fun needsAuthorizationFont200() = failed("ProductShare-auth-font200-w320", AUTH, fontScale = 2f)

    /** 去授权被限流：【去授权】置灰，写明操作太频繁。 */
    @Test
    fun authorizationWaitLight() {
        ProductShareHost(rule).use { wired ->
            wired.server.reply(ProductShareHost.CREATE, ProductShareHost.unauthorized(AUTH))
            wired.server.reply(ProductShareHost.BIND, ProductShareHost.failure(LIMITED, waitMillis = LONG_WAIT_MILLIS))
            wired.open("taobao", json(card()))
            wired.openSheet()
            wired.consent()
            capture("ProductShare-auth-wait-light")
        }
    }

    @Test fun startingPriceLight() = startingPrice("ProductShare-from-light")

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun startingPriceFont200() = startingPrice("ProductShare-from-font200-w320", fontScale = 2f)

    private fun startingPrice(
        name: String,
        fontScale: Float = 1f,
    ) {
        open(fontScale = fontScale, product = hinted("\"price_from\""))
        awaitTile(0)
        capture(name)
    }

    @Test fun retryLight() = failed("ProductShare-retry-light", FAILED)

    /** 返利被停用：客服出口由真实接线给。 */
    @Test
    fun blockedLight() {
        ProductShareHost(rule).use { wired ->
            wired.server.reply(ProductShareHost.CREATE, ProductShareHost.failure(BLOCKED))
            wired.open("taobao", json(card()))
            capture("ProductShare-blocked-light")
        }
    }

    private fun failed(
        name: String,
        code: Int,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        open(dark, fontScale, reply = ProductShareHost.failure(code), product = card())
        capture(name)
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun capture(name: String) {
        rule.waitForIdle()
        captureScreenRoboImage("src/test/snapshots/promo-v/$name.png")
    }

    private companion object {
        const val PRESALE_NOTE = "定金与尾款以下单页为准"
        const val SPEC_NOTE = "规格以下单页为准"
        const val WAIT_SECONDS = 10L
        const val SETTLE_ROUNDS = 6
        const val ROUND_MILLIS = 20L
        const val FOCUS_SLACK_MILLIS = 200L
        const val BLUE = 0xFF3A7AFE.toInt()
        const val ORANGE = 0xFFF2994A.toInt()
        const val AUTH = 30101
        const val LIMITED = 42901
        const val LONG_WAIT_MILLIS = 60_000L
        const val FAILED = 50303
        const val BLOCKED = 30153
        const val IMG1 = "https://img.example.test/1.png"
        const val IMG2 = "https://img.example.test/2.png"
        const val IMG3 = "https://img.example.test/3.png"

        /** 竖版白底，上下边各一道橙色：看得出图有没有被挡住。 */
        fun whitePoster(): ByteArray {
            val bitmap = Bitmap.createBitmap(300, 900, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            Canvas(bitmap).apply {
                val edge = Paint().apply { color = ORANGE }
                drawRect(0f, 0f, 300f, 12f, edge)
                drawRect(0f, 888f, 300f, 900f, edge)
            }
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        fun card() = PromotionFixture.card("tb:7").replace("\"platform\":\"jd\"", "\"platform\":\"taobao\"")

        const val MATERIALS =
            """{"link_id":"link-1","share_url":"https://share.example.test/s/1","tpwd":"￥AbCd123￥","poster_url":null,
            "images":[{"url":"$IMG1"},{"url":"$IMG2"},{"url":"$IMG3"}],
            "copy":{"default_text":"复古蓝牙音箱\n券后 ¥79.00 · 12-17 取价\n口令 ￥AbCd123￥\n价格以下单页为准",
            "parts":{"title":"复古蓝牙音箱","price_line":"券后 ¥79.00 · 12-17 取价","pre_coupon_line":"券前价 ¥89.00",
            "coupon_line":"券面额 ¥10.00","tpwd_line":"口令 ￥AbCd123￥","link_line":null},
            "include_default":["title","price_line","tpwd_line"]},
            "est_promo":{"rebate_min_fen":234,"rebate_max_fen":234,"rebate_basis":"normal"},"quoted_at":"2026-12-17T09:30:00+08:00"}"""
    }
}
