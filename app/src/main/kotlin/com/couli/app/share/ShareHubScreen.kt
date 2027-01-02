package com.couli.app.share

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.R
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.LookupItem
import com.couli.app.discovery.DiscoveryDraftTexts
import com.couli.app.discovery.DiscoveryPhase
import com.couli.app.discovery.DiscoveryState
import com.couli.app.home.EntryIssues
import com.couli.app.home.FixEntry
import com.couli.app.home.NoticeRow
import com.couli.app.search.SearchDraftTexts
import com.couli.app.share.ShareDraftTexts.text
import com.couli.core.clipboard.ClipboardCandidates
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.clipboard.ParseNoticeAction
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliFilterChip
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.MappedProductCard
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
    LaunchedEffect(hub, limited) { if (!limited) hub.picker.start() }
    key(version) {
        HubLayout(back) {
            ShareIntroduction(access)
            HubCard(text("hub.input_tab")) { ParsePanel(hub, blocked, busy, board.rebateLookup.platforms()) }
            val manage = hub.manage()
            HubCard(
                text("share_hub.from_favorites"),
                end = { if (manage != null) HubLink(text("hub.manage"), manage, Modifier.testTag("hub.manage")) },
            ) { FavoritePanel(hub, limited) }
        }
    }
}

@Composable
private fun HubLayout(
    back: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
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
            content = content,
        )
    }
}

internal const val HUB_MAX_WIDTH = 600

/** 字放得比这还大时，横幅不画插图，并排的东西改成上下排。 */
private const val WIDE_MAX_SCALE = 1.3f

@Composable
internal fun stacked(): Boolean = LocalDensity.current.fontScale > WIDE_MAX_SCALE

@Composable
private fun HubCard(
    title: String,
    end: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        EndWrapRow(
            Modifier.fillMaxWidth(),
            start = {
                Text(
                    title,
                    Modifier.semantics { heading() },
                    style = CouliTextStyles.bodySemibold,
                    color = CouliColors.textPrimary,
                )
            },
            end = end,
        )
        content()
    }
}

/** 文字和箭头，左右不留边，能和标题对齐。 */
@Composable
private fun HubLink(
    label: String,
    tap: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Row(
        modifier
            .clickable(role = Role.Button, onClick = tap)
            .heightIn(min = CouliSizes.touchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textLink)
        Text(label, style = CouliTextStyles.footnoteMedium, color = CouliColors.textLink)
        Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textLink)
    }
}

private class HubShortcut(
    val label: String,
    val icon: ImageVector,
    val tap: () -> Unit,
)

@Composable
private fun ShareIntroduction(access: PromotionAccess) {
    val shortcuts =
        listOfNotNull(
            HubShortcut("hub.orders", CouliIcons.orders, access::orders).takeIf { "OrderList" in access.deps.env.availableRoutes() },
            HubShortcut("hub.earnings", CouliIcons.trend) { access.open("Earnings") }.takeIf { access.allows("Earnings") },
        )
    Column(
        Modifier
            .fillMaxWidth()
            .couliCard()
            .shareBanner()
            .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, top = CouliSpacing.space4),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).padding(bottom = CouliSpacing.space2),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
            ) {
                Text(text("hub.title"), style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
                Hint(text("share_hub.rule_note"))
                access.help("share_rules")?.let { HubLink(text("hub.rules"), it, Modifier.testTag("hub.rules")) }
            }
            if (!stacked()) Image(painterResource(R.drawable.share_flight), null, Modifier.size(96.dp, 88.dp))
        }
        if (shortcuts.isNotEmpty()) {
            HorizontalDivider(color = CouliColors.brandSubtle)
            Shortcuts(shortcuts)
        }
    }
}

