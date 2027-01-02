package com.couli.app.shell

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.recalculateWindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.couli.app.home.RebateCopy
import com.couli.app.trade.AuthManageEntry
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.SearchEntry as CouliSearchEntry
import com.couli.core.designsystem.TabBar
import com.couli.core.designsystem.TabItem
import com.couli.core.home.HomeDraftTexts
import com.couli.core.me.MeDraftTexts
import com.couli.core.wallet.WalletDraftTexts
import com.couli.feature.me.MessageBell
import com.couli.generated.DefaultTexts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

const val TAB_SHELL_TAG = "tab_shell"
const val BASIC_MODE_PAGE_TAG = "basic_mode_page"
const val BASIC_MODE_ENABLE_TAG = "basic_mode_enable_full"
const val BASIC_MODE_SETTINGS_TAG = "basic_mode_settings"
const val HOME_SEARCH_ENTRY_TAG = "home_search_entry"

/** 底部四个 Tab：路由名（routes.json）→ 图标与名称（名称取 [ShellDraftTexts]，TODO(N-16)）。 */
enum class ShellTab(
    val route: String,
) {
    HOME("Home"),
    AGENT("AgentChat"),
    ORDERS("OrderList"),
    ME("Me"),
    ;

    val item: TabItem
        get() =
            when (this) {
                HOME -> TabItem(CouliIcons.home, ShellDraftTexts.TAB_HOME)
                AGENT -> TabItem(CouliIcons.chat, ShellDraftTexts.TAB_AGENT)
                ORDERS -> TabItem(CouliIcons.orders, ShellDraftTexts.TAB_ORDERS)
                ME -> TabItem(CouliIcons.user, ShellDraftTexts.TAB_ME)
            }

    companion object {
        val routes: Set<String> = entries.map { it.route }.toSet()

        fun ofRoute(route: String): ShellTab? = entries.firstOrNull { it.route == route }
    }
}

/** 在底栏上又点了一次正在看的那个 Tab：这一页滚回顶部。各 Tab 的根页自己接，不接就没有动作。 */
val LocalTabAgain = staticCompositionLocalOf<Flow<ShellTab>> { emptyFlow() }

/** [LocalTabAgain] 里属于 [tab] 的那些，交给这个 Tab 的根页回顶用。 */
@Composable
fun rememberTabAgain(tab: ShellTab): Flow<Unit> {
    val again = LocalTabAgain.current
    return remember(again, tab) { again.filter { it == tab }.map { } }
}

/**
 * Tab 外壳（GUIDE §3「底部 Tab」）：上面是选中 Tab 的根页（经路由注册表渲染各 Feature 的占位页，不 import Feature 类型），
 * 下面是 DesignSystem 的 [TabBar]，白底铺满到屏幕底边（adaptation-a11y-spec「Tab 栏同样铺满到底」）。
 * 基本模式下四个 Tab 照常显示（设计稿 BasicMode）；点非放行的 Tab 由调用方经 Router 判定（补同意），见 AppShell。
 */
