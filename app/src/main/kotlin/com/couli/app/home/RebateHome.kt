package com.couli.app.home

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.R
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.ClipboardDraftTexts
import com.couli.app.clipboard.ClipboardScreens
import com.couli.app.clipboard.RebatePage
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.clipboard.ClipboardUi
import com.couli.core.clipboard.ManualPasteAction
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
                val accent = CouliColors.brandEmphasis
                val title =
                    buildAnnotatedString {
                        append(RebateCopy.HOME)
                        addStyle(SpanStyle(color = accent), length - RebateCopy.HOME_ACCENT.length, length)
                    }
                Text(title, Modifier.semantics { heading() }, color = CouliColors.textPrimary, style = CouliTypography.heading)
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

@Composable
internal fun RebateHome(
    board: AppClipboard,
    onOrders: () -> Unit,
) {
    val desk = board.rebateLookup
    val guide = { desk.show(RebatePage.GUIDE) }
    Column(Modifier.fillMaxWidth()) {
        val cards =
            listOf(
                DeckCard(RebateCopy.ORDER_TITLE, RebateCopy.ORDER_NOTE, RebateCopy.ORDERS, CouliIcons.orders, onOrders),
                DeckCard(RebateCopy.GUIDE_TITLE, RebateCopy.GUIDE_NOTE, RebateCopy.GUIDE, CouliIcons.help, guide),
            )
        RebateDeck(cards, first = { RebateEntryCard(board) })
    }
}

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

internal data class DeckCard(
    val title: String,
    val note: String,
    val action: String,
    val icon: ImageVector,
    val open: () -> Unit,
)

@Composable
internal fun RebateDeck(
    cards: List<DeckCard>,
    first: (@Composable () -> Unit)? = null,
) {
    val offset = if (first == null) 0 else 1
    if (cards.isEmpty()) {
        first?.invoke()
        return
    }
    if (LocalDensity.current.fontScale > LARGE_TEXT) {
        first?.invoke()
        cards.forEach { card ->
            CouliButton(card.action, card.open, Modifier.fillMaxWidth(), variant = CouliButtonVariant.TEXT)
        }
        return
    }
    key(cards.map { it.title }, offset) {
        DeckPages(cards, offset, first)
    }
}

@Composable
private fun DeckPages(
    cards: List<DeckCard>,
    offset: Int,
    first: (@Composable () -> Unit)?,
) {
    val pager = rememberPagerState { cards.size + offset }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxWidth()) {
        if (pager.pageCount > 1) {
            val shape = RoundedCornerShape(CouliRadius.panel)
            Box(
                Modifier
                    .matchParentSize()
                    .padding(top = CouliSpacing.space8, bottom = CouliSpacing.space1)
                    .rotate(-DECK_TILT)
                    .clip(shape)
                    .deckSurface(DeckSurface.GUIDE),
            )
            Box(
                Modifier
                    .matchParentSize()
                    .padding(start = CouliSpacing.space12, top = CouliSpacing.space8)
                    .rotate(DECK_TILT)
                    .clip(shape)
                    .deckSurface(DeckSurface.ORDERS),
            )
        }
        HorizontalPager(pager, Modifier.testTag("rebate.deck").fillMaxWidth()) { index ->
            Box(Modifier.fillMaxWidth().padding(horizontal = CouliSpacing.space3)) {
                if (index < offset) {
                    first?.invoke()
                } else {
                    DeckPage(cards[index - offset], index)
                }
            }
        }
    }
    if (pager.pageCount > 1) {
        DeckNavigation(pager.pageCount, pager.currentPage) { index -> scope.launch { pager.animateScrollToPage(index) } }
    }
}

@Composable
private fun DeckPage(
    card: DeckCard,
    index: Int,
) {
    val art =
        when (index) {
            0 -> DeckSurface.LOOKUP
            1 -> DeckSurface.ORDERS
            else -> DeckSurface.GUIDE
        }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = CARD_HEIGHT.dp)
            .clip(RoundedCornerShape(CouliRadius.panel))
            .deckSurface(art)
            .clickable(role = Role.Button, onClick = card.open)
            .testTag("rebate.card.$index")
            .padding(CouliSpacing.space5),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(card.title, style = CouliTypography.title, color = Color.White)
        Text(card.note, style = CouliTypography.footnote, color = Color.White)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Icon(card.icon, null, Modifier.size(CouliSizes.iconLarge), tint = Color.White)
            Text(
                card.action,
                Modifier.background(Color.White, CircleShape).padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
                color = art.start,
                style = CouliTextStyles.footnoteSemibold,
            )
        }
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

@Composable
private fun RebateEntryCard(board: AppClipboard) {
    val blocked by board.blocked.collectAsStateWithLifecycle()
    val busy by board.busy.collectAsStateWithLifecycle()
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .heightIn(min = CARD_HEIGHT.dp)
            .clip(RoundedCornerShape(CouliRadius.panel))
            .deckSurface(DeckSurface.LOOKUP)
            .testTag(ClipboardUi.HOME_PASTE_CARD),
        propagateMinConstraints = true,
    ) {
        val showArt = maxWidth >= ART_MIN_WIDTH.dp && LocalDensity.current.fontScale <= ART_MAX_SCALE
        if (showArt) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
                Image(
                    painterResource(R.drawable.rebate_ticket),
                    null,
                    Modifier.size(126.dp, 112.dp).testTag(ClipboardUi.HOME_PASTE_ILLUSTRATION),
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                Modifier
                    .padding(end = if (showArt) ART_TEXT_INSET else CouliSpacing.space0)
                    .clickable(role = Role.Button) { board.rebateLookup.show(RebatePage.LOOKUP) }
                    .padding(top = CouliSpacing.space3),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            ) {
                Text(
                    RebateCopy.CHECK_TITLE,
                    Modifier.semantics { heading() },
                    style = CouliTypography.title,
                    color = Color.White,
                )
                Text(RebateCopy.CHECK_NOTE, style = CouliTextStyles.footnoteSemibold, color = Color.White)
            }
            EndWrapRow(
                start = {
                    Row(
                        Modifier
                            .heightIn(min = CouliSizes.touchTarget)
                            .testTag("rebate.card.0")
                            .clickable(role = Role.Button) { board.rebateLookup.show(RebatePage.LOOKUP) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
                    ) {
                        Icon(CouliIcons.link, null, Modifier.size(CouliSizes.iconSmall), tint = Color.White)
                        Text(RebateCopy.MANUAL, style = CouliTypography.footnote, color = Color.White)
                    }
                },
                end = { PastePill(!blocked && !busy) { board.paste(ManualPasteAction.ENTRY_HOME) } },
            )
        }
    }
}

@Composable
private fun PastePill(
    enabled: Boolean,
    paste: () -> Unit,
) {
    Row(
        Modifier
            .heightIn(min = CouliSizes.touchTarget)
            .clip(CircleShape)
            .background(if (enabled) Color.White else CouliColors.buttonPrimaryDisabledBackground)
            .testTag(ClipboardScreens.HOME_PASTE_BUTTON)
            .clickable(role = Role.Button, enabled = enabled, onClick = paste)
            .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val ink = if (enabled) DeckSurface.LOOKUP.start else CouliColors.buttonPrimaryDisabledText
        Text(ClipboardDraftTexts.text("clipboard.paste_entry"), color = ink, style = CouliTextStyles.footnoteSemibold)
        Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = ink)
    }
}
