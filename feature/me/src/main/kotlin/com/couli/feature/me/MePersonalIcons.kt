package com.couli.feature.me

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSizes

/** 个人中心独有的票据、银行卡、流水线稿；其余入口复用公共图标。 */
internal object MePersonalIcons {
    val receipt by lazy { icon("Receipt", "M5 3h14v18l-3.5-2.4-3.5 2.3-3.5-2.3L5 21zM9 8h6m-6 4h4") }
    val bank by lazy { icon("Bank", "M5 5H19a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H5a3 3 0 0 1-3-3V8a3 3 0 0 1 3-3ZM2 10h20m-6 5h2") }
    val ledger by lazy { icon("Ledger", "M7 3H17a3 3 0 0 1 3 3v12a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3ZM8 8h8m-8 4h8m-8 4h4") }

    private const val VIEWPORT = 24f
    private const val STROKE = 1.7f

    private fun icon(
        name: String,
        path: String,
    ): ImageVector =
        ImageVector
            .Builder(name, CouliSizes.iconLarge, CouliSizes.iconLarge, VIEWPORT, VIEWPORT)
            .addPath(
                pathData = PathParser().parsePathString(path).toNodes(),
                fill = null,
                stroke = SolidColor(CouliColors.all.getValue("text.primary")),
                strokeLineWidth = STROKE,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ).build()
}