@Composable
fun TabShell(
    selected: ShellTab,
    onSelect: (ShellTab) -> Unit,
    /**
     * APP-10b G32（BR-AI-12）：`agent.entry.visible=false` 时 AI 助手 Tab 换成「搜索」——同一位置显示搜索图标与名称，点它经 Router 打开 Search（[onSearch]），
     * 不切到 Agent 页。缺省为 false（Tab 照旧）。
     */
    agentAsSearch: Boolean = false,
    onSearch: () -> Unit = {},
    showTabs: Boolean = true,
    /** 浮在内容之上、贴着底栏上沿的一条（邀请、系统分享的提示条）；不推动 Tab 页的内容。 */
    floating: (@Composable () -> Unit)? = null,
    tabRoot: @Composable (ShellTab) -> Unit,
) {
    val again = remember { MutableSharedFlow<ShellTab>(extraBufferCapacity = 1) }
    Column(modifier = Modifier.fillMaxSize().background(CouliColors.backgroundCanvas).testTag(TAB_SHELL_TAG)) {
        // 内容区在底栏上方：底栏（连同它铺到的导航条区域）已经占掉的那一段要从 inset 里扣掉。recalculateWindowInsets 按内容区
        // 到窗口底边的实际距离重算——键盘弹起时 Tab 页里的 imePadding 只补「键盘高出底栏」的部分，输入框贴着键盘、不再多空出一条底栏的高度。
        // 不显示底栏时内容区一直铺到底，没有要扣的，inset 原样下传。
        val insets =
            if (showTabs) {
                Modifier.recalculateWindowInsets().consumeWindowInsets(WindowInsets.navigationBars)
            } else {
                Modifier
            }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Box(Modifier.fillMaxSize().then(insets).tabFadeIn(selected)) {
                CompositionLocalProvider(LocalTabAgain provides again) { tabRoot(selected) }
            }
            // 放在重算 inset 的那一层外面：那一层里的东西从没有到有时不会重新对齐到底边
            if (floating != null) Box(Modifier.align(Alignment.BottomCenter)) { floating() }
        }
        if (showTabs) {
            TabBar(
                items =
                    ShellTab.entries.map {
                        if (agentAsSearch &&
                            it == ShellTab.AGENT
                        ) {
                            TabItem(CouliIcons.search, ShellDraftTexts.TAB_SEARCH)
                        } else {
                            it.item
                        }
                    },
                selectedIndex = selected.ordinal,
                onSelect = { index ->
                    val tab = ShellTab.entries[index]
                    if (agentAsSearch && tab == ShellTab.AGENT) {
                        onSearch()
                    } else {
                        onSelect(tab)
                        if (tab == selected) again.tryEmit(tab)
                    }
                },
            )
        }
    }
}

/**
 * 换 Tab 时新页面淡入（android.md §2）。旧页面直接撤掉，任何时候只有一页：剪贴板、AI 页按「当前是哪一页」判断能不能读、能不能弹。
 * 第一次出现不播；系统关掉动画时不播。
 */
@Composable
private fun Modifier.tabFadeIn(selected: ShellTab): Modifier {
    val first = remember { selected }
    var switched by remember { mutableStateOf(false) }
    val alpha =
        remember(selected) {
            val play = (switched || selected != first) && ValueAnimator.areAnimatorsEnabled()
            Animatable(if (play) 0f else 1f)
        }
    LaunchedEffect(alpha) {
        if (selected != first) switched = true
        alpha.animateTo(1f, tween(TAB_FADE_MILLIS))
    }
    return graphicsLayer { this.alpha = alpha.value }
}

private const val TAB_FADE_MILLIS = 200

/**
 * 基本模式页（设计稿 BasicMode；BR-ID-11、BR-ID-02 细则）：首页 Tab 的根在基本模式下换成本页——
 * 顶部搜索入口（只读搜索）与【设置】，提示条 privacy.basic_mode.notice + 【开启完整功能】，下面是首页内容（[content]，占位）。
 */
