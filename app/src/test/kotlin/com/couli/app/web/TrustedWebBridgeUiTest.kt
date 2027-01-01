package com.couli.app.web

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.bridge.BridgeUi
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.ProductImageLoader
import com.couli.feature.web.TrustedWebConfig
import com.couli.feature.web.TrustedWebScreen
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** 网页经桥动到的容器界面：全屏看图、标题栏带不支持的参数、页面底部还要让开多少（规划/04 §9 media.previewImage、ui.setNavBar、app.getEnv）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w360dp-h800dp-xxhdpi")
class TrustedWebBridgeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var hostView: View? = null
    private var captured: BridgeUi? = null
    private val ui: BridgeUi get() = checkNotNull(captured)
    private var closes = 0
    private val loads = mutableListOf<String>()
    private val broken = mutableSetOf<String>()

    @Test
    fun previewOpensAtTheAskedPictureAndSwipesWithoutAnythingToSelect() {
        start()
        preview(1)
        assertPosition(2)
        assertTrue("取的是网页给的那张", IMAGES[1] in loads)
        assertEquals("只看图，没有选择圈", 0, count(CHECKBOX))
        composeRule.onNode(position(2)).assertExists()
        composeRule.onNode(PAGER).performTouchInput { swipeLeft() }
        settle()
        assertPosition(3)
    }

    @Test
    fun backClosesThePictureFirstAndLeavesThePageAsItWas() {
        start()
        val web = webView()
        preview(0)
        assertPosition(1)
        back()
        assertEquals("大图收起", 0, count(ANY_POSITION))
        assertEquals("页面没有关", 0, closes)
        assertSame("网页没有重建", web, webView())
        back()
        assertEquals("再按一次才关页面", 1, closes)
    }

    @Test
    fun theCloseButtonClosesOnlyThePictureAndItCanOpenAgain() {
        start()
        preview(0)
        assertPosition(1)
        composeRule.onNode(hasContentDescription(text("external_page.close")) and hasClickAction()).performClick()
        settle()
        assertEquals(0, count(ANY_POSITION))
        assertEquals(0, closes)
        preview(2)
        assertPosition(3)
    }

    @Test
    fun aPictureThatFailedCanBeRetried() {
        start()
        broken += IMAGES[0]
        preview(0)
        assertEquals("失败要能重试", 1, count(RETRY))
        val before = loads.count { it == IMAGES[0] }
        broken.clear()
        composeRule.onNode(RETRY).performClick()
        settle()
        assertEquals("只重取这一张", before + 1, loads.count { it == IMAGES[0] })
        assertEquals(0, count(RETRY))
        assertPosition(1)
    }

    @Test
    fun aTitleSentTogetherWithABackgroundImageStillShows() {
        start(defaultTitle = "page-name")
        composeRule.runOnUiThread { ui.setNavBar(json("""{"title":"h5-title","bg_image":"https://img.example.test/bg.png"}""")) }
        settle()
        assertEquals(1, count(textMatcher("h5-title")))
        assertEquals(0, count(textMatcher("page-name")))
    }

    @Test
    fun aPageThatDrawsUnderTheNavigationBarIsToldHowTallItIs() {
        start()
        navigationBar(48)
        assertEquals("容器自己让开了，页面不用再让", 0, ui.bottomSafeArea)
        composeRule.runOnUiThread { ui.setNavBar(json("""{"hide_bottom_safe_area":true}""")) }
        settle()
        assertEquals("按 dp 给，不是像素", 48, ui.bottomSafeArea)
        navigationBar(0)
        assertEquals("跟着当前布局变", 0, ui.bottomSafeArea)
        navigationBar(48)
        composeRule.runOnUiThread { ui.setNavBar(json("""{"hide_bottom_safe_area":false}""")) }
        settle()
        assertEquals(0, ui.bottomSafeArea)
    }

    /** app.getEnv 的 safe_area.bottom 就是容器此刻给的高度；其余三边容器都让开了。 */
    @Test
    fun theEnvironmentReportsTheContainersBottomHeight() {
        val container =
            object : BridgeUi by silentUi() {
                override val bottomSafeArea = 34
            }
        Fx24BridgeFixture(ui = container).use { bridge ->
            bridge.start()
            val env = bridge.call("app.getEnv").getValue("data").jsonObject
            val area = env.getValue("safe_area").jsonObject.mapValues { it.value.jsonPrimitive.int }
            assertEquals(mapOf("top" to 0, "bottom" to 34, "left" to 0, "right" to 0), area)
        }
    }

    private fun start(defaultTitle: String? = null) {
        val loader =
            ProductImageLoader { url ->
                loads += url
                if (url in broken) null else Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
        composeRule.setContent {
            hostView = LocalView.current
            CompositionLocalProvider(LocalProductImageLoader provides loader) {
                TrustedWebScreen(
                    url = PAGE,
                    config = TrustedWebConfig(setOf(TRUSTED), emptySet(), "1.0.0"),
                    hostFactory = { containerUi, _ ->
                        captured = containerUi
                        null
                    },
                    onOpenExternal = {},
                    onClose = { closes += 1 },
                    defaultTitle = defaultTitle,
                )
            }
        }
        settle()
    }

    private fun preview(index: Int) {
        composeRule.runOnUiThread { ui.previewImages(IMAGES, index) }
        settle()
    }

    private fun assertPosition(current: Int) = assertEquals("第 $current 张，共 ${IMAGES.size} 张", 1, count(position(current)))

    private fun count(matcher: SemanticsMatcher): Int = composeRule.onAllNodes(matcher).fetchSemanticsNodes().size

    /** 系统返回：大图开着时先交给它的窗口。 */
    private fun back() {
        composeRule.runOnUiThread {
            val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
            if (dialog != null) dialog.onBackPressed() else composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        settle()
    }

    private fun navigationBar(heightDp: Int) {
        val type = WindowInsetsCompat.Type.navigationBars()
        val pixels = (heightDp * composeRule.density.density).toInt()
        val insets =
            WindowInsetsCompat
                .Builder()
                .setInsets(type, Insets.of(0, 0, 0, pixels))
                .setVisible(type, heightDp > 0)
                .build()
        composeRule.runOnUiThread { checkNotNull(hostView).rootView.dispatchApplyWindowInsets(checkNotNull(insets.toWindowInsets())) }
        settle()
    }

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

    private companion object {
        const val TRUSTED = "https://h5.example.test"
        const val PAGE = "$TRUSTED/invite"
        const val SETTLE_ROUNDS = 5
        val IMAGES = List(3) { "https://img.example.test/poster-$it.png" }
        val CHECKBOX = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        val PAGER = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        val RETRY = textMatcher(text("state.retry")) and hasClickAction()
        val ANY_POSITION = spoken("k / N") { Regex("""\d+\s*/\s*${IMAGES.size}""").matches(it) }

        fun position(current: Int) = spoken("$current / ${IMAGES.size}") { Regex("""$current\s*/\s*${IMAGES.size}""").matches(it) }

        private fun spoken(
            name: String,
            matches: (String) -> Boolean,
        ) = SemanticsMatcher(name) { node ->
            node.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .any { matches(it.text) }
        }

        fun text(key: String): String = checkNotNull(DefaultTexts.text(key))

        fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

        fun silentUi(): BridgeUi =
            object : BridgeUi {
                override fun toast(
                    text: String,
                    long: Boolean,
                ) = Unit

                override fun showLoading(text: String?) = Unit

                override fun hideLoading() = Unit

                override fun setNavBar(params: JsonObject) = true

                override fun close() = Unit
            }
    }
}
