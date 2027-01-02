package com.couli.app.web

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.FakeWebResourceError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import com.couli.app.clipboard.ClipboardReviewLogin0724Graph
import com.couli.app.routing.RouteDestination
import com.couli.app.shell.AppShell
import com.couli.app.update.AppUpdate
import com.couli.app.update.StoreAccess
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.network.InFlightCalls
import com.couli.core.privacy.AndroidPermissionRequester
import com.couli.core.privacy.AndroidPermissionSystem
import com.couli.core.privacy.PermissionPrompts
import com.couli.core.router.GuardDecision
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteNavigator
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateGate
import com.couli.feature.web.CLOSE_TAG
import com.couli.feature.web.EXTERNAL_WEB_TAG
import com.couli.generated.DefaultTexts
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * 第三方页在 App 里的整条链路：[ExternalPageRoute] 与 [AppWeb] 走生产接线，登录、路由、请求客户端沿用
 * [ClipboardReviewLogin0724Graph]，只换掉网络出口（[ExternalPageWire]）和 WebView 的隔离能力（[ExternalPageIsolation]）。
 */
@Suppress("TooManyFunctions", "LargeClass") // 网页能做的每种动作与用户看得见的每种结果各一个入口
internal class ExternalPageHarness(
    private val rule: ComposeContentTestRule,
    productIntercept: Boolean = true,
    /** 配置里带的链接规则表；null 为配置里没有这一项（只剩包里自带的规则）。 */
    linkPatterns: String? = LINK_PATTERNS,
) : AutoCloseable {
    private val context: Context = ApplicationProvider.getApplicationContext()
    val graph = ClipboardReviewLogin0724Graph(config(productIntercept, linkPatterns))
    private val inFlight = InFlightCalls()
    private var trackerDisk: String? = null

    /** 每次埋点落盘时（在上报的那个线程上）执行。 */
    var onReported: () -> Unit = {}
    private var hostView: View? = null
    private var nav: NavHostController? = null

    /** false：被别的页面盖住（移出组合，回退栈条目还在）。 */
    private var shown by mutableStateOf(true)

    /** 页面所在的宿主；null 时就是测试 Activity，一直在前台。 */
    private var host: PageHost? = null

    /** Router 打开过的页面。 */
    val opened = mutableListOf<Pair<String, JsonObject>>()
    var closes = 0
        private set
    private val web: AppWeb

    init {
        ExternalPageWire.reset()
        graph.config.store.onForeground()
        graph.routing.attach(Navigator())
        registerBrowser()
        val prefs = context.getSharedPreferences("couli_permission", Context.MODE_PRIVATE)
        val permissions = AndroidPermissionSystem(context, prefs, sdkInt = 33, declared = { true }, granted = { false })
        val events = tracker()
        web =
            AppWeb(
                context,
                graph.config,
                Provider { graph.client },
                graph.routing,
                graph.privacy,
                update(),
                Provider { events },
                AndroidPermissionRequester(permissions, PermissionPrompts(), prefs),
                BridgeHostRegistry(),
                graph.tokens,
                inFlight,
                Provider { graph.login },
                Provider { graph.board },
            )
    }

    @Composable
    private fun Hosted(content: @Composable () -> Unit) =
        CompositionLocalProvider(LocalLifecycleOwner provides (host ?: LocalLifecycleOwner.current), content = content)

    /** 打开页面之前调：宿主的前后台由用例控制，从 [state] 开始。 */
    fun hostedFrom(state: Lifecycle.State) {
        rule.runOnUiThread { host = PageHost().also { it.lifecycle.currentState = state } }
    }

    /** 宿主的生命周期走到 [state]：STARTED 是暂停（还看得见），CREATED 是完全到后台，RESUMED 是回到前台。 */
    fun hostTo(state: Lifecycle.State) {
        rule.runOnUiThread { checkNotNull(host).lifecycle.currentState = state }
        settle()
    }

    /** 打开 [url]；[loaded] 时网页的主文档已经开始显示。 */
    fun open(
        url: String = BRAND,
        loaded: Boolean = true,
    ) {
        val page = RouteDestination("ExternalPage", """{"url":"$url"}""", readonly = false)
        rule.setContent {
            hostView = LocalView.current
            Hosted { if (shown) ExternalPageRoute(page, web) { closes += 1 } }
        }
        settle()
        if (loaded) pageStarted(url)
    }

    /** 在真实外壳里打开 [url]：导航栈、切页动画和栈顶变化的通知都走生产接线；别的页面没有接线，是占位页。 */
    fun openInShell(
        url: String = BRAND,
        loaded: Boolean = true,
    ) {
        rule.setContent {
            hostView = LocalView.current
            val controller = rememberNavController()
            nav = controller
            Hosted {
                AppShell(graph.routing, graph.privacy, homeContent = {}, navController = controller, web = web, clipboard = graph.board)
            }
        }
        settle()
        reopenInShell(url, loaded)
    }

    fun reopenInShell(
        url: String = BRAND,
        loaded: Boolean = true,
    ) {
        navigate("ExternalPage", JsonObject(mapOf("url" to JsonPrimitive(url))))
        settle()
        assertEquals("前提：第三方页在栈顶", "ExternalPage", stack().last())
        if (loaded) pageStarted(url)
    }

    /** App 内打开一页；只改导航栈，界面还没重画。 */
    fun navigate(
        route: String,
        params: JsonObject = JsonObject(emptyMap()),
    ) {
        rule.runOnUiThread { graph.routing.router.open(RouteRequest(route, params, RouteSource.IN_APP)) }
        graph.queue.drain()
    }

    /** 栈顶那页出栈；只改导航栈，界面还没重画。 */
    fun popTop() {
        rule.runOnUiThread { checkNotNull(nav).popBackStack() }
        graph.queue.drain()
    }

    /** 首页之上的页面，由底到顶。 */
    @SuppressLint("RestrictedApi") // 完整回退栈只有 currentBackStack 给得出（只读）
    fun stack(): List<String> =
        checkNotNull(nav)
            .currentBackStack.value
            .filter { it.destination.hasRoute(RouteDestination::class) }
            .map { it.toRoute<RouteDestination>().name }

    /** [block] 期间界面不重画：已经出栈或被盖住的页面还留在组合里。 */
    fun beforeRedraw(block: () -> Unit) {
        rule.mainClock.autoAdvance = false
        try {
            block()
        } finally {
            rule.mainClock.autoAdvance = true
        }
        settle()
    }

    /** 主线程轮转，界面最多前进几帧（切页动画走不完），直到 [condition] 成立。 */
    fun turnUntil(condition: () -> Boolean): Boolean {
        repeat(TURNS) {
            graph.settle()
            if (condition()) return true
            rule.mainClock.advanceTimeByFrame()
            Thread.sleep(POLL_MS)
        }
        return condition()
    }

    /** 主文档到了；[visible] 时内容也已经画出来。 */
    fun pageStarted(
        url: String = BRAND,
        visible: Boolean = true,
    ) {
        val view = webView()
        rule.runOnUiThread {
            shadowOf(view).webViewClient.onPageStarted(view, url, null)
            if (visible) shadowOf(view).webViewClient.onPageCommitVisible(view, url)
        }
        settle()
    }

    /** 在网页里点一个能打开的链接：请求已经发出，新网页还没到。 */
    fun follow(url: String) {
        assertFalse("普通网页不拦", tapLink(url))
        requestSent(url)
    }

    /** 主文档的请求发出去了（在后台线程放行）。 */
    fun requestSent(url: String) {
        val view = webView()
        var cancelled = true
        thread { cancelled = shadowOf(view).webViewClient.shouldInterceptRequest(view, PageRequest(url)) != null }.join()
        assertFalse("普通网页照常请求", cancelled)
        settle()
    }

    /** 加载中的地址被服务器重定向到 [url]，返回有没有被取消。 */
    fun redirected(url: String): Boolean {
        val view = webView()
        var cancelled = false
        rule.runOnUiThread {
            cancelled = shadowOf(view).webViewClient.shouldOverrideUrlLoading(view, PageRequest(url, redirect = true))
        }
        settle()
        return cancelled
    }

    /** 系统说 [url] 加载完了；被取消、停止的加载也会这样报。 */
    fun pageFinished(url: String) {
        val view = webView()
        rule.runOnUiThread { shadowOf(view).webViewClient.onPageFinished(view, url) }
        settle()
    }

    /** [url] 的证书有问题。 */
    fun certificateRejected(url: String) {
        val view = webView()
        rule.runOnUiThread {
            shadowOf(view).webViewClient.onReceivedSslError(
                view,
                ReflectionHelpers.callConstructor(SslErrorHandler::class.java),
                SslError(SslError.SSL_UNTRUSTED, SslCertificate("CN=test", "CN=test", Date(), Date()), url),
            )
        }
        settle()
    }

    /** 时间过去 [millis] 毫秒（加载时限按它算）。 */
    fun timePasses(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)
        settle()
    }

    /** 网页历史里依次有这些地址，现在停在最后一个。 */
    fun history(vararg urls: String) {
        rule.runOnUiThread { urls.forEach(shadowOf(webView())::pushEntryToHistory) }
        settle()
    }

    /** 主文档加载中的提示（骨架或顶上的进度条）。 */
    fun loadingHints(): Int = count(hasContentDescription(text(LOADING)))

    /** 主文档连不上。 */
    fun pageFailed(url: String = BRAND) {
        val view = webView()
        rule.runOnUiThread { shadowOf(view).webViewClient.onReceivedError(view, PageRequest(url), FakeWebResourceError()) }
        settle()
    }

    /** 网页里的一张图等没加载出来，主文档照常。 */
    fun resourceFailed(url: String) {
        val view = webView()
        rule.runOnUiThread {
            shadowOf(view).webViewClient.onReceivedError(view, PageRequest(url, main = false), FakeWebResourceError())
        }
        settle()
    }

    /** 网页请求全屏，返回容器让系统退出全屏的次数（系统随后照常通知全屏已结束）。 */
    fun requestFullscreen(hidesAtOnce: Boolean = true): () -> Int {
        val view = webView()
        var exits = 0
        rule.runOnUiThread {
            val chrome = checkNotNull(shadowOf(view).webChromeClient)
            chrome.onShowCustomView(View(context)) {
                exits += 1
                if (hidesAtOnce) chrome.onHideCustomView()
            }
        }
        settle()
        return { exits }
    }

    /** 按系统返回。 */
    fun systemBack() {
        rule.runOnUiThread {
            val owner = checkNotNull(hostView?.findViewTreeOnBackPressedDispatcherOwner())
            owner.onBackPressedDispatcher.onBackPressed()
        }
        settle()
    }

    /** 在网页里点一个链接，返回这次跳转有没有被取消。 */
    fun tapLink(url: String): Boolean {
        val view = webView()
        var cancelled = false
        rule.runOnUiThread { cancelled = shadowOf(view).webViewClient.shouldOverrideUrlLoading(view, PageRequest(url)) }
        settle()
        return cancelled
    }

    /** 网页自己要加载一个主文档：在后台线程判定并取消，处理结果还排在主线程上，[settle] 之后才轮到。 */
    fun requestDocument(
        url: String,
        view: WebView = webView(),
    ) = request(PageRequest(url), view)

    /** 网页里的内嵌框架要加载 [url]；被取消的结果已经处理完。 */
    fun loadFrame(url: String) {
        request(PageRequest(url, main = false))
        settle()
    }

    private fun request(
        request: PageRequest,
        view: WebView = webView(),
    ) {
        var cancelled = false
        thread { cancelled = shadowOf(view).webViewClient.shouldInterceptRequest(view, request) != null }.join()
        assertTrue("平台页面不发出请求", cancelled)
    }

    /** 点一个要在新窗口打开的链接（target=_blank）：地址已经取到，处理结果还排在主线程上，[settle] 之后才轮到。 */
    fun tapNewWindowLink(url: String) {
        val view = webView()
        rule.runOnUiThread { openWindow(view, url) }
    }

    /** 页面移出组合时，网页 [view] 又要在新窗口打开 [url]；处理结果还没轮到，页面先回来了。 */
    fun newWindowThenUncover(
        url: String,
        view: WebView,
    ) {
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread {
            openWindow(view, url)
            shown = true
            Snapshot.sendApplyNotifications()
            repeat(SETTLE_ROUNDS) { rule.mainClock.advanceTimeByFrame() }
            assertTrue("前提：页面已经回来", view.isAttachedToWindow)
        }
        rule.mainClock.autoAdvance = true
        settle()
    }

    private fun openWindow(
        view: WebView,
        url: String,
    ) {
        val transport = view.WebViewTransport()
        val reply = Message.obtain(Handler(Looper.getMainLooper()), 0, transport)
        val chrome = checkNotNull(shadowOf(view).webChromeClient)
        assertTrue("新窗口交给容器处理", chrome.onCreateWindow(view, false, true, reply))
        val window = checkNotNull(transport.webView)
        assertTrue("新窗口不加载", shadowOf(window).webViewClient.shouldOverrideUrlLoading(window, PageRequest(url)))
    }

    /** 同一份网页里只换了地址（pushState 一类）。 */
    fun addressChanged(url: String) {
        val view = webView()
        rule.runOnUiThread { shadowOf(view).webViewClient.doUpdateVisitedHistory(view, url, false) }
        settle()
    }

    /** 用户碰了一下网页本身（提示以外的地方）。 */
    fun touchPage() {
        // 本机的网页控件没有大小，先铺满它的位置，触摸才落得到网页上
        val page = webView()
        val area = page.parent as View
        rule.runOnUiThread {
            page.right = area.width
            page.bottom = area.height
        }
        rule.onNode(hasTestTag(EXTERNAL_WEB_TAG)).performTouchInput { click(Offset(centerX, height * PAGE_SPOT)) }
        settle()
    }

    /** 先取好按钮的动作，之后调用时不让主线程先转一圈。 */
    fun clickOf(matcher: SemanticsMatcher): () -> Unit {
        val node = rule.onNode(matcher).fetchSemanticsNode()
        val action = checkNotNull(node.config[SemanticsActions.OnClick].action)
        return { rule.runOnUiThread { action() } }
    }

    /** 登录状态已经在存储里换掉，主线程还没轮到处理；[account] 为 null 表示账号读不出。 */
    fun storeSession(account: String?) = graph.tokens.save("sample-access-${account.orEmpty()}", "sample-refresh", "full", account)

    fun cover() {
        shown = false
        settle()
    }

    fun uncover() {
        shown = true
        settle()
    }

    fun withdrawConsent() {
        rule.runOnUiThread {
            graph.privacy.withdraw()
            inFlight.onPrivacyRevoked()
            graph.routing.privacy.value = graph.privacy.conclusion
        }
        settle()
        assertEquals("前提：已撤回", PrivacyState.BASIC_MODE, graph.privacy.conclusion)
    }

    fun loginAs(phone: String) {
        graph.loginAs(phone)
        settle()
    }

    fun settle() {
        repeat(SETTLE_ROUNDS) {
            graph.settle()
            rule.waitForIdle()
        }
    }

    /** 等到 [condition] 成立，到时返回 false（由用例的断言说明缺了什么）。 */
    fun reached(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (System.nanoTime() < deadline) {
            settle()
            if (condition()) return true
            Thread.sleep(POLL_MS)
        }
        return condition()
    }

    /** 真实时间过去 [millis] 毫秒，界面时钟跟着走。 */
    fun waitOut(millis: Long) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        while (System.nanoTime() < end) {
            settle()
            rule.mainClock.advanceTimeBy(CLOCK_STEP_MS)
            Thread.sleep(POLL_MS)
        }
        settle()
    }

    /** 反向观察：给迟到的请求和回答一段真实时间。 */
    fun linger() {
        repeat(LINGER_ROUNDS) {
            Thread.sleep(POLL_MS)
            settle()
        }
    }

    fun requests(): List<ExternalPageWire.Sent> = synchronized(ExternalPageWire.sent) { ExternalPageWire.sent.toList() }

    fun assertRequests(expected: Int) {
        reached { requests().size >= expected }
        assertEquals("识别请求的次数", expected, requests().size)
    }

    fun details(): List<JsonObject> = opened.filter { it.first == "ProductDetail" }.map { it.second }

    /** 原页面没动：容器没关，还是同一个网页，没有加载别的地址。 */
    fun assertPageUntouched(url: String = BRAND) {
        assertEquals("容器不关闭", 0, closes)
        assertEquals("网页不离开原来的地址", url, shadowOf(webView()).lastLoadedUrl)
    }

    /** 平台页面从没在容器里加载过。 */
    fun assertNeverLoaded() {
        webViews().forEach { assertNull("不加载平台页面", shadowOf(it).lastLoadedUrl) }
    }

    fun webView(): WebView = webViews().single()

    fun webViews(): List<WebView> {
        val out = mutableListOf<WebView>()

        fun walk(view: View) {
            if (view is WebView) out += view
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        rule.runOnUiThread { hostView?.rootView?.let(::walk) }
        return out
    }

    fun count(key: String): Int = count(textMatcher(text(key)))

    fun buttons(key: String): Int = count(textMatcher(text(key)) and hasClickAction())

    fun count(matcher: SemanticsMatcher): Int = rule.onAllNodes(matcher).fetchSemanticsNodes().size

    fun assertShown(key: String) {
        assertEquals("应看到「${text(key)}」", 1, count(key))
        rule.onNode(textMatcher(text(key))).assertIsDisplayed()
    }

    /** 提示和按钮都没有。 */
    fun assertNoPrompt() {
        (UNRESOLVED_TEXTS + UNION_BLOCKED + GO_SEARCH).forEach { assertEquals("不应看到「${text(it)}」", 0, count(it)) }
    }

    fun press(key: String) = press(textMatcher(text(key)) and hasClickAction())

    fun press(matcher: SemanticsMatcher) {
        rule.onNode(matcher).performClick()
        settle()
    }

    /** 命中作废：没有识别请求，没打开页面，没有任何提示，也不记成识别过。 */
    fun assertDiscarded() {
        linger()
        assertEquals("不发识别请求", 0, requests().size)
        assertEquals("不打开任何页面", 0, opened.size)
        assertNoPrompt()
        assertEquals("不显示加载中", 0, count(LOADING))
        assertEquals("没有识别，不记识别结果", emptyList<String>(), hitOutcomes().map { it.last() }.filter { it.startsWith("parse") })
    }

    /** 标题栏以外的【关闭】。 */
    val contentClose: SemanticsMatcher = textMatcher(text(CLOSE)) and hasClickAction() and !hasTestTag(CLOSE_TAG)

    /** 上报过的「命中平台网页」结果，按发生顺序。 */
    fun hitOutcomes(): List<List<String>> =
        trackerDisk
            ?.let { disk ->
                Json
                    .parseToJsonElement(disk)
                    .jsonObject
                    .getValue("events")
                    .jsonArray
                    .map { item ->
                        val event =
                            item.jsonObject
                                .getValue("event")
                                .jsonPrimitive.content
                        Json.parseToJsonElement(event).jsonObject
                    }
            }.orEmpty()
            .filter { it["name"]?.jsonPrimitive?.content == "external_page_union_host" }
            .map { event ->
                listOf("union_platform", "category", "frame", "outcome").map { field(event, it) }
            }

    /** 字段在事件顶层或 fields 里（以队列写盘的形状为准）。 */
    private fun field(
        event: JsonObject,
        name: String,
    ): String {
        val nested = event.values.filterIsInstance<JsonObject>()
        return (listOf(event) + nested)
            .firstNotNullOfOrNull { it[name] }
            ?.jsonPrimitive
            ?.content
            .orEmpty()
    }

    override fun close() {
        ExternalPageWire.reply.release()
        graph.close()
    }

    private fun registerBrowser() {
        val packages = shadowOf(context.packageManager)
        val browser = ComponentName("com.example.browser", "com.example.browser.Main")
        packages.addActivityIfNotPresent(browser)
        packages.addIntentFilterForActivity(
            browser,
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_APP_BROWSER)
                addCategory(Intent.CATEGORY_DEFAULT)
            },
        )
        packages.addIntentFilterForActivity(
            browser,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addCategory(Intent.CATEGORY_BROWSABLE)
                addDataScheme("https")
            },
        )
    }

    private fun tracker() =
        TrackerQueue(
            readFile = { null },
            writeFile = {
                trackerDisk = it
                onReported()
            },
            sink = { false },
            privacy = PrivacyStateRaw.CONSENTED,
            userId = { null },
            deviceId = "fixture-device",
            platform = ClientPlatformRaw.ANDROID,
            appVersion = "1.0.0",
            sessionId = "fixture-session",
            clock = { NOW },
            canUpload = { false },
        )

    private fun update(): AppUpdate {
        val store = MemoryUpdateStore()
        return AppUpdate(
            gate = UpdateGate(store, { NOW }, appVersion = "1.0.0", platform = "android", channel = "official", installSource = null),
            store = store,
            checker = { CompletableDeferred<Nothing>().await() },
            stores = NoStores,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            canCheck = { false },
            clock = { NOW },
        )
    }

    private object NoStores : StoreAccess {
        override val installSource: String? = null

        override fun canOpen(storeKey: String) = false

        override fun open(storeKey: String) = false
    }

    private inner class Navigator : RouteNavigator {
        override fun open(
            route: String,
            params: JsonObject,
            readonly: Boolean,
        ) {
            opened += route to params
        }

        override fun showUpgradePrompt(request: RouteRequest) = Unit

        override fun requestConsent(request: RouteRequest) = Unit

        override fun blocked(
            request: RouteRequest,
            decision: GuardDecision,
        ) = Unit
    }

    private class PageHost : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    private class PageRequest(
        private val address: String,
        private val main: Boolean = true,
        private val redirect: Boolean = false,
    ) : WebResourceRequest {
        override fun getUrl() = address.toUri()

        override fun isForMainFrame() = main

        override fun isRedirect() = redirect

        override fun hasGesture() = true

        override fun getMethod() = "GET"

        override fun getRequestHeaders(): Map<String, String> = mapOf("Accept" to "text/html")
    }

    companion object {
        const val BRAND = "https://www.brand.test/about"
        const val PRODUCT = "https://item.shop-a.test/item.htm?id=1"
        const val OTHER_PRODUCT = "https://item.shop-a.test/item.htm?id=2"
        const val PLATFORM_PAGE = "https://shop-a.test/sale"

        const val UNION_BLOCKED = "external_page.union_host_blocked"
        const val UNRESOLVED = "external_page.product_unresolved"
        const val GO_SEARCH = "agent.search"
        const val OPEN_IN_BROWSER = "external_page.open_in_browser"
        const val LOAD_FAILED = "external_page.load_failed"
        const val RETRY = "external_page.retry"
        const val CLOSE = "external_page.close"
        const val LOADING = "state.loading"

        /** 识别没成时可能给的提示句。 */
        val UNRESOLVED_TEXTS =
            listOf(UNRESOLVED, "error.30131", "error.30141", "error.42901", "net.unavailable", "state.timeout")

        private const val NOW = 1_800_000_000_000L
        private const val SETTLE_ROUNDS = 3
        private const val WAIT_S = 5L
        private const val POLL_MS = 20L
        private const val LINGER_ROUNDS = 15
        private const val CLOCK_STEP_MS = 100L
        private const val TURNS = 250

        /** 网页高度里避开上下两头的位置：提示只会贴着一头。 */
        private const val PAGE_SPOT = 0.62f

        fun text(key: String): String = checkNotNull(DefaultTexts.text(key)) { key }

        /** 与共享向量 external-navigation 的规则表同形的假平台。 */
        private const val LINK_PATTERNS =
            """{"version":"synthetic-1","rules":[""" +
                """{"platform":"taobao","category":"union_host","hosts":["shop-a.test"],"path_patterns":[]},""" +
                """{"platform":"taobao","category":"product","hosts":["item.shop-a.test"],"path_patterns":["/item.htm"]}]}"""

        private fun config(
            productIntercept: Boolean,
            linkPatterns: String?,
        ) = """{"clipboard":{"consent_version":"1"},"external_page":{"nav_host_sample_bp":10000},""" +
            linkPatterns?.let { """"link_patterns":$it,""" }.orEmpty() +
            """"features":{"flags":{"external_page.product_intercept":$productIntercept,"external_page.union_host_block":true}}}"""

        fun assertCancelled(cancelled: Boolean) = assertTrue("平台页面不在容器里加载", cancelled)
    }
}
