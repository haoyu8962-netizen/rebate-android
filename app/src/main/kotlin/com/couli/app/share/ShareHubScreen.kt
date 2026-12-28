package com.couli.app.share

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.R
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.ClipboardDraftTexts
import com.couli.app.discovery.DiscoveryDraftTexts
import com.couli.app.discovery.DiscoveryItem
import com.couli.app.discovery.DiscoveryPhase
import com.couli.app.discovery.DiscoveryState
import com.couli.app.discovery.value
import com.couli.app.search.SearchDraftTexts
import com.couli.app.share.ShareDraftTexts.text
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFilterChip
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.PlatformIcon
import com.couli.core.designsystem.PlatformIconSize
import com.couli.core.designsystem.PriceTagMain
import com.couli.core.designsystem.PriceTagSize
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.ProductThumbnail
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.memberCanvas
import com.couli.core.designsystem.shareBanner
import kotlinx.serialization.json.JsonObject

@Composable
internal fun ShareHubRoute(
    access: PromotionAccess,
    board: AppClipboard,
    share: AppShare,
    back: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val hub = remember(access, board, share) { ShareHub(board, access, scope, share) }
    DisposableEffect(hub) { onDispose { hub.close() } }
    val blocked by board.blocked.collectAsStateWithLifecycle()
    val busy by board.busy.collectAsStateWithLifecycle()
    val limited by access.deps.gates.discovery.blocked
        .collectAsStateWithLifecycle()
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    key(version) {
        HubLayout(
            back,
            {
                // 两个入口都可见。仅手动展开收藏时请求列表，切换来源仍由原选择器撤销旧勾选。
                PickerCard(
                    title = text("hub.input_tab"),
                    active = hub.tab == 0,
                    action = text("hub.show_input"),
                    open = { hub.switch(0) },
                ) {
                    ParsePanel(hub, blocked, busy, board.rebateLookup.platforms())
                }
                PickerCard(
                    title = text("share_hub.from_favorites"),
                    active = hub.tab == 1,
                    action = text("hub.show_favorites"),
                    open = {
                        focus.clearFocus()
                        hub.switch(1)
                    },
                ) {
                    FavoritePanel(hub, limited)
                }
            },
            {
                if (hub.selected != null) {
                    CouliButton(
                        text(if (hub.tab == 1) "share_hub.go_share" else "hub.generate"),
                        hub::generate,
                        Modifier.fillMaxWidth().testTag("hub.generate"),
                        enabled = hub.selected?.let(hub::allowed) == true,
                    )
                }
                if (hub.rejected) Hint(text("hub.stale"))
            },
            {
                access.help("share_rules")?.let { Shortcut("hub.full_rules", it) }
                if ("OrderList" in access.deps.env.availableRoutes()) Shortcut("hub.orders", access::orders)
                if (access.allows("Earnings")) Shortcut("hub.earnings") { access.open("Earnings") }
            },
        )
    }
}

@Composable
private fun HubLayout(
    back: () -> Unit,
    picker: @Composable () -> Unit,
    action: @Composable () -> Unit,
    shortcuts: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .memberCanvas()
            .safeDrawingPadding()
            .imePadding(),
    ) {
        NavBar(text("share_hub.title"), text("share.page.back"), back)
        Column(
            Modifier
                .weight(1f)
                .align(Alignment.CenterHorizontally)
                .widthIn(max = HUB_MAX_WIDTH.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(CouliSpacing.space4),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            ShareIntroduction(shortcuts)
            picker()
        }
        Column(
            Modifier
                .align(Alignment.CenterHorizontally)
                .widthIn(max = HUB_MAX_WIDTH.dp)
                .fillMaxWidth()
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        ) { action() }
    }
}

private const val HUB_MAX_WIDTH = 600
private const val ILLUSTRATION_MAX_SCALE = 1.3f

@Composable
private fun PickerCard(
    title: String,
    active: Boolean,
    action: String,
    open: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .couliCard()
            .then(if (active) Modifier else Modifier.clickable(role = Role.Button, onClick = open))
            .padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                Modifier.weight(1f).semantics { heading() },
                style = CouliTextStyles.bodySemibold,
                color = CouliColors.textPrimary,
            )
            if (!active) {
                Text(action, style = CouliTextStyles.footnoteMedium, color = CouliColors.textLink)
                Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textLink)
            }
        }
        if (active) content()
    }
}

@Composable
private fun ShareIntroduction(shortcuts: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .couliCard()
            .shareBanner()
            .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, top = CouliSpacing.space4),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                Text(text("hub.title"), style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
                Hint(text("share_hub.rule_note"))
                Shortcut(if (expanded) "hub.less" else "hub.rules") { expanded = !expanded }
            }
            if (LocalDensity.current.fontScale <= ILLUSTRATION_MAX_SCALE) {
                Image(painterResource(R.drawable.share_flight), null, Modifier.size(96.dp, 88.dp))
            }
        }
        if (expanded) Hint(text("hub.details"))
        HorizontalDivider(color = CouliColors.brandSubtle)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) { shortcuts() }
    }
}

