package com.couli.core.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke

/**
 * UI-r3 叠卡插画的固定底色，取值在令牌 `color.deck.*`（v0.5.4 起）。
 * 与白色前景成对使用，不随系统模式反转。
 */
enum class DeckSurface(
    key: String,
) {
    LOOKUP("lookup"),
    ORDERS("orders"),
    GUIDE("guide"),
    ;

    val start: Color = deckColor("$key.start")
    val end: Color = deckColor("$key.end")
    val glow: Color = deckColor("$key.glow")
}

/** 叠卡令牌深浅色同值（[DeckSurfaceTokensTest] 守着），所以直接读令牌源的浅色表、不经主题。 */
private fun deckColor(name: String): Color = CouliColors.all.getValue("deck.$name")

private const val HALO_WIDTH = 0.68f

/** 渐变与纹理只在尺寸改变时重建，调用方负责裁圆角。 */
fun Modifier.deckSurface(art: DeckSurface): Modifier =
    drawWithCache {
        val fill = Brush.linearGradient(listOf(art.start, art.end))
        val top = Offset(size.width, 0f)
        val halo = Brush.radialGradient(listOf(art.glow, Color.Transparent), top, size.width * HALO_WIDTH)
        val origin = Offset(size.width, size.height)
        val ink = deckColor("line")
        val stroke = Stroke(CouliSizes.hairline.toPx())
        val step = CouliSpacing.space10.toPx()
        onDrawBehind {
            drawRect(fill)
            drawRect(halo)
            var radius = step / 2
            while (radius < size.maxDimension * 2) {
                drawCircle(ink, radius, origin, style = stroke)
                radius += step
            }
        }
    }