@Composable
fun BasicModePage(
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onEnableFullFunction: () -> Unit,
    content: @Composable () -> Unit,
) {
    // 进入基本模式时读屏读一次；从搜索、设置返回时这一页重新组合，不再读
    var announced by rememberSaveable { mutableStateOf(false) }
    val announce = remember { !announced }
    if (announce) ErrorAnnouncement(DefaultTexts.text("privacy.basic_mode.notice").orEmpty(), actionFocus = null)
    SideEffect { announced = true }
    // 大屏与首页同一内容列（r1 S2-4）：搜索行、提示区限宽 600 居中，与下面的价值卡 / SDUI 卡边界一致（03 §10.4）
    Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding().testTag(BASIC_MODE_PAGE_TAG),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier =
                Modifier
                    .widthIn(max = HOME_CONTENT_MAX_WIDTH.dp)
                    .fillMaxWidth()
                    .padding(start = CouliSpacing.space4, end = CouliSpacing.space2, top = CouliSpacing.space2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            SearchEntry(
                placeholderKey = HomeDraftTexts.BASIC_SEARCH_PLACEHOLDER,
                onClick = onSearch,
                modifier = Modifier.weight(1f),
            )
            CouliIconButton(
                icon = CouliIcons.settings,
                label = ShellDraftTexts.SETTINGS_LABEL,
                onClick = onSettings,
                modifier = Modifier.testTag(BASIC_MODE_SETTINGS_TAG),
            )
        }
        Column(
            modifier =
                Modifier
                    .widthIn(max = HOME_CONTENT_MAX_WIDTH.dp)
                    .fillMaxWidth()
                    .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, top = CouliSpacing.space3),
        ) {
            BasicModeNotice(onEnableFullFunction)
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

/**
 * 搜索入口（只是入口，点了经 Router 打开 Search）：组件库 [CouliSearchEntry]（按钮语义，读屏名随可见占位）。占位键（G-V09 更正）：
 * 首页用 search.placeholder「搜商品名，或粘贴商品链接」，基本模式首页用 basic.search.placeholder「搜索商品」（TODO(CT-16g)）。
 */
@Composable
private fun SearchEntry(
    placeholderKey: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CouliSearchEntry(
        placeholder = HomeDraftTexts.text(placeholderKey),
        singleLine = true,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * 首页 Tab（已同意）：顶部搜索行吸顶（搜索入口、【查返利】、铃铛，限宽 600 居中，03 §10.4；AI 入口只在底栏），下面是首页内容（[content]：
 * 首页 SDUI 列表，剪贴板提示条、平台返利、卡组、我的返利作为同一列表的头部项，经 [com.couli.app.home.LocalHomeNativeHeader] 传入，与 SDUI 卡一起滚动、
 * 一起下拉刷新）。
 */
@Composable
fun HomeWithSearch(
    onSearch: () -> Unit,
    onCheck: (() -> Unit)? = null,
    onMessages: (() -> Unit)? = null,
    unread: Boolean = false,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().background(CouliColors.backgroundSurface).statusBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier =
                Modifier
                    .widthIn(max = HOME_CONTENT_MAX_WIDTH.dp)
                    .fillMaxWidth()
                    .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            if (onCheck != null) {
                RebateSearchBar(onSearch, onCheck, Modifier.weight(1f))
            } else {
                SearchEntry(
                    placeholderKey = HomeDraftTexts.SEARCH_PLACEHOLDER,
                    onClick = onSearch,
                    modifier = Modifier.weight(1f).testTag(HOME_SEARCH_ENTRY_TAG),
                )
            }
            if (onMessages != null) MessageBell(unread, onMessages, Modifier.testTag("home.messages"))
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

/** 搜商品和查链接共享视觉容器。两个按钮独立聚焦，不在进入首页时读取剪贴板。 */
@Composable
private fun RebateSearchBar(
    onSearch: () -> Unit,
    onCheck: () -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier.clip(CircleShape).background(CouliColors.backgroundCanvas),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .heightIn(min = CouliSizes.touchTarget)
                .testTag(HOME_SEARCH_ENTRY_TAG)
                .clickable(role = Role.Button, onClick = onSearch)
                .padding(start = CouliSpacing.space4, end = CouliSpacing.space1),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            Icon(CouliIcons.search, null, Modifier.size(CouliSizes.iconMedium), tint = CouliColors.textPrimary)
            Text(
                HomeDraftTexts.text(HomeDraftTexts.SEARCH_PLACEHOLDER),
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // 可点区域按 48 算，画出来的胶囊仍是原来的大小
        Box(
            Modifier
                .heightIn(min = CouliSizes.touchTarget)
                .testTag("home_rebate_action")
                .clickable(role = Role.Button, onClick = onCheck)
                .padding(CouliSpacing.space1),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .heightIn(min = CouliSizes.visualTarget)
                    .clip(CircleShape)
                    .background(CouliColors.buttonPrimaryDefaultBackground)
                    .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
                contentAlignment = Alignment.Center,
            ) {
                Text(RebateCopy.CHECK, color = CouliColors.buttonPrimaryDefaultText, style = CouliTextStyles.footnoteSemibold)
            }
        }
    }
}

/** 首页内容的最大宽度（与搜索、商品详情页同为 600dp，03 §10.4）。 */
private const val HOME_CONTENT_MAX_WIDTH = 600

/** 「我的」Tab 的入口行：设置（ME_SETTINGS_ENTRY_TAG）。 */
const val ME_SETTINGS_ENTRY_TAG = "me_settings_entry"

/**
 * 「我的」Tab 的早期占位（【授权管理】A-R1-14、【设置】、钱包冒烟入口）：生产已由 APP-12 的正式「我的」页（feature:me MeTabScreen，宫格里有授权管理、设置、
 * 钱包）取代；这里只留给没有接「我的」的外壳单测（更早任务的测试不改）。
 */
@Composable
fun MeWithEntries(
    onAuthManage: () -> Unit,
    onSettings: () -> Unit,
    onWallet: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2)
                    .background(CouliColors.backgroundSurface, RoundedCornerShape(CouliRadius.card)),
        ) {
            AuthManageEntry(onOpen = onAuthManage)
            // 【钱包】冒烟入口（APP-09；「我的」页正文属 APP-12）
            if (onWallet != null) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = CouliSizes.touchTarget)
                            .clickable(role = Role.Button, onClick = onWallet)
                            .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3)
                            .testTag(ME_WALLET_ENTRY_TAG),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = WalletDraftTexts.text(WALLET_TEXT_KEY),
                        style = CouliTypography.body,
                        color = CouliColors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(CouliIcons.chevron, contentDescription = null, tint = CouliColors.textSecondary)
                }
            }
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = CouliSizes.touchTarget)
                        .clickable(role = Role.Button, onClick = onSettings)
                        .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3)
                        .testTag(ME_SETTINGS_ENTRY_TAG),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = MeDraftTexts.text(SETTINGS_TEXT_KEY),
                    style = CouliTypography.body,
                    color = CouliColors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Icon(CouliIcons.chevron, contentDescription = null, tint = CouliColors.textSecondary)
            }
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

