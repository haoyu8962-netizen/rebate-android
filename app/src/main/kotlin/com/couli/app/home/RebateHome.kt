package com.couli.app.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.R
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.RebateLookup
import com.couli.app.clipboard.RebatePage
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.DeckSurface
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.PlatformIcon
import com.couli.core.designsystem.PlatformIconSize
import com.couli.core.designsystem.deckSurface
import kotlinx.coroutines.launch

@Composable
internal fun RebatePlatforms(board: AppClipboard) {
    val guide = { board.rebateLookup.show(RebatePage.GUIDE) }
    Column(Modifier.fillMaxWidth()) {
        EndWrapRow(
            start = {
                Text(
                    RebateCopy.HOME,
                    Modifier.semantics { heading() },
                    color = CouliColors.textPrimary,
                    style = CouliTypography.heading,
                )
            },
            end = {
                Row(
                    Modifier.heightIn(min = CouliSizes.touchTarget).clickable(role = Role.Button, onClick = guide),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(RebateCopy.GUIDE, style = CouliTextStyles.captionMedium, color = CouliColors.textSecondary)
                    Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textSecondary)
                }
            },
        )
        PlatformRail(board)
    }
}

/** 首页固定的几张卡。运营下发的卡以后接在这份列表里，卡组本身不用改（点开都不读剪贴板，D-29）。 */
internal fun homeDeck(desk: RebateLookup): List<DeckCard> =
    listOf(
        DeckCard(
            id = "lookup",
            title = RebateCopy.CHECK_TITLE,
            note = RebateCopy.CHECK_NOTE,
            action = RebateCopy.CHECK,
            surface = DeckSurface.LOOKUP,
            art = R.drawable.rebate_ticket,
        ) { desk.show(RebatePage.LOOKUP) },
        DeckCard(
            id = "guide",
            title = RebateCopy.GUIDE_TITLE,
            note = RebateCopy.GUIDE_NOTE,
            action = RebateCopy.GUIDE,
            surface = DeckSurface.GUIDE,
            icon = CouliIcons.help,
        ) { desk.show(RebatePage.GUIDE) },
    )

@Composable
internal fun PlatformRail(board: AppClipboard) {
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    val shops = remember(board, version) { board.rebateLookup.platforms() }
    PlatformStrip(shops) { code -> board.rebateLookup.show(RebatePage.LESSON, code) }
}

@Composable
internal fun PlatformStrip(
    shops: List<String>,
    open: (String) -> Unit,
) {
    if (shops.isEmpty()) return
    LazyRow(
        Modifier.fillMaxWidth().padding(vertical = CouliSpacing.space2),
        horizontalArrangement = Arrangement.SpaceAround,
    ) {
        items(shops, key = { it }) { code ->
            Column(
                Modifier
                    .widthIn(min = CouliSizes.gridCellMinWidth)
                    .clip(RoundedCornerShape(CouliRadius.button))
                    .clickable(role = Role.Button) { open(code) }
                    .testTag("rebate.shop.$code")
                    .padding(CouliSpacing.space2),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
            ) {
                PlatformIcon(code, Modifier.size(54.dp).clip(CircleShape), size = PlatformIconSize.HOME)
                Text(ClipboardRules.displayNameOf(code), color = CouliColors.textPrimary, style = CouliTextStyles.bodySemibold)
                Text(
                    RebateCopy.SHOP,
                    color = CouliColors.brandEmphasis,
                    style = CouliTextStyles.footnoteSemibold,
                )
            }
        }
    }
}

/**
 * 卡组里的一张卡，整张只去一个地方。[id] 稳定不变，用它记住看到哪一张。
 * 有排期的卡给 [startsAt] / [endsAt]（毫秒）和写在卡上的 [dates]，不在期内就不出；去不了、缺图的卡由调用方不放进列表。
 */
internal data class DeckCard(
    val id: String,
    val title: String,
    val note: String,
    val action: String,
    val surface: DeckSurface,
    @DrawableRes val art: Int? = null,
    val icon: ImageVector? = null,
    val dates: String? = null,
    val startsAt: Long? = null,
    val endsAt: Long? = null,
    val open: () -> Unit,
) {
    fun live(now: Long): Boolean = (startsAt == null || now >= startsAt) && (endsAt == null || now < endsAt)
}

/** 卡组停在哪一张（卡的编号）。切 Tab、进子页、转屏后回来还是那一张；那张撤下了就从第一张开始。 */
internal class DeckMemory {
    var cardId: String? = null
}

/** 左右滑的互动卡组：不自动轮播；只有一张时不倾斜、没有圆点；一张都没有时整组不占位置。 */
@Composable
internal fun RebateDeck(
    cards: List<DeckCard>,
    modifier: Modifier = Modifier,
    memory: DeckMemory = remember { DeckMemory() },
    now: () -> Long = System::currentTimeMillis,
) {
    // 点开时发现已经过期：不打开，重新挑一遍还在期内的卡
    var stale by remember { mutableIntStateOf(0) }
    val shown = remember(cards.map { Triple(it.id, it.startsAt, it.endsAt) }, stale) { cards.filter { it.live(now()) }.map { it.id } }
    val live = cards.filter { it.id in shown }
    if (live.isEmpty()) return
    val open = { card: DeckCard -> if (card.live(now())) card.open() else stale += 1 }
    Column(modifier.fillMaxWidth()) {
        if (LocalDensity.current.fontScale > LARGE_TEXT) {
            DeckPage(live.first(), 0, open)
            live.drop(1).forEach { card ->
                CouliButton(card.action, { open(card) }, Modifier.fillMaxWidth(), variant = CouliButtonVariant.TEXT)
            }
        } else {
            key(shown) { DeckPages(live, memory, open) }
        }
    }
}

