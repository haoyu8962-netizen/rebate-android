package com.couli.app.discovery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.discovery.DiscoveryDraftTexts.count
import com.couli.app.discovery.DiscoveryDraftTexts.text
import com.couli.app.search.SearchDraftTexts
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliAlertDialog
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliCheckbox
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliLoading
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTag
import com.couli.core.designsystem.CouliTagTone
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.LoadingSize
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.PriceTagContent
import com.couli.core.designsystem.PriceTagMain
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.ProductThumbnail
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun FavoritesPage(
    state: DiscoveryState,
    actions: DiscoveryActions,
) {
    require(state.source == DiscoverySource.Favorites)
    val manager = actions.manager
    val edit = manager?.edit?.collectAsStateWithLifecycle()?.value ?: FavoriteEdit()
    val focus = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        FavoriteHeader(actions, edit, state.products.isNotEmpty())
        val canRefresh = !actions.blocked && !edit.managing && !edit.locked
        Box(Modifier.weight(1f)) {
            DiscoveryRefreshBox(state, canRefresh, { actions.onLoad(DiscoveryState(state.source)) }) {
                DiscoveryItems(state, actions, Modifier.couliFocusTarget(focus).focusable(), edit)
            }
            if (manager != null) FavoriteFeedback(manager, focus, Modifier.align(Alignment.BottomCenter))
        }
        if (edit.managing && manager != null) {
            SelectionBar(manager, edit, state.products.size, actions.blocked || state.phase == DiscoveryPhase.LOADING)
        }
    }
    val dialog = edit.confirmation
    if (dialog != null && manager != null) {
        CouliAlertDialog(
            title = count("favorites.delete_confirm.title", dialog.keys.size),
            confirmText = text("favorites.delete"),
            dismissText = stringResource(android.R.string.cancel),
            destructive = true,
            onDismissRequest = { manager.dismiss(dialog) },
            onConfirm = { manager.confirm(dialog) },
        )
    }
}

@Composable
private fun FavoriteHeader(
    actions: DiscoveryActions,
    edit: FavoriteEdit,
    hasProducts: Boolean,
) {
    val manager = actions.manager
    val back: () -> Unit = {
        val current = manager?.edit?.value
        when {
            current?.locked == true -> Unit
            current?.managing == true -> manager.manage(false)
            else -> actions.onBack()
        }
    }
    NavBar(text("me.grid.favorites"), text("discovery.back"), back) {
        if (manager != null && (edit.managing || hasProducts)) {
            CouliButton(
                text(if (edit.managing) "favorites.done" else "favorites.manage"),
                { manager.manage(!edit.managing) },
                enabled = !edit.locked,
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
            )
        }
    }
}

private const val NOTICE_MILLIS = 2_000L

@Composable
private fun FavoriteFeedback(
    manager: FavoriteManager,
    focus: FocusRequester,
    modifier: Modifier,
) {
    var notice by remember(manager) { mutableStateOf<FavoriteNotice?>(null) }
    var serial by remember(manager) { mutableIntStateOf(0) }
    LaunchedEffect(manager) {
        manager.notices.collectLatest { event ->
            notice = event
            serial++
            if (event.key == "favorite.removed") {
                withFrameNanos { }
                focus.requestFocus()
            }
            delay(NOTICE_MILLIS)
            notice = null
        }
    }
    // 页面自己有底部容器（管理态的选择栏在它下面），提示对齐列表底部即可
    notice?.let { message ->
        CouliSnackbar(
            message.message(),
            icon = CouliIcons.check.takeIf { message.key == "favorite.removed" },
            announcementId = serial,
            modifier = modifier.padding(CouliSpacing.space3),
        )
    }
}

