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
    private const val LINE_WIDTH = 1.7f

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

    /** 订单、提现记录：与「我的」宫格同名入口同一枚（那边是 feature/me 私有的，feature 之间不能互相依赖）。 */
    val receipt: ImageVector by lazy { line("Receipt", "M5 3h14v18l-3.5-2.4-3.5 2.3-3.5-2.3L5 21zM9 8h6m-6 4h4") }
    val bank: ImageVector by lazy { line("Bank", "M5 5H19a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3H5a3 3 0 0 1-3-3V8a3 3 0 0 1 3-3ZM2 10h20m-6 5h2") }

    /** 绑定手机号卡。 */
    val phone: ImageVector by lazy {
        line("Phone", "M8 2.5h8a2 2 0 0 1 2 2v15a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2v-15a2 2 0 0 1 2-2ZM10.5 18.5h3")
    }

    private fun line(
        name: String,
        path: String,
    ): ImageVector =
        ImageVector
            .Builder(
                name = name,
                defaultWidth = CouliSizes.iconLarge,
                defaultHeight = CouliSizes.iconLarge,
                viewportWidth = VIEWPORT,
                viewportHeight = VIEWPORT,
            ).addPath(
                pathData = PathParser().parsePathString(path).toNodes(),
                // 实际颜色由 Icon 的 tint 决定
                stroke = SolidColor(CouliColors.all.getValue("text.primary")),
                strokeLineWidth = LINE_WIDTH,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ).build()
}
