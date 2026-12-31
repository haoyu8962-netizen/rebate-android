package com.couli.app.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.ClipboardDraftTexts
import com.couli.app.clipboard.RebateLookup
import com.couli.app.clipboard.RebatePage
import com.couli.app.clipboard.canViewProduct
import com.couli.app.search.SearchDraftTexts
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.PriceTagMain
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.RebateKind
import com.couli.core.designsystem.RebateTag
import com.couli.core.designsystem.couliCard
import com.couli.core.network.ResultSignals
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val workspaceWidth = 600.dp
private const val NO_REBATE_KEY = "no_rebate.notice"
private const val SIMILAR_KEY = "btn.search_similar"
private const val LINK_LIMIT_KEY = "agent.notice.link_limit"
private const val OFF_SHELF_KEY = "error.30141"
private const val OFF_SHELF = "off_shelf"

@Composable
internal fun RebateWorkspace(
    board: AppClipboard,
    onSearch: () -> Unit,
    onHelp: () -> Unit,
    onOrders: (() -> Unit)? = null,
    onLedger: (() -> Unit)? = null,
) {
    val desk = board.rebateLookup
    val page = desk.page ?: return
    val prompt by board.prompt.collectAsStateWithLifecycle()
    val result by board.result.collectAsStateWithLifecycle()
    // 从购物 App 分享回来等情形：提示在首页上，课程页不能盖住它
    LaunchedEffect(prompt?.id, result?.id) { desk.makeWay(prompt, result) }
    LifecycleResumeEffect(desk) {
        desk.returned()
        onPauseOrDispose {}
    }
    BackHandler(onBack = desk::back)
    val title =
        when (page) {
            RebatePage.LOOKUP -> RebateCopy.CHECK
            RebatePage.GUIDE -> RebateCopy.GUIDE
            RebatePage.LESSON -> ClipboardRules.displayNameOf(desk.platform.orEmpty())
            RebatePage.CHAPTER -> RebateCopy.chapterTitle((desk.chapter ?: 0) + 1)
        }
    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = workspaceWidth)
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            NavBar(title, RebateCopy.BACK, desk::back, handleSystemBack = false)
            key(page, desk.chapter.takeIf { page == RebatePage.CHAPTER }) {
                val scroll = remember { ScrollState(desk.savedPosition(page)) }
                DisposableEffect(scroll) {
                    onDispose { desk.savePosition(page, scroll.value) }
                }
                Column(
                    Modifier.verticalScroll(scroll).padding(CouliSpacing.space4),
                    verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                ) {
                    when (page) {
                        RebatePage.LOOKUP -> RebateInput(board, onSearch)
                        RebatePage.GUIDE -> RebateGuide(board, onHelp)
                        RebatePage.CHAPTER -> RebateChapter(board, onOrders, onLedger)
                        RebatePage.LESSON -> desk.platform?.let { ShoppingSteps(desk, it) }
                    }
                }
            }
        }
    }
}

private fun RebateLookup.savedPosition(page: RebatePage): Int =
    when (page) {
        RebatePage.LOOKUP -> position
        RebatePage.GUIDE -> guidePosition
        else -> 0
    }

/** 查询页只在被别的页面盖住时记；目录打开某一课时也要记，回来停在原处。整个关掉就不记。 */
private fun RebateLookup.savePosition(
    from: RebatePage,
    value: Int,
) {
    if (from == RebatePage.LOOKUP && page == from) position = value
    if (from == RebatePage.GUIDE && page != null) guidePosition = value
}

@Composable
private fun RebateInput(
    board: AppClipboard,
    onSearch: () -> Unit,
) {
    val desk = board.rebateLookup
    val blocked by board.blocked.collectAsStateWithLifecycle()
    val busy by board.busy.collectAsStateWithLifecycle()
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    val available = desk.input.isNotBlank() && !busy && !blocked
    val focus = LocalFocusManager.current
    RebateField(board, !busy && !blocked && !desk.loading)
    CouliButton(
        if (desk.response == null && desk.messageKey == null) RebateCopy.CHECK else RebateCopy.AGAIN,
        {
            // 收起键盘，结果才不会被挡在键盘后面
            focus.clearFocus()
            desk.submit()
        },
        Modifier.fillMaxWidth().testTag("rebate.submit"),
        enabled = available,
        loading = desk.loading,
        loadingDescription = RebateCopy.PROGRESS,
    )
    if (!desk.loading) {
        RebateStatus(desk, blocked)
        key(version) { RebateResults(board) }
        CouliButton(
            ClipboardDraftTexts.text("clipboard.search_by_name"),
            onSearch,
            Modifier.fillMaxWidth(),
            variant = CouliButtonVariant.TEXT,
        )
    }
}

