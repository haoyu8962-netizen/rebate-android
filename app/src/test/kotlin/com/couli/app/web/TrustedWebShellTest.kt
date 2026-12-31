package com.couli.app.web

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.FakeWebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.bridge.BridgeUi
import com.couli.feature.web.BACK_TAG
import com.couli.feature.web.TrustedWebConfig
import com.couli.feature.web.TrustedWebScreen
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 可信容器的外壳：标题从哪来、断网与维护画面、页面开着时改字号。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class TrustedWebShellTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var hostView: View? = null
    private var ui: BridgeUi? = null
    private var closes = 0
    private var offline = false
    private var maintenance = false
    private var fontScale by mutableFloatStateOf(1f)

    @Test
    fun thePageNameStaysUntilTheH5SendsItsOwnTitle() {
        start(defaultTitle = PAGE_NAME)
        assertEquals("还没加载完也有标题", 1, count(PAGE_NAME))
        documentTitle(SITE_NAME)
        assertEquals("网页标题不盖掉页面名", 1, count(PAGE_NAME))
        assertEquals(0, count(SITE_NAME))
        composeRule.runOnUiThread { checkNotNull(ui).setNavBar(JsonObject(mapOf("title" to JsonPrimitive(H5_TITLE)))) }
        settle()
        assertEquals(1, count(H5_TITLE))
        assertEquals(0, count(PAGE_NAME))
    }

    @Test
    fun withoutAPageNameTheDocumentTitleIsUsedButNeverAnAddress() {
        start()
        documentTitle(SITE_NAME)
        assertEquals(1, count(SITE_NAME))
        documentTitle(PAGE.removePrefix("https://"))
        assertEquals("换到没写标题的网页：旧标题也不留着", 0, count(SITE_NAME))
        assertEquals(0, composeRule.onAllNodes(textMatcher("example.test", substring = true)).fetchSemanticsNodes().size)
    }

    @Test
    fun offlineSaysSoAndRetryOpensThePageOnceTheNetworkIsBack() {
        offline = true
        start()
        fail()
        assertEquals(1, count(OFFLINE))
        assertEquals(1, count(OFFLINE_DESC))
        assertEquals(0, count(FAILED))
        offline = false
        click(RETRY)
        client { onPageStarted(it, PAGE, null) }
        client { onPageFinished(it, PAGE) }
        assertEquals(0, count(OFFLINE))
    }

    @Test
    fun aFailureThatIsNoLongerOfflineSwitchesToTheGeneralMessage() {
        offline = true
        start()
        fail()
        offline = false
        click(RETRY)
        fail()
        assertEquals(1, count(FAILED))
        assertEquals(0, count(OFFLINE))
    }

    @Test
    fun aPageThatWentIntoMaintenanceShowsItOnRetryInsteadOfLoadingAgain() {
        start()
        fail()
        val web = webView()
        val reloads = shadowOf(web).reloadInvocations
        maintenance = true
        click(RETRY)
        composeRule.onNode(textMatcher(MAINTENANCE)).assertIsDisplayed()
        assertEquals(reloads, shadowOf(web).reloadInvocations)
        repeat(2) { shadowOf(web).pushEntryToHistory("$PAGE/$it") }
        composeRule.onNode(hasTestTag(BACK_TAG)).performClick()
        settle()
        assertEquals("维护页不退回网页历史，直接关闭", 1, closes)
    }

    @Test
    fun changingTheSystemFontSizeResizesTheOpenPageInPlace() {
        start()
        val web = webView()
        assertEquals(100, web.settings.textZoom)
        fontScale = 2f
        settle()
        assertSame("不重新加载", web, webView())
        assertEquals(200, web.settings.textZoom)
    }

    private fun start(defaultTitle: String? = null) {
        composeRule.setContent {
            hostView = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                TrustedWebScreen(
                    url = PAGE,
                    config = TrustedWebConfig(setOf(TRUSTED), emptySet(), "1.0.0"),
                    hostFactory = { captured, _ ->
                        ui = captured
                        null
                    },
                    onOpenExternal = {},
                    onClose = { closes += 1 },
                    defaultTitle = defaultTitle,
                    underMaintenance = { maintenance },
                    isOffline = { offline },
                )
            }
        }
        settle()
    }

    private fun fail() = client { onReceivedError(it, MainRequest, FakeWebResourceError()) }

    private fun documentTitle(title: String) {
        val web = webView()
        composeRule.runOnUiThread { checkNotNull(shadowOf(web).webChromeClient).onReceivedTitle(web, title) }
        settle()
    }

    private fun client(action: WebViewClient.(WebView) -> Unit) {
        val web = webView()
        composeRule.runOnUiThread { shadowOf(web).webViewClient.action(web) }
        settle()
    }

    private fun click(label: String) {
        composeRule.onNode(textMatcher(label) and hasClickAction()).performClick()
        settle()
    }

    private fun count(text: String): Int = composeRule.onAllNodes(textMatcher(text)).fetchSemanticsNodes().size

    private fun webView(): WebView {
        val out = mutableListOf<WebView>()

        fun walk(view: View) {
            if (view is WebView) out += view
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        composeRule.runOnUiThread { hostView?.rootView?.let(::walk) }
        return out.single()
    }

    private fun settle() {
        repeat(SETTLE_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
        }
    }

    private object MainRequest : WebResourceRequest {
        override fun getUrl() = PAGE.toUri()

        override fun isForMainFrame() = true

        override fun isRedirect() = false

        override fun hasGesture() = false

        override fun getMethod() = "GET"

        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    private companion object {
        const val TRUSTED = "https://h5.example.test"
        const val PAGE = "$TRUSTED/help"
        const val PAGE_NAME = "page-name"
        const val SITE_NAME = "site-name"
        const val H5_TITLE = "h5-title"
        const val SETTLE_ROUNDS = 5
        val FAILED = DefaultTexts.text("h5.load_failed").orEmpty()
        val OFFLINE = DefaultTexts.text("net.unavailable").orEmpty()
        val OFFLINE_DESC = DefaultTexts.text("net.unavailable.desc").orEmpty()
        val MAINTENANCE = DefaultTexts.text("web_page.maintenance").orEmpty()
        val RETRY = DefaultTexts.text("state.retry").orEmpty()
    }
}
