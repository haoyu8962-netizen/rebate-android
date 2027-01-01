package com.couli.feature.wallet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.designsystem.AmountCell
import com.couli.core.designsystem.AmountGrid
import com.couli.core.designsystem.AmountGridTone
import com.couli.core.designsystem.AmountMask
import com.couli.core.designsystem.AmountValue
import com.couli.core.designsystem.AmountValueSize
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EntryGrid
import com.couli.core.designsystem.EntryItem
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorStateFocus
import com.couli.core.designsystem.InfoStrip
import com.couli.core.designsystem.KeyValueRow
import com.couli.core.designsystem.ListRow
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.WalletHeroCard
import com.couli.core.designsystem.WalletHeroFailure
import com.couli.core.designsystem.WalletHeroTexts
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget
import com.couli.core.wallet.MaskableAmount
import com.couli.core.wallet.WalletSummaryDisplay
import com.couli.core.wallet.WalletSummaryView
import com.couli.core.wallet.WalletTexts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject

/** 页面配置（App 给）。[params] 是 Router 给的路由参数（资金与实名四页已被丢弃）。 */
class WalletPageConfig(
    val deps: WalletDeps,
    val onBack: () -> Unit,
    val hooks: PageHooks = PageHooks(),
    val params: JsonObject = JsonObject(emptyMap()),
    /** 本页的回退栈条目（成功后的出栈 / 替换只作用于它，APP-09 共性第 50 条）。 */
    val entryId: String? = null,
)

class WalletViewModel(
    config: WalletPageConfig,
) : ViewModel() {
    val resume = ResumeTracker()

    val controller = WalletController(config.deps, viewModelScope)

    init {
        config.hooks.bindLeave(controller::leave)
        config.hooks.bindSession(controller::onSessionChanged)
        config.hooks.bindIdentity(controller::onIdentity)
        controller.load()
    }

    override fun onCleared() {
        controller.leave()
        super.onCleared()
    }
}

/**
 * 钱包（Wallet 路由；设计稿 Wallet、WalletFrozen、WalletNegative、WalletRiskFrozen、WalletStale、WalletNote*、WalletEarningsEntry；AdaptLargeTextWallet）：
 * 断网提示条 → 风控暂停提示条 → 可提现余额主卡（眼睛、「提现记录 ›」、【提现】；冻结中 / 已提现两列数字格）→ 待抵扣 / 提现关闭 → 预估收益卡
 * （其中已收货、最早预计、入账核对中、暂缓入账、说明句；各项都是 0 时是一句说明加【去首页逛逛】）→ 宫格入口（订单、余额流水、收益看板）→
 * 收款账号、提现规则。金额隐藏时可提现、待抵扣、冻结中、已提现、预估收益及其分项一律「****」，
 * 月份行与「入账核对中」照常显示。金额取不到时（BR-TEXT-10 细则「金额缺失」）那一格写占位；余额卡、预估卡整块取不到时各自换成加载失败加【重试】，
 * 隐藏时一律写遮罩、不出错块。大屏内容限宽 600 居中。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WalletScreen(config: WalletPageConfig) {
    val model: WalletViewModel = viewModel { WalletViewModel(config) }
    val controller = model.controller
    val state = controller.state.collectAsStateWithLifecycle().value
    val blocked = controller.blocked.collectAsStateWithLifecycle().value
    val noMask = remember { MutableStateFlow(false) }
    val masked = (config.deps.mask?.hidden ?: noMask).collectAsStateWithLifecycle().value
    val texts = config.deps.texts
    val help = remember { WalletHelp() }
    OnReturn(model.resume) { controller.refresh() }
    OnVisibility(controller::onVisible)
    WalletPage(
        tag = WalletTags.WALLET_PAGE,
        title = texts.text("wallet.title"),
        texts = texts,
        onBack = config.onBack,
        overlay = {
            state.toast?.let { toast ->
                WalletToast(toast.message(texts), toast.id, error = false, info = true, lower = true) { controller.consumeToast(toast.id) }
            }
        },
    ) {
        val summary = state.summary
        when {
            summary != null -> {
                val pullState = rememberPullToRefreshState()
                Box(
                    modifier =
                        Modifier.fillMaxSize().pullToRefresh(
                            isRefreshing = state.refreshing,
                            state = pullState,
                            enabled = !blocked,
                            onRefresh = { controller.refresh() },
                        ),
                ) {
                    val view = WalletSummaryView.of(summary, masked, config.deps.clock(), texts, state.risk)
                    WalletContent(controller, state, view, masked, texts, config, help)
                    PullToRefreshDefaults.Indicator(
                        state = pullState,
                        isRefreshing = state.refreshing,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }

            state.phase == WalletSnapshot.ERROR -> {
                LoadFailed(state.error, texts, WalletTags.WALLET_ERROR, retryEnabled = !blocked, onRetry = controller::retry)
            }

            else -> {
                WalletSkeleton(texts)
            }
        }
    }
    help.shown?.let { key ->
        HelpSheet(
            texts,
            key,
            help.origin(key),
            bodyStyle = CouliTypography.footnote,
            okVariant = CouliButtonVariant.SECONDARY,
        ) { help.shown = null }
    }
}

/** 三个金额说明：正在显示哪一个，以及点开它的那个问号（关闭后焦点还给它，规格 app-wallet §6 V-3）。 */
private class WalletHelp {
    var shown by mutableStateOf<String?>(null)
    private val origins = listOf(FROZEN, ESTIMATED, PAUSED).associateWith { FocusRequester() }

