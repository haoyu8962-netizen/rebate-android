package com.couli.feature.agent

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSizes

internal object AgentIcons {
    private const val VIEWPORT = 24f

    /** 发送箭头，来源为 Material Symbols arrow_upward。 */
    val send: ImageVector by lazy {
        ImageVector
            .Builder(
                name = "Send",
                defaultWidth = CouliSizes.iconLarge,
                defaultHeight = CouliSizes.iconLarge,
                viewportWidth = VIEWPORT,
                viewportHeight = VIEWPORT,
            ).addPath(
                pathData = PathParser().parsePathString("M4,12l1.41,1.41L11,7.83V20h2V7.83l5.58,5.59L20,12l-8,-8L4,12z").toNodes(),
                // 实际颜色由 Icon 跟随按钮的主题和启用状态。
                fill = SolidColor(CouliColors.all.getValue("button.primary.default.text")),
            ).build()
    }
}
