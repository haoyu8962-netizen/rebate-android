package com.couli.app.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.ClipboardDraftTexts
import com.couli.app.clipboard.LookupItem
import com.couli.app.clipboard.RebateLookup
import com.couli.app.clipboard.canBuyProduct
import com.couli.app.clipboard.canViewProduct
import com.couli.app.search.SearchDraftTexts
import com.couli.core.clipboard.ClipboardCandidates
import com.couli.core.clipboard.ParseNotice
import com.couli.core.clipboard.ParseNoticeAction
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDialog
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTag
import com.couli.core.designsystem.CouliTagTone
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.DisclaimerInfoButton
import com.couli.core.designsystem.DisclaimerKeys
import com.couli.core.designsystem.DisclaimerNoteDialog
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.MappedProductCard
import com.couli.core.designsystem.PriceTagMain
import com.couli.core.designsystem.PriceTagSize
import com.couli.core.designsystem.ProductCardData
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.ProductThumbnail
import com.couli.core.designsystem.RebateTag
import com.couli.core.designsystem.RebateTagSize
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonObject

private const val LINK_LIMIT_KEY = "agent.notice.link_limit"
private const val UNSUPPORTED_KEY = "error.30131"
private const val HALF_TURN = 180f

/** 字放得很大时，价格移到图片下面，占整行宽度。 */
private const val STACKED_FONT_SCALE = 1.3f

// ---------------------------------------------------------------- 只有一条

@Composable
internal fun LookupResult(
    board: AppClipboard,
    desk: RebateLookup,
    item: LookupItem,
    blocked: Boolean,
    onSearch: (String?) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("rebate.row.0")
            .couliCard()
            .padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        val card = item.card
        val notice = item.notice
        if (notice != null) {
            val row = desk.rowAt(0)
            NoticeBlock(notice, blocked || desk.retrying != null) { desk.follow(notice, item, row, onSearch) }
        } else if (card != null) {
            LookupQuote(board, desk, card)
        }
    }
}

@Composable
private fun LookupQuote(
    board: AppClipboard,
    desk: RebateLookup,
    card: JsonObject,
) {
    // 商品没变、只是平台购买状态变了，也要按新状态重画
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    val mapped = version.let { board.mapped(card) }
    val data = mapped.data
    if (!mapped.priceUnavailable) RebateHeadline(data)
    val open = { desk.viewCard(card) }
    val live = board.canViewProduct(card)
    LookupProduct(data, "rebate.product.0", live, showRebate = false) { open() }
    CouliButton(
        if (live) RebateCopy.DETAIL else mapped.retryLaterText,
        { open() },
        Modifier.fillMaxWidth().testTag("rebate.open"),
        enabled = live,
    )
}

/** 预估返利放在最前面；右边的 i 说明价格和返利怎么算。 */
@Composable
private fun RebateHeadline(data: ProductCardData) {
    var explained by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    EndWrapRow(
        Modifier.fillMaxWidth(),
        start = { RebateTag(data.displayedRebate, size = RebateTagSize.LARGE) },
        end = {
            if (data.disclaimer.isNotEmpty()) {
                DisclaimerInfoButton(
                    label = data.infoLabel,
                    expanded = false,
                    onToggle = { explained = true },
                    modifier = Modifier.testTag("rebate.explain").couliFocusTarget(focus),
                )
            }
        },
    )
    if (explained) {
        DisclaimerNoteDialog(
            title = SearchDraftTexts.text("card.disclaimer_title"),
            lines = data.disclaimer,
            closeText = SearchDraftTexts.text("card.disclaimer_close"),
            onDismiss = { explained = false },
            restoreFocusTo = focus,
        )
    }
}

/** 图 + 平台与标题 + 价格与券，整行打开详情。金额只用商品卡映射给出的。 */
@Composable
private fun LookupProduct(
    data: ProductCardData,
    tag: String,
    live: Boolean,
    showRebate: Boolean,
    open: () -> Unit,
) {
    val stacked = LocalDensity.current.fontScale > STACKED_FONT_SCALE
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clickable(enabled = live, role = Role.Button, onClickLabel = RebateCopy.DETAIL, onClick = open)
            .heightIn(min = CouliSizes.touchTarget)
            .padding(vertical = CouliSpacing.space2),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            ProductThumbnail(data.imageLabel, size = CouliSpacing.space16, imageUrl = data.imageUrl)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                BadgedTitle(data.platformName, data.title, style = CouliTextStyles.footnoteSemibold, platformCode = data.platformCode)
                if (!stacked) LookupPrice(data, showRebate)
            }
            if (live) {
                Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textSecondary)
            }
        }
        if (stacked) LookupPrice(data, showRebate)
    }
}