    fun origin(key: String): FocusRequester = origins.getValue(key)

    companion object {
        const val FROZEN = "frozen"
        const val ESTIMATED = "estimated"
        const val PAUSED = "pending_paused"
    }
}

/**
 * 钱包内容（Wallet 画板）：断网条紧贴导航栏、不随内容滚动；其下可滚动内容 上 8、左右 16、块间 12：风控条 → 刷新失败条 → 主卡（底部冻结中 /
 * 已提现两格）→ 待抵扣 / 提现关闭警告条（G-W06，主卡外下方）→ 预估卡 → 入口行（列数 = 入口数）→ 列表卡。
 */
@Suppress("LongParameterList")
@Composable
private fun WalletContent(
    controller: WalletController,
    state: WalletSnapshot,
    view: WalletSummaryDisplay,
    masked: Boolean,
    texts: WalletTexts,
    config: WalletPageConfig,
    help: WalletHelp,
) {
    val version = state.version
    val blocked = controller.blocked.collectAsStateWithLifecycle().value
    val mask = AmountMask(hidden = masked, mask = texts.text(WalletUi.MASK_KEY), spoken = texts.text(WalletUi.HIDDEN_SPOKEN_KEY))
    // 断网条与余额主卡取不到时的【重试】，预估区另有自己的入口：同一个接口，等待时按钮变「加载中」、不能再点
    val retry =
        StateAction(
            label = texts.text(if (state.refreshing) "state.loading" else "state.retry"),
            enabled = !blocked && !state.refreshing,
            onClick = controller::retry,
        )
    if (!masked) AnnounceFailedBlocks(view, texts)
    Column(modifier = Modifier.fillMaxSize()) {
        StaleBar(state, texts, config, retry)
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(
                        start = CouliSpacing.space4,
                        end = CouliSpacing.space4,
                        top = CouliSpacing.space2,
                        bottom = CouliSpacing.space4,
                    ),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            // 风控暂停提示条：只有账号冻结时可点（经 Router 打开 RiskNotice）并带第二行（BR-TEXT-14 表 C wallet.risk_paused.sub）
            if (view.riskBanner.show) {
                val opens = view.riskBanner.opensNotice
                StatusBar(
                    text = view.riskBanner.line(texts),
                    secondary = if (opens) texts.text("wallet.risk_paused.sub") else null,
                    tag = WalletTags.WALLET_RISK,
                    onClick = if (opens) controller::openRiskNotice else null,
                )
            }
            state.error?.let { error ->
                RetryErrorBar(error, texts, WalletTags.WALLET_REFRESH_ERROR, retryEnabled = !blocked, onRetry = controller::retry)
            }
            Hero(controller, state, view, mask, texts, version, retry, help)
            WalletWarnings(view, masked, texts)
            when {
                // 金额隐藏时照常画遮罩，不透露「都是 0」或取不到
                masked -> EstimateCard(view, mask, texts, help)

                view.estimateFailed -> EstimateFailed(texts, retry.copy(onClick = controller::retryEstimate))

                view.allZero -> EstimateEmpty(texts, controller::openHome)

                else -> EstimateCard(view, mask, texts, help)
            }
            val entries =
                buildList {
                    add(entry(CouliIcons.orders, texts.text("wallet.entry.orders"), WalletTags.ENTRY_ORDERS, controller::openOrders))
                    add(entry(CouliIcons.ledger, texts.text("wallet.entry.ledger"), WalletTags.ENTRY_LEDGER, controller::openLedger))
                    if (controller.earningsVisible()) {
                        val label = texts.text("wallet.entry.earnings")
                        add(entry(CouliIcons.barChart, label, WalletTags.ENTRY_EARNINGS, controller::openEarnings))
                    }
                }
            EntryGrid(items = entries, columns = entries.size, topPadding = CouliSpacing.space2)
            LinkCard(controller, texts)
        }
    }
}

