package com.couli.feature.product

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonPair
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.ImageLoadState
import com.couli.core.designsystem.ImagePlaceholder
import com.couli.core.designsystem.ImageViewer
import com.couli.core.designsystem.ImageViewerTags
import com.couli.core.designsystem.ImageViewerTexts
import com.couli.core.designsystem.ImageZoomTexts
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.ViewerImage

// 分享素材网格与大图预览（APP-13s F4 / F5）。只由组件库的件拼成（ImagePlaceholder、Skeleton、CouliButton、令牌）。
// 全屏看图的外壳在 core:designsystem 的 ImageViewer（网页的看图共用）。
// TODO(APP-13s-FU-DS-SHARE): 网格与选择圈迁入 core:designsystem 并进组件目录 — blocked on 组件库源码由资金守卫 Fu0730FundsGuardTest 与
// search-visual-a 守卫冻结（新增文件须按 approvals #24 重钉），本切片不碰资金守卫。

/** 分享素材一格（商品图 / 海报）的加载状态。 */
enum class ShareTileState {
    LOADING,
    READY,
    FAILED,
}

/**
 * 分享素材的一格（APP-13s F3 / F4）：[label] 是读屏名称（「商品图 2」「含二维码的海报」），[name] 是图下写的图名，
 * [image] 是本页已解码的图（与交给系统分享的是同一份字节，解码在页面里做），[state] 为加载中 / 已就绪 / 失败。
 */
@Immutable
data class ShareTile(
    val label: String,
    val state: ShareTileState,
    val image: ImageBitmap? = null,
    val name: String = label,
)

/** 分享素材组件的读屏文字（字典给）。 */
@Immutable
data class ShareTileTexts(
    /**
     * 选择圈的读屏名称，带勾选状态与分享序号（03 §10.5「读屏读到的与看得见的一致」：序号画在圈里，也要读到）：
     * 已选「商品图 2，已选，第 1 张分享」，未选「商品图 2，未选」。[ordinal] 为 null 即未选。
     */
    val checkLabel: (tile: ShareTile, ordinal: Int?) -> String,
    /** 点图看大图的读屏动作名（「查看大图」）。 */
    val openLabel: String,
    /** 失败的格子写的两句：「加载失败」「点一下重试」。 */
    val failed: String = "",
    val retry: String = "",
)

/** 测试与冒烟用的标记。 */
object ShareComponentTags {
    const val GRID = "share_grid"
    const val VIEWER = ImageViewerTags.VIEWER
    const val VIEWER_CLOSE = ImageViewerTags.CLOSE
    const val VIEWER_POSITION = ImageViewerTags.POSITION
    const val VIEWER_CHECK = "share_viewer_check"
    const val VIEWER_RETRY = ImageViewerTags.RETRY
    const val VIEWER_CAPTION = "share_viewer_caption"
    const val VIEWER_SAVE = "share_viewer_save"
    const val VIEWER_DONE = "share_viewer_done"

    fun tile(index: Int): String = "share_tile_$index"

    fun check(index: Int): String = "share_check_$index"
}

/**
 * 分享素材网格（APP-13s F3 / F5；组件清单 §4 `ShareMaterialPicker` 的实图版）：一行 [SHARE_GRID_COLUMNS] 张方图，图下写图名；格子本身点开大图
 * （[onOpen]），右上角的选择圈单独勾选（[onToggle]）；选中的圈里显示分享序号（勾选先后，[order] 里的位置 + 1），未选是空圈。
 * 还没加载好、加载失败的不能勾选（已经勾上的能取消），读屏说明原因；失败的格子点一下只重取这一张（[onRetry]）。
 * 命中区（设备验收第 1 轮 A1）：选择圈本体只占格子右上角 [SHARE_CHECK_HIT]，格子里除这一角外都打开大图（含格子正中）；圈的命中区按系统最小触控
 * 尺寸（48）向格子外扩到间隙里——格子内部直接命中格子本身优先，所以外扩只吃间隙、不抢邻格与格子中心。[tileModifier] 挂到每格上（焦点）。
 */
