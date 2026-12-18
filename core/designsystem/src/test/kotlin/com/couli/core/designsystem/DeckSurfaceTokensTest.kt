package com.couli.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.couli.generated.DesignTokens
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 首页叠卡底色改读令牌 `color.deck.*`（令牌 v0.5.4）的验收：画面取值与改之前写死的一致，
 * 并守住「直接读浅色表」成立的前提（这组令牌深浅色同值）。
 */
class DeckSurfaceTokensTest {
    @Test
    fun everyDeckSurfaceKeepsTheColorsItHadAsLiterals() {
        // 第 4 批定稿的取值：改读令牌之前，这九个值写死在 DeckSurface.kt 里。
        val before =
            mapOf(
                DeckSurface.LOOKUP to listOf(0xFF073D39, 0xFF086054, 0xFF3CAD94),
                DeckSurface.ORDERS to listOf(0xFF14344E, 0xFF11314B, 0xFF39789E),
                DeckSurface.GUIDE to listOf(0xFF55220D, 0xFF94220E, 0xFFDB531C),
            )
        assertEquals("三张叠卡一张不多、一张不少", before.keys, DeckSurface.entries.toSet())
        before.forEach { (surface, colors) ->
            assertEquals(surface.name, colors.map { Color(it) }, listOf(surface.start, surface.end, surface.glow))
        }
    }

    @Test
    fun arcTextureIsStillWhiteAtTenPercentWithAOneDpStroke() {
        // 改之前是 Color.White.copy(alpha = 0.10f) 与 1.dp；令牌写成 #FFFFFF1A，线宽读 control.border-width。
        assertEquals(Color.White.copy(alpha = 0.10f), CouliColors.all.getValue("deck.line"))
        assertEquals(1.dp, CouliSizes.hairline)
    }

    @Test
    fun deckTokensHaveTheSameValueInLightAndDark() {
        val keys = DesignTokens.colors.keys.filter { it.startsWith("deck.") }
        assertEquals("三张卡各 start / end / glow，另加 line", 10, keys.size)
        keys.forEach { key ->
            assertEquals("$key 深浅色须同值，否则不能直接读浅色表", DesignTokens.colors.getValue(key), DesignTokens.colorsDark.getValue(key))
        }
    }
}