@Composable
private fun DeckPages(
    cards: List<DeckCard>,
    memory: DeckMemory,
    open: (DeckCard) -> Unit,
) {
    val pager = rememberPagerState(cards.indexOfFirst { it.id == memory.cardId }.coerceAtLeast(0)) { cards.size }
    val scope = rememberCoroutineScope()
    val ids = cards.map { it.id }
    LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect { memory.cardId = ids.getOrNull(it) } }
    Box(Modifier.fillMaxWidth()) {
        if (cards.size > 1) {
            // 后面露出来的两个角用前一张、后一张的底色
            val previous = cards[(pager.currentPage + cards.size - 1) % cards.size]
            val next = cards[(pager.currentPage + 1) % cards.size]
            val shape = RoundedCornerShape(CouliRadius.panel)
            Box(
                Modifier
                    .matchParentSize()
                    .padding(top = CouliSpacing.space8, bottom = CouliSpacing.space1)
                    .rotate(-DECK_TILT)
                    .clip(shape)
                    .deckSurface(previous.surface),
            )
            Box(
                Modifier
                    .matchParentSize()
                    .padding(start = CouliSpacing.space12, top = CouliSpacing.space8)
                    .rotate(DECK_TILT)
                    .clip(shape)
                    .deckSurface(next.surface),
            )
        }
        HorizontalPager(pager, Modifier.testTag("rebate.deck").fillMaxWidth(), key = { cards[it].id }) { index ->
            Box(Modifier.fillMaxWidth().padding(horizontal = CouliSpacing.space3)) { DeckPage(cards[index], index, open) }
        }
    }
    if (cards.size > 1) {
        DeckNavigation(cards.size, pager.currentPage) { index -> scope.launch { pager.animateScrollToPage(index) } }
    }
}

/** 整张卡是一个按钮，读屏读成一句；右下的白色胶囊只是样子。 */
@Composable
private fun DeckPage(
    card: DeckCard,
    index: Int,
    open: (DeckCard) -> Unit,
) {
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .heightIn(min = CARD_HEIGHT.dp)
            .clip(RoundedCornerShape(CouliRadius.panel))
            .deckSurface(card.surface)
            .testTag("rebate.card.$index")
            .clickable(role = Role.Button) { open(card) },
        propagateMinConstraints = true,
    ) {
        val art = card.art?.takeIf { maxWidth >= ART_MIN_WIDTH.dp && LocalDensity.current.fontScale <= ART_MAX_SCALE }
        if (art != null) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
                Image(painterResource(art), null, Modifier.size(126.dp, 112.dp).testTag("rebate.art"))
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                Modifier
                    .padding(end = if (art != null) ART_TEXT_INSET else CouliSpacing.space0)
                    .padding(top = CouliSpacing.space3),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            ) {
                Text(card.title, style = CouliTypography.title, color = Color.White)
                Text(card.note, style = CouliTextStyles.footnoteSemibold, color = Color.White)
            }
            EndWrapRow(
                modifier = Modifier.padding(top = CouliSpacing.space2),
                start = { DeckFooter(card) },
                end = { DeckPill(card) },
            )
        }
    }
}

/** 左下角：有排期的写起止日期，没有的只放一个图标。 */
@Composable
private fun DeckFooter(card: DeckCard) {
    if (card.icon == null && card.dates == null) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        card.icon?.let { Icon(it, null, Modifier.size(CouliSizes.iconMedium), tint = Color.White) }
        card.dates?.let { Text(it, style = CouliTextStyles.footnoteSemibold, color = Color.White) }
    }
}

@Composable
private fun DeckPill(card: DeckCard) {
    val ink = card.surface.start
    Row(
        Modifier
            .heightIn(min = CouliSizes.visualTarget)
            .background(Color.White, CircleShape)
            .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(card.action, color = ink, style = CouliTextStyles.footnoteSemibold)
        Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = ink)
    }
}

@Composable
private fun DeckNavigation(
    count: Int,
    selectedPage: Int,
    goTo: (Int) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        repeat(count) { index ->
            val color = if (index == selectedPage) CouliColors.textPrimary else CouliColors.borderControl
            Box(
                Modifier
                    .size(CouliSizes.touchTarget)
                    .semantics {
                        contentDescription = RebateCopy.cardIndex(index + 1, count)
                        selected = index == selectedPage
                    }.clickable(role = Role.Tab) { goTo(index) },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(CouliSpacing.space2).background(color, CircleShape))
            }
        }
    }
}

private const val LARGE_TEXT = 1.5f
private const val DECK_TILT = 4f
private const val CARD_HEIGHT = 164
private const val ART_MIN_WIDTH = 296
private const val ART_MAX_SCALE = 1.16f

/** 插画占掉的宽度：标题区让开它。 */
private val ART_TEXT_INSET = 102.dp
