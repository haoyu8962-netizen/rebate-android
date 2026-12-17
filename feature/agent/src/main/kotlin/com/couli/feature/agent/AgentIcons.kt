package com.couli.feature.agent

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSizes

internal object AgentIcons {
    private const val VIEWPORT = 24f
    private const val STROKE = 2f

    val send: ImageVector by lazy {
        ImageVector
            .Builder(
                name = "Send",
                defaultWidth = CouliSizes.iconLarge,
                defaultHeight = CouliSizes.iconLarge,
                viewportWidth = VIEWPORT,
                viewportHeight = VIEWPORT,
            ).addPath(
                pathData = PathParser().parsePathString("M12 20V4m-7 7 7-7 7 7").toNodes(),
                fill = null,
                // 实际颜色由 Icon 跟随按钮的主题和启用状态。
                stroke = SolidColor(CouliColors.all.getValue("button.primary.default.text")),
                strokeLineWidth = STROKE,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ).build()
    }
}
