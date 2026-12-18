package com.couli.feature.web

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 可信容器的安全区留白（[trustedWebInsets]）：键盘弹出时系统不整体上推窗口（MainActivity 是 adjustResize + edge-to-edge），由容器按 inset 让位。
 * 默认四边 safeDrawing（已含键盘）；页面声明 hide_bottom_safe_area 时只放掉底部导航条那一段，键盘仍要让开。
 * 数值照三星 A54 的像素：状态栏 80、导航条 135、键盘 903（键盘 inset 从屏幕底边算，含导航条那一段）。
 */
class TrustedWebInsetsTest {
    private val density = Density(1f)
    private val noIme = WindowInsets(0, 0, 0, 0)
    private val ime = WindowInsets(left = 0, top = 0, right = 0, bottom = IME)
    private val closed = WindowInsets(left = CUTOUT, top = STATUS, right = CUTOUT, bottom = NAV)
    private val open = WindowInsets(left = CUTOUT, top = STATUS, right = CUTOUT, bottom = IME)

    @Test
    fun defaultPadsAllFourSidesIncludingTheKeyboard() {
        assertEquals(listOf(CUTOUT, STATUS, CUTOUT, NAV), sides(trustedWebInsets(false, closed, noIme)))
        assertEquals(listOf(CUTOUT, STATUS, CUTOUT, IME), sides(trustedWebInsets(false, open, ime)))
    }

    @Test
    fun hideBottomSafeAreaDropsOnlyTheNavigationBarStrip() {
        assertEquals("键盘收起：底部不留白，页面自己画到导航条区域", listOf(CUTOUT, STATUS, CUTOUT, 0), sides(trustedWebInsets(true, closed, noIme)))
    }

    @Test
    fun hideBottomSafeAreaStillAvoidsTheKeyboard() {
        assertEquals("键盘弹起：底部仍让出整块键盘", listOf(CUTOUT, STATUS, CUTOUT, IME), sides(trustedWebInsets(true, open, ime)))
    }

    @Test
    fun trustedContainerPadsWithTheseInsets() {
        // 接线：可信容器的根用这份留白（函数算对了但容器没用上，等于没改）
        val source = File("src/main/kotlin/com/couli/feature/web/WebScreens.kt").readText(Charsets.UTF_8)
        assertTrue(
            "TrustedWebScreen 须用 trustedWebInsets 的结果做 windowInsetsPadding",
            "val insets = trustedWebInsets(navBar.hideBottomSafeArea, WindowInsets.safeDrawing, WindowInsets.ime)" in source &&
                ".windowInsetsPadding(insets)" in source,
        )
    }

    private fun sides(insets: WindowInsets): List<Int> =
        listOf(
            insets.getLeft(density, LayoutDirection.Ltr),
            insets.getTop(density),
            insets.getRight(density, LayoutDirection.Ltr),
            insets.getBottom(density),
        )

    private companion object {
        const val STATUS = 80
        const val NAV = 135
        const val IME = 903
        const val CUTOUT = 24
    }
}
