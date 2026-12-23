package com.couli.app.me

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.assertNoTextOverflow
import com.couli.app.product.productPixels
import com.couli.feature.me.MeTags
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1032dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageBadgeVisualTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun dotIsDecorativeAndTouchingItStillOpensMessages() {
        host.api.badge = { unreadCount(3) }
        host.launch()
        val center = checkUnreadBell()
        for (unmerged in listOf(false, true)) {
            assertEquals(listOf("消息中心 未读"), rule.meReadouts(unmerged).filter { "未读" in it })
        }
        rule.onNodeWithText("3").assertDoesNotExist()
        rule.meTouch(center)
        assertEquals(listOf("Messages"), host.env.opened.map { it.first })
        rule.runOnIdle {
            host.api.badge = { unreadCount(0) }
            host.controller.autoRefresh()
        }
        rule.meTag(MeTags.ME_BELL).assertContentDescriptionEquals("消息中心")
        assertNotEquals(host.error.toArgb(), rule.productPixels().getPixel(center.x.toInt(), center.y.toInt()))
    }

    @Test fun dark() = capture("dark", dark = true)

    @Test fun font200() = capture("font200", scale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun narrowDarkFont200() = capture("dark-font200-w320", dark = true, scale = 2f)

    private fun capture(
        name: String,
        dark: Boolean = false,
        scale: Float = 1f,
    ) {
        host.api.badge = { unreadCount(3) }
        host.launch(dark = dark, fontScale = scale)
        checkUnreadBell()
        rule.onNodeWithText("我的", useUnmergedTree = true).assertNoTextOverflow()
        rule.onRoot().captureRoboImage("src/test/snapshots/me-badge/MessageBadge-$name.png")
    }

    private fun checkUnreadBell(): Offset {
        val bell = rule.meTag(MeTags.ME_BELL).assertIsDisplayed().assertContentDescriptionEquals("消息中心 未读")
        val bounds = bell.meBounds()
        val density = bell.meDensity()
        assertMeTargetsSeparate(bounds, rule.meTag("me.settings").meBounds(), density)
        // 直接取图标右上角的像素，装饰点无需增加读屏节点或触摸目标。
        val center = Offset(bounds.right - 12 * density, bounds.top + 12 * density)
        assertEquals(host.error.toArgb(), rule.productPixels().getPixel(center.x.toInt(), center.y.toInt()))
        return center
    }
}
