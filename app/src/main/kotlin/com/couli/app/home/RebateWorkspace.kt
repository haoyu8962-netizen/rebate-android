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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.LookupItem
import com.couli.app.clipboard.RebateLookup
import com.couli.app.clipboard.RebatePage
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ListRow
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.NoticeBar
import com.couli.core.designsystem.couliCard
import com.couli.generated.DefaultTexts

private val workspaceWidth = 600.dp

@Composable
internal fun RebateWorkspace(
    board: AppClipboard,
    onSearch: (String?) -> Unit,
    onHelp: () -> Unit,
    onOrders: (() -> Unit)? = null,
    onLedger: (() -> Unit)? = null,
) {
    val desk = board.rebateLookup
    val page = desk.page ?: return
    val prompt by board.prompt.collectAsStateWithLifecycle()
    // 从购物 App 分享回来等情形：提示在首页上，课程页不能盖住它
    LaunchedEffect(prompt?.id) { desk.makeWay(prompt) }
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
    DeskPage(desk, page, title, desk::back) {
        when (page) {
            RebatePage.LOOKUP -> RebateInput(board, desk, onSearch)
            RebatePage.GUIDE -> RebateGuide(board, onHelp)
            RebatePage.CHAPTER -> RebateChapter(board, onOrders, onLedger)
            RebatePage.LESSON -> desk.platform?.let { ShoppingSteps(desk, it) }
        }
    }
}

/**
 * 搜索框里提交了几条链接：同一张查返利页，带着原文、已经自动查过一次，逐条核对、改一条不影响别的（BR-ID-16）。原文已经在这里，不放【粘贴】。
 * 返回（[onBack]）回到搜索输入页。
 */
@Composable
internal fun LinkCheckPage(
    board: AppClipboard,
    desk: RebateLookup,
    onSearch: (String?) -> Unit,
    onBack: () -> Unit,
) {
    val focus = LocalFocusManager.current
    // 收起搜索框的键盘
    LaunchedEffect(desk) { focus.clearFocus() }
    BackHandler(onBack = onBack)
    DeskPage(desk, RebatePage.LOOKUP, RebateCopy.CHECK, onBack) { RebateInput(board, desk, onSearch, submitted = true) }
}

@Composable
private fun DeskPage(
    desk: RebateLookup,
    page: RebatePage,
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = workspaceWidth)
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            NavBar(title, RebateCopy.BACK, onBack, handleSystemBack = false)
            key(page, desk.chapter.takeIf { page == RebatePage.CHAPTER }) {
                val scroll = remember { ScrollState(desk.savedPosition(page)) }
                DisposableEffect(scroll) {
                    onDispose { desk.savePosition(page, scroll.value) }
                }
                Column(
                    Modifier.verticalScroll(scroll).padding(CouliSpacing.space4),
                    verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                ) { content() }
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
    desk: RebateLookup,
    onSearch: (String?) -> Unit,
    /** 内容是从搜索框带过来的：不再给【粘贴】和空白时的两个去处。 */
    submitted: Boolean = false,
) {
    val blocked by board.blocked.collectAsStateWithLifecycle()
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    // 平台购买状态变了要重新判断这一条出不出卡
    val items = version.let { desk.items() }
    val batch = desk.listed
    // 有商品时先收起原文，让商品靠上；一件都没查到就摊开，方便直接改
    var open by remember(desk.response) { mutableStateOf(items.none { it.notice == null }) }
    Column(
        Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        if (batch) BatchSummary(desk, open, { open = !open }, onSearch)
        if (!batch || open) RebateForm(board, desk, blocked, titled = !batch, canPaste = !submitted)
    }
    if (desk.loading) return
    if (desk.pastedNothing) PastedNothing()
    LookupOutcome(board, desk, items, blocked, onSearch)
    val idle = items.isEmpty() && desk.input.isBlank()
    if (idle && !blocked && !submitted) LookupLinks(desk) { onSearch(null) }
}

