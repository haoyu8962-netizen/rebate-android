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
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.BuyButtonOverride
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.ProductCardMapper
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 购买流程换了 AI 卡按钮的字：【复制淘口令】与最长的那句安装说明（BR-TEXT-14 表 C、BR-ATTR-27 ②）。整句都要看得见，不截断。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h3200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentBuyWordsSnapshotTest {
    @get:Rule
    val rule = createComposeRule()

    @Test fun copy() = capture("copy-light", COPY, "taobao")

    @Test fun copyDark() = capture("copy-dark", COPY, "taobao", dark = true)

    @Test fun copyFont200() = capture("copy-font200", COPY, "taobao", font = 2f)

    @Test
    @Config(qualifiers = "w320dp-h3200dp-xhdpi")
    fun copyNarrow() = capture("copy-w320", COPY, "taobao")

    @Test fun install() = capture("install-light", INSTALL, "pdd")

    @Test fun installDark() = capture("install-dark", INSTALL, "pdd", dark = true)

    @Test fun installFont200() = capture("install-font200", INSTALL, "pdd", font = 2f)

    @Test
    @Config(qualifiers = "w320dp-h3200dp-xhdpi")
    fun installNarrow() = capture("install-w320", INSTALL, "pdd")

    @Test
    @Config(qualifiers = "w320dp-h3200dp-xhdpi")
    fun installNarrowFont200() = capture("install-w320-font200", INSTALL, "pdd", font = 2f)

    private fun capture(
        name: String,
        words: String,
        platform: String,
        dark: Boolean = false,
        font: Float = 1f,
    ) {
        val kit = AgentUiKit()
        val controller = kit.controller()
        val ui =
            AgentPageUi(
                mapCard = { ProductCardMapper.map(it, AgentUiKit.CARD_TEXTS, nowMillis = kit.now, purchaseStatus = "on") },
                buyButton = { BuyButtonOverride(BuyButtonState.NORMAL, words) },
            )
        rule.setContent {
            CompositionLocalProvider(
                LocalProductImageLoader provides AgentUiKit.images,
                LocalDensity provides Density(LocalDensity.current.density, font),
            ) {
                CouliTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) { AgentScreen(controller, ui) }
                }
            }
        }
        idle()
        val lines =
            AgentUiKit.fixtureLines("normal").map {
                it.replace("\"jd:", "\"$platform:").replace("\"platform\":\"jd\"", "\"platform\":\"$platform\"")
            }
        rule.runOnIdle { kit.playLines(controller, lines) }
        idle()
        val card = AgentTags.product("c1", "c2")
        rule.onNode(hasText(words) and hasAnyAncestor(hasTestTag(card)), useUnmergedTree = true).performScrollTo()
        idle()
        rule.onNodeWithTag(card).captureRoboImage("src/test/snapshots/buy-words-$name.png")
    }

    private fun idle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    private companion object {
        const val COPY = "复制淘口令"
        const val INSTALL = "安装拼多多后下单才有返利"
    }
}
