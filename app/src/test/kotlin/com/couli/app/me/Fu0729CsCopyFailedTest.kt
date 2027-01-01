package com.couli.app.me

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performMouseInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.textLayout
import com.couli.feature.me.MeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 客服半屏（未装微信 → 复制客服链接）里的复制结果：
 * - 成功（cs.copy_link.done）：按钮上方一句，成功色，与按钮左齐、到按钮 12、无图标，polite 播报一次后消失；
 * - 失败（cs.copy_link.failed）：错误色的一句和链接原文一直留在半屏里，可长按选中；再点复制成功、或关掉半屏才收起。
 * 浅 / 深都量（令牌随主题取）。颜色先比排版样式，再比字形像素，防止样式对了但画出来不是。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1032dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Fu0729CsCopyFailedTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PrivacyVisualTestHost(rule) }
    private val failed get() = AppMeTexts.text("cs.copy_link.failed")
    private val copied get() = AppMeTexts.text("cs.copy_link.done")

    @After fun tearDown() = host.close()

    @Test fun copyFailureInTheSheetUsesTheErrorColor() {
        copy(FAILED_CASE)
        assertTint(failed, host.palette.error, host.palette.success, "复制失败用错误色")
    }

    @Test fun copyFailureInTheDarkSheetUsesTheErrorColor() {
        copy(FAILED_CASE, dark = true)
        assertTint(failed, host.palette.error, host.palette.success, "深色：复制失败用错误色")
    }

    @Test fun copySuccessStillUsesTheSuccessColor() {
        copy(OK_CASE)
        assertTint(copied, host.palette.success, host.palette.error, "复制成功仍用成功色")
    }

    @Test fun copySuccessInTheDarkSheetStillUsesTheSuccessColor() {
        copy(OK_CASE, dark = true)
        assertTint(copied, host.palette.success, host.palette.error, "深色：复制成功仍用成功色")
    }

    @Test fun copyFailureCopiesOnceStaysInTheSheetWithOneToast() {
        copy(FAILED_CASE)
        assertEquals("复制恰一次、写入原串", listOf(PrivacyVisualFixtures.kf), host.ports.copies)
        assertEquals("失败句出现一次", 1, host.count(failed))
        assertEquals("成功句不出现", 0, host.count(copied))
        assertTrue("提示后留在半屏", host.has(MeTags.CS_SHEET))
        assertEquals("不另出一闪而过的提示", 0, host.countTag(MeTags.TOAST))
        host.sheetText(PrivacyVisualFixtures.kf).assertIsDisplayed()
        assertTrue("按钮不因失败消失、可再试", host.has(MeTags.CS_COPY))
        assertEquals("不打开、不去帮助", 0, host.ports.opened.size + host.ports.help)
    }

    @Test fun copyFailureIsPoliteOnceWithoutActiveAnnouncement() {
        copy(FAILED_CASE)
        val node = host.node(MeTags.CS_COPY_FAILED).fetchSemanticsNode()
        assertEquals("polite 不变", LiveRegionMode.Polite, node.config.getOrNull(SemanticsProperties.LiveRegion))
        val deliveries = host.announcements.sample().filter { it.text.contains(failed) }
        assertEquals("不叠加主动播报：$deliveries", 0, deliveries.count { it.channel == "active" })
        assertTrue("合计至多播一次（liveRegion 一次）：$deliveries", deliveries.size <= 1)
        assertTrue("不是 assertive：$deliveries", deliveries.none { it.priority == LiveRegionMode.Assertive })
    }

    /** 失败后不会自己消失；再点成功了换回成功提示。 */
    @Test fun theLinkStaysUntilACopySucceeds() {
        copy(FAILED_CASE)
        rule.mainClock.advanceTimeBy(LONG_AFTER_MS)
        host.idle()
        host.sheetText(PrivacyVisualFixtures.kf).assertIsDisplayed()
        host.ports.copyOk = true
        host.tap(MeTags.CS_COPY)
        assertEquals("收起", 0, host.count(failed) + host.count(PrivacyVisualFixtures.kf))
        assertEquals("换回成功提示", 1, host.count(copied))
    }

    @Test fun closingTheSheetClearsTheFailure() {
        copy(FAILED_CASE)
        host.tap(host.closeButton())
        rule.runOnUiThread { host.entry.open("Me") }
        host.idle()
        assertTrue("重新打开", host.has(MeTags.CS_COPY))
        assertEquals(0, host.count(failed))
    }

    /** 链接能选中（系统给出复制）。用鼠标双击选：手指长按会带出放大镜，Robolectric 画不了。 */
    @Test fun theLinkCanBeSelected() {
        copy(FAILED_CASE)
        val link = host.sheetText(PrivacyVisualFixtures.kf)
        val before = host.pixels(link)
        link.performMouseInput { doubleClick(center) }
        host.idle()
        val box = link.textBox()
        val after = host.pixels(link)
        assertTrue("选中后有底色", changed(before, after, box) > MIN_INK)
    }

    /** 很长的链接折行显示完整，不把按钮顶出屏幕；大字号、窄屏同样看得到。 */
    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun aLongLinkWrapsAndIsScrolledIntoView() {
        val long = PrivacyVisualFixtures.kf + "?scene=" + "a1b2c3d4".repeat(12)
        host.launchCs(FAILED_CASE, fontScale = 2f) { url = long }
        host.tap(MeTags.CS_COPY)
        host.settle("滚到链接") { runCatching { host.sheetText(long).assertIsDisplayed() }.isSuccess }
        val link = host.sheetText(long)
        assertFalse("不截断", link.textLayout().hasVisualOverflow)
        assertTrue("折行", link.textLayout().lineCount > 1)
        host.node(MeTags.CS_COPY).assertIsDisplayed()
        host.node(MeTags.CS_HELP).assertIsDisplayed()
    }

    @Test fun successPositionAndNoIconAreUnchanged() {
        copy(OK_CASE)
        assertPositionAndNoIcon(copied)
    }

    // ---------------------------------------------------------------- 工具

    private fun copy(
        case: String,
        dark: Boolean = false,
    ) {
        host.launchCs(case, dark = dark)
        host.tap(MeTags.CS_COPY)
        assertTrue("复制结果已出现", host.has(if (case == FAILED_CASE) MeTags.CS_COPY_FAILED else MeTags.TOAST))
    }

    private fun changed(
        before: Bitmap,
        after: Bitmap,
        box: Rect,
    ): Int =
        (box.top.toInt() until box.bottom.toInt()).sumOf { y ->
            (box.left.toInt() until box.right.toInt()).count { x -> before.getPixel(x, y) != after.getPixel(x, y) }
        }

    private fun assertTint(
        message: String,
        expected: Color,
        other: Color,
        what: String,
    ) {
        assertNotEquals("先正：两种令牌色不同", expected, other)
        val text = host.sheetText(message)
        assertEquals(what, expected, text.textStyle().color)
        val px = host.pixels(text)
        val glyph = text.glyphBox()
        assertTrue("$what：字形里有该色墨迹", px.countNear(glyph, expected, INK_TOLERANCE) >= MIN_INK)
        assertEquals("$what：字形里没有另一种状态色", 0, px.countNear(glyph, other, INK_TOLERANCE))
    }

    /** 位置：操作区首行，与【复制客服链接】左齐、到按钮上沿 12；文字左右（到按钮宽度内）没有任何墨迹（无图标）。 */
    private fun assertPositionAndNoIcon(message: String) {
        val text = rule.textUnder(MeTags.TOAST, message)
        val button = host.node(MeTags.CS_COPY).box()
        val box = text.textBox()
        val glyph = text.glyphBox()
        val d = text.density()
        assertDp("与按钮左齐", 0f, box.left - button.left, d, 1f)
        assertDp("到按钮 12（操作区 spacedBy 12）", 12f, button.top - box.bottom, d, 1f)
        val px = host.pixels(text)
        val before = Rect(button.left, box.top, glyph.left - 2, box.bottom)
        val after = Rect(glyph.right + 2, box.top, button.right, box.bottom)
        assertNull("文字左侧无图标墨迹", px.ink(before, host.palette.surface))
        assertNull("文字右侧无图标墨迹", px.ink(after, host.palette.surface))
    }

    private companion object {
        const val FAILED_CASE = "cs_wechat_missing_copy_failed"
        const val OK_CASE = "cs_wechat_missing"
        const val INK_TOLERANCE = 24
        const val MIN_INK = 10
        const val LONG_AFTER_MS = 10_000L
    }
}
