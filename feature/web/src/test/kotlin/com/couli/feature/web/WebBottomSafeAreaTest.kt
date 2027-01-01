package com.couli.feature.web

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Test

/** app.getEnv 的 safe_area.bottom（[uncoveredBottom]）：只报容器自己没让开的那一段，按 dp（像素 135、密度 2.8125 即 48dp）。 */
class WebBottomSafeAreaTest {
    private val density = Density(2.8125f)
    private val noIme = WindowInsets(0, 0, 0, 0)
    private val ime = WindowInsets(0, 0, 0, 903)
    private val closed = WindowInsets(0, 80, 0, 135)
    private val open = WindowInsets(0, 80, 0, 903)

    @Test
    fun nothingIsLeftWhenTheContainerPadsTheBottomItself() {
        assertEquals(0, bottom(hide = false, closed, noIme))
        assertEquals(0, bottom(hide = false, open, ime))
    }

    @Test
    fun aPageThatOwnsTheBottomGetsTheNavigationBarHeight() = assertEquals(48, bottom(hide = true, closed, noIme))

    @Test
    fun theKeyboardIsAlreadyAvoidedSoNothingMoreIsLeft() = assertEquals(0, bottom(hide = true, open, ime))

    private fun bottom(
        hide: Boolean,
        safeDrawing: WindowInsets,
        ime: WindowInsets,
    ) = uncoveredBottom(safeDrawing, trustedWebInsets(hide, safeDrawing, ime), density)
}