/** 有一块取不到时播报一次；页面其余部分还能用，不移走焦点。 */
@Composable
private fun AnnounceFailedBlocks(
    view: WalletSummaryDisplay,
    texts: WalletTexts,
) {
    if (!view.balanceFailed && !view.estimateFailed) return
    ErrorAnnouncement(ErrorStateFocus.announcement(texts.text(LOAD_FAILED_KEY), texts.text(LOAD_FAILED_DESC_KEY)), actionFocus = null)
}

/** 断网 / 旧数据条（WalletStale）：断网图标、警告字色、礼貌播报；最先显示，没有旧数据时不画。 */
@Composable
private fun StaleBar(
    state: WalletSnapshot,
    texts: WalletTexts,
    config: WalletPageConfig,
    retry: StateAction,
) {
    val at = state.staleAt ?: return
    StatusBar(
        text =
            texts.format(
                if (state.staleNetwork) "net.stale_data" else "wallet.updated_at",
                mapOf("time" to CouliFormat.timeListPast(at, config.deps.clock())),
            ),
        tag = WalletTags.WALLET_STALE,
        icon = CouliIcons.wifiOff,
        textStyle = CouliTypography.footnote,
        // 断网条带【重试】；等待时按钮变「加载中」、条不消失，拿到新结果才清。其他读取失败的【重试】在下面的错误条上
        action = retry.takeIf { state.staleNetwork },
        // 画板：条下外边距 8 + 内容上内边距 8，与主卡（或风控条）相隔 16
        modifier = Modifier.padding(start = CouliSpacing.space4, end = CouliSpacing.space4, bottom = CouliSpacing.space2),
    )
}

/** 列表卡：收款账号、提现规则（没有配置帮助文章时不显示后一行）。 */
@Composable
private fun LinkCard(
    controller: WalletController,
    texts: WalletTexts,
) {
    Column(modifier = Modifier.fillMaxWidth().couliCard().clip(RoundedCornerShape(CouliRadius.card))) {
        ListRow(
            title = texts.text("withdraw.payout_label"),
            modifier = Modifier.testTag(WalletTags.ENTRY_PAYOUT),
            onClick = controller::openPayout,
        )
        if (controller.helpTarget() != null) {
            CouliDivider(modifier = Modifier.padding(horizontal = CouliSpacing.space4))
            ListRow(
                title = texts.text("withdraw.rules_link"),
                modifier = Modifier.testTag(WalletTags.ENTRY_HELP),
                onClick = controller::openHelp,
            )
        }
    }
}

@Composable
private fun entry(
    icon: ImageVector,
    label: String,
    tag: String,
    onClick: () -> Unit,
): EntryItem =
    EntryItem(icon = icon, label = label, modifier = Modifier.testTag(tag), iconTint = CouliColors.brandPrimary, onClick = onClick)

