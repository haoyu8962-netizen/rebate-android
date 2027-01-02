@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.web

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.FakeWebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.bridge.ExternalNavPolicy
import com.couli.core.designsystem.CouliTheme
import com.couli.feature.web.ExternalNavFlags
import com.couli.feature.web.ExternalProducts
import com.couli.feature.web.ExternalWebScreen
import com.couli.feature.web.ProductOpening
import com.couli.generated.DefaultTexts
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 第三方页容器自己画的几种画面（app-external-page §1）；网页内容在本机画不出来，是空白。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    qualifiers = "w390dp-h844dp-xhdpi",
    shadows = [ExternalPageIsolation::class],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExternalPageVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()

    private enum class State(
        val file: String,
        val url: String,
        val key: String,
    ) {
        BLOCKED("blocked", BRAND, "external_page.union_host_blocked"),
        BLOCKED_FIRST("blocked-first", PLATFORM, "external_page.union_host_blocked"),
        UNRESOLVED("unresolved", BRAND, "external_page.product_unresolved"),
        LIMITED_FIRST("limited-first", PRODUCT, "error.42901"),
        RECOGNIZING("recognizing", BRAND, "state.loading"),
        ERROR("error", BRAND, "external_page.load_failed"),
        LOADING("loading", BRAND, "state.loading"),
        LOADING_NEXT("loading-next", BRAND, "state.loading"),
    }

    @Test fun blockedLight() = capture(State.BLOCKED, LIGHT)

    @Test fun blockedDark() = capture(State.BLOCKED, DARK)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun blockedNarrowFont200() = capture(State.BLOCKED, LARGE)

    @Test fun blockedFirstLight() = capture(State.BLOCKED_FIRST, LIGHT)

    @Test fun blockedFirstDark() = capture(State.BLOCKED_FIRST, DARK)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun blockedFirstNarrowFont200() = capture(State.BLOCKED_FIRST, LARGE)

    @Test fun unresolvedLight() = capture(State.UNRESOLVED, LIGHT)

    @Test fun unresolvedDark() = capture(State.UNRESOLVED, DARK)

    @Test fun limitedFirstLight() = capture(State.LIMITED_FIRST, LIGHT)

    @Test fun limitedFirstDark() = capture(State.LIMITED_FIRST, DARK)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun limitedFirstNarrowFont200() = capture(State.LIMITED_FIRST, LARGE)

    @Test fun recognizingLight() = capture(State.RECOGNIZING, LIGHT)

    @Test fun errorLight() = capture(State.ERROR, LIGHT)

    @Test fun errorDark() = capture(State.ERROR, DARK)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun errorNarrowFont200() = capture(State.ERROR, LARGE)

    @Test fun loadingLight() = capture(State.LOADING, LIGHT)

    @Test fun loadingDark() = capture(State.LOADING, DARK)

    @Test fun loadingNextLight() = capture(State.LOADING_NEXT, LIGHT)

    @Test fun loadingNextDark() = capture(State.LOADING_NEXT, DARK)

    private fun capture(
        state: State,
        name: String,
    ) {
        var host: View? = null
        rule.setContent {
            host = LocalView.current
            CouliTheme(darkTheme = name == DARK) {
                ExternalWebScreen(
                    url = state.url,
                    subtitle = null,
                    navStyle = null,
                    policy = ExternalNavPolicy(PATTERNS),
                    linkPatterns = { PATTERNS },
                    flags = { ExternalNavFlags(consented = true, productIntercept = true, navHostSampleBp = 0) },
                    track = {},
                    appVersion = "1.0.0",
                    products = Products(state),
                    onOpenBrowser = {},
                    onSearch = {},
                    onClose = {},
                )
            }
        }
        settle()
        val web = webView(checkNotNull(host).rootView)
        rule.runOnUiThread { drive(state, web) }
        settle()
        val label = checkNotNull(DefaultTexts.text(state.key))
        rule.onNode(textMatcher(label) or hasContentDescription(label)).assertExists()
        captureScreenRoboImage("src/test/snapshots/web-v/external-${state.file}-$name.png")
    }

    private fun drive(
        state: State,
        web: WebView,
    ) {
        val client = shadowOf(web).webViewClient
        if (state.url == BRAND && state != State.LOADING) {
            client.onPageStarted(web, BRAND, null)
            client.onPageCommitVisible(web, BRAND)
        }
        when (state) {
            State.BLOCKED -> client.shouldOverrideUrlLoading(web, Request(PLATFORM))
            State.BLOCKED_FIRST, State.LIMITED_FIRST, State.LOADING -> Unit
            State.LOADING_NEXT -> client.shouldInterceptRequest(web, Request(NEXT))
            State.UNRESOLVED, State.RECOGNIZING -> client.shouldOverrideUrlLoading(web, Request(PRODUCT))
            State.ERROR -> client.onReceivedError(web, Request(BRAND), FakeWebResourceError())
        }
    }

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        // 识别中有一直在转的加载圈，等空闲等不到头
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(SETTLE_MS)
    }

    private fun webView(root: View): WebView =
        generateSequence(listOf(root)) { level ->
            level.flatMap { (it as? ViewGroup)?.let { group -> List(group.childCount, group::getChildAt) }.orEmpty() }
        }.takeWhile { it.isNotEmpty() }.flatten().filterIsInstance<WebView>().single()

    private class Products(
        private val state: State,
    ) : ExternalProducts {
        override suspend fun open(
            url: String,
            onStarted: () -> Unit,
        ): ProductOpening {
            onStarted()
            if (state == State.RECOGNIZING) awaitCancellation()
            return ProductOpening.Failed(state.key)
        }

        override fun limited() = flowOf(state == State.LIMITED_FIRST)

        override fun cancel() = Unit
    }

    private class Request(
        private val address: String,
    ) : WebResourceRequest {
        override fun getUrl() = address.toUri()

        override fun isForMainFrame() = true

        override fun isRedirect() = false

        override fun hasGesture() = true

        override fun getMethod() = "GET"

        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    private companion object {
        const val BRAND = "https://www.brand.test/about"
        const val NEXT = "https://www.brand.test/next"
        const val PLATFORM = "https://shop-a.test/sale"
        const val PRODUCT = "https://item.shop-a.test/item.htm?id=1"
        const val LIGHT = "light"
        const val DARK = "dark"
        const val LARGE = "320-font200-light"
        const val NARROW = "w320dp-h844dp-xhdpi"
        const val SETTLE_MS = 500L
        val PATTERNS =
            Json
                .parseToJsonElement(
                    """{"version":"synthetic-1","rules":[""" +
                        """{"platform":"taobao","category":"union_host","hosts":["shop-a.test"],"path_patterns":[]},""" +
                        """{"platform":"taobao","category":"product","hosts":["item.shop-a.test"],"path_patterns":["/item.htm"]}]}""",
                ).jsonObject
    }
}
