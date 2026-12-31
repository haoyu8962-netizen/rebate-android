package com.couli.feature.home

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.network.ApiResult
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 没有网络时的首页（缓存首页、第一次打开）与弹窗读屏名：经真实渲染器。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeOfflineSnapshotTest {
    @get:Rule
    val rule = createComposeRule()

    private var now = HomeTestKit.NOON
    private val timers = ManualTimers { now }
    private val signals = FakeSignals()
    private val port = FakePort { HomeTestKit.ok(HomeTestKit.golden("main_v3")) }.apply { items = { _, _ -> OFFLINE } }
    private val controller by lazy {
        HomeController(FakeHost.IDENTITY, testDeps(signals = signals, port = port, clock = { now }, timers = timers))
    }

    @After
    fun close() = rule.runOnUiThread { controller.invalidate() }

    private fun show(
        widthDp: Int = 390,
        fontScale: Float = 1f,
        dark: Boolean = false,
    ) {
        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalProductImageLoader provides HomeTestKit.images,
            ) {
                CouliTheme(darkTheme = dark) {
                    Box(Modifier.width(widthDp.dp).fillMaxHeight().background(CouliColors.backgroundCanvas)) {
                        HomeSduiScreen(controller = controller, signals = signals)
                    }
                }
            }
        }
        rule.runOnUiThread { controller.start() }
        idle()
    }

    private fun idle() {
        repeat(ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    private fun shot(name: String) = rule.onRoot().captureRoboImage("src/test/snapshots/$name.png")

    @Test
    fun cachedHomeOffline() {
        show()
        shot("Offline")
    }

    @Test
    fun cachedHomeOfflineDark() {
        show(dark = true)
        shot("Offline-dark")
    }

    @Test
    @Config(qualifiers = "w390dp-h1600dp-xhdpi")
    fun cachedHomeOfflineFont200() {
        show(fontScale = 2f)
        shot("Offline200")
    }

    @Test
    @Config(qualifiers = "w320dp-h1800dp-xhdpi")
    fun cachedHomeOfflineNarrowFont200() {
        show(widthDp = 320, fontScale = 2f)
        shot("Offline320-200")
    }

    @Test
    fun firstLaunchOffline() {
        port.page = { OFFLINE }
        show()
        now += HomeController.COLD_WAIT_MS
        rule.runOnUiThread { timers.fire(now) }
        idle()
        shot("OfflineFirstLaunch")
    }

    @Test
    fun retryButtonBringsProductsBack() {
        show()
        rule.onNodeWithTag(HomeTags.OFFLINE).assertExists()
        port.items = { _, _ -> HomeTestKit.items(0, 2, null) }
        rule.onNodeWithTag(HomeTags.OFFLINE_RETRY).assertIsEnabled().performClick()
        idle()
        rule.onNodeWithTag(HomeTags.OFFLINE).assertDoesNotExist()
        rule.onNodeWithTag(HomeTags.CARD_PREFIX + "scroll").assertExists()
    }

    @Test
    fun popupImageReadsTheConfiguredName() {
        val popup = HomeTestKit.golden("popup")
        val section =
            popup
                .getValue("sections")
                .jsonArray
                .single()
                .jsonObject
        val props = JsonObject(section.getValue("props").jsonObject + ("alt" to JsonPrimitive(POPUP_ALT)))
        val named = JsonObject(popup + ("sections" to JsonArray(listOf(JsonObject(section + ("props" to props))))))
        port.page = { HomeTestKit.ok(named) }
        show()
        rule.onNodeWithTag(HomeTags.POPUP_IMAGE).assertContentDescriptionEquals(POPUP_ALT)
    }

    private companion object {
        const val ROUNDS = 6
        const val POPUP_ALT = "年终会场"
        val OFFLINE: ApiResult = ApiResult.TransportFailure("disconnect", null, null, false)
    }
}
