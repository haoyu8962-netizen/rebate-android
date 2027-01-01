package com.couli.feature.product

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliLoading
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
import com.couli.core.designsystem.ViewerImage

// 分享素材网格与大图预览（APP-13s F4 / F5）。只由组件库的件拼成（ImagePlaceholder、CouliButton、CouliLoading、令牌）。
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
 * 分享素材的一格（APP-13s F3 / F4）：[label] 是读屏名称（「商品图 2」「含二维码的海报」），[badge] 是格子左下的角标（海报「含二维码」），
 * [image] 是本页已解码的图（与交给系统分享的是同一份字节，解码在页面里做），[state] 为加载中 / 已就绪 / 失败。
 */
@Immutable
data class ShareTile(
    val label: String,
    val state: ShareTileState,
    val image: ImageBitmap? = null,
    val badge: String? = null,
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
)

/** 测试与冒烟用的标记。 */
object ShareComponentTags {
    const val GRID = "share_grid"
    const val VIEWER = ImageViewerTags.VIEWER
    const val VIEWER_CLOSE = ImageViewerTags.CLOSE
    const val VIEWER_POSITION = ImageViewerTags.POSITION
    const val VIEWER_CHECK = "share_viewer_check"
    const val VIEWER_RETRY = ImageViewerTags.RETRY

    fun tile(index: Int): String = "share_tile_$index"

    fun check(index: Int): String = "share_check_$index"
}

/**
 * 分享素材网格（APP-13s F3 / F5；组件清单 §4 `ShareMaterialPicker` 的实图版）：4 列方格，格子本身点开大图（[onOpen]），右上角的选择圈单独勾选
 * （[onToggle]）；选中的圈里显示分享序号（勾选先后，[order] 里的位置 + 1），未选是空圈。
 * 命中区（设备验收第 1 轮 A1）：选择圈本体只占格子右上角 [SHARE_CHECK_HIT]，格子里除这一角外都打开大图（含格子正中）；圈的命中区按系统最小触控
 * 尺寸（48）向格子外扩到间隙里——格子内部直接命中格子本身优先，所以外扩只吃间隙、不抢邻格与格子中心。
 */
