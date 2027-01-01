package com.couli.core.designsystem

import android.annotation.SuppressLint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.debugInspectorInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.couli.generated.DesignTokens

/**
 * 组件尺寸。令牌里有的直接取令牌；令牌没有、只在 GUIDE 里给出的尺寸（图标 14 / 16、缩略图 96 等）用令牌间距组合出来，
 * 组合不出来的写成命名常量并注明出处。
 */
@Immutable
object CouliSizes {
    /** 最小命中区（interaction.target.android = 48）。 */
    val touchTarget: Dp = CouliInteraction.minTouchTarget

    /** 设计稿视觉高度 44（interaction.target.minimum）；Android 命中区仍扩到 [touchTarget]。 */
    val visualTarget: Dp = DesignTokens.interactionTarget.getValue("minimum").dp

    /**
     * 图标：24 = component.icon.default，20 = icon.medium，16 = icon.inline，14 = icon.small。
     * 注意本对象的 iconSmall 是 16（源 icon.inline），iconTiny 才是源 icon.small 14；名字沿用旧 API。
     */
    val iconLarge: Dp = componentDp("icon.default")
    val iconMedium: Dp = CouliComponentTokens.iconMedium
    val iconSmall: Dp = CouliComponentTokens.iconInline
    val iconTiny: Dp = CouliComponentTokens.iconSmall

    /** 列表卡左图（component.image.list）。 */
    val listThumbnail: Dp = CouliComponentTokens.imageList

    /** 宫格格高下限（component.grid-cell.min-height，GUIDE §7.2）。 */
    val gridCellMinHeight: Dp = CouliComponentTokens.gridCellMinHeight

    /** 标签（胶囊）高（component.tag.min-height）、来源标签高（component.platform-badge.min-height）（GUIDE §3 / §7.2.1）。 */
    val tagHeight: Dp = CouliComponentTokens.tagMinHeight
    val badgeHeight: Dp = CouliComponentTokens.platformBadgeMinHeight

    /** 空态占位块 96。 */
    val emptyIllustration: Dp = listThumbnail

    /** 半屏把手 36 × 4。 */
    val sheetHandleWidth: Dp = CouliSpacing.space8 + CouliSpacing.space1
    val sheetHandleHeight: Dp = CouliSpacing.space1

    /** 卡片阴影（shadow.card：首层 y 偏移），Compose 用 elevation 近似。 */
    val cardElevation: Dp = cardShadowLayer().y.dp

    /** 分隔线、描边（component.control.border-width）。 */
    val hairline: Dp = componentDp("control.border-width")

    /** 宫格最小单元宽（4 列宫格在 200% 字号下改 2 列的判断阈值，GUIDE 未给，取 72 与格高一致）。 */
    val gridCellMinWidth: Dp = gridCellMinHeight
}

/** 透明度与字体特性常量。 */
internal object CouliAlpha {
    /** 遮罩透明度：浅色 overlay.scrim（#RRGGBBAA）的 alpha。 */
    val SCRIM: Float = parseHexColor(DesignTokens.colors.getValue("overlay.scrim")).alpha

    /**
     * 卡片阴影颜色透明度：shadow.card 浅色首层 opacity。深色 shadow.card.dark（#000000 / 0.3）尚未接入 [couliCard]
     * （接入会改深色快照像素，待编排定范围），深色仍沿用浅色透明度 + 当前主题 text.primary。
     */
    val CARD_SHADOW: Float = cardShadowLayer().opacity.toFloat()

    /** 200% 字号：两列数字格、宫格一律纵排（adaptation-a11y-spec §2）。 */
    const val LARGE_FONT_SCALE = 2f

    /** 等宽数字。 */
    const val TABULAR_NUMS = "tnum"
}

/** 常用文字样式（在 6 级令牌上调字重 / 等宽数字）。 */
@Immutable
object CouliTextStyles {
    val captionMedium: TextStyle = CouliTypography.caption.copy(fontWeight = FontWeight.Medium)
    val captionSemibold: TextStyle = CouliTypography.caption.copy(fontWeight = FontWeight.SemiBold)
    val footnoteMedium: TextStyle = CouliTypography.footnote.copy(fontWeight = FontWeight.Medium)
    val footnoteSemibold: TextStyle = CouliTypography.footnote.copy(fontWeight = FontWeight.SemiBold)
    val bodySemibold: TextStyle = CouliTypography.body.copy(fontWeight = FontWeight.SemiBold)
    val bodyMedium: TextStyle = CouliTypography.body.copy(fontWeight = FontWeight.Medium)
    val titleSemibold: TextStyle = CouliTypography.title