@Composable
private fun Shortcut(
    label: String,
    tap: () -> Unit,
) {
    val icon =
        when (label) {
            "hub.orders" -> CouliIcons.orders
            "hub.earnings" -> CouliIcons.trend
            "hub.full_rules" -> CouliIcons.info
            else -> null
        }
    CouliButton(
        text(label),
        tap,
        variant = CouliButtonVariant.TEXT,
        size = CouliButtonSize.COMPACT,
        leadingIcon = icon,
        leadingIconSize = CouliSizes.iconSmall,
        textStyle = CouliTextStyles.footnoteMedium,
    )
}

@Composable
private fun Hint(message: String) {
    Text(message, style = CouliTypography.footnote, color = CouliColors.textSecondary)
}

@Composable
private fun PasteField(
    hub: ShareHub,
    enabled: Boolean,
) {
    val desk = hub.lookup
    CouliTextField(
        value = desk.input,
        onValueChange = hub::edit,
        modifier = Modifier.fillMaxWidth().testTag("hub.input"),
        placeholder = text("share_hub.paste_hint"),
        accessibilityLabel = text("hub.input_tab"),
        clearLabel = text("hub.clear"),
        singleLine = false,
        multilineMinLines = 2,
        mutedSurface = true,
        trailing = {
            CouliButton(
                text("share_hub.paste"),
                hub::paste,
                Modifier.testTag("hub.paste"),
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                enabled = enabled,
                leadingIcon = CouliIcons.copy,
                leadingIconSize = CouliSizes.iconSmall,
            )
        },
    )
    if (hub.emptyClip) Hint(text("hub.empty_clip"))
}

