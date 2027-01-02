package com.couli.app.share

import android.app.Application
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.gallery.GalleryFixtures
import com.couli.app.gallery.MemoryAlbum
import com.couli.app.share.ProductShareHost.Companion.AUTH_URL
import com.couli.app.share.ProductShareHost.Companion.CONTACT
import com.couli.app.share.ProductShareHost.Companion.CREATE
import com.couli.app.share.ProductShareHost.Companion.GENERATE_FAILED
import com.couli.app.share.ProductShareHost.Companion.RETRY
import com.couli.app.share.ProductShareHost.Companion.SHARE_URL
import com.couli.app.share.ProductShareHost.Companion.TO_PRODUCT
import com.couli.app.share.ProductShareHost.Companion.TPWD
import com.couli.app.share.ProductShareHost.Companion.changed
import com.couli.app.share.ProductShareHost.Companion.failure
import com.couli.app.share.ProductShareHost.Companion.materials
import com.couli.app.share.ProductShareHost.Companion.offline
import com.couli.app.share.ProductShareHost.Companion.ok
import com.couli.app.share.ProductShareHost.Companion.unauthorized
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.feature.product.ProductShareConfig
import com.couli.feature.product.ProductShareViewModel
import com.couli.feature.product.ShareComponentTags
import com.couli.feature.product.ShareFailureKind
import com.couli.feature.product.ShareHandoff
import com.couli.feature.product.SharePayload
import com.couli.feature.product.SharePhase
import com.couli.feature.product.ShareSaveImage
import com.couli.feature.product.ShareTags
import com.couli.generated.DefaultTexts
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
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
 * 返利停用（30153）对同一次登录、同一平台的所有分享页生效（BR-ID-17、BR-ATTR-10；BR-TEXT-14 表 A 30153 分享场景）：不管哪一页问出来的，
 * 已经生成好的物料都不能再用，在途的保存、分享也停下；只有服务端对这个平台明确说成功才解除。别的平台、别的登录不受影响。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每条规则一个用例
class ProductShareBlockedTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductShareHost(rule) }
    private val album = MemoryAlbum()

    @After fun close() = host.close()

    private val reason get() = checkNotNull(DefaultTexts.text("error.30153"))

    private fun tapTag(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        host.settle()
    }

    /** 再开一页，这一页问出停用。 */
    private fun pushBlocked(platform: String) {
        host.server.reply(CREATE, failure(BLOCKED))
        host.push(platform)
        host.assertFailure(reason, CONTACT, BACK)
    }

    // ---------------------------------------------------------------- 回到先前那一页

    @Test fun theEarlierTaobaoPageStops() = theEarlierPageStops("taobao")

    @Test fun theEarlierJdPageStops() = theEarlierPageStops("jd")

    @Test fun theEarlierPinduoduoPageStops() = theEarlierPageStops("pdd")

    /** 先前那一页已经生成好：回去看到的是停用说明和它的两个出口，没有物料，也不再请求。 */
    private fun theEarlierPageStops(platform: String) {
        host.open(platform, json(card(ProductShareHost.KEY).replace("\"platform\":\"jd\"", "\"platform\":\"$platform\"")))
        host.assertReady(platform)
        pushBlocked(platform)
        host.back()
        host.assertFailure(reason, CONTACT, TO_PRODUCT)
        host.tap(CONTACT)
        assertEquals(listOf("ProductShare"), host.contacts)
        host.tap(TO_PRODUCT)
        assertEquals(1, host.backs)
        assertEquals("不再生成", 2, host.creates().size)
        assertTrue(host.copied.isEmpty())
    }

    /** 另一页在去授权的时候才知道停用。 */
    @Test fun aStopFoundBeforeAuthorizingReachesTheEarlierPage() {
        host.open("taobao")
        host.server.reply(CREATE, unauthorized())
        host.server.reply(AUTH_URL, failure(BLOCKED))
        host.push("taobao")
        host.openSheet()
        host.consent()
        host.assertFailure(reason, CONTACT, BACK)
        host.back()
        host.assertFailure(reason, CONTACT, BACK)
    }

    /** 从拼多多回来才知道停用。 */
    @Test fun aStopFoundAfterPinduoduoReachesTheEarlierPage() {
        host.open("pdd")
        host.server.reply(CREATE, unauthorized(PDD_UNAUTHORIZED))
        host.push("pdd")
        host.openSheet()
        host.consent()
        host.server.binding = "blocked"
        host.awayAndBack()
        host.assertFailure(reason, CONTACT, BACK)
        host.back()
        host.assertFailure(reason, CONTACT, BACK)
    }

    /** 反过来：下面那一页的结果后到，说停用，正看着的这一页当场停下。 */
    @Test fun aLateAnswerFromThePageBelowStopsTheOneOnTop() {
        val late = host.server.hold(CREATE)
        host.open("taobao")
        host.push("taobao")
        host.assertReady()
        late.complete(failure(BLOCKED))
        host.settle()
        host.assertFailure(reason, CONTACT, BACK)
        assertTrue(host.share.rebateBlocked("taobao"))
    }

    // ---------------------------------------------------------------- 在途的动作

    /** 先前那一页正在存图：正写的那张不留下，后面的不再开始，也不说已保存。 */
    @Test fun savingOnTheEarlierPageStops() {
        val gate = CompletableDeferred<Unit>()
        var started = 0
        album.before = {
            started += 1
            gate.await()
        }
        openWithImages()
        rule.onNodeWithTag(ShareComponentTags.check(1)).performScrollTo().performClick()
        tapTag(ShareTags.SAVE_IMAGES)
        host.waitUntil("开始存第一张") { started == 1 }
        pushBlocked("taobao")
        gate.complete(Unit)
        host.linger()
        assertEquals("相册里没有新图", 0, album.saved.size)
        assertEquals("第二张没有开始", 1, started)
        host.back()
        assertEquals(0, host.textCount("已保存", substring = true))
        host.assertFailure(reason, CONTACT, BACK)
    }

    /** 先前那一页点了【分享】、还在准备：系统分享面板不再打开。 */
    @Test fun handingOffFromTheEarlierPageStops() {
        startHandingOff()
        pushBlocked("taobao")
        checkNotNull(host.preparing).countDown()
        host.linger()
        assertEquals("没有打开系统分享", 0, host.panels.size)
    }

    private fun startHandingOff() {
        host.preparing = CountDownLatch(1)
        host.open("taobao")
        tapTag(ShareTags.SHARE)
        assertEquals("还在准备", 0, host.panels.size)
    }

    /** 大图开着时得知停用：大图关掉，不能再存。 */
    @Test fun anOpenImageClosesWhenThePlatformIsStopped() {
        val late = host.server.hold(CREATE)
        openWithImages(first = null)
        host.server.reply(CREATE, ok(materials(images = listOf(IMG1, IMG2))))
        host.push("taobao")
        awaitImage(0)
        rule.onNodeWithTag(ShareComponentTags.tile(0)).performScrollTo().performClick()
        host.settle()
        rule.onNodeWithTag(ShareComponentTags.VIEWER).assertExists()
        late.complete(failure(BLOCKED))
        host.settle()
        rule.onNodeWithTag(ShareComponentTags.VIEWER).assertDoesNotExist()
        host.assertFailure(reason, CONTACT, BACK)
    }

    private fun openWithImages(first: String? = materials(images = listOf(IMG1, IMG2))) {
        host.album = album
        host.pictures = { GalleryFixtures.png() }
        if (first != null) host.server.reply(CREATE, ok(first))
        host.open("taobao")
        if (first != null) awaitImage(1)
    }

    private fun awaitImage(index: Int) =
        host.waitUntil("第 ${index + 1} 张加载好") {
            rule.onAllNodes(hasTestTag(ShareComponentTags.check(index)) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }

    /** 页面还没来得及换，手已经点下去：复制、存图、分享的出口自己也拦；别的平台照常。 */
    @Test fun nothingLeavesAPageOfTheStoppedPlatform() {
        host.album = album
        val handed = mutableListOf<String>()
        host.open("taobao")
        val taobao = exits("taobao", handed)
        val jd = exits("jd", handed)
        assertEquals("停用之前都能用", listOf(true, true, true), use(taobao, "先前"))
        host.copied.clear()
        handed.clear()
        pushBlocked("taobao")
        assertEquals("复制、分享、存图", listOf(false, false, false), use(taobao, "淘宝"))
        assertEquals(listOf(true, true, true), use(jd, "京东"))
        assertEquals(listOf("京东"), host.copied)
        assertEquals(listOf("京东"), handed)
    }

    private fun exits(
        platform: String,
        handed: MutableList<String>,
    ): ProductShareConfig =
        checkNotNull(host.share.config(host.page(platform), "exits-$platform", ShareHandoff { handed.add(it.text) }, {})) { platform }

    /** 依次复制、分享、存图，各自成没成。 */
    private fun use(
        config: ProductShareConfig,
        text: String,
    ): List<Boolean> =
        runBlocking {
            val before = album.saved.size
            val copied = config.copy(text)
            val shared = config.handoff.handOff(SharePayload(emptyList(), text))
            checkNotNull(config.saver).save(listOf(ShareSaveImage(IMG1, GalleryFixtures.png()))) { _, _ -> }
            listOf(copied, shared, album.saved.size > before)
        }

    // ---------------------------------------------------------------- 不受影响的

    /** 京东停用：淘宝那一页照常复制，准备中的分享照常打开。 */
    @Test fun anotherPlatformKeepsWorking() {
        startHandingOff()
        pushBlocked("jd")
        checkNotNull(host.preparing).countDown()
        host.waitUntil("系统分享打开了") { host.panels.size == 1 }
        host.back()
        host.assertReady()
        host.copied.clear()
        tapTag(ShareTags.COPY_TEXT)
        assertTrue(host.copied.single(), TPWD in host.copied.single())
    }

    @Test fun theNextSignInIsNotStopped() = notHeldAgainstTheNext { host.signInAgain() }

    @Test fun theNextAccountIsNotStopped() =
        notHeldAgainstTheNext {
            host.account = "u2"
            host.signInAgain()
        }

    private fun notHeldAgainstTheNext(change: () -> Unit) {
        host.open("taobao")
        pushBlocked("taobao")
        change()
        host.push("taobao", "tb:9")
        assertUsable()
    }

    /** 上一次登录问来的停用后到：不停现在这一次登录的页面。 */
    @Test fun aLateStopFromThePreviousSignInDoesNotReachThisOne() {
        val late = host.server.hold(CREATE)
        host.open("taobao")
        host.signInAgain()
        host.push("taobao")
        late.complete(failure(BLOCKED))
        host.settle()
        assertUsable()
    }

    private fun assertUsable() {
        host.assertReady()
        tapTag(ShareTags.COPY_TEXT)
        assertTrue(host.copied.single(), TPWD in host.copied.single())
        assertFalse(host.share.rebateBlocked("taobao"))
    }

    // ---------------------------------------------------------------- 回包丢了的那一页再点【重试】

    @Test fun retryingTheEarlierTaobaoPageStaysStopped() = retryingTheEarlierPageStaysStopped("taobao")

    @Test fun retryingTheEarlierJdPageStaysStopped() = retryingTheEarlierPageStaysStopped("jd")

    @Test fun retryingTheEarlierPinduoduoPageStaysStopped() = retryingTheEarlierPageStaysStopped("pdd")

    /** 服务端还存着停用之前那次的成功：先前那一页再点【重试】，不能靠它拿到物料或解除停用。 */
    private fun retryingTheEarlierPageStaysStopped(platform: String) {
        loseTheFirst(platform)
        pushBlocked(platform)
        host.back()
        host.assertFailure(GENERATE_FAILED, RETRY)
        host.server.reply(CREATE, failure(BLOCKED))
        host.tap(RETRY)
        host.assertFailure(reason, CONTACT, BACK)
        assertTrue("还是停用", host.share.rebateBlocked(platform))
        assertFalse("停用之前的键不再用", firstKey() == lastKey())
        assertEquals(3, host.creates().size)
    }

    /** 服务端对新的请求说成功：解除，能用。 */
    @Test fun retryingWithANewKeyCanLiftTheStop() {
        loseTheFirst("taobao")
        pushBlocked("taobao")
        host.back()
        host.tap(RETRY)
        assertFalse("停用之前的键不再用", firstKey() == lastKey())
        assertUsable()
    }

    /** 没有停用过：重试沿用原键，拿回丢掉的那一份。 */
    @Test fun withoutAStopTheRetryKeepsItsKey() {
        loseTheFirst("taobao")
        retriesWithTheSameKey(0)
    }

    /** 京东停用，不动淘宝这一页的键。 */
    @Test fun aStopOfAnotherPlatformKeepsTheKey() {
        loseTheFirst("taobao")
        pushBlocked("jd")
        host.back()
        retriesWithTheSameKey(0)
    }

    /** 上一次登录问来的停用后到，不动现在这一页的键。 */
    @Test fun aLateStopFromThePreviousSignInKeepsTheKey() = aLateStopKeepsTheKey { host.signInAgain() }

    @Test fun aLateStopFromThePreviousAccountKeepsTheKey() =
        aLateStopKeepsTheKey {
            host.account = "u2"
            host.signInAgain()
        }

    private fun aLateStopKeepsTheKey(change: () -> Unit) {
        val late = host.server.hold(CREATE)
        host.open("taobao")
        change()
        host.server.lose(CREATE, ok(materials()))
        host.push("taobao")
        host.assertFailure(GENERATE_FAILED, RETRY)
        late.complete(failure(BLOCKED))
        host.settle()
        retriesWithTheSameKey(1)
    }

    /** 停用之后，先前那一页被系统重建（App 一直在运行）：存着的是停用之前的键，不再用。 */
    @Test fun aPageRebuiltAfterTheStopAsksWithANewKey() {
        host.open("jd")
        val saved = SavedStateHandle()
        host.server.lose(CREATE, ok(materials()))
        build(saved)
        val before = lastKey()
        pushBlocked("taobao")
        host.server.reply(CREATE, failure(BLOCKED))
        val page = build(saved)
        host.idleFor(RESTORE_WAIT_MILLIS)
        assertEquals(4, host.creates().size)
        assertFalse("停用之前的键不再用", before == lastKey())
        assertEquals(
            ShareFailureKind.BLOCKED,
            page.controller.state.value.failure
                ?.kind,
        )
        assertTrue("还是停用", host.share.rebateBlocked("taobao"))
    }

    /** 停用之后发出的键，回包丢了、页面又被重建：还是同一次请求，沿用它，不多生成一份。 */
    @Test fun aKeySentAfterTheStopSurvivesTheRebuild() {
        host.open("jd")
        val saved = SavedStateHandle()
        host.server.lose(CREATE, ok(materials()))
        build(saved)
        pushBlocked("taobao")
        host.server.lose(CREATE, ok(materials()))
        build(saved)
        host.idleFor(RESTORE_WAIT_MILLIS)
        val sentAfter = lastKey()
        val page = build(saved)
        host.idleFor(RESTORE_WAIT_MILLIS)
        assertEquals(5, host.creates().size)
        assertEquals("停用之后的键沿用", sentAfter, lastKey())
        assertEquals(SharePhase.READY, page.controller.state.value.phase)
        assertFalse("服务端说成功，解除", host.share.rebateBlocked("taobao"))
    }

    /** 停用已被别的页解除，先前那一页才被重建：存着的是停用之前的键，照样不用。 */
    @Test fun aPageRebuiltAfterTheStopWasLiftedAsksWithANewKey() {
        host.open("jd")
        val saved = SavedStateHandle()
        host.server.lose(CREATE, ok(materials()))
        build(saved)
        val before = lastKey()
        pushBlocked("taobao")
        host.push("taobao")
        assertFalse("前提：已解除", host.share.rebateBlocked("taobao"))
        build(saved)
        host.idleFor(RESTORE_WAIT_MILLIS)
        assertFalse("停用之前的键不再用", before == lastKey())
    }

    /** App 进程重启过：这一次运行里已经得知停用，就不再用上一次运行存着的键，哪怕上一次运行里也停用过同样多次。 */
    @Test fun aKeyFromAnEarlierRunIsNotUsedAfterAStopInThisRun() {
        val (saved, before) = aKeySentAfterTheStop()
        val restarted = host.newShare()
        host.server.reply(CREATE, failure(BLOCKED))
        build(SavedStateHandle(), restarted, "another")
        assertTrue("前提：这一次运行里停用", restarted.rebateBlocked("taobao"))
        val asked = host.creates().size
        host.server.reply(CREATE, failure(BLOCKED))
        val page = build(saved, restarted)
        host.idleFor(RESTORE_WAIT_MILLIS)
        assertEquals("重建后重新问一次", asked + 1, host.creates().size)
        assertEquals(
            ShareFailureKind.BLOCKED,
            page.controller.state.value.failure
                ?.kind,
        )
        assertFalse("上一次运行的键不再用", before == lastKey())
        assertTrue("还是停用", restarted.rebateBlocked("taobao"))
    }

    /** App 进程重启过，这一次运行里没有停用：还是同一次请求，沿用存着的键。 */
    @Test fun aKeyFromAnEarlierRunIsKeptWithoutAStopInThisRun() {
        val (saved, before) = aKeySentAfterTheStop()
        val page = build(saved, host.newShare())
        host.idleFor(RESTORE_WAIT_MILLIS)
        assertEquals("沿用原键", before, lastKey())
        assertEquals(SharePhase.READY, page.controller.state.value.phase)
    }

    /** 停用过一次之后发出、回包丢了的那次生成：页面存下的状态和它的键。 */
    private fun aKeySentAfterTheStop(): Pair<SavedStateHandle, String?> {
        host.open("jd")
        pushBlocked("taobao")
        val saved = SavedStateHandle()
        host.server.lose(CREATE, ok(materials()))
        build(saved)
        return saved to lastKey()
    }

    /** 停用的是别的平台：重建的那一页沿用它存着的键，拿回丢掉的那一份。 */
    @Test fun aPageRebuiltWhileAnotherPlatformIsStoppedKeepsItsKey() {
        host.open("taobao")
        val saved = SavedStateHandle()
        host.server.lose(CREATE, ok(materials()))
        build(saved)
        val before = lastKey()
        pushBlocked("jd")
        val page = build(saved)
        host.idleFor(RESTORE_WAIT_MILLIS)
        assertEquals("沿用原键", before, lastKey())
        assertEquals(SharePhase.READY, page.controller.state.value.phase)
    }

    /** 同一个回退栈条目（[saved] 是它存下的状态）的淘宝分享页。 */
    private fun build(
        saved: SavedStateHandle,
        share: AppShare = host.share,
        entryId: String = "rebuilt",
    ): ProductShareViewModel {
        val config = checkNotNull(share.config(host.page("taobao"), entryId, ShareHandoff { true }, {}))
        return rule.runOnUiThread { ProductShareViewModel(config, saved) }.also { host.settle() }
    }

    /** 打开一页，服务端生成成功、回包丢了。 */
    private fun loseTheFirst(platform: String) {
        host.server.lose(CREATE, ok(materials(platform = platform)))
        host.open(platform)
        host.assertFailure(GENERATE_FAILED, RETRY)
    }

    /** 第 [index] 次生成的那一页点【重试】：还是那个键，拿回来的能用。 */
    private fun retriesWithTheSameKey(index: Int) {
        host.tap(RETRY)
        assertEquals(host.creates()[index].idempotencyKey, lastKey())
        assertUsable()
    }

    private fun firstKey() = host.creates().first().idempotencyKey

    private fun lastKey() = host.creates().last().idempotencyKey

    // ---------------------------------------------------------------- 解除：只认服务端对这个平台明确说成功

    /** 停用之后再开一页照样去问服务端；这次生成成功，就不再算停用。 */
    @Test fun generatingAgainLiftsTheStop() {
        host.server.reply(CREATE, failure(BLOCKED))
        host.open("taobao")
        assertTrue(host.share.rebateBlocked("taobao"))
        host.push("taobao")
        assertEquals("照样问服务端", 2, host.creates().size)
        assertUsable()
    }

    /** 服务端确认已授权也算；哪怕接着生成的那一次断网。 */
    @Test fun aConfirmedAuthorizationLiftsTheStop() {
        host.server.reply(CREATE, failure(BLOCKED), unauthorized(EXPIRED), offline())
        host.open("taobao")
        host.push("taobao")
        host.openSheet()
        host.consent()
        host.assertFailure(GENERATE_FAILED, RETRY)
        assertFalse("已经确认授权", host.share.rebateBlocked("taobao"))
        host.tap(RETRY)
        host.assertReady()
    }

    /** 断网、服务端出错、回包缺口令、别的平台成功，都不解除。 */
    @Test fun nothingElseLiftsTheStop() {
        host.server.reply(CREATE, failure(BLOCKED))
        host.open("taobao")
        listOf(offline(), failure(50303), changed("taobao", "tpwd" to JsonNull)).forEach {
            host.server.reply(CREATE, it)
            host.push("taobao")
            assertTrue(host.share.rebateBlocked("taobao"))
        }
        host.push("jd")
        host.assertReady("jd")
        tapTag(ShareTags.COPY_TEXT)
        assertTrue(host.copied.single(), SHARE_URL in host.copied.single())
        assertTrue("京东成功不算淘宝的", host.share.rebateBlocked("taobao"))
    }

    private companion object {
        const val BLOCKED = 30153
        const val EXPIRED = 30102
        const val PDD_UNAUTHORIZED = 30111
        const val IMG1 = "https://img.example.test/1.png"
        const val IMG2 = "https://img.example.test/2.png"

        /** 测试直接打开分享页，没有商品页可回。 */
        const val BACK = "返回"

        /** 重建的页面先等版本检查，最长五秒。 */
        const val RESTORE_WAIT_MILLIS = 5_001L
    }
}
