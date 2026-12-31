package com.couli.app.web

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.ClipboardReviewLogin0724Graph
import com.couli.app.clipboard.ClipboardReviewLogin0724Wire
import com.couli.app.routing.RouteDestination
import com.couli.app.update.AppUpdate
import com.couli.app.update.StoreAccess
import com.couli.core.network.InFlightCalls
import com.couli.core.privacy.AndroidPermissionRequester
import com.couli.core.privacy.AndroidPermissionSystem
import com.couli.core.privacy.PermissionPrompts
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateGate
import com.couli.generated.DefaultTexts
import com.couli.generated.RouteKind
import com.couli.generated.Routes
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** H5 路由在 App 里的外壳：页面名、页面级维护开关、断网判断都走生产接线（[H5RoutePage] 与 [AppWeb]）。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ClipboardReviewLogin0724Wire::class, ClipboardReviewCipher0724::class],
)
class H5RouteShellTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var hostView: View? = null
    private var closes = 0

    @Test
    fun everyH5RouteHasItsPageName() {
        val routes = Routes.all.values.filter { it.kind == RouteKind.H5 }
        assertTrue(routes.isNotEmpty())
        routes.forEach { assertFalse("${it.name} 没有页面名", H5RouteTitles.of(it.name).isNullOrBlank()) }
    }

    @Test
    fun aPageSwitchedOffShowsMaintenanceWithoutAWebViewAndBackCloses() =
        open(flags(""""h5.route.Help.enabled":false""")) {
            composeRule.onNode(textMatcher(text("help.title")) and isHeading()).assertIsDisplayed()
            composeRule.onNode(textMatcher(text("web_page.maintenance"))).assertIsDisplayed()
            assertEquals("不加载 H5", 0, webViews().size)
            composeRule.onNode(textMatcher(text("web_page.back")) and hasClickAction()).performClick()
            assertEquals(1, closes)
        }

    @Test
    fun aPageSwitchedOnOpens() = assertOpens(flags(""""h5.route.Help.enabled":true"""))

    @Test
    fun withoutASwitchThePageOpens() = assertOpens(flags(""))

    @Test
    fun aMalformedSwitchDoesNotCloseThePage() = assertOpens(flags(""""h5.route.Help.enabled":"false""""))

    @Test
    fun switchingOffAnotherPageDoesNotAffectThisOne() = assertOpens(flags(""""h5.route.Rules.enabled":false"""))

    @Test
    @Suppress("DEPRECATION") // 断网只能经系统替身的旧接口设置
    fun onlyADeviceWithoutInternetAccessIsOffline() =
        withWeb(flags("")) { web ->
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val capabilities = ShadowNetworkCapabilities.newInstance()
            shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
            assertTrue("连着的网络不提供上网", web.isOffline())
            shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            assertFalse("系统还没确认能上网也不算断网", web.isOffline())
            shadowOf(manager).setActiveNetworkInfo(null)
            assertTrue("没有网络", web.isOffline())
        }

    private fun assertOpens(config: String) =
        open(config) {
            assertEquals(0, composeRule.onAllNodes(textMatcher(text("web_page.maintenance"))).fetchSemanticsNodes().size)
            assertEquals(1, webViews().size)
        }

    private fun open(
        config: String,
        check: () -> Unit,
    ) = withWeb(config) { web ->
        composeRule.setContent {
            hostView = LocalView.current
            H5RoutePage(RouteDestination("Help", "{}", false), Routes.all.getValue("Help"), web, web.routing) { closes += 1 }
        }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
        check()
    }

    private fun withWeb(
        config: String,
        check: (AppWeb) -> Unit,
    ) = ClipboardReviewLogin0724Graph(config).use { graph ->
        graph.config.store.onForeground()
        val prefs = context.getSharedPreferences("couli_permission", Context.MODE_PRIVATE)
        val system = AndroidPermissionSystem(context, prefs, sdkInt = 33, declared = { true }, granted = { false })
        check(
            AppWeb(
                context,
                graph.config,
                Provider { graph.client },
                graph.routing,
                graph.privacy,
                update(),
                Provider { error("本用例不埋点") },
                AndroidPermissionRequester(system, PermissionPrompts(), prefs),
                BridgeHostRegistry(),
                graph.tokens,
                InFlightCalls(),
                Provider { graph.login },
                Provider { graph.board },
            ),
        )
    }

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

    private fun flags(entries: String) = """{"h5_base_url":"https://h5.example.test/","features":{"flags":{$entries}}}"""

    private fun webViews(): List<WebView> {
        val out = mutableListOf<WebView>()

        fun walk(view: View) {
            if (view is WebView) out += view
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        composeRule.runOnUiThread { hostView?.rootView?.let(::walk) }
        return out
    }

    private fun text(key: String): String = checkNotNull(DefaultTexts.text(key))

    private companion object {
        const val NOW = 1_000L
    }
}