    /**
     * 半屏大标题 20/700（授权半屏 ProductAuthSheet-v2、下单须知 ProductJumpTip-v2，G-D14）：6 级令牌没有 20 一档，在 title 级上取画板字号，
     * 行高按 title 的 1.3。
     */
    val sheetTitle: TextStyle =
        CouliTypography.title.copy(fontSize = SHEET_TITLE_SIZE.sp, lineHeight = SHEET_TITLE_LINE.sp, fontWeight = FontWeight.Bold)

    /** 等宽数字版本（金额一律等宽，GUIDE §2）。 */
    fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = CouliAlpha.TABULAR_NUMS)

    val captionAmount: TextStyle = CouliTypography.caption.tabular()
    val amountListAi: TextStyle = CouliTypography.body.copy(fontWeight = FontWeight.Bold).tabular()
    val amountList: TextStyle = CouliTypography.title.copy(fontWeight = FontWeight.Bold).tabular()
    val amountDisplay: TextStyle = CouliTypography.display.tabular()
    val amountTitle: TextStyle = CouliTypography.title.copy(fontWeight = FontWeight.SemiBold).tabular()
    val amountBody: TextStyle = bodySemibold.tabular()

    /** 28/700 等宽（订单详情返利主数字，APP-08v O22）。 */
    val amountHeading: TextStyle = CouliTypography.heading.copy(fontWeight = FontWeight.Bold).tabular()
}

/** shadow.card 浅色首层（[CouliSizes.cardElevation] 与 [CouliAlpha.CARD_SHADOW] 的来源）。 */
private fun cardShadowLayer(): DesignTokens.ShadowLayer = DesignTokens.shadows.getValue("card").first()

private const val SHEET_TITLE_SIZE = 20
private const val SHEET_TITLE_LINE = 26

/**
 * 白卡片：圆角 16、卡片阴影、白底。不裁切内容：卡内控件的焦点环（控件外 2 + 2）贴近卡片边缘时也完整可见
 * （adaptation-a11y-spec §8）；卡内图片等需要圆角的元素各自裁切。
 */
@SuppressLint("UnnecessaryComposedModifier") // 误报：composed 里读 @Composable 属性（按主题取色）
fun Modifier.couliCard(
    background: Color = Color.Unspecified,
    shape: Shape = RoundedCornerShape(CouliRadius.card),
): Modifier =
    composed(
        inspectorInfo =
            debugInspectorInfo {
                name = "couliCard"
                properties["background"] = background
                properties["shape"] = shape
            },
    ) {
        // 颜色在组合里按当前主题取（浅 / 深两套令牌）；[background] 不给时用 background.surface
        val shadow = CouliColors.textPrimary.copy(alpha = CouliAlpha.CARD_SHADOW)
        val fill = background.takeOrElse { CouliColors.backgroundSurface }
        Modifier
            .shadow(
                elevation = CouliSizes.cardElevation,
                shape = shape,
                clip = false,
                ambientColor = shadow,
                spotColor = shadow,
            ).background(fill, shape)
    }

/** 焦点令牌：focus.width（线宽）、focus.offset（与控件的间距），颜色 focus.ring（[CouliColors.focusRing]）。 */
@Immutable
object CouliFocus {
    val width: Dp = DesignTokens.focus.getValue("width").dp
    val offset: Dp = DesignTokens.focus.getValue("offset").dp
}

/**
 * 控件此刻要不要画焦点环：有焦点、且是键盘或辅助输入（非触摸，InputMode.Keyboard）时才画（adaptation-a11y-spec §8）。
 * 传入控件 clickable / selectable 用的同一个 [interactionSource]。
 */
@Composable
fun focusRingVisible(interactionSource: InteractionSource): Boolean {
    val focused by interactionSource.collectIsFocusedAsState()
    return focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard
}

/**
 * 焦点环：控件外 [CouliFocus.offset] 处画 [CouliFocus.width] 实线（focus.ring），圆角跟随控件（控件圆角 + 外距）。
 * 放在 clip 之前，环画在控件外侧不被自身裁切；[visible] 用 [focusRingVisible] 算。
 */
@SuppressLint("UnnecessaryComposedModifier") // 误报：composed 里读 @Composable 属性（按主题取色）
fun Modifier.couliFocusRing(
    visible: Boolean,
    cornerRadius: Dp,
): Modifier =
    if (!visible) {
        this
    } else {
        composed { focusRingDrawing(cornerRadius, CouliColors.focusRing) }
    }

private fun Modifier.focusRingDrawing(
    cornerRadius: Dp,
    ring: Color,
): Modifier =
    drawWithContent {
        drawContent()
        val stroke = CouliFocus.width.toPx()
        val inset = CouliFocus.offset.toPx() + stroke / 2
        val radius = minOf(cornerRadius.toPx(), size.minDimension / 2) + inset
        drawRoundRect(
            color = ring,
            topLeft = Offset(-inset, -inset),
            size = Size(size.width + inset * 2, size.height + inset * 2),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(width = stroke),
        )
    }