@Suppress("LongParameterList")
@Composable
private fun Hero(
    controller: WalletController,
    state: WalletSnapshot,
    view: WalletSummaryDisplay,
    mask: AmountMask,
    texts: WalletTexts,
    version: Long,
    retry: StateAction,
    help: WalletHelp,
) {
    val label = texts.text("wallet.withdrawable")
    // 断网显示上次数据时照常可点（规格 app-wallet §1），由提现页重新取资格；其他读取失败留下的旧数据置灰（共性第 30 条）
    val enabled = view.withdrawEnabled && state.error == null
    val withdrawing = controller.withdrawing.collectAsStateWithLifecycle().value
    WalletHeroCard(
        texts =
            WalletHeroTexts(
                label = label,
                amount = view.hero.render(),
                amountSpoken = label + PriceTerms.SPOKEN_PAUSE + view.hero.spoken(texts),
                withdraw = texts.text("wallet.withdraw"),
                records = texts.text("wallet.records"),
                hideLabel = texts.text(WalletUi.MASK_HIDE_KEY),
                showLabel = texts.text(WalletUi.MASK_SHOW_KEY),
                hiddenSpoken = label + PriceTerms.SPOKEN_PAUSE + texts.text(WalletUi.HIDDEN_SPOKEN_KEY),
            ),
        onWithdraw = { controller.withdraw(version) },
        amountHidden = mask.hidden,
        hiddenMask = view.hero.maskedText.orEmpty(),
        onToggleHidden = controller::toggleMask,
        onRecords = controller::openRecords,
        withdrawEnabled = enabled,
        // 画板【提现】最小宽 96（W3）；置灰判定 enabled 不变
        withdrawModifier = Modifier.testTag(WalletTags.WALLET_WITHDRAW).widthIn(min = CouliSpacing.space12 * 2),
        contentGap = CouliSpacing.space4,
        compactHeader = true,
        decorated = true,
        withdrawLoading = withdrawing,
        withdrawLoadingLabel = texts.text("state.loading"),
        failure =
            if (view.balanceFailed && !mask.hidden) {
                WalletHeroFailure(texts.text(LOAD_FAILED_KEY), texts.text(LOAD_FAILED_DESC_KEY), retry)
            } else {
                null
            },
        modifier = Modifier.testTag(WalletTags.WALLET_HERO),
    ) {
        // 冻结中 / 已提现在主卡底部（W1）：白字，标签 14、数值 17/600；冻结中带白色问号
        AmountGrid(
            cells =
                listOf(
                    cell(texts, "wallet.frozen", view.frozen, WalletHelp.FROZEN, help),
                    cell(texts, "wallet.withdrawn", view.withdrawn),
                ),
            modifier = Modifier.testTag(WalletTags.WALLET_FROZEN),
            tone = AmountGridTone.ON_SOLID,
            valueSize = AmountValueSize.BODY,
            mask = mask,
            compactHelpRow = true,
        )
    }
}

/**
 * 主卡下方的警告条（G-W06，WalletNegative-v2 / WalletStates ①）：待抵扣两行（首行 600 + error.30302）、提现关闭一行（500）。
 * 两者都有时只出待抵扣，抵扣完才出提现关闭（规格 app-wallet §1 `neg-off`）；【提现】的置灰条件不受影响。
 */
@Composable
private fun WalletWarnings(
    view: WalletSummaryDisplay,
    masked: Boolean,
    texts: WalletTexts,
) {
    view.negativeLine?.let { line ->
        StatusBar(
            text = texts.format("wallet.negative", mapOf("amount" to line.render())),
            secondary = texts.text(NEGATIVE_REASON_KEY),
            tag = WalletTags.WALLET_NEGATIVE,
            spoken = if (masked) texts.format("wallet.negative", mapOf("amount" to texts.text(WalletUi.HIDDEN_SPOKEN_KEY))) else null,
            live = false,
        )
        return
    }
    view.withdrawReasonKey?.let { key ->
        StatusBar(
            text = texts.text(key),
            tag = WalletTags.WALLET_DISABLED_REASON,
            textStyle = CouliTextStyles.footnoteMedium,
            live = false,
        )
    }
}

/** 新用户各项都是 0：预估卡换成一句说明加【去首页逛逛】（BR-TEXT-14 表 C wallet.estimate.empty_hint）。 */
@Composable
private fun EstimateEmpty(
    texts: WalletTexts,
    onHome: () -> Unit,
) {
    WalletCard(modifier = Modifier.testTag(WalletTags.WALLET_ESTIMATED), spacing = CouliSpacing.space1) {
        Text(text = texts.text("wallet.estimate.empty_hint"), style = CouliTypography.footnote, color = CouliColors.textPrimary)
        CouliButton(
            text = texts.text("favorites.go_home"),
            onClick = onHome,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            // 文字按钮左内边距 8：往左收回，字与上一行左对齐
            modifier = Modifier.offset(x = -CouliSpacing.space2).testTag(WalletTags.WALLET_GO_HOME),
        )
    }
}