@Composable
private fun LookupPrice(
    data: ProductCardData,
    showRebate: Boolean,
) {
    if (data.priceUnavailable) {
        Text(data.priceUnavailableText.orEmpty(), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        return
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        data.price?.let { price ->
            PriceTagMain(price, size = PriceTagSize.AI)
            price.couponAmount?.let {
                CouliTag(SearchDraftTexts.format("coupon.tag", mapOf("amount" to it)), tone = CouliTagTone.SELECTED)
            }
        }
    }
    if (showRebate) RebateTag(data.displayedRebate)
    data.staleNote?.let { Text(it, style = CouliTypography.caption, color = CouliColors.textSecondary) }
}

/** 不出卡的那一句，占一整块。能重试或能换个办法找的用警示图标，商品本身没有返利或下架的只是说明。 */
@Composable
private fun NoticeBlock(
    notice: ParseNotice,
    blocked: Boolean,
    act: () -> Unit,
) {
    val action = notice.action
    if (action == null || action == ParseNoticeAction.SEARCH_SIMILAR) {
        ErrorAnnouncement(notice.text, actionFocus = null)
        EmptyState(
            title = notice.text,
            icon = CouliIcons.info,
            action = action?.let { StateAction(it.label(), onClick = act) },
        )
    } else {
        ErrorState(
            title = notice.text,
            message = notice.detail,
            retry = StateAction(action.label(), enabled = action != ParseNoticeAction.RETRY || !blocked, primary = true, onClick = act),
            actionModifier = Modifier.testTag("rebate.next"),
        )
    }
}

// ---------------------------------------------------------------- 一次几条

@Composable
internal fun LookupList(
    board: AppClipboard,
    desk: RebateLookup,
    items: List<LookupItem>,
    blocked: Boolean,
    onSearch: (String?) -> Unit,
) {
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    val cards = items.filter { it.notice == null }.mapNotNull { it.card }
    Column(
        Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        if (cards.isNotEmpty()) {
            Text(
                RebateEntryCopy.found(cards.size),
                Modifier.semantics { heading() },
                style = CouliTextStyles.bodySemibold,
                color = CouliColors.textPrimary,
            )
            Text(RebateCopy.PICK_ONE, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        }
        items.forEachIndexed { index, item ->
            if (index > 0) CouliDivider()
            Column(Modifier.fillMaxWidth().testTag("rebate.row.$index")) {
                val card = item.card
                val notice = item.notice
                if (notice != null) {
                    val row = desk.rowAt(index)
                    val retry = RowRetry(row != null, desk.retrying?.let { it == index })
                    NoticeRow(item, notice, blocked, retry = retry) { desk.follow(notice, item, row, onSearch) }
                } else if (card != null) {
                    val mapped = version.let { board.mapped(card) }
                    val live = board.canViewProduct(card)
                    LookupProduct(mapped.data, "rebate.product.$index", live, showRebate = true) { desk.viewCard(card) }
                    if (!board.canBuyProduct(card)) RetryLater(mapped.retryLaterText)
                }
            }
        }
        BasisNote(cards.map { board.mapped(it).data })
    }
}

/** 现在买不了的那一件（查不到价格，或平台维护中）：按钮点不了，只说稍后再试（BR-PRICE-01）。 */
@Composable
private fun RetryLater(text: String) =
    CouliButton(text, {}, variant = CouliButtonVariant.SECONDARY, size = CouliButtonSize.COMPACT, enabled = false)

/** 列表底部的价格口径，一屏一句（BR-PRICE-03）；没有显示价格的卡就不出。 */
@Composable
private fun BasisNote(cards: List<ProductCardData>) {
    val keys = cards.filter { it.price != null && !it.priceUnavailable }.map { it.disclaimerKeys }
    DisclaimerKeys.listFooterPriceKey(keys)?.let(DisclaimerKeys::text)?.let {
        Text(it, style = CouliTypography.caption, color = CouliColors.textSecondary)
    }
}

/** 一行的【重试】：[allowed] 为 false 时说不清是提交的哪一条，不给；[running] 是这一行（true）或别的行（false）正在重新查。 */
internal class RowRetry(
    val allowed: Boolean = true,
    val running: Boolean? = null,
)

/** 几条一起查时，不出卡的那一条占一行；带上第几条和取得到的标题，好分清是哪一件。给了 [fix] 就在旁边多一个【修改】。 */
@Composable
internal fun NoticeRow(
    item: LookupItem,
    notice: ParseNotice,
    blocked: Boolean,
    fix: (() -> Unit)? = null,
    retry: RowRetry = RowRetry(),
    act: () -> Unit,
) {
    Column(Modifier.padding(vertical = CouliSpacing.space2), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        item.number?.let {
            Text(RebateCopy.resultNumber(it), style = CouliTextStyles.captionMedium, color = CouliColors.textSecondary)
        }
        item.title?.let {
            Text(
                it,
                style = CouliTypography.footnote,
                color = CouliColors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val sentence = listOfNotNull(notice.text, notice.detail).joinToString("\n")
        Text(sentence, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        val action = notice.action.takeUnless { it == ParseNoticeAction.RETRY && !retry.allowed }
        if (action == null && fix == null) return@Column
        FlowRow(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            if (action != null) {
                val retries = action == ParseNoticeAction.RETRY
                CouliButton(
                    action.label(),
                    act,
                    Modifier.testTag("rebate.next"),
                    variant = CouliButtonVariant.SECONDARY,
                    size = CouliButtonSize.COMPACT,
                    enabled = !retries || (!blocked && retry.running != false),
                    loading = retries && retry.running == true,
                    loadingDescription = RebateCopy.PROGRESS,
                )
            }
            if (fix != null) EntryAction(RebateCopy.FIX, item.number?.let(RebateCopy::resultNumber), "rebate.fix.${item.number ?: 1}", fix)
        }
    }
}

/** 交了几条、哪条重复、哪条认不出。改一条只动那一条的原文。 */
@Composable
internal fun BatchSummary(
    desk: RebateLookup,
    open: Boolean,
    toggle: () -> Unit,
    onSearch: (String?) -> Unit,
) {
    EndWrapRow(
        Modifier.fillMaxWidth(),
        start = {
            Text(
                RebateEntryCopy.submitted(desk.entries.size),
                Modifier.semantics { heading() },
                style = CouliTextStyles.bodySemibold,
                color = CouliColors.textPrimary,
            )
        },
        end = { SourceToggle(open, toggle) },
    )
    var fixing by remember(desk.response) { mutableStateOf<Int?>(null) }
    EntryIssues(desk, { fixing = it }) { onSearch(desk.nameIn(it)) }
    fixing?.let { FixEntry(desk, it, { fixing = null }, desk::replace) }
}

/** 重复、认不出、平台关着的是第几条，各给能走的路；超过条数另说一句。查返利页和分享赚共用。 */
@Composable
internal fun EntryIssues(
    desk: RebateLookup,
    fix: (Int) -> Unit,
    search: (ClipboardCandidates.Entry) -> Unit,
) {
    val odd = desk.entries.withIndex().filter { it.value.stateText() != null }
    if (odd.isNotEmpty()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(CouliColors.brandSubtle, RoundedCornerShape(CouliRadius.button))
                .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space1),
        ) {
            odd.forEach { (index, entry) -> EntryRow(index, entry, { fix(index) }) { search(entry) } }
        }
    }
    if (desk.truncated) {
        Text(
            DefaultTexts.text(LINK_LIMIT_KEY).orEmpty(),
            Modifier.testTag("rebate.limit"),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
        )
    }
}

/** 改第 [index] 条：只拿出它自己的那一段原文，改完只换这一段。 */
@Composable
internal fun FixEntry(
    desk: RebateLookup,
    index: Int,
    close: () -> Unit,
    save: (ClipboardCandidates.Entry, String) -> Unit,
) {
    val entry = desk.entries.getOrNull(index) ?: return
    FixDialog(index + 1, entry.text, close) { save(entry, it) }
}

@Composable
private fun SourceToggle(
    open: Boolean,
    toggle: () -> Unit,
) {
    Row(
        Modifier
            .testTag("rebate.source")
            .clickable(role = Role.Button, onClick = toggle)
            .semantics { stateDescription = if (open) RebateCopy.COLLAPSE else RebateCopy.EXPAND }
            .heightIn(min = CouliSizes.touchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Text(RebateCopy.SHOW_SOURCE, style = CouliTextStyles.footnoteMedium, color = CouliColors.brandEmphasis)
        Icon(
            CouliIcons.chevronDown,
            null,
            Modifier.size(CouliSizes.iconSmall).rotate(if (open) HALF_TURN else 0f),
            tint = CouliColors.brandEmphasis,
        )
    }
}

@Composable
private fun EntryRow(
    index: Int,
    entry: ClipboardCandidates.Entry,
    fix: () -> Unit,
    search: () -> Unit,
) {
    val number = RebateCopy.resultNumber(index + 1)
    EndWrapRow(
        Modifier.fillMaxWidth().heightIn(min = CouliSpacing.space10).testTag("rebate.entry.${index + 1}"),
        start = {
            Text(
                RebateEntryCopy.entryState(index + 1, entry.stateText().orEmpty()),
                style = CouliTypography.footnote,
                color = CouliColors.textPrimary,
            )
        },
        end = {
            FlowRow(horizontalArrangement = Arrangement.End) {
                if (entry.state == ClipboardCandidates.EntryState.UNSUPPORTED) {
                    EntryAction(ParseNoticeAction.SEARCH_BY_NAME.label(), number, "rebate.entry.search.${index + 1}", search)
                }
                if (entry.state != ClipboardCandidates.EntryState.DUPLICATE) {
                    EntryAction(RebateCopy.FIX, number, "rebate.fix.${index + 1}", fix)
                }
            }
        },
    )
}

@Composable
private fun EntryAction(
    text: String,
    number: String?,
    tag: String,
    act: () -> Unit,
) = CouliButton(
    text,
    act,
    Modifier.testTag(tag).semantics { if (number != null) stateDescription = number },
    variant = CouliButtonVariant.TEXT,
    size = CouliButtonSize.COMPACT,
)

@Composable
private fun FixDialog(
    number: Int,
    source: String,
    close: () -> Unit,
    save: (String) -> Unit,
) {
    var draft by remember { mutableStateOf(source) }
    val title = RebateEntryCopy.fixTitle(number)
    CouliDialog(
        title = title,
        confirmText = RebateCopy.CONFIRM,
        onConfirm = {
            save(draft)
            close()
        },
        onDismissRequest = close,
        dismissText = RebateCopy.CANCEL,
        confirmEnabled = draft.isNotBlank(),
        confirmTag = "rebate.fix.confirm",
        body = {
            CouliTextField(
                draft,
                { draft = it },
                Modifier.fillMaxWidth().testTag("rebate.fix.input"),
                clearLabel = RebateCopy.CLEAR,
                singleLine = false,
                accessibilityLabel = title,
            )
        },
    )
}

// ---------------------------------------------------------------- 共用

internal fun AppClipboard.mapped(card: JsonObject): MappedProductCard =
    ProductCardMapper.map(card, SearchDraftTexts, purchaseStatus = purchaseStatusOf(card))

/** 能查的、超过条数的不单独说（超过条数另有一句）。 */
private fun ClipboardCandidates.Entry.stateText(): String? =
    when (state) {
        ClipboardCandidates.EntryState.DUPLICATE -> RebateCopy.DUPLICATE
        ClipboardCandidates.EntryState.UNRECOGNIZED -> RebateCopy.UNKNOWN
        ClipboardCandidates.EntryState.UNSUPPORTED -> DefaultTexts.text(UNSUPPORTED_KEY)
        ClipboardCandidates.EntryState.READY, ClipboardCandidates.EntryState.OVER_LIMIT -> null
    }

internal fun ParseNoticeAction.label(): String =
    when (this) {
        ParseNoticeAction.SEARCH_BY_NAME -> ClipboardDraftTexts.text("clipboard.search_by_name")
        ParseNoticeAction.SEARCH_SIMILAR -> DefaultTexts.text("btn.search_similar").orEmpty()
        ParseNoticeAction.RETRY -> DefaultTexts.text("state.retry").orEmpty()
    }

/** [row]：画这颗按钮时那一行的身份（[RebateLookup.rowAt]）。 */
private fun RebateLookup.follow(
    notice: ParseNotice,
    item: LookupItem,
    row: RebateLookup.RowId?,
    onSearch: (String?) -> Unit,
) {
    when (notice.action) {
        ParseNoticeAction.SEARCH_BY_NAME -> if (item.unbuyable) searchByName(item) else onSearch(item.prefill)
        ParseNoticeAction.SEARCH_SIMILAR -> searchSimilar(item)
        ParseNoticeAction.RETRY -> if (row != null) retry(row)
        null -> Unit
    }
}
