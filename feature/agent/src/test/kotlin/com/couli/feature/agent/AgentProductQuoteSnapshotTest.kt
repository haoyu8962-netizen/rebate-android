package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 第 4 批 AI 商品卡的补充截图：深色列表、旧会话 layout=grid 的浅深（同样画成单列；契约 fixture normal 的商品，服务端键 btn.buy.rebate）。浅色列表与 200% 字号见 01、27。另有 ⓘ 说明弹窗。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentProductQuoteSnapshotTest {
    @get:Rule
    val rule = createComposeRule()

    @Test fun listDark() = capture("33-quote-list-dark", layout = "list", dark = true)

    @Test fun grid() = capture("34-quote-grid-light", layout = "grid", dark = false)

    @Test fun gridDark() = capture("34b-quote-grid-dark", layout = "grid", dark = true)

    @Test fun infoDialog() = capture("c4-info-light", layout = "list", dark = false, info = true)

    @Test fun infoDialogDark() = capture("c4-info-dark", layout = "list", dark = true, info = true)

    @Test fun infoDialogFont200() = capture("c4-info-font200", layout = "list", dark = false, font = 2f, info = true)

    private fun capture(
        name: String,
        layout: String,
        dark: Boolean,
        font: Float = 1f,
        info: Boolean = false,
    ) {
        val kit = AgentUiKit()
        val controller = kit.controller()
        rule.setContent {
            CompositionLocalProvider(
                LocalProductImageLoader provides AgentUiKit.images,
                LocalDensity provides Density(LocalDensity.current.density, font),
            ) {
                CouliTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) { AgentScreen(controller, kit.ui()) }
                }
            }
        }
        idle()
        val lines = AgentUiKit.fixtureLines("normal").map { it.replace("\"layout\":\"list\"", "\"layout\":\"$layout\"") }
        rule.runOnIdle { kit.playLines(controller, lines) }
        idle()
        if (!info) {
            rule.onRoot().captureRoboImage("src/test/snapshots/$name.png")
            return
        }
        // 点 ⓘ 打开的说明弹窗（推荐卡，末尾有佣金披露）
        val card = hasAnyAncestor(hasTestTag(AgentTags.product("c1", "c2")))
        rule.onNode(card and hasClickAction() and hasContentDescription("价格与返利说明")).performScrollTo().performClick()
        idle()
        captureScreenRoboImage("src/test/snapshots/$name.png")
    }

    private fun idle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }
}