@Composable
private fun Shortcuts(items: List<HubShortcut>) {
    if (stacked()) {
        Column(Modifier.fillMaxWidth()) { items.forEach { HubLink(text(it.label), it.tap, Modifier.fillMaxWidth(), it.icon) } }
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        items.forEachIndexed { index, item ->
            if (index > 0) VerticalDivider(Modifier.height(CouliSpacing.space5), color = CouliColors.borderSubtle)
            HubLink(text(item.label), item.tap, Modifier.weight(1f), item.icon)
        }
    }
}

@Composable
private fun TextAction(
    label: String,
    tap: () -> Unit,
) = CouliButton(
    text(label),
    tap,
    variant = CouliButtonVariant.TEXT,
    size = CouliButtonSize.COMPACT,
    textStyle = CouliTextStyles.footnoteMedium,
)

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
        variant = if (desk.items().isEmpty()) CouliButtonVariant.PRIMARY else CouliButtonVariant.SECONDARY,
    )
    ParseFeedback(hub, blocked)
}

/** 识别到的每一件直接【去分享】；分享不了的那一条说清原因，给能改、能搜的路。 */
@Composable
private fun ParseFeedback(
    hub: ShareHub,
    blocked: Boolean,
) {
    val desk = hub.lookup
    if (desk.loading) return
    val several = desk.entries.size > 1
    val sent = desk.entries.any { it.state == ClipboardCandidates.EntryState.READY }
    hub.fixing?.let { FixEntry(desk, it, { hub.fixing = null }, hub::replace) }
    if (several && (desk.response != null || !sent)) {
        EntryIssues(desk, { hub.fixing = it }, hub::searchFor)
        // 一条都没交出去时，上面已经逐条说清
        if (!sent) return
    }
    val items = hub.items()
    if (items.isEmpty() && blocked) Hint(text("error.42901"))
    items.singleOrNull()?.notice?.let { ErrorAnnouncement(it.text, actionFocus = null) }
    items.forEachIndexed { index, item ->
        if (index > 0) CouliDivider()
        ParsedItem(item, hub, several, blocked)
    }
}

@Composable
private fun ParsedItem(
    item: LookupItem,
    hub: ShareHub,
    several: Boolean,
    blocked: Boolean,
) {
    val notice = item.notice
    if (notice == null) {
        item.card?.let { ProductRow(it, hub) }
        return
    }
    val fixable = notice.unrecognized && hub.entryOf(item) != null
    NoticeRow(
        // 只有一件时不显示条号和标题（BR-PRICE-08 细则「无返利不出卡」）
        item = if (several) item else item.copy(number = null, title = null),
        notice = notice,
        blocked = blocked,
        fix = if (fixable) ({ hub.fixing = item.number?.minus(1) }) else null,
    ) { hub.follow(item) }
}

@Composable
private fun FavoritePanel(
    hub: ShareHub,
    limited: Boolean,
) {
    val picker = hub.picker
    val page = picker.page
    if (page == null) {
        if (limited) Hint(text("error.42901")) else TextAction("hub.retry") { picker.more() }
        return
    }
    val loaded = picker.loaded()
    if (loaded.isNotEmpty() || page.phase == DiscoveryPhase.LOADING) FavoritePlatforms(picker.platform) { picker.platform = it }
    val hidden = picker.hidden()
    if (hidden > 0) Hint(DiscoveryDraftTexts.count("favorites.unavailable.notice", hidden))
    val shown = picker.shown()
    if (loaded.isNotEmpty() && shown.isEmpty()) Hint(text("hub.no_match"))
    shown.forEachIndexed { index, card ->
        if (index > 0) CouliDivider()
        ProductRow(card, hub) { picker.view(card) }
    }
    if (limited) Hint(text("error.42901")) else FavoriteFooter(page, hub)
}