/** 预估区的金额一项都取不到：这一块换成加载失败加【重试】，余额主卡照常（规格 app-wallet §1「金额取不到」）。 */
@Composable
private fun EstimateFailed(
    texts: WalletTexts,
    retry: StateAction,
) {
    WalletCard(modifier = Modifier.testTag(WalletTags.WALLET_ESTIMATED), spacing = CouliSpacing.space1) {
        Text(text = texts.text(LOAD_FAILED_KEY), style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
        Text(text = texts.text(LOAD_FAILED_DESC_KEY), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        CouliButton(
            text = retry.label,
            onClick = retry.onClick,
            enabled = retry.enabled,
            variant = CouliButtonVariant.SECONDARY,
            size = CouliButtonSize.COMPACT,
            modifier = Modifier.padding(top = CouliSpacing.space1),
        )
    }
}

/**
 * 预估区：「预估收益 ⓘ ¥x」一行，下面依次是小字「其中已收货 ¥x」（为 0 照常显示，G-W04）、「最早预计 {M} 月结算」、「入账核对中」；月份与核对中
 * 分开判断，两者都有时都写（规格 app-wallet §1 `est-mixed`）；再下面是暂缓条与说明句。
 */
@Composable
private fun EstimateCard(
    view: WalletSummaryDisplay,
    mask: AmountMask,
    texts: WalletTexts,
    help: WalletHelp,
) {
    WalletCard(modifier = Modifier.testTag(WalletTags.WALLET_ESTIMATED)) {
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            EstimateLine(view.estimated, mask, texts, help)
            // 隐藏时「其中已收货」仍是独立一项：读「其中已收货 金额已隐藏」，不读遮罩字符（APP-09v r1 S2-2）；取不到时同样不读占位符号
            val plain = !mask.hidden && view.receivedLine.fen != null
            val received = if (plain) null else texts.format("wallet.received", mapOf("amount" to view.receivedLine.spoken(texts)))
            WholeNumberText(
                text = texts.format("wallet.received", mapOf("amount" to view.receivedLine.render())),
                style = CouliTextStyles.captionAmount,
                color = CouliColors.textSecondary,
                modifier = Modifier.testTag(WalletTags.WALLET_RECEIVED),
                textModifier = if (received != null) Modifier.clearAndSetSemantics { contentDescription = received } else Modifier,
            )
            view.earliestMonth?.let { month ->
                EstimateNote(
                    listOf(texts.text("wallet.earliest_label"), texts.format("wallet.earliest", mapOf("month" to month))).joinToString(" "),
                    WalletTags.WALLET_EARLIEST,
                )
            }
            if (view.overdueNote) EstimateNote(texts.text("wallet.overdue"), WalletTags.WALLET_OVERDUE)
        }
        view.pausedLine?.let { line ->
            InfoStrip(
                text = texts.format("wallet.paused", mapOf("amount" to line.render())),
                spoken = if (mask.hidden) texts.format("wallet.paused", mapOf("amount" to mask.spoken)) else null,
                helpLabel = texts.text("wallet.help.pending_paused_label"),
                onHelp = { help.shown = WalletHelp.PAUSED },
                modifier = Modifier.testTag(WalletTags.WALLET_PAUSED),
                compactHelp = true,
                helpFocus = help.origin(WalletHelp.PAUSED),
            )
        }
        EstimateNote(texts.text("wallet.estimate_note"))
    }
}

/** 预估卡里的小字（月份、核对中、说明句）；不是金额，不随遮罩。 */
@Composable
private fun EstimateNote(
    text: String,
    tag: String? = null,
) = Text(
    text = text,
    style = CouliTypography.caption,
    color = CouliColors.textSecondary,
    modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
)

/** 「预估收益 ⓘ ¥x」：金额紧跟标签，放不下时整块换到下一行；读屏把标签与金额读成一项，问号单独一项。0 与取不到不用返利色，隐藏时不靠颜色透露。 */
@Composable
private fun EstimateLine(
    amount: MaskableAmount,
    mask: AmountMask,
    texts: WalletTexts,
    help: WalletHelp,
) {
    val label = texts.text("wallet.estimated")
    val spoken = label + PriceTerms.SPOKEN_PAUSE + amount.spoken(texts)
    val accent = mask.hidden || (amount.fen ?: 0) > 0
    val labelColor = if (accent) CouliColors.rebateText else CouliColors.textSecondary
    KeyValueRow(gap = CouliSpacing.space2, centerVertically = true) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Text(
                text = label,
                style = CouliTypography.footnote,
                color = labelColor,
                modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
            )
            CouliIconButton(
                icon = CouliIcons.help,
                label = texts.text("wallet.help.estimated_label"),
                onClick = { help.shown = WalletHelp.ESTIMATED },
                tint = labelColor,
                iconSize = CouliSizes.iconTiny,
                // 行内只占 14 × 14；按钮仍按 48 × 48 量、以图标为中心摆放（命中区 ≥48，不撑高这一行）
                modifier =
                    Modifier
                        .size(CouliSizes.iconTiny)
                        .wrapContentSize(unbounded = true)
                        .couliFocusTarget(help.origin(WalletHelp.ESTIMATED)),
            )
        }
        WholeNumberText(
            text = amount.render(),
            style = CouliTextStyles.amountBody,
            color = if (accent) CouliColors.rebateText else CouliColors.priceText,
            modifier = Modifier.clearAndSetSemantics { },
            // 占位符号连文字节点也不留
            textModifier = if (!mask.hidden && amount.fen == null) Modifier.clearAndSetSemantics { } else Modifier,
        )
    }
}

