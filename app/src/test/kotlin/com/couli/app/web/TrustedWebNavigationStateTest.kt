package com.couli.app.web

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.FakeWebResourceError
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.bridge.BridgeUi
import com.couli.core.bridge.TrustedAuthSync
import com.couli.core.bridge.TrustedWebStore
import com.couli.core.bridge.WebAuthIdentity
import com.couli.core.bridge.WebDataJournal
import com.couli.core.bridge.WebDataOwner
import com.couli.core.bridge.WebDataOwnerRecord
import com.couli.feature.web.BACK_TAG
import com.couli.feature.web.CLOSE_TAG
import com.couli.feature.web.TrustedWebConfig
import com.couli.feature.web.TrustedWebScreen
import com.couli.feature.web.TrustedWebViewFactory
import com.couli.generated.DefaultTexts
import java.io.ByteArrayInputStream
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * 可信容器的返回、加载提示与失败态（安卓第六批）。容器是正式的 [TrustedWebScreen]，WebView 是 Robolectric 替身：不走网络，由测试按真实
 * 顺序调用它的 WebViewClient 回调（HTTP 错误先于文档提交，出错的那份正文随后照样提交、加载完成）。真实 WebView 的行为见 feature:web 的
 * TrustedWebLoadStateDeviceTest。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrustedWebNavigationStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var hostView: View? = null
    private var ui: BridgeUi? = null
    private var backDispatcher: OnBackPressedDispatcher? = null
    private var closes = 0
    private val opened = mutableListOf<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sync: TrustedAuthSync? = null
    private var maintenance = false

    /** 会话容器建过几份网页。 */
    private var created = 0

    @After
    fun tearDown() {
        composeRule.runOnUiThread {
            sync?.close()
            scope.cancel()
        }
    }

    // ---------------------------------------------------------------- 返回

    @Test
    fun backArrowGoesBackInPageHistoryThenClosesLikeTheSystemBack() {
        start()
        loaded()
        val web = webView()
        repeat(3) { shadowOf(web).pushEntryToHistory("$PAGE/$it") }

        tapBack()
        assertEquals("有页内历史：退一页", 1, shadowOf(web).goBackInvocations)
        assertEquals("不关闭", 0, closes)
        systemBack()
        assertEquals("系统返回走同一条路", 2, shadowOf(web).goBackInvocations)
        assertEquals(0, closes)

        assertFalse("先正：历史已退完", web.canGoBack())
        tapBack()
        assertEquals("没有历史：关闭容器", 1, closes)
        assertEquals(2, shadowOf(web).goBackInvocations)
    }

    @Test
    fun systemBackClosesWhenThereIsNoHistory() {
        start()
        loaded()
        systemBack()
        assertEquals(1, closes)
    }

    @Test
    fun backStaysWithItsAccessibleNameInEveryTitleBarStyle() {
        start()
        loaded()
        assertBackButton()
        assertEquals("普通标题栏同时有关闭", 1, count(CLOSE_TAG))

        navBar("""{"hide_close":true}""")
        assertBackButton()
        assertEquals("hide_close 只去掉关闭", 0, count(CLOSE_TAG))

        navBar("""{"immersive":true,"text_color":"#FF0000","bg_color":"#00FF00"}""")
        assertBackButton()
        // 绿底上画红箭头：1 倍屏的细线都带抗锯齿，不会有纯红像素
        val red = backButtonPixels().any { Color.red(it) > 0xE0 && Color.green(it) < 0x20 }
        assertTrue("沉浸式标题栏的返回箭头颜色随 text_color", red)
    }

    @Test
    fun backFromAFailedPageShowsThePreviousPageAgain() {
        start()
        loaded()
        val web = webView()
        repeat(2) { shadowOf(web).pushEntryToHistory("$PAGE/$it") }
        httpError(NEXT, SERVER_ERROR)
        assertEquals(1, failedCount())
        tapBack()
        assertEquals(1, shadowOf(web).goBackInvocations)
        assertEquals("上一页还没提交：先不露出错误正文", 1, failedCount())
        client { onPageStarted(it, "$PAGE/1", null) }
        assertEquals("退回上一页后不再盖着失败态", 0, failedCount())
    }

    /** 后退只是同一份文档里的历史切换（没有新请求）：下面仍是错误正文，失败态与【重试】要留着。 */
    @Test
    fun backWithinTheFailedDocumentKeepsTheFailureAndRetry() {
        start()
        loaded()
        repeat(2) { shadowOf(webView()).pushEntryToHistory("$PAGE/$it") }
        httpError(PAGE, SERVER_ERROR)
        tapBack()
        client { doUpdateVisitedHistory(it, PAGE, false) }
        assertEquals(1, failedCount())
        assertEquals(1, retryCount())
        clickRetry()
        loaded()
        assertEquals(0, failedCount())
    }

    /** 失败态盖着的是系统自带的英文错误页：读屏不能念到它，重试成功后网页恢复可读。 */
    @Test
    fun theCoveredErrorPageIsHiddenFromScreenReaders() {
        start()
        loaded()
        assertTrue("先正：网页可读", webView().isImportantForAccessibility)
        httpError(PAGE, SERVER_ERROR)
        composeRule.waitForIdle()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, webView().importantForAccessibility)
        clickRetry()
        loaded()
        composeRule.waitForIdle()
        assertEquals(0, failedCount())
        assertTrue("失败态撤掉后网页恢复可读", webView().isImportantForAccessibility)
    }

    @Test
    fun backToAPageThatAlsoFailsStaysFailed() {
        start()
        loaded()
        repeat(2) { shadowOf(webView()).pushEntryToHistory("$PAGE/$it") }
        httpError(NEXT, SERVER_ERROR)
        tapBack()
        httpError(PAGE, SERVER_ERROR)
        assertEquals(1, failedCount())
    }

    @Test
    fun theTitleOfAServerErrorPageIsNotShown() {
        start()
        client { onPageStarted(it, PAGE, null) }
        title("帮助中心")
        assertTrue(has("帮助中心"))
        httpError(PAGE, SERVER_ERROR)
        title(ERROR_TITLE)
        assertFalse("不显示服务器错误页自带的标题", has(ERROR_TITLE))
        assertTrue(has("帮助中心"))
        clickRetry()
        client { onPageStarted(it, PAGE, null) }
        title("凑狸")
        assertTrue("重试成功后照常更新", has("凑狸"))
    }

    // ---------------------------------------------------------------- 加载提示

    @Test
    fun theOverlayCoversTheWholeDocumentLoadAndNeverBlocksBackOrClose() {
        start()
        assertTrue("请求一发出就显示（慢网时新文档还没提交）", overlay())
        client { onPageStarted(it, PAGE, null) }
        assertTrue(overlay())
        assertBackButton()
        client { onPageFinished(it, PAGE) }
        assertFalse(overlay())
        // 页内 pushState 只有历史变化的回调
        client { doUpdateVisitedHistory(it, "$PAGE/tab", false) }
        assertFalse("页内切换不触发", overlay())

        // 页面自己发起的跨文档导航：拦截入口放行时就显示
        assertNull(intercept(request(NEXT)))
        assertTrue(overlay())
        composeRule.onNode(hasTestTag(CLOSE_TAG)).performClick()
        settle()
        assertEquals("加载中也能关闭", 1, closes)
    }

    @Test
    fun theBackArrowWorksWhileTheOverlayIsShown() {
        start()
        assertTrue(overlay())
        tapBack()
        assertEquals(1, closes)
    }

    @Test
    fun theOverlayIsPutAwayOnEveryFailure() {
        val failures =
            mapOf<String, WebViewClient.(WebView) -> Unit>(
                "断网" to { onReceivedError(it, request(PAGE), FakeWebResourceError()) },
                "证书错误" to {
                    onReceivedSslError(
                        it,
                        ReflectionHelpers.callConstructor(SslErrorHandler::class.java),
                        SslError(SslError.SSL_UNTRUSTED, SslCertificate("CN=test", "CN=test", Date(), Date()), PAGE),
                    )
                },
                "渲染进程退出" to { onRenderProcessGone(it, Gone) },
                "500" to { onReceivedHttpError(it, request(PAGE), response(SERVER_ERROR)) },
            )
        start()
        failures.forEach { (name, fail) ->
            assertTrue("$name 之前在加载", overlay())
            client { fail(it) }
            assertFalse("$name 后收起", overlay())
            assertEquals("$name 显示失败态", 1, failedCount())
            clickRetry()
        }
    }

    @Test
    fun aLoadThatNeverAnswersFailsAfter21SecondsAndRetryRequestsTheAddressAgain() {
        start()
        idleFor(20)
        assertTrue(overlay())
        assertEquals(0, failedCount())
        idleFor(2)
        assertFalse(overlay())
        assertEquals("不留空白页", 1, failedCount())
        // 没有提交过文档：真实 WebView 的 reload 什么都不会请求
        val web = shadowOf(webView())
        val reloads = web.reloadInvocations
        clickRetry()
        assertEquals(reloads, web.reloadInvocations)
        assertEquals(PAGE, web.lastLoadedUrl)
        assertTrue(overlay())
        loaded()
        assertEquals(0, failedCount())
        assertFalse(overlay())
    }

    @Test
    fun aCommittedDocumentThatIsStillLoadingAfter21SecondsIsShownInsteadOfFailing() {
        start()
        client { onPageStarted(it, PAGE, null) }
        idleFor(22)
        assertFalse(overlay())
        assertEquals(0, failedCount())
    }

    @Test
    fun theOverlayAndTheH5LoadingDoNotClearEachOther() {
        start()
        client { onPageStarted(it, PAGE, null) }
        onUi { checkNotNull(ui).showLoading(H5_TEXT) }
        settle()
        client { onPageFinished(it, PAGE) }
        assertTrue("主文档完成，H5 的加载层仍在", has(H5_TEXT))
        onUi { checkNotNull(ui).hideLoading() }
        settle()
        assertFalse("H5 收起后才消失", has(H5_TEXT) || overlay())

        assertNull(intercept(request(NEXT)))
        client { onPageStarted(it, NEXT, null) }
        onUi { checkNotNull(ui).showLoading(H5_TEXT) }
        onUi { checkNotNull(ui).hideLoading() }
        settle()
        assertTrue("H5 收起自己的，主文档还没完成：加载层仍在", overlay())
        client { onPageFinished(it, NEXT) }
        assertFalse(overlay())
    }

    @Test
    fun aNewDocumentDropsTheLoadingLeftByTheOldOne() {
        start()
        loaded()
        onUi { checkNotNull(ui).showLoading(H5_TEXT) }
        settle()
        assertTrue(has(H5_TEXT))
        client { onPageStarted(it, NEXT, null) }
        client { onPageFinished(it, NEXT) }
        assertFalse("旧文档已不在，没人会再调 hideLoading", has(H5_TEXT))
    }

    // ---------------------------------------------------------------- HTTP 错误

    @Test
    fun mainDocumentHttpErrorsShowTheFailureUntilRetrySucceeds() {
        start()
        for (status in listOf(SERVER_ERROR, NOT_FOUND)) {
            httpError(PAGE, status)
            assertEquals("$status：错误正文随后加载完成，也不盖掉失败态", 1, failedCount())
            assertEquals(1, retryCount())
            assertFalse(overlay())
            val reloads = shadowOf(webView()).reloadInvocations
            clickRetry()
            assertEquals("走原来的 reload", reloads + 1, shadowOf(webView()).reloadInvocations)
            assertTrue("重试时重新显示加载层", overlay())
            loaded()
            assertEquals("重试成功后恢复", 0, failedCount())
            assertFalse(overlay())
        }
    }

    @Test
    fun subresourceErrorsAndCancelledNavigationsAreNotFailures() {
        start()
        client { onPageStarted(it, PAGE, null) }
        client { onReceivedHttpError(it, request("$PAGE/logo.png", main = false), response(SERVER_ERROR)) }
        client { onReceivedHttpError(it, request("$PAGE/v1/list", main = false), response(SERVER_ERROR)) }
        assertEquals("图片、接口 500 不算", 0, failedCount())
        assertTrue("也不提前收起加载层", overlay())
        client { onPageFinished(it, PAGE) }

        // 外域主框架请求（如表单 POST）由拦截入口回 204，不发出；子框架文档回 403
        val blocked = checkNotNull(intercept(request(OUTSIDE)))
        assertEquals(NO_CONTENT, blocked.statusCode)
        client { onReceivedHttpError(it, request(OUTSIDE), blocked) }
        val frame = checkNotNull(intercept(request("$PAGE/frame", main = false, headers = mapOf("Accept" to "text/html"))))
        assertEquals(FORBIDDEN, frame.statusCode)
        client { onReceivedHttpError(it, request("$PAGE/frame", main = false), frame) }
        assertEquals("自造的 204 / 403 不算", 0, failedCount())
        assertFalse("拦下的导航不显示加载层", overlay())

        // 取消的导航：交给外部容器，原页面不动
        client { assertTrue(shouldOverrideUrlLoading(it, request(OUTSIDE))) }
        assertEquals(listOf(OUTSIDE), opened)
        assertEquals(0, failedCount())
        assertFalse(overlay())
    }

    @Test
    fun aRedirectOutOfTheTrustedOriginsPutsTheOverlayAway() {
        start()
        assertTrue(overlay())
        client { assertTrue(shouldOverrideUrlLoading(it, request(OUTSIDE, redirect = true))) }
        assertFalse("这次导航已取消，不会再有完成回调", overlay())
        assertEquals(0, failedCount())
    }

    // ---------------------------------------------------------------- 切账号

    @Test
    fun callbacksOfTheOldAccountsPageDoNotTouchTheNewPage() {
        val coordinator = switchable()
        start(coordinator)
        assertTrue(overlay())
        val old = webView()
        val oldClient = shadowOf(old).webViewClient

        onUi { coordinator.observe(WebAuthIdentity(true, NEW_ACCOUNT, 2L)) }
        settle()
        assertEquals("旧页在拆除：等 about:blank 提交", BLANK, shadowOf(old).lastLoadedUrl)
        assertFalse("切号隔离期间不显示加载层", overlay())
        onUi {
            oldClient.onPageStarted(old, BLANK, null)
            oldClient.onReceivedError(old, request(PAGE), FakeWebResourceError())
            oldClient.onReceivedHttpError(old, request(PAGE), response(SERVER_ERROR))
        }
        settle()
        assertFalse(overlay())
        assertEquals("旧页的失败不显示", 0, failedCount())

        onUi { oldClient.onPageFinished(old, BLANK) }
        settle()
        val fresh = webView()
        assertNotSame("新账号建了新页面", old, fresh)
        assertEquals(PAGE, shadowOf(fresh).lastLoadedUrl)
        assertTrue("新页面在加载", overlay())
        onUi {
            oldClient.onPageFinished(old, PAGE)
            oldClient.onReceivedHttpError(old, request(PAGE), response(SERVER_ERROR))
            oldClient.onReceivedError(old, request(PAGE), FakeWebResourceError())
        }
        settle()
        assertTrue("旧页迟到的完成不收起新页的加载层", overlay())
        assertEquals("旧页迟到的失败不改新页", 0, failedCount())
        loaded()
        assertFalse(overlay())
    }

    /** 上一个账号的网页改过的标题栏、报上来的标题都不留给下一个账号。 */
    @Test
    fun theOldAccountsTitleBarIsGoneAfterAnAccountChange() {
        val coordinator = switchable()
        start(coordinator)
        loaded()
        title(OLD_TITLE)
        assertTrue(has(OLD_TITLE))
        navBar("""{"title":"$OLD_BAR","hide_close":true}""")
        assertTrue(has(OLD_BAR))
        assertEquals(0, count(CLOSE_TAG))
        val old = webView()

        onUi { coordinator.observe(WebAuthIdentity(true, NEW_ACCOUNT, 2L)) }
        settle()
        onUi { checkNotNull(shadowOf(old).webChromeClient).onReceivedTitle(old, OLD_TITLE) }
        onUi { shadowOf(old).webViewClient.onPageFinished(old, BLANK) }
        settle()
        assertNotSame("先正：新账号建了新页面", old, webView())
        assertFalse(has(OLD_BAR))
        assertFalse(has(OLD_TITLE))
        assertEquals("关闭按钮也回来了", 1, count(CLOSE_TAG))
        loaded()
        onUi { checkNotNull(shadowOf(old).webChromeClient).onReceivedTitle(old, OLD_TITLE) }
        settle()
        assertFalse(has(OLD_BAR))
        assertFalse("旧网页迟到的标题也不显示", has(OLD_TITLE))
    }

    /** 重试时发现页面已在维护：拆掉已建的网页，之后切号不会在后台又把它加载出来。 */
    @Test
    fun aPageInMaintenanceIsNotLoadedAgainByAnAccountChange() {
        val coordinator = switchable()
        start(coordinator)
        httpError(PAGE, SERVER_ERROR)
        val pages = created
        assertEquals("先正", 1, pages)
        maintenance = true
        clickRetry()
        assertTrue(has(MAINTENANCE))
        assertEquals("网页已拆", 0, webViews().size)

        onUi { coordinator.observe(WebAuthIdentity(true, NEW_ACCOUNT, 2L)) }
        settle()
        assertTrue(has(MAINTENANCE))
        assertEquals("切号没有再建网页", pages, created)
        var settled: Boolean? = null
        onUi { coordinator.whenSettled { settled = it } }
        settle()
        assertEquals("也不卡住切号", true, settled)
    }

    // ---------------------------------------------------------------- 大图

    /** 大图是旧网页打开的（可能是邀请海报），旧网页不在了就一起收起；新网页可以再打开自己的。 */
    @Test
    fun aNewDocumentClosesThePictureTheOldOneOpened() {
        start()
        loaded()
        openPicture()
        client { onPageStarted(it, NEXT, null) }
        assertEquals("大图随旧网页收起", 0, pictureCount())
        openPicture()
    }

    @Test
    fun switchingAccountClosesThePictureBeforeTheNewPageShows() = pictureClosesOn { it.observe(WebAuthIdentity(true, NEW_ACCOUNT, 2L)) }

    @Test
    fun loggingOutClosesThePictureBeforeTheNewPageShows() = pictureClosesOn { it.sessionCleared("logout") }

    private fun pictureClosesOn(change: (TrustedAuthSync) -> Unit) {
        val coordinator = switchable()
        start(coordinator)
        loaded()
        openPicture()
        val old = webView()
        onUi { change(coordinator) }
        settle()
        onUi { shadowOf(old).webViewClient.onPageFinished(old, BLANK) }
        settle()
        assertNotSame("前提：已换成新页面，它还没有内容", old, webView())
        assertTrue("前提：新页面还在加载", overlay())
        assertEquals("上一个账号的大图不留给下一个人看", 0, pictureCount())
        loaded()
        assertEquals(0, pictureCount())
    }

    /** 旧网页一直拆不掉：到时限显示加载失败，大图同样不留着。 */
    @Test
    fun thePictureIsGoneEvenWhenTheAccountSwitchCannotFinish() {
        val coordinator = switchable()
        start(coordinator)
        loaded()
        openPicture()
        onUi { coordinator.observe(WebAuthIdentity(true, NEW_ACCOUNT, 2L)) }
        settle()
        idleFor(TimeUnit.MILLISECONDS.toSeconds(SYNC_TIMEOUT_MS) + 1)
        assertEquals("前提：切号没换成，显示加载失败", 1, failedCount())
        assertEquals(0, pictureCount())
    }

    // ---------------------------------------------------------------- 辅助

    /** 网页打开大图（media.previewImage），停在第 2 张。 */
    private fun openPicture() {
        onUi { checkNotNull(ui).previewImages(List(PICTURES) { "https://img.example.test/poster-$it.png" }, 1) }
        settle()
        assertEquals("前提：大图开着", 1, pictureCount())
    }

    private fun pictureCount(): Int = composeRule.onAllNodes(PICTURE_POSITION).fetchSemanticsNodes().size

    private fun switchable(): TrustedAuthSync {
        val coordinator = TrustedAuthSync(scope, Journal(), Owner(), Store(), SYNC_TIMEOUT_MS).also { sync = it }
        onUi { coordinator.observe(WebAuthIdentity(true, OLD_ACCOUNT, 1L)) }
        return coordinator
    }

    private fun start(authSync: TrustedAuthSync? = null) {
        val counted = { context: Context -> WebView(context).also { created += 1 } }
        val factory = authSync?.let { TrustedWebViewFactory(Store(), profiles = false, counted) }
        composeRule.setContent {
            hostView = LocalView.current
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            TrustedWebScreen(
                url = PAGE,
                config = TrustedWebConfig(setOf(TRUSTED), emptySet(), "1.0.0"),
                hostFactory = { captured, _ ->
                    ui = captured
                    null
                },
                onOpenExternal = { opened += it },
                onClose = { closes += 1 },
                authSync = authSync,
                webViews = factory,
                underMaintenance = { maintenance },
            )
        }
        settle()
    }

    /** 当前页面的主文档正常提交并加载完成。 */
    private fun loaded() {
        client { onPageStarted(it, PAGE, null) }
        client { onPageFinished(it, PAGE) }
    }

    /** 主文档回 [status]：真实顺序是先报 HTTP 错误，那份错误正文随后照样提交并加载完成。 */
    private fun httpError(
        url: String,
        status: Int,
    ) {
        client { onReceivedHttpError(it, request(url), response(status)) }
        client { onPageStarted(it, url, null) }
        client { onPageFinished(it, url) }
    }

    private fun client(action: WebViewClient.(WebView) -> Unit) {
        val web = webView()
        onUi { shadowOf(web).webViewClient.action(web) }
        settle()
    }

    private fun title(text: String) {
        val web = webView()
        onUi { checkNotNull(shadowOf(web).webChromeClient).onReceivedTitle(web, text) }
        settle()
    }

    private fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val web = webView()
        return shadowOf(web).webViewClient.shouldInterceptRequest(web, request).also { settle() }
    }

    private fun navBar(params: String) {
        onUi { assertTrue(checkNotNull(ui).setNavBar(Json.parseToJsonElement(params).jsonObject)) }
        settle()
    }

    private fun tapBack() {
        composeRule.onNode(hasTestTag(BACK_TAG)).performClick()
        settle()
    }

    private fun systemBack() {
        assertNotNull(backDispatcher)
        onUi { backDispatcher?.onBackPressed() }
        settle()
    }

    private fun assertBackButton() {
        composeRule
            .onNode(hasTestTag(BACK_TAG) and hasContentDescription(BACK_LABEL) and hasClickAction())
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    /** 返回按钮范围内的像素：把界面画到位图上再取那一块。 */
    private fun backButtonPixels(): Set<Int> {
        val bounds = composeRule.onNode(hasTestTag(BACK_TAG)).fetchSemanticsNode().boundsInRoot
        val out = mutableSetOf<Int>()
        onUi {
            val host = checkNotNull(hostView)
            val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            host.draw(Canvas(bitmap))
            for (x in bounds.left.toInt() until bounds.right.toInt()) {
                for (y in bounds.top.toInt() until bounds.bottom.toInt()) out += bitmap.getPixel(x, y)
            }
        }
        return out
    }

    private fun clickRetry() {
        composeRule.onNode(hasText(RETRY) and hasClickAction()).performClick()
        settle()
    }

    private fun overlay(): Boolean = composeRule.onAllNodes(hasContentDescription(LOADING)).fetchSemanticsNodes().isNotEmpty()

    private fun has(text: String): Boolean = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun failedCount(): Int = composeRule.onAllNodes(hasText(FAILED)).fetchSemanticsNodes().size

    private fun retryCount(): Int = composeRule.onAllNodes(hasText(RETRY) and hasClickAction()).fetchSemanticsNodes().size

    private fun count(tag: String): Int = composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun onUi(action: () -> Unit) = composeRule.runOnUiThread(action)

    private fun idleFor(seconds: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS)
        settle()
    }

    private fun settle() {
        repeat(SETTLE_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
        }
    }

    private fun webView(): WebView = webViews().single()

    private fun webViews(): List<WebView> {
        val out = mutableListOf<WebView>()

        fun walk(view: View) {
            if (view is WebView) out += view
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        composeRule.runOnUiThread { hostView?.rootView?.let(::walk) }
        return out
    }

    private fun request(
        url: String,
        main: Boolean = true,
        redirect: Boolean = false,
        headers: Map<String, String> = emptyMap(),
    ): WebResourceRequest =
        object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(url)

            override fun isForMainFrame(): Boolean = main

            override fun isRedirect(): Boolean = redirect

            override fun hasGesture(): Boolean = false

            override fun getMethod(): String = "GET"

            override fun getRequestHeaders(): Map<String, String> = headers
        }

    private fun response(status: Int) =
        WebResourceResponse("text/html", "utf-8", status, "Error", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private object Gone : RenderProcessGoneDetail() {
        override fun didCrash(): Boolean = true

        override fun rendererPriorityAtExit(): Int = WebView.RENDERER_PRIORITY_IMPORTANT
    }

    private class Journal : WebDataJournal {
        private var pending: WebAuthIdentity? = null

        override fun readPending(): WebAuthIdentity? = pending

        override fun markPending(owner: WebAuthIdentity): Boolean = true.also { pending = owner }

        override fun clearPending(): Boolean = true.also { pending = null }
    }

    private class Owner : WebDataOwnerRecord {
        private var current: WebDataOwner? = WebDataOwner(OLD_ACCOUNT)

        override fun read(): WebDataOwner? = current

        override fun write(owner: WebDataOwner): Boolean = true.also { current = owner }
    }

    private class Store : TrustedWebStore {
        override fun current(): String = "store"

        override fun rotate(completed: (Boolean) -> Unit) = completed(true)

        override fun discardPending(completed: (Boolean) -> Unit) = completed(true)
    }

    private companion object {
        const val TRUSTED = "https://h5.example.test"
        const val PAGE = "$TRUSTED/help"
        const val NEXT = "$TRUSTED/rules"
        const val OUTSIDE = "https://outside.example.test/post"
        const val BLANK = "about:blank"
        const val OLD_ACCOUNT = "account-old"
        const val NEW_ACCOUNT = "account-new"
        const val H5_TEXT = "h5-loading"
        const val NO_CONTENT = 204
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val SERVER_ERROR = 500
        const val ERROR_TITLE = "502 Bad Gateway"
        const val OLD_TITLE = "old-account-title"
        const val OLD_BAR = "old-account-bar"
        const val SETTLE_ROUNDS = 5
        const val PICTURES = 3

        /** 大图上的「2 / 3」。 */
        val PICTURE_POSITION =
            SemanticsMatcher("2 / $PICTURES") { node ->
                val position = Regex("""2\s*/\s*$PICTURES""")
                node.config
                    .getOrNull(SemanticsProperties.Text)
                    .orEmpty()
                    .any { position.matches(it.text) }
            }
        const val SYNC_TIMEOUT_MS = 60_000L
        val LOADING = DefaultTexts.text("state.loading").orEmpty()
        val FAILED = DefaultTexts.text("h5.load_failed").orEmpty()
        val MAINTENANCE = DefaultTexts.text("web_page.maintenance").orEmpty()
        val RETRY = DefaultTexts.text("external_page.retry").orEmpty()
        val BACK_LABEL = DefaultTexts.text("web_page.back").orEmpty()
    }
}
