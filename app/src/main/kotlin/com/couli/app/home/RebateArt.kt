package com.couli.app.home

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliColors

private const val BAG_WIDTH = 96f
private const val BAG_HEIGHT = 88f
private const val MILK_SIZE = 56f
private const val BAG_TILT = -9f
private const val RECEIPT_TILT = 13f
private const val BAG_X = 40f
private const val BAG_Y = 43f
private const val RECEIPT_X = 69f
private const val RECEIPT_Y = 57f
private const val HANDLE = 5f
private const val SMILE = 4f
private const val INK = 3f
private const val LABEL = 2f
private const val CARTON_GAP = 20f

/** 指南插图的配色，全部取令牌，随深浅色重建。 */
private data class ArtColors(
    val brand: Color,
    val paper: Color,
    val accent: Color,
    val tint: Color,
)

@Composable
private fun artColors() =
    ArtColors(CouliColors.brandPrimary, CouliColors.backgroundSurface, CouliColors.statusSuccessText, CouliColors.statusSuccessBackground)

/** 购物袋和核对过的小票，与 H5 新手指南同一张自绘图。纯装饰，不给读屏描述。 */
@Composable
internal fun GuideBagArt(modifier: Modifier = Modifier) {
    val colors = artColors()
    Image(rememberVectorPainter(remember(colors) { bagArt(colors) }), null, modifier)
}

/** 搜索示例里的两盒牛奶，不带任何品牌。 */
@Composable
internal fun MilkArt(modifier: Modifier = Modifier) {
    val colors = artColors()
    Image(rememberVectorPainter(remember(colors) { milkArt(colors) }), null, modifier)
}

private fun bagArt(c: ArtColors): ImageVector {
    val art = ImageVector.Builder("GuideBag", BAG_WIDTH.dp, BAG_HEIGHT.dp, BAG_WIDTH, BAG_HEIGHT)
    art.group(rotate = BAG_TILT, pivotX = BAG_X, pivotY = BAG_Y) {
        line(c.brand, "M22 29V23a16 16 0 0 1 32 0v6", HANDLE)
        fill(c.brand, "M13 25h50l6 47H7Z")
        line(c.paper, "M23 35a15 15 0 0 0 30 0", SMILE)
    }
    art.group(rotate = RECEIPT_TILT, pivotX = RECEIPT_X, pivotY = RECEIPT_Y) {
        fill(c.paper, "M47 24h37v52l-6-4-6 4-6-4-6 4-6-4-7 4Z")
        line(c.brand, "M55 35h22M55 43h14", INK)
        fill(c.accent, "M62 63a14 14 0 1 0 28 0a14 14 0 1 0 -28 0Z")
        line(c.tint, "m69 63 5 5 9-10", INK)
    }
    return art.build()
}

private fun milkArt(c: ArtColors): ImageVector {
    val art = ImageVector.Builder("MilkCartons", MILK_SIZE.dp, MILK_SIZE.dp, MILK_SIZE, MILK_SIZE)
    art.fill(c.tint, "M0 0H56V56H0Z")
    listOf(0f, CARTON_GAP).forEach { shift ->
        art.group(translationX = shift) {
            fill(c.accent, "M10 18 14 10H24L28 18Z")
            fill(c.paper, "M10 18H28V46H10Z")
            fill(c.accent, "M10 34c5-4 10 3 18-1v13H10Z")
            line(c.accent, "M14 24h10", LABEL)
        }
    }
    return art.build()
}

private fun ImageVector.Builder.fill(
    color: Color,
    data: String,
) = addPath(PathParser().parsePathString(data).toNodes(), fill = SolidColor(color))

private fun ImageVector.Builder.line(
    color: Color,
    data: String,
    width: Float,
) = addPath(
    PathParser().parsePathString(data).toNodes(),
    stroke = SolidColor(color),
    strokeLineWidth = width,
    strokeLineCap = StrokeCap.Round,
    strokeLineJoin = StrokeJoin.Round,
)