/** 显示的字：遮罩、金额，取不到时是占位符号。 */
private fun MaskableAmount.render(): String = maskedText ?: fen?.let(CouliFormat::money) ?: AmountValue.Missing.TEXT

/** 读屏的说法：「金额已隐藏」、金额，取不到时「暂时取不到」。 */
private fun MaskableAmount.spoken(texts: WalletTexts): String =
    when {
        masked -> texts.text(WalletUi.HIDDEN_SPOKEN_KEY)
        else -> fen?.let(CouliFormat::moneySpoken) ?: texts.text(VALUE_MISSING_KEY)
    }

private fun cell(
    texts: WalletTexts,
    labelKey: String,
    amount: MaskableAmount,
    helpKey: String? = null,
    help: WalletHelp? = null,
): AmountCell =
    AmountCell.of(
        label = texts.text(labelKey),
        value = amount.fen?.let(AmountValue::Amount) ?: AmountValue.Missing(texts.text(VALUE_MISSING_KEY)),
        helpLabel = helpKey?.let { texts.text("wallet.help.${it}_label") },
        onHelp = help?.let { { it.shown = helpKey } },
        helpFocus = helpKey?.let { help?.origin(it) },
    )

/**
 * 加载骨架（无稿，按新结构）：主卡块（含底部两格的高度）→ 预估卡 → 入口行 → 列表卡；读屏只读一次「加载中」。
 */
@Composable
private fun WalletSkeleton(texts: WalletTexts) {
    val loading = texts.text("state.loading")
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, top = CouliSpacing.space2)
                .clearAndSetSemantics { contentDescription = loading },
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        // 主卡：白卡、内边距 20、行距 16；首行（标签 / 提现记录）、金额行（金额 / 按钮）、底部两格
        Column(
            modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space5),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Skeleton(Modifier.fillMaxWidth(SKELETON_LABEL).height(CouliSpacing.space5))
                Skeleton(Modifier.fillMaxWidth(SKELETON_LINK).height(CouliSpacing.space5))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Skeleton(Modifier.fillMaxWidth(SKELETON_AMOUNT).height(CouliSpacing.space10))
                Skeleton(Modifier.width(CouliSpacing.space12 * 2).height(CouliSpacing.space12))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                repeat(2) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                        Skeleton(Modifier.fillMaxWidth(SKELETON_LABEL).height(CouliSpacing.space4))
                        Skeleton(Modifier.fillMaxWidth(SKELETON_VALUE).height(CouliSpacing.space5))
                    }
                }
            }
        }
        WalletCard {
            Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                Skeleton(Modifier.fillMaxWidth(SKELETON_AMOUNT).height(CouliSpacing.space6))
                Skeleton(Modifier.fillMaxWidth(SKELETON_LABEL).height(CouliSpacing.space4))
                Skeleton(Modifier.fillMaxWidth(SKELETON_LABEL).height(CouliSpacing.space4))
            }
            Skeleton(Modifier.fillMaxWidth().height(CouliSpacing.space4))
        }
        Row(
            modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space2),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            repeat(2) {
                Column(
                    modifier = Modifier.weight(1f).heightIn(min = CouliSizes.gridCellMinHeight).padding(vertical = CouliSpacing.space2),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1, Alignment.CenterVertically),
                ) {
                    Skeleton(Modifier.size(CouliSizes.iconLarge))
                    Skeleton(Modifier.fillMaxWidth(SKELETON_LABEL).height(CouliSpacing.space4))
                }
            }
        }
        WalletCard { Skeleton(Modifier.fillMaxWidth(SKELETON_LINK).height(CouliSpacing.space5)) }
    }
}

/** 整块取不到、单个金额取不到（BR-TEXT-14 表 C 通用状态键）。 */
private const val VALUE_MISSING_KEY = "state.value_missing.a11y"

/** 待抵扣警告条次行：error.30302（契约原文，G-W06）。 */
private const val NEGATIVE_REASON_KEY = "error.30302"

private const val SKELETON_LABEL = 0.4f
private const val SKELETON_LINK = 0.3f
private const val SKELETON_AMOUNT = 0.45f
private const val SKELETON_VALUE = 0.7f
