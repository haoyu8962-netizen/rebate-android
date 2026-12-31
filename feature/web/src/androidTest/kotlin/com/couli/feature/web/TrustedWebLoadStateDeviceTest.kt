package com.couli.feature.web

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.couli.feature.web.LoopbackHttpsServer.Recorded
import com.couli.feature.web.LoopbackHttpsServer.Reply
import com.couli.generated.DefaultTexts
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 可信容器的加载提示、HTTP 错误与返回，在真实系统 WebView 上（本机回环 HTTPS 测试页）：回调的先后顺序由系统给出，
 * 不是 App 侧 TrustedWebNavigationStateTest 里手动排的。
 */
@RunWith(AndroidJUnit4::class)
class TrustedWebLoadStateDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComposeHostActivity>()

    private var server: LoopbackHttpsServer? = null
    private val release = CountDownLatch(1)
    private val status = AtomicInteger(OK)
    private var closes = 0

    @After
    fun tearDown() {
        release.countDown()
        server?.close()
    }

    @Test
    fun theOverlayShowsBeforeTheSlowServerAnswersAndGoesAwayWhenLoaded() {
        start { request ->
            if (request.path == PAGE) release.await(WebWait.CEILING_MS, TimeUnit.MILLISECONDS)
            Reply(OK, html = HTML)
        }
        compose.waitUntil(WebWait.CEILING_MS) { requested(PAGE) }
        assertTrue("服务器还没回应就已显示", loading())
        release.countDown()
        compose.waitUntil(WebWait.CEILING_MS) { !loading() }
        assertFalse(has(FAILED))
        ready()
    }

    @Test
    fun mainDocument500And404StayFailedUntilRetrySucceeds() {
        listOf(SERVER_ERROR, NOT_FOUND).forEachIndexed { index, code ->
            status.set(code)
            if (index == 0) start { Reply(status.get(), html = HTML) } else onUi { webView().reload() }
            compose.waitUntil(WebWait.CEILING_MS) { has(FAILED) }
            // 错误正文照样提交并加载完成：等它的脚本跑完，失败态仍在
            ready()
            compose.waitForIdle()
            assertTrue("$code：正文加载完成也不收回失败态", has(FAILED))
            assertFalse(loading())
            status.set(OK)
            compose.onNodeWithText(RETRY).performClick()
            compose.waitUntil(WebWait.CEILING_MS) { !has(FAILED) && !loading() }
            ready()
            assertFalse("$code：重试成功后恢复", has(FAILED))
        }
    }

    @Test
    fun failingImagesAndCallsAndABlockedFormPostAreNotPageFailures() {
        start { request -> if (request.path == PAGE) Reply(OK, html = SUBRESOURCES) else Reply(SERVER_ERROR) }
        compose.waitUntil(WebWait.CEILING_MS) { requested("/logo.png") && requested("/api") }
        ready()
        onUi { webView().evaluateJavascript("document.getElementById('f').submit()", null) }
        probe().await("被拦下的外域表单提交后原页面还在", "window.ready === true && document.getElementById('f') !== null") { it == "true" }
        compose.waitUntil(WebWait.CEILING_MS) { !loading() }
        assertFalse(has(FAILED))
        assertTrue("外域请求没有发出", checkNotNull(server).to(LoopbackHttpsServer.LOCALHOST).isEmpty())
    }

    @Test
    fun backArrowAndSystemBackBothGoBackThenClose() {
        start { Reply(OK, html = TABS) }
        listOf<() -> Unit>(
            { compose.onNodeWithTag(BACK_TAG).performClick() },
            { onUi { compose.activity.onBackPressedDispatcher.onBackPressed() } },
        ).forEach { back ->
            ready()
            tapPageUntilMoved()
            compose.waitUntil(WebWait.CEILING_MS) { onUi { webView().canGoBack() } }
            back()
            probe().await("退回上一步", "location.pathname") { it == "\"$PAGE\"" }
            assertEquals("还有历史时不关闭", 0, closes)
        }
        compose.waitUntil(WebWait.CEILING_MS) { onUi { !webView().canGoBack() } }
        assertFalse("页内切换不留下加载层", loading())
        compose.onNodeWithTag(BACK_TAG).performClick()
        compose.waitForIdle()
        assertEquals(1, closes)
    }

    /** 网页里的整屏高度（vh / dvh）要等于可见高度：控件没声明撑满时系统按 0 算，弹窗、整屏布局会塌掉。 */
    @Test
    fun fullHeightUnitsMatchTheVisibleHeight() {
        start { Reply(OK, html = TABS) }
        ready()
        probe().await("100vh 等于可见高度", FULL_HEIGHT) { it == "true" }
    }

    private fun start(handler: (Recorded) -> Reply) {
        val https = LoopbackHttpsServer(InstrumentationRegistry.getInstrumentation().context, handler).also { server = it }
        val origin = "https://${LoopbackHttpsServer.LOOPBACK}:${https.port}"
        compose.setContent {
            TrustedWebScreen(
                url = origin + PAGE,
                config = TrustedWebConfig(setOf(origin), emptySet(), "1.0.0"),
                hostFactory = { _, _ -> null },
                onOpenExternal = {},
                onClose = { closes += 1 },
            )
        }
        compose.waitUntil(WebWait.CEILING_MS) { compose.onAllNodes(hasTestTag(BACK_TAG)).fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * 真实触摸点到页面真的前进为止：页面刚画出来时系统可能还不收触摸，丢了就再点（页面脚本只前进一次）。
     * 不能用脚本直接前进：没有用户点按就加进历史的页面，系统浏览器的后退会跳过（canGoBack 为 false）。
     */
    private fun tapPageUntilMoved() {
        val deadline = SystemClock.uptimeMillis() + WebWait.CEILING_MS
        do {
            assertTrue("点按一直没有生效", SystemClock.uptimeMillis() < deadline)
            tapPage()
            SystemClock.sleep(TAP_RETRY_MS)
        } while (probe().read("location.pathname") != "\"/tab\"")
    }

    private fun tapPage() =
        onUi {
            val page = webView()
            val down = SystemClock.uptimeMillis()
            listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + TAP_MS).forEach { (action, at) ->
                val event = MotionEvent.obtain(down, at, action, page.width / 2f, page.height / 2f, 0)
                page.dispatchTouchEvent(event)
                event.recycle()
            }
        }

    private fun requested(path: String): Boolean = path in checkNotNull(server).requests.toList().map { it.path }

    private fun ready() = probe().await("页面脚本已执行", "window.ready === true") { it == "true" }

    private fun has(text: String): Boolean = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun loading(): Boolean = compose.onAllNodes(hasContentDescription(LOADING)).fetchSemanticsNodes().isNotEmpty()

    private fun probe() = PageProbe(onUi { webView() }) { block -> compose.runOnUiThread { block() } }

    private fun <T> onUi(action: () -> T): T {
        var value: T? = null
        compose.runOnUiThread { value = action() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun webView(): WebView =
        generateSequence(listOf<View>(compose.activity.window.decorView)) { level ->
            level.flatMap { (it as? ViewGroup)?.let { group -> List(group.childCount, group::getChildAt) }.orEmpty() }
        }.takeWhile { it.isNotEmpty() }
            .flatten()
            .filterIsInstance<WebView>()
            .first()

    private companion object {
        const val PAGE = "/page"
        const val OK = 200
        const val TAP_MS = 40L
        const val TAP_RETRY_MS = 600L
        const val NOT_FOUND = 404
        const val SERVER_ERROR = 500
        const val HTML = "<!doctype html><html><body><p>page</p><script>window.ready = true;</script></body></html>"

        const val FULL_HEIGHT =
            "innerHeight > 0 && Math.abs(document.querySelector('div').getBoundingClientRect().height - innerHeight) <= 1"

        /** 点页面任意处，页内前进一步。 */
        const val TABS =
            "<!doctype html><html><body style=\"margin:0\">" +
                "<div style=\"height:100vh\" onclick=\"if (location.pathname !== '/tab') history.pushState({}, '', '/tab')\">" +
                "page</div>" +
                "<script>window.ready = true;</script></body></html>"

        /** 图片与接口都回 500；表单提交到不可信的 localhost（拦截入口回 204，不发出）。 */
        const val SUBRESOURCES =
            "<!doctype html><html><body><img src=\"/logo.png\"><form id=\"f\" method=\"post\" action=\"https://localhost/post\"></form>" +
                "<script>fetch('/api').finally(function () { window.ready = true; });</script></body></html>"
        val LOADING = DefaultTexts.text("state.loading").orEmpty()
        val FAILED = DefaultTexts.text("h5.load_failed").orEmpty()
        val RETRY = DefaultTexts.text("external_page.retry").orEmpty()
    }
}
