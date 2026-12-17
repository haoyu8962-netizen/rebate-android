package com.couli.core.designsystem

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 底栏外形守卫（rebate-android#12；规划仓库 design/ui-rules/android.md §2）：[TabBar] 除品牌配色、文字样式外，必须和不加修饰的 M3 NavigationBar
 * 逐像素相同。设计稿的底栏只表示入口、名称、图标与选中项，不表示外形。参照组用当前 M3 版本现场渲染，不存基准图。
 * 能查出：胶囊、描边、左右留边、改变了高度或图标尺寸、手绘选中底色。查不出：调用处（TabShell）外加的修饰；单独的投影（软件画布不画 elevation）；
 * 系统导航区边距（测试环境为 0，由 app 的 FuNavBarTabShellTest 管）。[FuNavBarTabBarTest] 管结构、语义与取色。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w384dp-h832dp-xxhdpi")
class TabBarPlatformShapeTest {
    @get:Rule val rule = createComposeRule()

    private val items =
        listOf(
            TabItem(CouliIcons.home, "首页"),
            TabItem(CouliIcons.chat, "AI 助手"),
            TabItem(CouliIcons.orders, "订单"),
            TabItem(CouliIcons.user, "我的"),
        )

    @Test fun defaultFontLightMatchesMaterial() = assertMatchesMaterial(fontScale = 1f, dark = false)

    @Test fun defaultFontDarkMatchesMaterial() = assertMatchesMaterial(fontScale = 1f, dark = true)

    @Test fun mediumFontMatchesMaterial() = assertMatchesMaterial(fontScale = 1.3f, dark = false)

    @Test fun largestFontMatchesMaterial() = assertMatchesMaterial(fontScale = 2f, dark = false)

    @Test fun lastTabSelectedMatchesMaterial() = assertMatchesMaterial(fontScale = 1f, dark = false, selected = items.lastIndex)

    private fun assertMatchesMaterial(
        fontScale: Float,
        dark: Boolean,
        selected: Int = 0,
    ) {
        var reference by mutableStateOf(true)
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth())
                        if (reference) PlainMaterialBar(selected) else TabBar(items = items, selectedIndex = selected, onSelect = {})
                    }
                }
            }
        }
        val expected = pixels()
        val indicator = (if (dark) CouliThemeTokens.dark else CouliThemeTokens.light).getValue("brand.subtle").toArgb()
        assertTrue("先正：参照组已画出系统指示条", expected.count { it == indicator } >= MIN_INDICATOR_PX)
        rule.runOnIdle { reference = false }
        val actual = pixels()
        assertEquals("画布大小", expected.size, actual.size)
        val different = expected.indices.count { expected[it] != actual[it] }
        assertEquals(
            "底栏外形与系统 NavigationBar 不同（字号 $fontScale，深色 $dark，选中「${items[selected].label}」），见 android.md §2；不同像素数",
            0,
            different,
        )
    }

    /** 参照组：系统组件 + 品牌配色 + 文字样式，不加任何修饰。 */
    @Composable
    private fun PlainMaterialBar(selectedIndex: Int) {
        val scheme = MaterialTheme.colorScheme
        val colors =
            NavigationBarItemDefaults.colors(
                selectedIconColor = scheme.primary,
                selectedTextColor = scheme.onPrimaryContainer,
                indicatorColor = scheme.secondaryContainer,
                unselectedIconColor = scheme.onSurfaceVariant,
                unselectedTextColor = scheme.onSurfaceVariant,
            )
        NavigationBar(containerColor = scheme.surface) {
            items.forEachIndexed { index, item ->
                NavigationBarItem(
                    selected = index == selectedIndex,
                    onClick = {},
                    icon = { Icon(item.icon, contentDescription = null) },
                    label = { Text(item.label, style = CouliTypography.caption) },
                    colors = colors,
                )
            }
        }
    }

    /** Robolectric 里 captureToImage 给空白图，用 View.draw 取像素（与 [FuNavBarTabBarTest] 同一做法）。 */
    private fun pixels(): IntArray {
        rule.waitForIdle()
        val view = (rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        return IntArray(view.width * view.height).also { bitmap.getPixels(it, 0, view.width, 0, 0, view.width, view.height) }
    }

    private companion object {
        const val MIN_INDICATOR_PX = 300
    }
}