@Composable
private fun SupportedPlatforms(shops: List<String>) {
    if (shops.isNotEmpty()) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text("hub.supported"), style = CouliTypography.caption, color = CouliColors.textSecondary)
            shops.forEach { code ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                    PlatformIcon(code, size = PlatformIconSize.FILTER)
                    Text(
                        SearchDraftTexts.text(ProductCardKeys.platform(code)),
                        style = CouliTypography.caption,
                        color = CouliColors.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ParsePanel(
    hub: ShareHub,
    blocked: Boolean,
    busy: Boolean,
    shops: List<String>,
) {
    val desk = hub.lookup
    val focus = LocalFocusManager.current
    PasteField(hub, !blocked && !busy && !desk.loading)
    if (desk.input.isBlank()) SupportedPlatforms(shops)
    CouliButton(
        text("hub.parse"),
        {
            focus.clearFocus()
            hub.submit()
        },
        Modifier.fillMaxWidth().testTag("hub.parse"),
        enabled = desk.input.isNotBlank() && !busy && !blocked,
        loading = desk.loading,
        loadingDescription = text("hub.loading"),
        variant = if (desk.rows().isEmpty()) CouliButtonVariant.PRIMARY else CouliButtonVariant.SECONDARY,
    )
    ParseFeedback(hub, blocked)
}

@Composable
private fun ParseFeedback(
    hub: ShareHub,
    blocked: Boolean,
) {
    val desk = hub.lookup
    val warning = if (blocked) "error.42901" else desk.messageKey ?: desk.response?.textKey
    if (warning != null) {
        Hint(ClipboardDraftTexts.text(warning).ifBlank { text("hub.error") })
    } else if (desk.input.isNotBlank()) {
        Hint(text(if (desk.duplicateCount > 0) "hub.dedup" else "hub.limit"))
    }
    desk.rows().forEach { row ->
        val card = row.card
        if (card != null && row.errorCode == null) {
            ProductChoice(card, hub)
        } else {
            Hint(ClipboardDraftTexts.text("error.${row.errorCode}").ifBlank { text("hub.stale") })
        }
    }
}

@Composable
private fun FavoritePanel(
    hub: ShareHub,
    limited: Boolean,
) {
    val page = hub.picker.page
    if (page == null) {
        if (limited) Hint(text("error.42901")) else Shortcut("hub.retry") { hub.picker.more() }
        return
    }
    var filter by remember { mutableStateOf("") }
    val visible = page.products
    val platforms = visible.mapNotNull { it.card.value("platform") }.distinct()
    var shop by remember { mutableStateOf<String?>(null) }
    val active = shop?.takeIf { it in platforms && platforms.size > 1 }
    if (platforms.size > 1) {
        FavoritePlatforms(platforms, active) {
            shop = it
            hub.select(null)
        }
    }
    if (visible.isEmpty() && page.unavailable.isNotEmpty()) {
        Hint(DiscoveryDraftTexts.count("favorites.unavailable.notice", page.unavailable.size))
    }
    if (visible.isNotEmpty()) {
        CouliTextField(
            value = filter,
            onValueChange = {
                filter = it
                hub.select(null)
            },
            modifier = Modifier.fillMaxWidth().testTag("hub.filter"),
            placeholder = text("hub.filter"),
            clearLabel = text("hub.clear"),
        )
    }
    FilteredFavorites(visible, filter.trim(), active, hub)
    if (limited) Hint(text("error.42901")) else FavoriteFooter(page, hub)
}

@Composable
private fun FilteredFavorites(
    visible: List<DiscoveryItem.Product>,
    filter: String,
    active: String?,
    hub: ShareHub,
) {
    val matches = visible.filter { it.matchesFavorite(filter, active) }
    if (visible.isNotEmpty() && matches.isEmpty() && filter.isNotBlank()) Hint(text("hub.no_match"))
    matches.forEachIndexed { index, item ->
        if (index > 0) HorizontalDivider(color = CouliColors.borderSubtle)
        ProductChoice(item.card, hub)
    }
}

private fun DiscoveryItem.Product.matchesFavorite(
    query: String,
    platform: String?,
): Boolean =
    (platform == null || card.value("platform") == platform) &&
        card.value("title").orEmpty().contains(query, ignoreCase = true)

/** 只按当前已加载的收藏分组，翻页、搜索或改平台时沿用原商品有效性检查。 */
@Composable
private fun FavoritePlatforms(
    platforms: List<String>,
    selected: String?,
    select: (String?) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        CouliFilterChip(text("hub.all"), selected == null, { select(null) })
        platforms.forEach { code ->
            CouliFilterChip(SearchDraftTexts.text(ProductCardKeys.platform(code)), selected == code, { select(code) })
        }
    }
}

@Composable
private fun FavoriteFooter(
    page: DiscoveryState,
    hub: ShareHub,
) {
    when (page.phase) {
        DiscoveryPhase.READY -> {
            if (page.items.isEmpty()) {
                Hint(text("share_hub.favorites_empty"))
                Shortcut("favorites.go_home", hub.picker::browse)
            }
            if (page.products.any { ProductCardMapper.stale(it.card) }) {
                Shortcut("hub.refresh") { hub.picker.more(refresh = true) }
            }
            if (page.nextCursor != null) Shortcut("hub.more") { hub.picker.more() }
            if (page.nextCursor == null && page.products.isNotEmpty()) Hint(text("price_basis.general"))
        }

        DiscoveryPhase.LOADING -> {
            Hint(text("hub.loading"))
        }

        else -> {
            Hint(text("hub.error"))
            Shortcut("hub.retry") { hub.picker.more() }
        }
    }
}

@Composable
private fun ProductChoice(
    card: JsonObject,
    hub: ShareHub,
) {
    val selected = hub.selected === card
    val enabled = hub.allowed(card)
    val data = ProductCardMapper.map(card, SearchDraftTexts).data
    val favorite = hub.tab == 1
    val choice = Modifier.testTag("hub.choice").selectable(selected, enabled, Role.RadioButton) { hub.select(card) }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (favorite) Modifier else choice)
            .padding(vertical = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        val detail =
            if (favorite) {
                Modifier.testTag("hub.detail").clickable(enabled = enabled, role = Role.Button) { hub.picker.view(card) }
            } else {
                Modifier
            }
        Row(
            Modifier.weight(1f).then(detail),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            ProductThumbnail(label = data.imageLabel, size = CouliSpacing.space16, imageUrl = data.imageUrl)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                BadgedTitle(data.platformName, data.title, style = CouliTextStyles.footnoteSemibold, platformCode = data.platformCode)
                when {
                    ProductCardMapper.stale(card) -> Hint(data.staleNote ?: text("hub.stale"))
                    !enabled -> Hint(text("hub.invalid"))
                    data.price != null -> data.price?.let { PriceTagMain(it, size = PriceTagSize.AI) }
                    else -> data.priceUnavailableText?.let { Hint(it) }
                }
            }
        }
        if (enabled) ChoicePill(selected, if (favorite) choice else Modifier)
    }
}

@Composable
private fun ChoicePill(
    selected: Boolean,
    modifier: Modifier,
) {
    Box(
        modifier.heightIn(min = CouliSizes.touchTarget).widthIn(min = CouliSizes.touchTarget),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text(if (selected) "hub.picked" else "hub.pick"),
            Modifier
                .background(
                    if (selected) CouliColors.buttonPrimaryDefaultBackground else CouliColors.brandSubtle,
                    RoundedCornerShape(CouliRadius.pill),
                ).padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space2),
            style = CouliTextStyles.footnoteMedium,
            color = if (selected) CouliColors.buttonPrimaryDefaultText else CouliColors.brandEmphasis,
        )
    }
}