@Composable
internal fun FavoriteSelectionRow(
    item: DiscoveryItem.Product,
    actions: DiscoveryActions,
    edit: FavoriteEdit,
) {
    val key = item.favoriteKey ?: return
    val manager = actions.manager ?: return
    val checked = key in edit.selected
    val mapped = ProductCardMapper.map(item.card, SearchDraftTexts, purchaseStatus = actions.purchaseStatus(key.platform))
    val card = mapped.data
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .toggleable(checked, enabled = !edit.locked, role = Role.Checkbox) { manager.toggle(key) }
                .padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CouliCheckbox(
                checked = checked,
                onCheckedChange = { manager.toggle(key) },
                enabled = !edit.locked,
                contentDescription = card.title,
                modifier = Modifier.clearAndSetSemantics { },
            )
            ProductThumbnail(card.imageLabel, size = CouliSizes.listThumbnail, imageUrl = card.imageUrl)
            BadgedTitle(card.platformName, card.title, modifier = Modifier.weight(1f), platformCode = card.platformCode)
        }
        // 管理态整行只有勾选入口。金额沿用同一张卡的映射，整行留给价格以兼容大字。
        if (card.priceUnavailableText != null) {
            Text(card.priceUnavailableText.orEmpty(), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        } else {
            card.price?.let { SelectionPrice(it) }
            card.staleNote?.let { Text(it, style = CouliTypography.caption, color = CouliColors.textSecondary) }
        }
    }
}

/** 只有主价和券标签，不带副行（D-10）；预售的标签与说明要跟着价格走（BR-PRICE-22），照常显示。放不下时券标签换到下一行。 */
@Composable
private fun SelectionPrice(price: PriceTagContent) {
    price.presaleLabel?.let { CouliTag(it) }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PriceTagMain(price)
        price.couponAmount?.let {
            CouliTag(SearchDraftTexts.format("coupon.tag", mapOf("amount" to it)), tone = CouliTagTone.SELECTED, wholeNumber = true)
        }
    }
    if (price.presaleLabel != null) Text(PriceTerms.PRESALE_NOTE, style = CouliTypography.caption, color = CouliColors.textSecondary)
}

@Composable
private fun SelectionBar(
    manager: FavoriteManager,
    edit: FavoriteEdit,
    visibleCount: Int,
    blocked: Boolean,
) {
    EndWrapRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundSurface)
                .padding(end = CouliSpacing.space4, top = CouliSpacing.space2, bottom = CouliSpacing.space2),
        start = {
            SelectAll(edit, visibleCount, manager::selectAll)
        },
        end = {
            DeleteButton(edit.selected.size, !blocked && !edit.locked, edit.deleting) { manager.ask() }
        },
    )
}

@Composable
private fun SelectAll(
    edit: FavoriteEdit,
    visibleCount: Int,
    onClick: () -> Unit,
) {
    val state =
        when (edit.selected.size) {
            0 -> ToggleableState.Off
            visibleCount -> ToggleableState.On
            else -> ToggleableState.Indeterminate
        }
    // Android 全选按系统三态读出半选。整行是同一个勾选目标，文字只占实际所需宽度。
    Row(
        modifier =
            Modifier
                .heightIn(min = CouliSizes.touchTarget)
                .triStateToggleable(state, enabled = !edit.locked, role = Role.Checkbox, onClick = onClick)
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        TriStateCheckbox(
            state = state,
            onClick = null,
            enabled = !edit.locked,
            colors =
                CheckboxDefaults.colors(
                    checkedColor = CouliColors.controlChecked,
                    uncheckedColor = CouliColors.borderControl,
                    checkmarkColor = CouliColors.textInverse,
                ),
        )
        Text(
            text("favorites.select_all"),
            style = CouliTypography.body,
            color = if (edit.locked) CouliColors.textSecondary else CouliColors.textPrimary,
        )
    }
}

@Composable
private fun DeleteButton(
    selected: Int,
    enabled: Boolean,
    deleting: Boolean,
    ask: () -> Unit,
) {
    val active = enabled && selected > 0
    val shape = RoundedCornerShape(CouliRadius.button)
    val foreground = if (active) CouliColors.statusErrorText else CouliColors.buttonPrimaryDisabledText
    val background = if (active) CouliColors.backgroundSurface else CouliColors.buttonPrimaryDisabledBackground
    Row(
        modifier =
            Modifier
                .heightIn(min = CouliSizes.touchTarget)
                .clip(shape)
                .background(background)
                .border(CouliSizes.hairline, if (active) foreground else background, shape)
                .clickable(enabled = active, role = Role.Button, onClick = ask)
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        if (deleting) CouliLoading(text("discovery.loading"), size = LoadingSize.SMALL)
        val label = if (selected > 0) count("favorites.delete_n", selected) else text("favorites.delete")
        Text(label, style = CouliTextStyles.bodySemibold, color = foreground)
    }
}