@Suppress("LongParameterList") // 三种点法各一个回调
@Composable
fun ShareImageGrid(
    tiles: List<ShareTile>,
    order: List<Int>,
    onToggle: (Int) -> Unit,
    onOpen: (Int) -> Unit,
    texts: ShareTileTexts,
    modifier: Modifier = Modifier,
    onRetry: (Int) -> Unit = {},
    tileModifier: (Int) -> Modifier = { Modifier },
) {
    Column(modifier = modifier.testTag(ShareComponentTags.GRID), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        tiles.indices.chunked(SHARE_GRID_COLUMNS).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                repeat(SHARE_GRID_COLUMNS) { column ->
                    val index = row.getOrNull(column)
                    Box(modifier = Modifier.weight(1f)) {
                        if (index != null) {
                            val tile = tiles[index]
                            ShareGridTile(
                                tile = tile,
                                ordinal = order.indexOf(index).takeIf { it >= 0 }?.plus(1),
                                onToggle = { onToggle(index) },
                                onClick = { if (tile.state == ShareTileState.FAILED) onRetry(index) else onOpen(index) },
                                texts = texts,
                                index = index,
                                modifier = tileModifier(index),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareGridTile(
    tile: ShareTile,
    ordinal: Int?,
    onToggle: () -> Unit,
    onClick: () -> Unit,
    texts: ShareTileTexts,
    index: Int,
    modifier: Modifier,
) {
    val failed = tile.state == ShareTileState.FAILED
    val interaction = remember { MutableInteractionSource() }
    Box {
        Column(
            modifier =
                modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(CouliRadius.small))
                    .clickable(
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                        role = if (failed) Role.Button else Role.Image,
                        onClickLabel = if (failed) texts.retry else texts.openLabel,
                        onClick = onClick,
                    ).testTag(ShareComponentTags.tile(index)),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            TilePicture(tile, selected = ordinal != null)
            Text(
                text = tile.name,
                style = CouliTypography.caption,
                color = CouliColors.textPrimary,
                // 读屏名里已经有图名时不重复读
                modifier = if (tile.name in tile.label) Modifier.clearAndSetSemantics { } else Modifier,
            )
            if (failed) {
                listOf(texts.failed, texts.retry).filter(String::isNotEmpty).forEach {
                    Text(text = it, style = CouliTypography.caption, color = CouliColors.textSecondary)
                }
            }
        }
        ShareOrderCheck(
            ordinal = ordinal,
            onToggle = onToggle,
            label = texts.checkLabel(tile, ordinal),
            enabled = ordinal != null || tile.state == ShareTileState.READY,
            modifier = Modifier.align(Alignment.TopEnd).testTag(ShareComponentTags.check(index)),
        )
    }
}

/** 一格的图：没加载好是骨架，失败是占位图标；选中的加描边。 */
@Composable
private fun TilePicture(
    tile: ShareTile,
    selected: Boolean,
) {
    Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
        if (tile.state == ShareTileState.LOADING) {
            Skeleton(Modifier.matchParentSize().semantics { contentDescription = tile.label })
        } else {
            ImagePlaceholder(
                state = if (tile.state == ShareTileState.READY) ImageLoadState.SUCCESS else ImageLoadState.ERROR,
                label = tile.label,
                modifier = Modifier.matchParentSize(),
                painter = tile.image?.let { remember(it) { BitmapPainter(it) } },
            )
        }
        // 选中的格子加强调描边（状态不只靠颜色：圈里另有序号）
        if (selected) {
            val ring = CouliColors.brandPrimary
            Canvas(Modifier.matchParentSize().clearAndSetSemantics { }) {
                val stroke = CouliSizes.hairline.toPx() * 2
                drawRoundRect(color = ring, style = Stroke(width = stroke), cornerRadius = CornerRadius(CouliRadius.small.toPx()))
            }
        }
    }
}

/**
 * 带分享序号的选择圈（APP-13s F5）：选中为品牌色实心圆 + 白色序号，未选为白底描边空圈；本体 [SHARE_CHECK_HIT]（贴在所在格子 / 顶栏的右上角），
 * 命中区由系统最小触控尺寸外扩到 48（不压住格子中心，A1）；系统水波纹，读屏是「复选框」，名称带状态与序号（[label]，A2）。
 * [onDark] 为 true 时（大图预览黑底）空圈描边改用反白色。[text] 是圈旁边写的字，整块一起点；[enabled] 为 false 时不能勾，[label] 说明原因。
 */
@Suppress("LongParameterList") // 网格与大图两处的样子逐项给
@Composable
fun ShareOrderCheck(
    ordinal: Int?,
    onToggle: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    onDark: Boolean = false,
    /** 本体尺寸：网格里是角上的 [SHARE_CHECK_HIT]（系统外扩到 48）；大图顶栏直接给足 48。 */
    hitSize: Dp = SHARE_CHECK_HIT,
    enabled: Boolean = true,
    text: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val fill = CouliColors.brandPrimary
    val ring = if (onDark) CouliColors.textInverse else CouliColors.borderControl
    val empty =
        when {
            onDark -> Color.Transparent
            enabled -> CouliColors.backgroundSurface
            else -> CouliColors.backgroundMuted
        }
    Row(
        modifier =
            modifier
                .heightIn(min = hitSize)
                .widthIn(min = hitSize)
                .semantics { contentDescription = label }
                .toggleable(
                    value = ordinal != null,
                    enabled = enabled,
                    interactionSource = interaction,
                    indication = ripple(bounded = false, radius = CouliSizes.touchTarget / 2),
                    role = Role.Checkbox,
                    onValueChange = { onToggle() },
                ),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        text?.let {
            Text(
                text = it,
                style = CouliTextStyles.footnoteMedium,
                color = if (onDark) CouliColors.textInverse else CouliColors.textPrimary,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
        // 圈跟着字号长大，装得下序号
        val glyph = (SHARE_CHECK_GLYPH * LocalDensity.current.fontScale).coerceIn(SHARE_CHECK_GLYPH, SHARE_CHECK_GLYPH_MAX)
        Box(modifier = Modifier.size(glyph), contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize()) {
                val radius = size.minDimension / 2
                val stroke = CouliSizes.hairline.toPx() * 2
                if (ordinal != null) {
                    drawCircle(color = fill, radius = radius)
                } else {
                    drawCircle(color = empty, radius = radius - stroke)
                    drawCircle(color = ring, radius = radius - stroke / 2, center = Offset(radius, radius), style = Stroke(width = stroke))
                }
            }
            if (ordinal != null) {
                Text(
                    text = ordinal.toString(),
                    style = CouliTextStyles.captionSemibold,
                    color = CouliColors.textInverse,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.wrapContentSize(unbounded = true).clearAndSetSemantics { },
                )
            }
        }
    }
}

/** 大图预览的文字（字典给）。 */
@Immutable
data class ShareViewerTexts(
    val close: String,
    /** 顶部居中「k / N」。 */
    val position: (current: Int, total: Int) -> String,
    val failed: String,
    val retry: String,
    val loading: String,
    val tiles: ShareTileTexts,
    /** 图名行：第几张、图名、发出去排第几（或没选、加载中、没有加载出来）。 */
    val caption: (index: Int, tile: ShareTile, ordinal: Int?) -> String = { _, tile, _ -> tile.name },
    val selected: String = "",
    val select: String = "",
    val save: String = "",
    val saving: String = "",
    val done: String = "",
    val zoom: ImageZoomTexts? = null,
)

/** 大图里的【保存这张】；本机存不了时没有。 */
@Immutable
class ShareViewerSave(
    val saving: Boolean,
    val onSave: (Int) -> Unit,
)

/**
 * 分享素材大图预览（APP-13s F4）：外壳是组件库的 [ImageViewer]；左上【关闭】，顶部居中「k / N」，右上与网格同一个选择圈（可在这里勾选 / 取消，
 * 显示分享序号）；左右滑在全部素材间切换，顺序与网格相同，双指或双击缩放；底部是图名行、【保存这张】（[save]）与【完成】。
 * 单张加载中显示转圈，失败显示可重试状态（[onRetry]），这两种都不能勾选、不能保存。系统返回、【关闭】【完成】都调 [onClose]，焦点回到
 * [restoreFocusTo]。[notice] 是页面此刻的轻提示（大图是另一个窗口，提示要画在这里面）。只看图不触发任何业务动作。
 */
@Suppress("LongParameterList") // 勾选、重试、保存、关闭各一个回调
@Composable
fun ShareImageViewer(
    tiles: List<ShareTile>,
    initialIndex: Int,
    order: List<Int>,
    onToggle: (Int) -> Unit,
    onRetry: (Int) -> Unit,
    onClose: () -> Unit,
    texts: ShareViewerTexts,
    save: ShareViewerSave? = null,
    restoreFocusTo: FocusRequester? = null,
    notice: (@Composable () -> Unit)? = null,
) {
    fun ordinalOf(index: Int) = order.indexOf(index).takeIf { it >= 0 }?.plus(1)
    ImageViewer(
        count = tiles.size,
        initialIndex = initialIndex,
        onClose = onClose,
        texts = ImageViewerTexts(texts.close, texts.position, texts.failed, texts.retry, texts.loading),
        action = { index ->
            val ordinal = ordinalOf(index)
            ShareOrderCheck(
                ordinal = ordinal,
                onToggle = { onToggle(index) },
                label = texts.tiles.checkLabel(tiles[index], ordinal),
                onDark = true,
                hitSize = CouliSizes.touchTarget,
                enabled = ordinal != null || tiles[index].state == ShareTileState.READY,
                text = (if (ordinal != null) texts.selected else texts.select).takeIf(String::isNotEmpty),
                modifier = Modifier.testTag(ShareComponentTags.VIEWER_CHECK),
            )
        },
        zoom = texts.zoom,
        footer = { index -> ViewerFooter(index, tiles[index], ordinalOf(index), texts, save, onClose, notice) },
        restoreFocusTo = restoreFocusTo,
    ) { index -> tiles[index].toViewerImage { onRetry(index) } }
}

@Suppress("LongParameterList") // 图名行与两个按钮要用到的都在这里
@Composable
private fun ViewerFooter(
    index: Int,
    tile: ShareTile,
    ordinal: Int?,
    texts: ShareViewerTexts,
    save: ShareViewerSave?,
    onDone: () -> Unit,
    notice: (@Composable () -> Unit)?,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(CouliSpacing.space4),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        notice?.invoke()
        Text(
            text = texts.caption(index, tile, ordinal),
            style = CouliTypography.footnote,
            color = CouliColors.textInverse,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag(ShareComponentTags.VIEWER_CAPTION),
        )
        // 「保存中」比「保存这张」短：按「保存这张」留宽，存的时候两个按钮不换排法
        val saveWidth = rememberTextMeasurer().measure(texts.save, CouliTextStyles.bodyMedium, maxLines = 1).size.width
        val saveMin = with(LocalDensity.current) { saveWidth.toDp() } + CouliSpacing.space5 * 2
        val saveOne: @Composable () -> Unit = {
            CouliButton(
                text = if (save?.saving == true) texts.saving else texts.save,
                onClick = { save?.onSave?.invoke(index) },
                variant = CouliButtonVariant.SECONDARY,
                enabled = save?.saving == false && tile.state == ShareTileState.READY,
                modifier = Modifier.widthIn(min = saveMin).fillMaxWidth().testTag(ShareComponentTags.VIEWER_SAVE),
            )
        }
        val done: @Composable () -> Unit = {
            CouliButton(
                text = texts.done,
                onClick = onDone,
                modifier = Modifier.fillMaxWidth().testTag(ShareComponentTags.VIEWER_DONE),
            )
        }
        when {
            texts.done.isEmpty() -> if (save != null) saveOne()
            save == null -> done()
            else -> CouliButtonPair(primary = done, secondary = saveOne)
        }
    }
}

private fun ShareTile.toViewerImage(onRetry: () -> Unit): ViewerImage =
    when {
        state == ShareTileState.READY && image != null -> ViewerImage.Ready(image, label)
        state == ShareTileState.FAILED -> ViewerImage.Failed(onRetry)
        else -> ViewerImage.Loading
    }

private const val SHARE_GRID_COLUMNS = 3
private val SHARE_CHECK_GLYPH = 22.dp
private val SHARE_CHECK_GLYPH_MAX = 32.dp

/** 网格选择圈本体（22 的圆 + 四周 3）：贴格子右上角；系统最小触控尺寸把命中区外扩到 48（A1）。 */
internal val SHARE_CHECK_HIT = 28.dp