@Composable
fun ShareImageGrid(
    tiles: List<ShareTile>,
    order: List<Int>,
    onToggle: (Int) -> Unit,
    onOpen: (Int) -> Unit,
    texts: ShareTileTexts,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.testTag(ShareComponentTags.GRID), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        tiles.indices.chunked(SHARE_GRID_COLUMNS).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                repeat(SHARE_GRID_COLUMNS) { column ->
                    val index = row.getOrNull(column)
                    Box(modifier = Modifier.weight(1f).aspectRatio(1f)) {
                        if (index != null) {
                            ShareGridTile(
                                tile = tiles[index],
                                ordinal = order.indexOf(index).takeIf { it >= 0 }?.plus(1),
                                onToggle = { onToggle(index) },
                                onOpen = { onOpen(index) },
                                texts = texts,
                                index = index,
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
    onOpen: () -> Unit,
    texts: ShareTileTexts,
    index: Int,
) {
    val shape = RoundedCornerShape(CouliRadius.small)
    val interaction = remember { MutableInteractionSource() }
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .clickable(
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                        role = Role.Image,
                        onClickLabel = texts.openLabel,
                        onClick = onOpen,
                    ).testTag(ShareComponentTags.tile(index)),
        ) {
            ImagePlaceholder(
                state =
                    when (tile.state) {
                        ShareTileState.LOADING -> ImageLoadState.LOADING
                        ShareTileState.READY -> ImageLoadState.SUCCESS
                        ShareTileState.FAILED -> ImageLoadState.ERROR
                    },
                label = tile.label,
                modifier = Modifier.matchParentSize(),
                painter = tile.image?.let { remember(it) { BitmapPainter(it) } },
            )
            // 选中的格子加强调描边（状态不只靠颜色：圈里另有序号）
            if (ordinal != null) {
                val ring = CouliColors.brandPrimary
                Canvas(Modifier.matchParentSize().clearAndSetSemantics { }) {
                    val stroke = CouliSizes.hairline.toPx() * 2
                    drawRoundRect(color = ring, style = Stroke(width = stroke), cornerRadius = CornerRadius(CouliRadius.small.toPx()))
                }
            }
            tile.badge?.let { badge ->
                Text(
                    text = badge,
                    style = CouliTypography.caption,
                    color = CouliColors.textPrimary,
                    modifier =
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(CouliSpacing.space1)
                            .clip(RoundedCornerShape(CouliRadius.small))
                            .background(CouliColors.backgroundSurface)
                            .padding(horizontal = CouliSpacing.space1),
                )
            }
        }
        ShareOrderCheck(
            ordinal = ordinal,
            onToggle = onToggle,
            label = texts.checkLabel(tile, ordinal),
            modifier = Modifier.align(Alignment.TopEnd).testTag(ShareComponentTags.check(index)),
        )
    }
}

/**
 * 带分享序号的选择圈（APP-13s F5）：选中为品牌色实心圆 + 白色序号，未选为白底描边空圈；本体 [SHARE_CHECK_HIT]（贴在所在格子 / 顶栏的右上角），
 * 命中区由系统最小触控尺寸外扩到 48（不压住格子中心，A1）；系统水波纹，读屏是「复选框」，名称带状态与序号（[label]，A2）。
 * [onDark] 为 true 时（大图预览黑底）空圈描边改用反白色。
 */
@Composable
fun ShareOrderCheck(
    ordinal: Int?,
    onToggle: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    onDark: Boolean = false,
    /** 本体尺寸：网格里是角上的 [SHARE_CHECK_HIT]（系统外扩到 48）；大图顶栏下面压着翻页手势，直接给足 48。 */
    hitSize: Dp = SHARE_CHECK_HIT,
) {
    val interaction = remember { MutableInteractionSource() }
    val fill = CouliColors.brandPrimary
    val ring = if (onDark) CouliColors.textInverse else CouliColors.borderControl
    val empty = if (onDark) Color.Transparent else CouliColors.backgroundSurface
    Box(
        modifier =
            modifier
                .size(hitSize)
                .semantics { contentDescription = label }
                .toggleable(
                    value = ordinal != null,
                    interactionSource = interaction,
                    indication = ripple(bounded = false, radius = CouliSizes.touchTarget / 2),
                    role = Role.Checkbox,
                    onValueChange = { onToggle() },
                ),
        contentAlignment = Alignment.Center,
    ) {
        Box(modifier = Modifier.size(SHARE_CHECK_GLYPH), contentAlignment = Alignment.Center) {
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
                    modifier = Modifier.clearAndSetSemantics { },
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
)

/**
 * 分享素材大图预览（APP-13s F4，未定稿按推荐默认，集中在这一个组件里便于改口）：外壳是组件库的 [ImageViewer]；
 * 左上【关闭】，顶部居中「k / N」，右上与网格同一个选择圈（可在这里勾选 / 取消，显示分享序号）；左右滑在全部素材间切换，顺序与网格相同；
 * 单张加载中显示转圈，失败显示可重试状态（[onRetry]）。系统返回与【关闭】都调 [onClose]。只看图不触发任何业务动作。
 */
@Composable
fun ShareImageViewer(
    tiles: List<ShareTile>,
    initialIndex: Int,
    order: List<Int>,
    onToggle: (Int) -> Unit,
    onRetry: (Int) -> Unit,
    onClose: () -> Unit,
    texts: ShareViewerTexts,
) {
    ImageViewer(
        count = tiles.size,
        initialIndex = initialIndex,
        onClose = onClose,
        texts = ImageViewerTexts(texts.close, texts.position, texts.failed, texts.retry, texts.loading),
        action = { index ->
            val ordinal = order.indexOf(index).takeIf { it >= 0 }?.plus(1)
            ShareOrderCheck(
                ordinal = ordinal,
                onToggle = { onToggle(index) },
                label = texts.tiles.checkLabel(tiles[index], ordinal),
                onDark = true,
                hitSize = CouliSizes.touchTarget,
                modifier = Modifier.testTag(ShareComponentTags.VIEWER_CHECK),
            )
        },
    ) { index -> tiles[index].toViewerImage { onRetry(index) } }
}

private fun ShareTile.toViewerImage(onRetry: () -> Unit): ViewerImage =
    when {
        state == ShareTileState.READY && image != null -> ViewerImage.Ready(image, label)
        state == ShareTileState.FAILED -> ViewerImage.Failed(onRetry)
        else -> ViewerImage.Loading
    }

private const val SHARE_GRID_COLUMNS = 4
private val SHARE_CHECK_GLYPH = 22.dp

/** 网格选择圈本体（22 的圆 + 四周 3）：贴格子右上角；系统最小触控尺寸把命中区外扩到 48（A1）。 */
internal val SHARE_CHECK_HIT = 28.dp
