package com.couli.core.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

private const val LOOKUP_BASE = 0xFF073D39
private const val LOOKUP_END = 0xFF086054
private const val LOOKUP_GLOW = 0xFF3CAD94
private const val ORDERS_BASE = 0xFF14344E
private const val ORDERS_END = 0xFF11314B
private const val ORDERS_GLOW = 0xFF39789E
private const val GUIDE_BASE = 0xFF55220D
private const val GUIDE_END = 0xFF94220E
private const val GUIDE_GLOW = 0xFFDB531C

/** UI-r3 叠卡插画的固定底色。与白色前景成对使用，不随系统模式反转。 */
enum class DeckSurface(
    val start: Color,
    val end: Color,
    val glow: Color,
) {
    LOOKUP(Color(LOOKUP_BASE), Color(LOOKUP_END), Color(LOOKUP_GLOW)),
    ORDERS(Color(ORDERS_BASE), Color(ORDERS_END), Color(ORDERS_GLOW)),
    GUIDE(Color(GUIDE_BASE), Color(GUIDE_END), Color(GUIDE_GLOW)),
}

private const val HALO_WIDTH = 0.68f
private const val ORBIT_OPACITY = 0.10f

/** 渐变与纹理只在尺寸改变时重建，调用方负责裁圆角。 */
fun Modifier.deckSurface(art: DeckSurface): Modifier =
    drawWithCache {
        val fill = Brush.linearGradient(listOf(art.start, art.end))
        val top = Offset(size.width, 0f)
        val halo = Brush.radialGradient(listOf(art.glow, Color.Transparent), top, size.width * HALO_WIDTH)
        val origin = Offset(size.width, size.height)
        val ink = Color.White.copy(alpha = ORBIT_OPACITY)
        val stroke = Stroke(1.dp.toPx())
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