@Composable
private fun RebateField(
    board: AppClipboard,
    canPaste: Boolean,
) {
    val desk = board.rebateLookup
    var emptyClip by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        val title = desk.platform?.let { ClipboardRules.displayNameOf(it) + RebateCopy.PLATFORM_LINK } ?: RebateCopy.SOURCE
        Text(title, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
        CouliTextField(
            value = desk.input,
            onValueChange = {
                emptyClip = false
                desk.edit(it)
            },
            modifier = Modifier.fillMaxWidth().testTag("rebate.input"),
            placeholder = RebateCopy.INPUT,
            clearLabel = RebateCopy.CLEAR,
            singleLine = false,
            multilineMinLines = 3,
            mutedSurface = true,
            trailing = {
                CouliButton(
                    RebateCopy.PASTE,
                    {
                        val value = board.pasteForRebate()
                        emptyClip = value == null
                        if (value != null) desk.edit(value)
                    },
                    Modifier.testTag("rebate.paste"),
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                    enabled = canPaste,
                    leadingIcon = CouliIcons.copy,
                    leadingIconSize = CouliSizes.iconSmall,
                )
            },
        )
        if (emptyClip) Text(RebateCopy.EMPTY_CLIP, style = CouliTypography.footnote, color = CouliColors.textSecondary)
    }
}

@Composable
private fun RebateStatus(
    desk: RebateLookup,
    blocked: Boolean,
) {
    val action = desk.response
    val error = if (blocked) "error.42901" else desk.messageKey ?: action?.textKey
    val label =
        when {
            error != null -> {
                val message = ClipboardDraftTexts.text(error).ifBlank { RebateCopy.FAILED }
                if (action?.showTrace6 == true) ResultSignals.withTrace6(message, action.traceId) else message
            }

            action == null -> {
                RebateCopy.LOOKUP_HELP
            }

            else -> {
                RebateCopy.summary(desk.submittedCount, desk.rows().size, desk.duplicateCount)
            }
        }
    Text(label, style = CouliTypography.footnote, color = CouliColors.textSecondary)
    if (desk.truncated && error == null) {
        Text(
            DefaultTexts.text(LINK_LIMIT_KEY).orEmpty(),
            Modifier.testTag("rebate.limit"),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
        )
    }
}

@Composable
private fun RebateResults(board: AppClipboard) {
    board.rebateLookup.rows().forEachIndexed { index, row ->
        val card = row.card
        Column(
            Modifier
                .fillMaxWidth()
                .testTag("rebate.row.$index")
                .couliCard()
                .padding(CouliSpacing.space4),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            if (board.rebateLookup.submittedCount > 1) {
                Text(RebateCopy.resultNumber(index + 1), style = CouliTextStyles.footnoteSemibold, color = CouliColors.textSecondary)
            }
            if (card == null || row.errorCode != null) {
                val message = ClipboardDraftTexts.text("error.${row.errorCode}").ifBlank { RebateCopy.FAILED }
                Text(message, style = CouliTypography.body, color = CouliColors.textSecondary)
            } else {
                RebateQuote(board, card)
            }
        }
    }
}

@Composable
private fun RebateQuote(
    board: AppClipboard,
    card: JsonObject,
) {
    val mapped = ProductCardMapper.map(card, SearchDraftTexts, purchaseStatus = board.purchaseStatusOf(card))
    val data = mapped.data
    if ((card["availability"] as? JsonPrimitive)?.content == OFF_SHELF) {
        // 下架卡不显示价格与返利，只留标题、「商品已下架」和【搜相似商品】（BR-PRICE-14 细则）；下架优先于「暂无返利」
        BadgedTitle(data.platformName, data.title, style = CouliTextStyles.bodySemibold)
        Text(DefaultTexts.text(OFF_SHELF_KEY).orEmpty(), style = CouliTypography.body, color = CouliColors.textSecondary)
        CouliButton(
            DefaultTexts.text(SIMILAR_KEY).orEmpty(),
            { board.rebateLookup.searchSimilar(card) },
            Modifier.testTag("rebate.similar"),
            size = CouliButtonSize.COMPACT,
            variant = CouliButtonVariant.SECONDARY,
        )
        return
    }
    if (data.rebate.kind == RebateKind.NONE) {
        Text(DefaultTexts.text(NO_REBATE_KEY).orEmpty(), style = CouliTypography.body, color = CouliColors.textSecondary)
        CouliButton(
            DefaultTexts.text(SIMILAR_KEY).orEmpty(),
            { board.rebateLookup.searchSimilar(card) },
            Modifier.testTag("rebate.similar"),
            size = CouliButtonSize.COMPACT,
            variant = CouliButtonVariant.SECONDARY,
        )
        return
    }
    BadgedTitle(data.platformName, data.title, style = CouliTextStyles.bodySemibold)
    if (mapped.priceUnavailable) {
        Text(data.priceUnavailableText.orEmpty(), style = CouliTypography.body, color = CouliColors.textSecondary)
    } else {
        data.price?.let { PriceTagMain(it) }
        RebateTag(data.rebate)
        data.staleNote?.let { Text(it, style = CouliTypography.footnote, color = CouliColors.textSecondary) }
    }
    CouliButton(
        RebateCopy.DETAIL,
        { board.rebateLookup.viewCard(card) },
        size = CouliButtonSize.COMPACT,
        variant = CouliButtonVariant.SECONDARY,
        enabled = board.canViewProduct(card),
    )
}