/** 四格常驻，只在已加载的收藏里分；没有的再【加载更多】。 */
@Composable
private fun FavoritePlatforms(
    selected: String?,
    select: (String?) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        CouliFilterChip(text("hub.all"), selected == null, { select(null) })
        ClipboardRules.PLATFORMS.forEach { code ->
            CouliFilterChip(
                SearchDraftTexts.text(ProductCardKeys.platform(code)),
                selected == code,
                { select(code) },
                Modifier.testTag("hub.platform.$code"),
            )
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
                TextAction("favorites.go_home", hub.picker::browse)
            }
            if (page.products.any { ProductCardMapper.stale(it.card) }) {
                TextAction("hub.refresh") { hub.picker.more(refresh = true) }
            }
            if (page.nextCursor != null) TextAction("hub.more") { hub.picker.more() }
            if (page.nextCursor == null && hub.picker.loaded().isNotEmpty()) Hint(text("price_basis.general"))
        }

        DiscoveryPhase.LOADING -> {
            Hint(text("hub.loading"))
        }

        else -> {
            Hint(text("hub.error"))
            TextAction("hub.retry") { hub.picker.more() }
        }
    }
}

/** 一件商品：左边图、标题和价格，右边【去分享】。收藏里的点左边看详情（[view]）。 */
@Composable
private fun ProductRow(
    card: JsonObject,
    hub: ShareHub,
    view: (() -> Unit)? = null,
) {
    val mapped = hub.mapped(card)
    val enabled = hub.allowed(card)
    val stacked = stacked()
    Column(Modifier.fillMaxWidth().padding(vertical = CouliSpacing.space2).testTag("hub.product")) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            val open =
                if (view ==
                    null
                ) {
                    Modifier
                } else {
                    Modifier.testTag("hub.detail").clickable(enabled = enabled, role = Role.Button, onClick = view)
                }
            ProductSummary(mapped, Modifier.weight(1f).then(open)) { ProductNote(card, mapped, enabled, hub) }
            if (!stacked) ShareAction(card, mapped, enabled, hub)
        }
        if (stacked) Box(Modifier.align(Alignment.End)) { ShareAction(card, mapped, enabled, hub) }
        if (hub.rejected === card) Hint(text("hub.stale"))
    }
}

@Composable
private fun ProductSummary(
    mapped: MappedProductCard,
    modifier: Modifier = Modifier,
    note: @Composable () -> Unit,
) {
    val data = mapped.data
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        ProductThumbnail(label = data.imageLabel, size = CouliSpacing.space16, imageUrl = data.imageUrl)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            BadgedTitle(data.platformName, data.title, style = CouliTextStyles.footnoteSemibold, platformCode = data.platformCode)
            note()
        }
    }
}

/** 标题下面那一行：现在的价格，或为什么分享不了。 */
@Composable
private fun ProductNote(
    card: JsonObject,
    mapped: MappedProductCard,
    enabled: Boolean,
    hub: ShareHub,
) {
    val price = mapped.data.price
    when {
        mapped.stale -> Hint(text("hub.stale"))
        mapped.priceUnavailable -> Hint(mapped.data.priceUnavailableText.orEmpty())
        !enabled && !hub.supported(card) -> Hint(text("error.30131"))
        !enabled && mapped.buyState != BuyButtonState.RETRY_LATER -> Hint(text("hub.stale"))
        price != null -> PriceTagMain(price, size = PriceTagSize.AI)
    }
}

/** 【去分享】；平台维护或查不到价格时是点不了的「稍后再试」，其他分享不了的不出按钮。 */
@Composable
private fun ShareAction(
    card: JsonObject,
    mapped: MappedProductCard,
    enabled: Boolean,
    hub: ShareHub,
) {
    if (!enabled && (mapped.stale || mapped.buyState != BuyButtonState.RETRY_LATER)) return
    val title = mapped.data.title
    CouliButton(
        if (enabled) text("share_hub.go_share") else mapped.retryLaterText,
        { hub.share(card) },
        // 一屏好几个同名按钮，读屏要分得清是哪一件
        Modifier.testTag("hub.share").semantics { stateDescription = title },
        variant = CouliButtonVariant.TONAL,
        size = CouliButtonSize.COMPACT,
        enabled = enabled,
    )
}
