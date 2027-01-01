package com.couli.app.me

import android.app.Application
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.me.MeTags
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 系统导航条、键盘占掉底部时，操作按钮还看得见、点得到。Robolectric 宿主默认没有系统栏，这里在宿主根视图上注入合成 inset
 * （WindowInsetsCompat → rootView.dispatchApplyWindowInsets），先证明注入到了页面再量。
 * - 修改昵称：【保存】在内容里，导航条不盖住，键盘弹起时整个按钮仍在键盘上面；
 * - 白底固定操作栏（MeSubPage 的 bottomSurface，以申诉页为例）：栏底色铺到导航条下面，不露出画布色（F-AND-72 ②）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Fu0728NicknameInsetTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { SettingsVisualTestHost(rule) }

    @After fun tearDown() = host.close()

    @Test fun saveStaysFullyVisibleAboveTheKeyboard() {
        host.launch()
        host.openNickname()
        host.type(SettingsVisualFixtures.savedName)
        inset(WindowInsetsCompat.Type.ime(), IME_DP)
        host.idle()
        val save = host.node(MeTags.NICKNAME_SAVE)
        val d = save.density()
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val page = rule.scrollUnder(MeTags.NICKNAME_PAGE).box()
        assertEquals("先正：键盘 inset 到达页面（内容区止于键盘上沿）", (root.bottom - IME_DP * d) / d, page.bottom / d, 1f)
        val box = save.box()
        assertTrue("【保存】整个在键盘上面：$box / $page", box.height / d >= 47.5f && box.bottom <= page.bottom)
        host.tap(MeTags.NICKNAME_SAVE)
        assertEquals("点得到、只保存一次", 1, host.nickname.saves.size)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun saveCanBeScrolledIntoViewWithLargeTextAndKeyboard() {
        host.launch(fontScale = 2f)
        host.openNickname()
        host.type(SettingsVisualFixtures.savedName)
        inset(WindowInsetsCompat.Type.ime(), SMALL_IME_DP)
        host.idle()
        host.tap(MeTags.NICKNAME_SAVE)
        assertEquals("滚到【保存】后点得到", 1, host.nickname.saves.size)
    }

    @Test fun whiteBottomBarRunsUnderTheNavigationBar() {
        val appeal = RiskVisualTestHost(rule)
        try {
            appeal.launchAppeal()
            val d = appeal.node(MeTags.APPEAL_SUBMIT).density()
            val before = appeal.node(MeTags.APPEAL_SUBMIT).box().bottom
            inset(WindowInsetsCompat.Type.navigationBars(), NAV_DP)
            appeal.idle()
            val submit = appeal.node(MeTags.APPEAL_SUBMIT).box()
            assertTrue(
                "先正：合成导航条 inset 到达页面（按钮上移 ≥ ${NAV_DP * 0.8f}dp，实际 ${(before - submit.bottom) / d}dp）",
                (before - submit.bottom) / d >= NAV_DP * 0.8f,
            )
            val px = rule.pixels()
            val surface = appeal.palette.surface.toArgb()
            val canvas = appeal.palette.canvas.toArgb()
            val bottom = px.height - 1
            val navTop = (px.height - NAV_DP * d).toInt()
            // 导航条区域（窗口最底 48dp）与按钮下方的栏内留白：左右边距处与正中都取样
            val xs = listOf(4 * d, px.width / 2f, px.width - 4 * d).map { it.toInt() }
            val ys = listOf(navTop + 2, (navTop + bottom) / 2, bottom - 2, (submit.bottom + 4 * d).toInt())
            val wrong =
                xs.flatMap { x -> ys.map { y -> Triple(x, y, px.getPixel(x, y)) } }.filterNot { (_, _, c) -> near(c, surface) }
            assertTrue(
                "白底栏铺到导航条下（导航条区域应为 surface，不得露出画布色）：${wrong.map { (x, y, c) -> "($x,$y)=#${Integer.toHexString(c)}" }}",
                wrong.isEmpty(),
            )
            assertTrue("先正：surface 与画布色可区分", !near(surface, canvas))
        } finally {
            appeal.close()
        }
    }

    /** 注入底部 inset（照 ProductVisualTestHost.navigationInset 的写法）。 */
    private fun inset(
        type: Int,
        bottomDp: Int,
    ) {
        val node = rule.onRoot().fetchSemanticsNode()
        val view = (node.root as ViewRootForTest).view
        val pixels = (bottomDp * node.layoutInfo.density.density).toInt()
        val insets =
            WindowInsetsCompat
                .Builder()
                .setInsets(type, Insets.of(0, 0, 0, pixels))
                .setVisible(type, true)
                .build()
        rule.runOnUiThread { view.rootView.dispatchApplyWindowInsets(checkNotNull(insets.toWindowInsets())) }
        rule.waitForIdle()
    }

    private fun near(
        a: Int,
        b: Int,
    ): Boolean = listOf(16, 8, 0).all { abs((a ushr it and 255) - (b ushr it and 255)) <= TOLERANCE }

    private companion object {
        const val NAV_DP = 48
        const val IME_DP = 300
        const val SMALL_IME_DP = 220
        const val TOLERANCE = 3
    }
}