/**
 * 「左边一块 + 右边一块」：放得下时同一行、右块靠右；放不下时右块整块换到下一行并靠右
 * （等同 CSS `flex-wrap: wrap` + `margin-left: auto`，GUIDE §6 / §7.2.1）。
 * [wrappedCenterGap]：换行时两块中线至少相距多少（行距按需加大，不小于 [verticalGap]）。两块的命中区向外溢出（如 48 命中区只占 20 的
 * 紧凑按钮）时用它让上下两个命中区不重叠；默认 0 = 只按 [verticalGap]（旧行为）。
 */
@Composable
fun EndWrapRow(
    modifier: Modifier = Modifier,
    horizontalGap: Dp = CouliSpacing.space2,
    verticalGap: Dp = CouliSpacing.space1,
    wrappedCenterGap: Dp = 0.dp,
    start: @Composable () -> Unit,
    end: @Composable () -> Unit,
) {
    Layout(
        contents = listOf(start, end),
        modifier = modifier,
    ) { (startMeasurables, endMeasurables), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val hGap = horizontalGap.roundToPx()
        val vGap = verticalGap.roundToPx()
        val starts = startMeasurables.map { it.measure(loose) }
        val ends = endMeasurables.map { it.measure(loose) }
        val startSize = starts.boxSize()
        val endSize = ends.boxSize()
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else startSize.first + hGap + endSize.first
        val sameLine = startSize.first == 0 || startSize.first + hGap + endSize.first <= width
        val wrapGap = maxOf(vGap, wrappedCenterGap.roundToPx() - (startSize.second + endSize.second + 1) / 2)
        val contentHeight = if (sameLine) maxOf(startSize.second, endSize.second) else startSize.second + wrapGap + endSize.second
        val height = maxOf(contentHeight, constraints.minHeight)
        layout(width, height) {
            val endTop = if (sameLine) 0 else startSize.second + wrapGap
            val rowHeight = if (sameLine) height else null
            starts.forEach { it.place(0, rowHeight?.let { h -> (h - it.height) / 2 } ?: 0) }
            ends.forEach { it.place(width - it.width, rowHeight?.let { h -> (h - it.height) / 2 } ?: endTop) }
        }
    }
}

private fun List<Placeable>.boxSize(): Pair<Int, Int> = (maxOfOrNull { it.width } ?: 0) to (maxOfOrNull { it.height } ?: 0)

/** 标签（胶囊）的配色（GUIDE §3 / §7.1）。 */
enum class CouliTagTone {
    /** 白底描边（来源、优惠标签：有券、预售、规格以下单页为准）。 */
    OUTLINE,

    /** 中性灰底（规格待确认、预估中等）。 */
    NEUTRAL,

    /** 已选：品牌浅底 + 强调字。 */
    SELECTED,
    SUCCESS,
    WARNING,
    ERROR,
}

/** 标签（胶囊）：高 22，12/18 字，可带 14 图标；状态不只靠颜色（带图标与文字）。 */
@Composable
fun CouliTag(
    text: String,
    modifier: Modifier = Modifier,
    tone: CouliTagTone = CouliTagTone.OUTLINE,
    icon: ImageVector? = null,
    wholeNumber: Boolean = false,
) {
    val (background, content) =
        when (tone) {
            CouliTagTone.OUTLINE -> CouliColors.backgroundSurface to CouliColors.textPrimary
            CouliTagTone.NEUTRAL -> CouliColors.statusPendingBackground to CouliColors.statusPendingText
            CouliTagTone.SELECTED -> CouliColors.brandSubtle to CouliColors.brandEmphasis
            CouliTagTone.SUCCESS -> CouliColors.statusSuccessBackground to CouliColors.statusSuccessText
            CouliTagTone.WARNING -> CouliColors.statusWarningBackground to CouliColors.statusWarningText
            CouliTagTone.ERROR -> CouliColors.statusErrorBackground to CouliColors.statusErrorText
        }
    val shape = RoundedCornerShape(CouliRadius.pill)
    Row(
        modifier =
            modifier
                .heightIn(min = CouliSizes.tagHeight)
                .clip(shape)
                .background(background)
                .then(
                    if (tone == CouliTagTone.OUTLINE) Modifier.border(CouliSizes.hairline, CouliColors.borderSubtle, shape) else Modifier,
                ).padding(horizontal = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = content, modifier = Modifier.size(CouliSizes.iconTiny))
        }
        if (wholeNumber) {
            WholeNumberText(text = text, style = CouliTypography.caption, color = content)
        } else {
            Text(text = text, style = CouliTypography.caption, color = content)
        }
    }
}
