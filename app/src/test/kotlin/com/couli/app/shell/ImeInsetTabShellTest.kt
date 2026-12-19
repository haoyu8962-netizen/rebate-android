package com.couli.app.shell

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 键盘弹出时 Tab 页里的输入区贴着键盘（AI 助手页的输入框在底栏上方，用 imePadding 让键盘）。
 * 内容区在底栏之上，底栏（连同它铺到的导航条区域）已经占掉的高度要从键盘 inset 里扣掉；不扣的话输入区会比键盘上沿高出一整条底栏
 * （三星 A54：约 225 像素）。合成 inset 的注入照 FuNavBarTabShellTest 的写法（WindowInsetsCompat → rootView.dispatchApplyWindowInsets）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImeInsetTabShellTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun imePaddedTabContentSitsOnTheKeyboard() {
        setShell()
        val d = density()
        val root = rootBottom()
        // 键盘收起：输入区贴着底栏上沿（底栏有高度）
        insets(navDp = NAV_DP, imeDp = 0)
        val barTop = bottomOf(COMPOSER)
        assertTrue("先正：键盘收起时输入区在底栏上方（底栏上沿 $barTop，根底边 $root）", barTop < root - NAV_DP * d)

        insets(navDp = NAV_DP, imeDp = IME_DP)
        val composer = bottomOf(COMPOSER)
        val keyboardTop = root - IME_DP * d
        assertTrue("先正：键盘 inset 到达 Tab 页（输入区上移，收起 $barTop → 弹起 $composer）", composer < barTop - d)
        assertTrue(
            "键盘弹起后输入区下沿应贴着键盘上沿（$keyboardTop），实际 $composer，相差 ${(keyboardTop - composer) / d}dp",
            abs(composer - keyboardTop) <= 1f,
        )
    }

    @Test
    fun keyboardShorterThanTheTabBarDoesNotLiftTheContent() {
        setShell()
        val d = density()
        insets(navDp = NAV_DP, imeDp = 0)
        val barTop = bottomOf(COMPOSER)
        // 比底栏还矮的键盘（悬浮 / 迷你键盘）盖不到内容区，输入区不动
        val shortImeDp = ((rootBottom() - barTop) / d).toInt() - 1
        assertTrue("先正：底栏比导航条高（$shortImeDp dp）", shortImeDp > NAV_DP)
        insets(navDp = NAV_DP, imeDp = shortImeDp)
        assertEquals("键盘没高过底栏时输入区留在底栏上沿", barTop, bottomOf(COMPOSER), 1f)
    }

    @Test
    fun statusBarInsetStillReachesTabContent() {
        setShell()
        val d = density()
        val before = topOf(HEADER)
        insets(navDp = NAV_DP, imeDp = 0, statusDp = STATUS_DP)
        assertEquals("顶部状态栏 inset 照旧传到 Tab 页（statusBarsPadding 生效）", before + STATUS_DP * d, topOf(HEADER), 1f)
    }

    @Test
    fun withoutTheTabBarTheKeyboardInsetPassesThrough() {
        // 不显示底栏时（首页的查返利页）内容区铺到窗口底边，没有底栏要扣：键盘 inset 原样交给页面
        setShell(showTabs = false)
        val d = density()
        val root = rootBottom()
        insets(navDp = NAV_DP, imeDp = 0)
        assertEquals("先正：不显示底栏、键盘收起时输入区贴着窗口底边", root, bottomOf(COMPOSER), 1f)
        insets(navDp = NAV_DP, imeDp = IME_DP)
        assertEquals("不显示底栏时输入区下沿贴着键盘上沿", root - IME_DP * d, bottomOf(COMPOSER), 1f)
    }

    // ---------- 工具 ----------

    private fun setShell(showTabs: Boolean = true) {
        rule.setContent {
            CouliTheme(darkTheme = false) {
                TabShell(
                    selected = ShellTab.AGENT,
                    onSelect = {},
                    showTabs = showTabs,
                    tabRoot = {
                        // 与 AgentScreen 同构：顶部让状态栏、底部输入区让键盘
                        Box(modifier = Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                            Box(modifier = Modifier.block(HEADER).align(Alignment.TopCenter))
                            Box(modifier = Modifier.block(COMPOSER).align(Alignment.BottomCenter))
                        }
                    },
                )
            }
        }
        rule.waitForIdle()
    }

    private fun density(): Float =
        rule
            .onRoot()
            .fetchSemanticsNode()
            .layoutInfo
            .density
            .density

    private fun rootBottom(): Float {
        val root = rule.onRoot().fetchSemanticsNode()
        return root.boundsInRoot.bottom
    }

    private fun bottomOf(tag: String): Float = node(tag).boundsInRoot.bottom

    private fun topOf(tag: String): Float = node(tag).boundsInRoot.top

    private fun node(tag: String): SemanticsNode = rule.onNodeWithTag(tag).fetchSemanticsNode()

    /** 40dp 高的通栏占位块（顶部一块代表标题、底部一块代表输入区）。 */
    private fun Modifier.block(tag: String): Modifier = fillMaxWidth().height(BLOCK_DP.dp).testTag(tag)

    private fun insets(
        navDp: Int,
        imeDp: Int,
        statusDp: Int = 0,
    ) {
        val node = rule.onRoot().fetchSemanticsNode()
        val view = (node.root as ViewRootForTest).view
        val d = node.layoutInfo.density.density

        fun px(dp: Int) = (dp * d).toInt()
        val insets =
            WindowInsetsCompat
                .Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(statusDp), 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, px(navDp)))
                .setVisible(WindowInsetsCompat.Type.navigationBars(), true)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px(imeDp)))
                .setVisible(WindowInsetsCompat.Type.ime(), imeDp > 0)
                .build()
        rule.runOnUiThread { view.rootView.dispatchApplyWindowInsets(checkNotNull(insets.toWindowInsets())) }
        rule.waitForIdle()
    }

    private companion object {
        const val NAV_DP = 48
        const val IME_DP = 320
        const val STATUS_DP = 24
        const val BLOCK_DP = 40
        const val HEADER = "ime_inset_header"
        const val COMPOSER = "ime_inset_composer"
    }
}
