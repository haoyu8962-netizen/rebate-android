package com.couli.core.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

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
private const val HEADER_WARMTH = 0.62f
private const val HEADER_DEPTH = 320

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

/** 个人区和分享工作台复用的暖色页头。由主题的浅强调色和画布色插值。 */
@Composable
fun Modifier.memberCanvas(): Modifier {
    val canvas = CouliColors.backgroundCanvas
    val tint = lerp(canvas, CouliColors.statusWarningBackground, HEADER_WARMTH)
    return drawWithCache {
        val brush = Brush.verticalGradient(listOf(tint, canvas), endY = HEADER_DEPTH.dp.toPx())
        onDrawBehind { drawRect(brush) }
    }
}

internal const val HERO_LINE_OPACITY = 0.24f
private const val RING_COUNT = 3
private const val RING_ALPHA = 0.085f
private const val RING_CENTER = 0.66f
private const val RING_INSET = 0.22f
private const val RING_STEP = 0.075f

@Composable
internal fun Modifier.walletRings(): Modifier {
    val line = CouliColors.rebateSolidText.copy(alpha = RING_ALPHA)
    return drawWithCache {
        val center = Offset(size.width, size.height * RING_CENTER)
        val pen = Stroke(CouliSizes.hairline.toPx())
        val edge = CouliRadius.card.toPx()
        val card = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(edge))) }
        onDrawBehind {
            clipPath(card) {
                repeat(RING_COUNT) { index ->
                    drawCircle(line, size.width * (RING_INSET + index * RING_STEP), center, style = pen)
                }
            }
        }
    }
}

private const val SHARE_TINT = 0.18f

/** 使用当前主题的浅色面与强调色，深色模式不直接使用浅色插画底色。 */
@Composable
fun Modifier.shareBanner(): Modifier {
    val start = CouliColors.statusWarningBackground
    val end = lerp(start, CouliColors.brandPrimary, SHARE_TINT)
    return drawWithCache {
        val fill = Brush.linearGradient(listOf(start, end))
        val edge = CouliRadius.card.toPx()
        onDrawBehind { drawRoundRect(fill, cornerRadius = CornerRadius(edge)) }
    }
}
