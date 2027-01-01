package com.couli.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.ProductCardGrid
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.homeSpoken
import com.couli.core.designsystem.rememberHomeCardMinWidth
import com.couli.core.home.HomeDraftTexts

/**
 * 今日精选（product_scroll，第 4 批稿）：标题行在卡外，下面一排不带卡底的商品卡，横滑到屏幕边。
 * 顺序和服务端一致，不重排、不补数（AC-S1-90 ③）；缺价格、缺返利金额的残缺卡由控制器先滤掉（BR-PRICE-08）。
 * [inset]：离容器边的留白；容器自己已经留了边（搜索页顶部）时给 0。
 */
@Composable
internal fun ProductScrollCard(
    card: HomeCardUi.ProductScroll,
    controller: HomeController,
    inset: Dp = CouliSpacing.space4,
) {
    var note by remember { mutableStateOf<HomeProductUi?>(null) }
    // 金额放不下时整组加宽，不裁数字
    val tileWidth = maxOf(SCROLL_TILE_WIDTH.dp, rememberHomeCardMinWidth(remember(card.items) { card.items.map { it.data } }))
    // 换一组后从第一件开始；从详情返回、切 Tab 回来停在原来那一件
    val row =
        remember(card.swap?.group) {
            val (index, offset) = controller.rowPosition(card.id, card.items)
            LazyListState(index, offset)
        }
    LaunchedEffect(row, card.items) {
        snapshotFlow { row.firstVisibleItemIndex to row.firstVisibleItemScrollOffset }.collect { (index, offset) ->
            controller.saveRowPosition(card.id, card.items, index, offset)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(HomeLayout.titleGap)) {
        SectionTitle(card.title, card.more, controller, Modifier.padding(horizontal = inset), card.swap)
        EqualHeightTiles(card.items, framed = false, tileWidth = { tileWidth.roundToPx() }) { height ->
            LazyRow(
                state = row,
                horizontalArrangement = Arrangement.spacedBy(HomeLayout.tileGap),
                contentPadding = PaddingValues(horizontal = inset),
            ) {
                // 键按位置 + 商品键：服务端重复的 product_key 不会撞键（R1-02）
                itemsIndexed(card.items, key = { index, product -> HomeListKeys.product(index, product.key) }) { _, product ->
                    ProductTile(product, controller, { note = it }, Modifier.width(tileWidth).height(height), framed = false)
                }
            }
        }
    }
    ProductNote(note, controller) { note = null }
}

/**
 * 一排等高：先按 [tileWidth]（由这一排的宽度算每张卡多宽，px）量出最高的一张（不加载图片、读屏看不见、不画出来），再把这个高度给 [row]。
 * 横滑的卡滑到才组合，不先量的话后面更高的卡出现时整排会变高；网格不用固有高度，它会把能并排的价格和券标签按换行算，卡底多出一截空白。
 */
@Composable
internal fun EqualHeightTiles(
    items: List<HomeProductUi>,
    framed: Boolean,
    tileWidth: Density.(Int) -> Int,
    row: @Composable (Dp) -> Unit,
) {
    SubcomposeLayout { constraints ->
        val tile = Constraints.fixedWidth(tileWidth(constraints.maxWidth))
        val tallest =
            subcompose(TilePart.RULER) {
                CompositionLocalProvider(LocalProductImageLoader provides null) {
                    items.forEach { ProductCardGrid(it.data, Modifier.clearAndSetSemantics {}, onInfo = {}, framed = framed, home = true) }
                }
            }.maxOfOrNull { it.measure(tile).height } ?: 0
        val content = subcompose(TilePart.ROW) { row(tallest.toDp()) }.map { it.measure(constraints.copy(minHeight = 0)) }
        layout(constraints.maxWidth, content.maxOfOrNull { it.height } ?: 0) { content.forEach { it.place(0, 0) } }
    }
}

private enum class TilePart { RULER, ROW }

/**
 * 首页一件商品（今日精选、商品网格、物料流共用）：点卡进详情，不放购买按钮（G13）。读屏整卡一句，返利说明单独聚焦。
 * 外层给了高度时撑满，返利那一行贴着卡底。
 */
@Composable
internal fun ProductTile(
    product: HomeProductUi,
    controller: HomeController,
    onInfo: (HomeProductUi) -> Unit,
    modifier: Modifier = Modifier,
    framed: Boolean = true,
) {
    val tap = product.tap
    val spoken = product.data.homeSpoken(product.adLabel)
    Box(
        modifier =
            modifier
                .then(if (tap != null) Modifier.clickable(role = Role.Button) { controller.open(tap) } else Modifier)
                .semantics(mergeDescendants = true) { contentDescription = spoken }
                .then(if (tap != null) Modifier.testTag(HomeTags.tap(tap.sectionId, tap.slot)) else Modifier),
    ) {
        ProductCardGrid(
            data = product.data,
            modifier = Modifier.fillMaxWidth().fillMaxHeight(),
            onInfo = { onInfo(product) },
            framed = framed,
            home = true,
        )
        // 「推广」角标在商品图左上 8（GUIDE §6）：带卡底时图片本身离卡边 8
        val inset = if (framed) CouliSpacing.space2 * 2 else CouliSpacing.space2
        product.adLabel?.let { AdLabel(it, Modifier.align(Alignment.TopStart).padding(inset)) }
    }
}

/** 第一次打开、内容还没到时的骨架：一行标题加两件商品，形状同今日精选。 */
@Composable
internal fun HomeSkeleton(modifier: Modifier = Modifier) {
    val loading = HomeDraftTexts.text(HomeDraftTexts.LOADING)
    Column(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = loading },
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Skeleton(Modifier.width(SKELETON_TITLE_WIDTH.dp).height(CouliSpacing.space6))
        Row(horizontalArrangement = Arrangement.spacedBy(HomeLayout.tileGap)) {
            repeat(FEED_COLUMNS) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                    Skeleton(Modifier.fillMaxWidth().aspectRatio(1f))
                    Skeleton(Modifier.fillMaxWidth(SKELETON_PRICE).height(CouliSpacing.space5))
                    Skeleton(Modifier.fillMaxWidth().height(CouliSpacing.space4))
                    Skeleton(Modifier.fillMaxWidth(SKELETON_REBATE).height(CouliSpacing.space4))
                }
            }
        }
    }
}

/** 横滑卡最窄宽（第 4 批稿实测）；长金额、大字号时整组加宽。 */
private const val SCROLL_TILE_WIDTH = 142

private const val SKELETON_TITLE_WIDTH = 112
private const val SKELETON_PRICE = 0.6f
private const val SKELETON_REBATE = 0.75f