private const val SETTINGS_TEXT_KEY = "settings.title"
private const val WALLET_TEXT_KEY = "wallet.title"

/** 「我的」占位页上的【钱包】冒烟入口（APP-09）。 */
const val ME_WALLET_ENTRY_TAG = "me_wallet_entry"

/** 提示条：品牌浅底、圆角 16、内边距 16；信息图标 + 说明，下面整行主按钮（紧凑尺寸）。 */
@Composable
private fun BasicModeNotice(onEnableFullFunction: () -> Unit) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.brandSubtle, RoundedCornerShape(CouliRadius.card))
                .padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            Icon(
                CouliIcons.info,
                contentDescription = null,
                tint = CouliColors.brandEmphasis,
                modifier = Modifier.padding(top = NOTICE_ICON_TOP).size(CouliSizes.iconMedium),
            )
            Text(
                text = DefaultTexts.text("privacy.basic_mode.notice").orEmpty(),
                style = CouliTypography.footnote,
                color = CouliColors.textPrimary,
            )
        }
        CouliButton(
            text = DefaultTexts.text("privacy.basic_mode.enable").orEmpty(),
            onClick = onEnableFullFunction,
            size = CouliButtonSize.COMPACT,
            modifier = Modifier.fillMaxWidth().testTag(BASIC_MODE_ENABLE_TAG),
        )
    }
}

private val NOTICE_ICON_TOP = 0.5.dp
