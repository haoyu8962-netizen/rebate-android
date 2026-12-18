package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 第 4 批 AI 商品卡的补充截图：深色列表、双列浅深（契约 fixture normal 的商品，服务端键 btn.buy.rebate）。浅色列表与 200% 字号见 01、27。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentProductQuoteSnapshotTest {
    @get:Rule
    val rule = createComposeRule()

    @Test fun listDark() = capture("33-quote-list-dark", layout = "list", dark = true)

    @Test fun grid() = capture("34-quote-grid-light", layout = "grid", dark = false)

    @Test fun gridDark() = capture("34b-quote-grid-dark", layout = "grid", dark = true)

    private fun capture(
        name: String,
        layout: String,
        dark: Boolean,
    ) {
        val kit = AgentUiKit()
        val controller = kit.controller()
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides AgentUiKit.images) {
                CouliTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) { AgentScreen(controller, kit.ui()) }
                }
            }
        }
        idle()
        val lines = AgentUiKit.fixtureLines("normal").map { it.replace("\"layout\":\"list\"", "\"layout\":\"$layout\"") }
        rule.runOnIdle { kit.playLines(controller, lines) }
        idle()
        rule.onRoot().captureRoboImage("src/test/snapshots/$name.png")
    }

    private fun idle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }
}