/** 查完以后输入框下面：几件逐条列出、只有一件的那一份；都没有时限流说一句。平台都关着、一条没发的，上面已经逐条说清，这里只让读屏也听到。 */
@Composable
private fun LookupOutcome(
    board: AppClipboard,
    desk: RebateLookup,
    items: List<LookupItem>,
    blocked: Boolean,
    onSearch: (String?) -> Unit,
) {
    when {
        desk.listed && desk.unsent -> ErrorAnnouncement(DefaultTexts.text(UNSUPPORTED_KEY).orEmpty(), actionFocus = null)
        items.size > 1 || (desk.listed && items.any { it.notice == null }) -> LookupList(board, desk, items, blocked, onSearch)
        items.isNotEmpty() -> LookupResult(board, desk, items.single(), blocked, onSearch)
        blocked -> Text(DefaultTexts.text(BUSY_KEY).orEmpty(), style = CouliTypography.footnote, color = CouliColors.textSecondary)
    }
}

/** 剪贴板里没有文字，下面的结果还在：只说这一句，读屏也读一遍。 */
@Composable
private fun PastedNothing() {
    val text = DefaultTexts.text(UNRECOGNIZED_KEY).orEmpty()
    ErrorAnnouncement(text, actionFocus = null)
    NoticeBar(text)
}

@Composable
private fun RebateForm(
    board: AppClipboard,
    desk: RebateLookup,
    blocked: Boolean,
    titled: Boolean,
    canPaste: Boolean,
) {
    val busy by board.busy.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val empty = desk.input.isBlank()
    if (titled) {
        val title =
            desk.platform?.let { ClipboardRules.displayNameOf(it) + RebateCopy.PLATFORM_LINK }
                ?: if (empty) RebateCopy.PASTE_HERE else RebateCopy.SOURCE
        Text(title, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
    }
    RebateField(board, desk, (!busy && !blocked && !desk.loading).takeIf { canPaste })
    val asked = !empty && (desk.response != null || desk.messageKey != null)
    CouliButton(
        if (asked) RebateCopy.AGAIN else RebateCopy.CHECK,
        {
            // 收起键盘，结果才不会被挡在键盘后面
            focus.clearFocus()
            desk.submit()
        },
        Modifier.fillMaxWidth().testTag("rebate.submit"),
        // 查过以后，主按钮让给结果里的下一步
        variant = if (asked) CouliButtonVariant.SECONDARY else CouliButtonVariant.PRIMARY,
        enabled = !empty && !busy && !blocked,
        loading = desk.loading,
        loadingDescription = RebateCopy.PROGRESS,
    )
}

@Composable
private fun RebateField(
    board: AppClipboard,
    desk: RebateLookup,
    /** 【粘贴】此刻能不能点；为 null 时没有这个按钮。 */
    canPaste: Boolean?,
) {
    CouliTextField(
        value = desk.input,
        onValueChange = desk::edit,
        modifier = Modifier.fillMaxWidth().testTag("rebate.input"),
        placeholder = RebateCopy.INPUT,
        clearLabel = RebateCopy.CLEAR,
        singleLine = false,
        multilineMinLines = 3,
        mutedSurface = true,
        trailing = {
            if (canPaste == null) return@CouliTextField
            CouliButton(
                RebateCopy.PASTE,
                { board.pasteForRebate()?.let(desk::edit) ?: desk.nothingToPaste() },
                Modifier.testTag("rebate.paste"),
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                enabled = canPaste,
                leadingIcon = CouliIcons.copy,
                leadingIconSize = CouliSizes.iconSmall,
            )
        },
    )
}

/** 还没输入时的两个去处。 */
@Composable
private fun LookupLinks(
    desk: RebateLookup,
    onSearch: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().couliCard().clip(RoundedCornerShape(CouliRadius.card))) {
        ListRow(RebateCopy.BY_NAME, Modifier.testTag("rebate.link.search"), onClick = onSearch)
        CouliDivider(inset = CouliSpacing.space4)
        ListRow(RebateCopy.HOW_TO_READ, Modifier.testTag("rebate.link.guide"), onClick = { desk.show(RebatePage.GUIDE) })
    }
}

private const val BUSY_KEY = "error.42901"
private const val UNRECOGNIZED_KEY = "error.30132"
private const val UNSUPPORTED_KEY = "error.30131"
