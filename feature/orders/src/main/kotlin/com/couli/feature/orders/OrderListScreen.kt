package com.couli.feature.orders

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliToast
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.ListRow
import com.couli.core.designsystem.RestoreLanding
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.awaitLanding
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget
import com.couli.core.orders.OrderErrorAction
import com.couli.core.orders.OrderQuery
import com.couli.core.orders.OrderTexts
import com.couli.core.orders.PendingTrackCards
import com.couli.core.orders.PendingTrackService
import com.couli.core.orders.PendingTrackState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow

/**
 * 订单列表（OrderList 路由，订单 Tab 根；稿 orders.self / orders.share / orders.month / orders.shareHelp）：标题「我的订单」+ 金额隐藏的眼睛 + 右上
 * 「订单帮助」（自购）或「分享订单说明」（分享）；子 Tab「自购订单 / 分享订单」；搜索框（自购「搜订单号或商品名」、分享「搜商品名」，最多 40 字，
 * 按键盘「搜索」或清空才发请求）；状态 / 平台 / 月份一行筛选，各自半屏单选；列表卡（整卡打开详情，卡内【复制】【重试】是独立目标）；下拉刷新、滚到
 * 底自动加载更多；末尾【联系客服】。自购子 Tab 的待跟单卡、置顶「订单帮助」、同步说明都在列表第一项里，随列表滚动。大屏内容限宽 600 居中。
 * [scrollToTop] 每发一次，列表平滑回到顶部（停在订单 Tab 时再点订单 Tab）；选好的筛选、搜索词和已加载的订单都不变，也不重新请求。
 */
@Composable
fun OrderListScreen(
    config: OrderListConfig,
    scrollToTop: Flow<Unit> = emptyFlow(),
) {
    val model: OrderListViewModel = viewModel(key = LIST_VM_KEY) { OrderListViewModel(config, createSavedStateHandle()) }
    model.update(config)
    val state by model.controller.state.collectAsStateWithLifecycle()
    val input by model.input.collectAsStateWithLifecycle()
    val sheet by model.sheet.collectAsStateWithLifecycle()
    // 渲染身份（R2-01，APP-09 共性第 63 条）：组合时取出普通值，本次组合交给控件的每个回调都捕获这一份；执行时只比较
    val ticket = model.ticket.collectAsStateWithLifecycle().value
    val actions = remember(model, ticket) { OrderListActions(model, ticket) }
    val noMask = remember { MutableStateFlow(false) }
    val masked by (config.mask?.hidden ?: noMask).collectAsStateWithLifecycle()
    val texts = config.texts
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) model.onStarted() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val focus = remember { HeaderFocus() }
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CouliColors.backgroundCanvas)
                .semantics { this[OrderListActions.Key] = actions }
                .testTag(OrderTags.LIST_PAGE),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(modifier = Modifier.widthIn(max = OrderUi.MAX_WIDTH.dp).fillMaxSize().statusBarsPadding()) {
            // 标题和列表使用同一帧可见卡片，滚出视口不改变入口位置。
            val pendingState =
                model.pending
                    ?.state
                    ?.collectAsStateWithLifecycle()
                    ?.value
            val placement = orderHelpPlacement(state.scope, state.claimPinned, pendingState)
            ListHeader(config, actions, state, input, sheet, masked, placement, focus)
            OrderListBody(model, actions, config, state, pendingState, placement, masked, scrollToTop, Modifier.weight(1f))
        }
        state.toast?.let { toast ->
            // 错误提示经统一的错误消息生成（带 trace6；APP-08 共性第 8 条）
            val message = toast.view?.let { OrderErrorAction.message(texts, it) } ?: texts.text(toast.key)
            ToastHost(message, toast.id, toast.error, OrderTags.TOAST) { model.controller.consumeToast(toast.id) }
        }
    }
    ListSheets(config, actions, state, sheet, focus)
}

/** 标题行、断网提示条、子 Tab、搜索框、筛选行：固定在顶部，不随列表滚动。 */
@Suppress("LongParameterList") // 页面各份状态逐项给
@Composable
private fun ListHeader(
    config: OrderListConfig,
    actions: OrderListActions,
    state: OrderListSnapshot,
    input: String,
    sheet: OrderSheet?,
    masked: Boolean,
    placement: OrderHelpPlacement,
    focus: HeaderFocus,
) {
    val texts = config.texts
    val share = state.scope == OrderQuery.SHARE
    TitleRow(
        texts = texts,
        masked = masked,
        entry =
            when {
                share -> TitleEntry.SHARE_HELP
                placement == OrderHelpPlacement.TITLE -> TitleEntry.HELP
                else -> null
            },
        shareHelpFocus = focus.shareHelp,
        onMask = { config.mask?.toggle() },
        onEntry = { if (share) actions.onSheet(OrderSheet.SHARE_HELP) else config.env.open(OrderRoutes.HELP, EMPTY) },
    )
    // 断网提示条在子 Tab 上方：下面的结果都是上次的数据
    state.staleAt?.let {
        StaleBanner(
            texts,
            it,
            config.clock(),
            outer = PaddingValues(start = CouliSpacing.space4, end = CouliSpacing.space4, bottom = CouliSpacing.space2),
            retry = StateAction(texts.text(OrderUi.RETRY_KEY), enabled = !state.blocked) { actions.onRetry() },
        )
    }
    ScopeTabs(texts, state.scope, actions.onScope)
    Column(
        modifier = Modifier.padding(horizontal = CouliSpacing.space4).padding(top = CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        OrderSearchField(
            texts,
            input,
            state.scope,
            enabled = !state.blocked,
            onInput = actions.onInput,
            onSubmit = actions.onSubmit,
            onClear = actions.onClear,
        )
        FilterRow(texts = texts, state = state, sheet = sheet, focus = focus, onSheet = actions.onSheet)
    }
}

/** 打开着的半屏；关闭后焦点回到打开它的那个按钮。 */
@Composable
private fun ListSheets(
    config: OrderListConfig,
    actions: OrderListActions,
    state: OrderListSnapshot,
    sheet: OrderSheet?,
    focus: HeaderFocus,
) {
    val texts = config.texts
    when (sheet) {
        OrderSheet.STATUS -> {
            StatusSheet(texts, state.conditions.group, focus.status, actions.onGroup, actions.onCloseSheet)
        }

        OrderSheet.PLATFORM -> {
            PlatformSheet(texts, state.conditions.platform, focus.platform, actions.onPlatform, actions.onCloseSheet)
        }

        OrderSheet.MONTH -> {
            MonthSheet(
                texts,
                state.conditions.month,
                state.earliestVisibleDate,
                config.clock(),
                focus.month,
                actions.onMonth,
                actions.onCloseSheet,
            )
        }

        // 只属于分享子 Tab（恢复出来的旧标记不在自购子 Tab 上弹）
        OrderSheet.SHARE_HELP -> {
            if (state.scope == OrderQuery.SHARE) {
                ShareHelpSheet(
                    texts,
                    focus.shareHelp,
                    onContact = { config.env.contactService(OrderRoutes.ORDER_LIST) },
                    onDismiss = actions.onCloseSheet,
                )
            }
        }

        null -> {
            Unit
        }
    }
}

internal enum class OrderHelpPlacement { TITLE, PINNED, CARD }

internal fun orderHelpPlacement(
    scope: String,
    claimPinned: Boolean,
    pending: PendingTrackState?,
): OrderHelpPlacement =
    when {
        scope != OrderQuery.SELF -> OrderHelpPlacement.TITLE
        pending?.cards?.any { it.claimEntry } == true -> OrderHelpPlacement.CARD
        claimPinned -> OrderHelpPlacement.PINNED
        else -> OrderHelpPlacement.TITLE
    }

/** 列表最前面那一项里有什么（待跟单卡、置顶「订单帮助」、同步说明，从上到下）；都没有时整项不进列表。 */
private class ListHead(
    val pending: PendingTrackState?,
    val pinned: Boolean,
    val note: Boolean,
) {
    val shown: Boolean get() = pending != null || pinned || note

    /** 真的画了东西：待跟单服务一直占着这一项，没有卡片时是空的。 */
    val visible: Boolean get() = pending?.cards.orEmpty().isNotEmpty() || pinned || note
}

private fun listHead(
    state: OrderListSnapshot,
    pending: PendingTrackState?,
    placement: OrderHelpPlacement,
): ListHead {
    val self = state.scope == OrderQuery.SELF
    return ListHead(
        // 有待跟单服务时整项一直在（卡片来去不改变后面各项的下标）
        pending = pending.takeIf { self },
        pinned = placement == OrderHelpPlacement.PINNED,
        // 只在没有筛选、有订单、又没有同步卡时说一句（规格 app-order-list §1「同步说明」）
        note = state.phase == OrderListPhase.CONTENT && !state.filtered && pending.takeIf { self }?.cards.isNullOrEmpty(),
    )
}

@Composable
private fun ListHeadItem(
    head: ListHead,
    service: PendingTrackService?,
    config: OrderListConfig,
) {
    val onHelp = { config.env.open(OrderRoutes.HELP, EMPTY) }
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        if (service != null && head.pending != null) {
            PendingTrackCards(service, config.texts, onOrderHelp = onHelp, state = head.pending, readonly = config.readonly)
        }
        if (head.pinned) PinnedHelpRow(config.texts, onHelp)
        if (head.note) {
            Text(
                text = config.texts.text("order_list.sync_note"),
                style = CouliTypography.caption,
                color = CouliColors.textSecondary,
                modifier = Modifier.testTag(OrderTags.SYNC_NOTE),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OrderListBody(
    model: OrderListViewModel,
    actions: OrderListActions,
    config: OrderListConfig,
    state: OrderListSnapshot,
    pendingState: PendingTrackState?,
    placement: OrderHelpPlacement,
    masked: Boolean,
    scrollToTop: Flow<Unit>,
    modifier: Modifier,
) {
    val texts = config.texts
    val listState = rememberLazyListState(model.anchor.index, model.anchor.offset)
    val restoreGuard = remember(model) { RestoreGuard() }
    val head = listHead(state, pendingState, placement)
    KeepTopOnUpdate(state, listState)
    ScrollKeeping(
        model,
        actions,
        state,
        listState,
        leading = if (head.shown) 1 else 0,
        restoreGuard,
    )
    LaunchedEffect(listState, restoreGuard, scrollToTop) {
        scrollToTop.collectLatest {
            // 还在恢复上次的位置时，要求回顶等于用户接管：不再把列表拉回旧位置
            restoreGuard.touched()
            if (listState.canScrollBackward) listState.animateScrollToItem(0)
        }
    }
    val pullState = rememberPullToRefreshState()
    // 下拉刷新：42901 禁用期内手势不可用（enabled = false；执行层也拦）
    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .pullToRefresh(
                    isRefreshing = state.refreshing,
                    state = pullState,
                    enabled = !state.blocked,
                    onRefresh = actions.onRefresh,
                ),
    ) {
        LazyColumn(
            state = listState,
            modifier =
                Modifier
                    .fillMaxSize()
                    .testTag(OrderTags.LIST)
                    // 第 1 轮修复 R1-06：恢复期间手指按下即算用户接管（未移动也取消），不消费事件
                    .pointerInput(restoreGuard) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            restoreGuard.touched()
                        }
                    },
            contentPadding =
                PaddingValues(
                    start = CouliSpacing.space4,
                    top = CouliSpacing.space2,
                    end = CouliSpacing.space4,
                    bottom = CouliSpacing.space4,
                ),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            if (head.shown) item(key = HEAD_KEY) { ListHeadItem(head, model.pending, config) }
            when (state.phase) {
                OrderListPhase.LOADING -> {
                    items(SKELETON_COUNT) { SkeletonOrderCard(texts) }
                }

                OrderListPhase.ERROR -> {
                    item(key = ERROR_KEY) { ListError(texts, state, actions.onRetry) }
                }

                OrderListPhase.EMPTY -> {
                    val fill = emptyFill(head, if (constraints.hasBoundedHeight) maxHeight else null)
                    item(key = EMPTY_KEY) { ListEmpty(texts, state, actions, config, fill) }
                }

                OrderListPhase.CONTENT -> {
                    // 渲染时取出普通值（APP-09 共性第 63 条）：复制回调只用这一轮的轮次，执行时不读最新状态（APP-08 共性第 41 条）
                    val round = state.round
                    val identity = state.identity
                    items(state.items, key = { it.orderId }) { item ->
                        OrderCard(
                            item = item,
                            texts = texts,
                            masked = masked,
                            now = config.clock(),
                            actions =
                                OrderCardActions(
                                    onOpen = { actions.onOpen(item.orderId) },
                                    onCopy = item.orderNo?.let { no -> { actions.onCopy(item.orderId, no, round, identity) } },
                                    onRetryAmounts = { actions.onRetryAmounts(item.orderId, round, identity) },
                                    retryEnabled = !state.blocked && item.orderId !in state.retryingRows,
                                ),
                        )
                    }
                    item(key = FOOTER_KEY) { ListTail(texts, state, config, actions.onRetry) }
                }

                else -> {
                    Unit
                }
            }
        }
        PullToRefreshDefaults.Indicator(
            state = pullState,
            isRefreshing = state.refreshing,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

/** 停在最顶上时静默更新带来了新订单：仍停在最顶上，新订单直接可见；已往下滑的由列表按订单号保持原位。 */
@Composable
private fun KeepTopOnUpdate(
    state: OrderListSnapshot,
    listState: LazyListState,
) {
    val first = state.items.firstOrNull()?.orderId
    val seen = remember(listState) { arrayOf<Any?>(state.round, first) }
    SideEffect {
        val inserted = seen[0] == state.round && seen[1] != null && seen[1] != first
        seen[0] = state.round
        seen[1] = first
        val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        if (inserted && atTop && !listState.isScrollInProgress) listState.requestScrollToItem(0)
    }
}

/**
 * 滚动位置：新一轮查询滚回顶部（返回本页、切回 Tab、重建、恢复时轮次没变，不滚）；记录锚点（第一个可见项的下标、偏移与订单号）；接近底部时加载更多。
 * 进程回收后的一次性恢复（APP-06a 第 40–43 条，APP-08 共性第 10 条）：按保存的订单号找目标卡——列表首次可交互时先回到顶部并记下基准位置；目标
 * 还没加载就按保存的查询条件继续翻页（不丢弃恢复任务）；目标就绪后一次 scrollToItem 让目标卡顶对齐，不做卡内偏移细调；每次挪动前比对基准，被
 * 用户（或别的来源）挪过就取消；翻到底、翻页失败或列表变空仍找不到时放弃，停在顶部。[leading] 为列表卡前面的项数（待跟单卡、置顶帮助、同步说明合成的那一项，有就是 1）。
 */
@Composable
@Suppress("CyclomaticComplexMethod") // 一次性恢复逐步判定
private fun ScrollKeeping(
    model: OrderListViewModel,
    actions: OrderListActions,
    state: OrderListSnapshot,
    listState: LazyListState,
    leading: Int,
    guard: RestoreGuard,
) {
    // 放弃恢复（换条件、列表变空或失败、被挪动、翻到底仍找不到）：恢复期间冻结的锚点立即改记当前位置，不留旧目标（共性第 17、24 条）
    val giveUp = {
        model.restoreDone()
        actions.onScrolled(anchorOf(listState, model))
    }
    // 第 1 轮修复 R1-06：恢复全过程（含等翻页的网络等待期）持续记录用户接管——触摸按下、不是本任务的滚动（拖动、惯性、读屏、键盘 / 焦点）、
    // 项数没变而位置变了；一旦接管就放弃并按当前位置记录，之后即使回到原位置也不再恢复（pendingRestore 已清）
    val takeOver = {
        if (model.pendingRestore != null) {
            model.restoreEnd = OrderListViewModel.RESTORE_TAKEN_OVER
            giveUp()
        }
    }
    // FU-AND-0717 第 3 轮（R2-05）：恢复决策还在延后（身份 / 分区没确认）时，触摸与用户滚动同样记为接管，身份确认后不再用旧记录覆盖。
    // 末轮窄修 R3-04：常驻的滚动监听不随 actions 重启，经最新渲染身份的引用调用（分阶段确认身份换了票据之后，旧票据不会让接管被拒）
    val currentActions by rememberUpdatedState(actions)
    guard.onTouch = {
        model.onUserTouch(currentActions.ticket)
        takeOver()
    }
    LaunchedEffect(listState, guard) {
        var last: Pair<Pair<Int, Int>, Int>? = null
        snapshotFlow { Triple(listState.isScrollInProgress, listState.position(), listState.layoutInfo.totalItemsCount) }
            .collect { (scrolling, position, count) ->
                // 延后期间：不是本页自己挪的滚动、或项数没变而位置变了（读屏 / 键盘 / 焦点移动，没有触摸按下）都记为接管
                val moved = last?.let { (p, c) -> c == count && p != position } == true
                last = position to count
                if ((scrolling || moved) && !guard.moving) model.onUserTouch(currentActions.ticket)
                if (model.pendingRestore == null || guard.moving) return@collect
                val expected = guard.expected ?: return@collect
                when {
                    scrolling -> takeOver()

                    count == guard.expectedCount && position != expected -> takeOver()

                    // 项数变了（翻页到达、布局追上）而没有滚动在进行：按此刻位置重设基准
                    count != guard.expectedCount -> guard.rebase(position, count)
                }
            }
    }
    LaunchedEffect(state.round) {
        if (model.seenRound != state.round) {
            model.seenRound = state.round
            // 用户换了条件（新一轮查询）：放弃进行中的恢复，之后照常记录锚点（APP-08 共性第 17 条）
            model.restoreDone()
            listState.scrollToItem(0)
            actions.onScrolled(anchorOf(listState, model))
        }
    }
    val restoreBase = remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(state.phase, state.items.size, state.endReached, state.loadingMore, state.loadMoreError) {
        val target = model.pendingRestore ?: return@LaunchedEffect
        // 每次挂起（滚动）之后复核：恢复任务仍是这一个、查询轮次没变（会话换代、换条件都会清掉恢复或换轮次），失效后不滚动、不持久化（共性第 24 条）
        val round = state.round
        val valid = { model.pendingRestore == target && model.controller.state.value.round == round && model.live(currentActions.ticket) }
        when (state.phase) {
            OrderListPhase.CONTENT -> Unit
            OrderListPhase.EMPTY, OrderListPhase.ERROR -> return@LaunchedEffect giveUp()
            else -> return@LaunchedEffect
        }
        val base =
            restoreBase.value ?: run {
                // 基准在列表首次可交互时建立：先回到顶部（列表自己保存的旧下标会被第一页的条数截断，不能当基准）
                guard.own(listState) { listState.scrollToItem(0) }
                listState.position().also { restoreBase.value = it }
            }
        if (!valid()) return@LaunchedEffect
        if (listState.position() != base) return@LaunchedEffect giveUp()
        val row = state.items.indexOfFirst { it.orderId == target }
        when {
            row >= 0 -> {
                // 自己的每次定位之后按实际位置重设基准（之后状态变化再进来时，基准比对只抓别人的移动）
                alignRestoreTarget(model, actions, state, listState, leading + row, valid, giveUp, guard) { restoreBase.value = it }
            }

            state.loadMoreError != null || state.endReached -> {
                giveUp()
            }

            !state.loadingMore -> {
                if (!actions.onLoadMore()) giveUp()
            }

            else -> {
                Unit
            }
        }
    }
    // 渲染身份换了（换号、清理）就重启：旧收集器捕获的旧身份不再写锚点
    LaunchedEffect(listState, actions) {
        snapshotFlow { anchorOf(listState, model) }
            .distinctUntilChanged()
            .collect { actions.onScrolled(it) }
    }
    // 42901 禁用期结束（blocked 变了）也重看一次：停在底部时不用再滑一下才接着翻
    LaunchedEffect(listState, state.items.size, state.endReached, state.blocked, actions) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo
                .lastOrNull()
                ?.index ?: 0
        }.distinctUntilChanged()
            .collect { last -> if (last >= listState.layoutInfo.totalItemsCount - LOAD_AHEAD) actions.onLoadMore() }
    }
}

/**
 * 目标卡已加载：顶对齐并按真实布局确认落点（F-X-18 / 补充，FU-AND-0717：不在 scrollToItem 返回后就算完成；[awaitLanding] 逐帧看布局，布局滞后时等它追上
 * 再补发，帧上限内没确认按没确认结束）。确认期间持续判接管：不是本任务造成的滚动（拖动、惯性、读屏滚动、键盘 / 焦点移动）或项数没变而位置变了（同卡片内
 * 小幅滚动）→ 立即放弃并按当前位置记录，之后不再定位。
 * 目标在已加载内容末尾、被列表底部截住（F-X-20：顶不上去）：还能翻页就先翻页、等新的一页到了再对齐（恢复任务保留）；正在翻页时等它结束（不重复发请求）；
 * 翻页失败、到底或翻不动时停在已能到的最近位置结束，不挂死。完成时按实际布局记锚点（不记假设的落点）。
 */
@Suppress("LongParameterList", "ReturnCount", "CyclomaticComplexMethod") // 接管 / 确认 / 截住翻页 / 结束逐步判定
private suspend fun alignRestoreTarget(
    model: OrderListViewModel,
    actions: OrderListActions,
    state: OrderListSnapshot,
    listState: LazyListState,
    index: Int,
    valid: () -> Boolean,
    giveUp: () -> Unit,
    guard: RestoreGuard,
    onMoved: (Pair<Int, Int>) -> Unit,
) {
    val landing = RestoreLanding(index, 0)
    // 接管由持续的监视（[RestoreGuard]，触摸 / 滚动 / 位置变化）判定并清掉恢复任务；这里每帧复核任务仍有效
    val step =
        awaitLanding(landing, { RestoreLanding.layoutOf(listState) }, valid) {
            guard.own(listState) { listState.scrollToItem(index) }
            onMoved(listState.position())
        }
    // 接管 / 失效（step 为 null）：结束原因已由接管处记下，这里什么都不做
    step ?: return
    model.restoreEnd =
        if (step == RestoreLanding.Step.CONFIRMED) OrderListViewModel.RESTORE_LANDED else OrderListViewModel.RESTORE_NOT_CONFIRMED
    if (step != RestoreLanding.Step.CONFIRMED) return giveUp()
    val clamped = listState.firstVisibleItemIndex != index && !listState.canScrollForward
    if (clamped && state.loadMoreError == null && !state.endReached) {
        // 目标之后不够一屏：先翻页再对齐（翻页中就等它结束，状态变化会再进来）
        model.restoreEnd = OrderListViewModel.RESTORE_PAGING
        if (state.loadingMore || actions.onLoadMore()) return
    }
    model.restoreDone()
    // 对齐完成才更新持久化锚点（恢复期间的滚动记录被冻结）：按真实布局记落点
    actions.onScrolled(anchorOf(listState, model))
}

/**
 * 一次性恢复的接管判定状态（第 1 轮修复 R1-06）：本任务自己挪动列表期间（[own]）不判接管，挪完按实际位置记基准；触摸按下（[touched]）交给 [onTouch]。
 */
internal class RestoreGuard {
    var moving: Boolean = false
        private set
    var expected: Pair<Int, Int>? = null
        private set
    var expectedCount: Int = -1
        private set
    var onTouch: () -> Unit = {}

    fun touched() = onTouch()

    fun rebase(
        position: Pair<Int, Int>,
        count: Int,
    ) {
        expected = position
        expectedCount = count
    }

    suspend fun own(
        listState: LazyListState,
        move: suspend () -> Unit,
    ) {
        moving = true
        try {
            move()
        } finally {
            moving = false
            rebase(listState.position(), listState.layoutInfo.totalItemsCount)
        }
    }
}

/**
 * 当前锚点：顶部第一张没有整张滚进上内边距的项（列表有上内边距，顶对齐时前一项会露在内边距里，不能把它当锚点）；它是当前列表里的订单卡时带订单号。
 */
private fun anchorOf(
    listState: LazyListState,
    model: OrderListViewModel,
): OrderAnchor {
    val first = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.offset + it.size > 0 }
    val id =
        (first?.key as? String)?.takeIf { k ->
            model.controller.state.value.items
                .any { it.orderId == k }
        }
    return OrderAnchor(first?.index ?: listState.firstVisibleItemIndex, first?.let { -it.offset } ?: 0, id)
}

@Composable
private fun ListError(
    texts: OrderTexts,
    state: OrderListSnapshot,
    onRetry: () -> Boolean,
) {
    val view = state.error ?: return
    Box(modifier = Modifier.fillMaxWidth().testTag(OrderTags.ERROR)) {
        ErrorState(
            title = texts.text(OrderUi.LOAD_FAILED_KEY),
            message = OrderErrorAction.message(texts, view),
            // 42901 禁用期内【重试】置灰（与执行层同一份禁用期）
            retry = StateAction(texts.text(OrderUi.RETRY_KEY), enabled = !state.blocked) { onRetry() },
        )
    }
}

/** 空态所在那一项的最小高：列表里只看得到它时占满可视区（空态居中、【联系客服】在底部）；前面还有待跟单卡等内容时为 0，照常往下排。[viewport] 为列表高。 */
private fun emptyFill(
    head: ListHead,
    viewport: Dp?,
): Dp {
    if (head.visible || viewport == null) return 0.dp
    // 上下留白；空着的那一项还多一段项间距
    val gaps = CouliSpacing.space2 + CouliSpacing.space4 + if (head.shown) CouliSpacing.space3 else 0.dp
    return viewport - gaps
}

@Composable
private fun ListEmpty(
    texts: OrderTexts,
    state: OrderListSnapshot,
    actions: OrderListActions,
    config: OrderListConfig,
    minHeight: Dp,
) {
    Column(modifier = Modifier.fillMaxWidth().heightIn(min = minHeight), verticalArrangement = Arrangement.SpaceBetween) {
        Spacer(Modifier)
        if (state.filtered) {
            FilterEmpty(texts, state, actions)
        } else {
            Box(modifier = Modifier.fillMaxWidth().testTag(OrderTags.EMPTY), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = texts.text("order_list.empty.${state.scope}.title"),
                    message = texts.text("order_list.empty.${state.scope}.message"),
                    icon = CouliIcons.orders,
                    // 实心主按钮、紧凑宽（不通栏）
                    action =
                        StateAction(
                            texts.text("order_list.empty.action"),
                            primary = true,
                        ) { config.env.open(OrderRoutes.HOME, EMPTY) },
                )
            }
        }
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            HistoryHint(texts, state, config)
            ContactRow(texts, config)
        }
    }
}

/**
 * 带筛选或搜索词而没有结果（BR-TEXT-14 `order_list.empty_filtered` / `order_list.search.none`）：写明当前筛选，给【清除筛选条件】【清除搜索】
 * （各清各的，都有就都给）；不出【去首页逛逛】。礼貌播报。
 */
@Composable
private fun FilterEmpty(
    texts: OrderTexts,
    state: OrderListSnapshot,
    actions: OrderListActions,
) {
    val conditions = filterLabels(texts, state).active
    val searched = state.conditions.q != null
    val lines =
        listOfNotNull(
            texts
                .format("filter.current", mapOf("conditions" to conditions.joinToString(texts.text("filter.separator"))))
                .takeIf { conditions.isNotEmpty() },
            texts.text("order_list.search.share_hint").takeIf { searched && state.scope == OrderQuery.SHARE },
        )
    Column(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag(OrderTags.SEARCH_EMPTY),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyState(
            title = texts.text(if (conditions.isEmpty()) "order_list.search.none" else "order_list.empty_filtered"),
            message = lines.joinToString("\n").ifEmpty { null },
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            if (conditions.isNotEmpty()) {
                ClearButton(texts.text("filter.clear"), OrderTags.CLEAR_FILTERS, !state.blocked, actions.onClearFilters)
            }
            if (searched) {
                ClearButton(texts.text("order_list.search.clear"), OrderTags.CLEAR_SEARCH, !state.blocked, actions.onClear)
            }
        }
    }
}

@Composable
private fun ClearButton(
    text: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    CouliButton(
        text = text,
        onClick = onClick,
        variant = CouliButtonVariant.SECONDARY,
        size = CouliButtonSize.COMPACT,
        enabled = enabled,
        modifier = Modifier.testTag(tag),
    )
}

/** 历史范围提示：「仅显示 {date} 以来的订单…」（服务端给了最早可查日期才有）。 */
@Composable
private fun HistoryHint(
    texts: OrderTexts,
    state: OrderListSnapshot,
    config: OrderListConfig,
) {
    val date = state.earliestVisibleDate ?: return
    Text(
        text = texts.format("order_list.history_hint", mapOf("date" to CouliFormat.dateOnly(date, config.clock()))),
        style = CouliTypography.caption,
        color = CouliColors.textSecondary,
        modifier = Modifier.fillMaxWidth().testTag(OrderTags.HISTORY_HINT),
    )
}

/** 末尾【联系客服】：来源是订单列表。 */
@Composable
private fun ContactRow(
    texts: OrderTexts,
    config: OrderListConfig,
) {
    Box(modifier = Modifier.fillMaxWidth().couliCard()) {
        ListRow(
            title = texts.text(OrderUi.CONTACT_KEY),
            onClick = { config.env.contactService(OrderRoutes.ORDER_LIST) },
            modifier = Modifier.clip(RoundedCornerShape(CouliRadius.card)).testTag(OrderTags.CONTACT_CS),
        )
    }
}

/**
 * 有订单时的列表末尾（合成一项，最后一张订单卡露出时就去取下一页）：翻页中一张骨架卡；翻页失败「加载失败」+ 原因 +【重试】（先播报、焦点到
 * 【重试】）；全部加载完「没有更多了」，有搜索词时换成「找到 {n} 笔订单」；下面是历史范围提示，再下面【联系客服】（后面还有订单时不出，免得来回跳）。
 */
@Composable
private fun ListTail(
    texts: OrderTexts,
    state: OrderListSnapshot,
    config: OrderListConfig,
    onRetry: () -> Boolean,
) {
    val error = state.loadMoreError
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
        when {
            state.loadingMore -> Box(modifier = Modifier.testTag(OrderTags.LOAD_MORE)) { SkeletonOrderCard(texts) }
            error != null -> LoadMoreError(texts, OrderErrorAction.message(texts, error), enabled = !state.blocked, onRetry)
            state.endReached -> EndLine(texts, state)
        }
        HistoryHint(texts, state, config)
        if (state.endReached || error != null || state.blocked) ContactRow(texts, config)
    }
}

@Composable
private fun EndLine(
    texts: OrderTexts,
    state: OrderListSnapshot,
) {
    val searched = state.conditions.q != null
    val found = texts.format("order_list.search.result_count", mapOf("n" to state.items.size.toString()))
    val mark =
        if (searched) {
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(OrderTags.SEARCH_FOUND)
        } else {
            Modifier.testTag(OrderTags.END)
        }
    Text(
        text = if (searched) found else texts.text("list.no_more"),
        style = CouliTypography.caption,
        color = CouliColors.textSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().then(mark),
    )
}

@Composable
private fun LoadMoreError(
    texts: OrderTexts,
    message: String,
    enabled: Boolean,
    onRetry: () -> Boolean,
) {
    val retryFocus = remember { FocusRequester() }
    val title = texts.text(OrderUi.LOAD_FAILED_KEY)
    ErrorAnnouncement(title + message, retryFocus)
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Text(text = title, style = CouliTextStyles.footnoteSemibold, color = CouliColors.textPrimary)
        Text(
            text = message,
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag(OrderTags.LOAD_MORE_ERROR),
        )
        CouliButton(
            text = texts.text(OrderUi.RETRY_KEY),
            onClick = { onRetry() },
            variant = CouliButtonVariant.SECONDARY,
            size = CouliButtonSize.COMPACT,
            enabled = enabled,
            modifier = Modifier.couliFocusTarget(retryFocus).testTag(OrderTags.RETRY),
        )
    }
}

/** 轻提示（页顶，2 秒）：同一句再提示时 [id] 不同，重新播报（复制成功 polite 播报一次）。 */
@Composable
internal fun ToastHost(
    message: String,
    id: Long,
    error: Boolean,
    tag: String,
    onDone: () -> Unit,
) {
    LaunchedEffect(id) {
        delay(TOAST_MILLIS)
        onDone()
    }
    Box(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(top = CouliSpacing.space12),
        contentAlignment = Alignment.TopCenter,
    ) {
        CouliToast(
            message = message,
            icon = if (error) CouliIcons.alert else CouliIcons.check,
            announcementId = id,
            modifier = Modifier.testTag(tag),
        )
    }
}

private val EMPTY = kotlinx.serialization.json.JsonObject(emptyMap())
private const val LIST_VM_KEY = "order_list"
private const val HEAD_KEY = "head"
private const val ERROR_KEY = "error"
private const val EMPTY_KEY = "empty"
private const val FOOTER_KEY = "footer"
private const val SKELETON_COUNT = 3
private const val LOAD_AHEAD = 2
private const val TOAST_MILLIS = 2_000L

private fun LazyListState.position(): Pair<Int, Int> = firstVisibleItemIndex to firstVisibleItemScrollOffset

/** 订单卡上的操作：打开详情、复制单号（只有自购单有）、金额全部缺失时只重取这一笔（[retryEnabled] 为假时按钮置灰）。 */
internal class OrderCardActions(
    val onOpen: () -> Unit,
    val onCopy: (() -> Unit)?,
    val onRetryAmounts: () -> Unit,
    val retryEnabled: Boolean,
)

/**
 * 本次组合交给列表页控件的全部用户回调（R2-01）：每个都捕获组合时取出的渲染身份 [ticket]（普通值），执行时交给 ViewModel 比较；身份失效（换号、
 * 撤回 / 切环境清理、作废旧列表）后不写内存、保存状态与恢复记录，不发请求。挂在页面根节点的语义属性 [Key] 上（同一批对象），测试与无障碍工具可取出。
 */
class OrderListActions internal constructor(
    model: OrderListViewModel,
    val ticket: OrderPageTicket,
) {
    val onScope: (String) -> Unit = { model.selectScope(ticket, it) }
    val onInput: (String) -> Unit = { model.onInput(ticket, it) }
    val onSubmit: () -> Unit = { model.submit(ticket) }
    val onClear: () -> Unit = { model.clearInput(ticket) }
    val onGroup: (String) -> Unit = { model.chooseGroup(ticket, it) }
    val onClearFilters: () -> Unit = { model.clearFilters(ticket) }
    val onSheet: (OrderSheet) -> Unit = { model.openSheet(ticket, it) }
    val onCloseSheet: () -> Unit = { model.closeSheet(ticket) }
    val onPlatform: (String?) -> Unit = { model.choosePlatform(ticket, it) }
    val onMonth: (String?) -> Unit = { model.chooseMonth(ticket, it) }
    val onRefresh: () -> Unit = { model.pullRefresh(ticket) }
    val onRetry: () -> Boolean = { model.retry(ticket) }
    val onLoadMore: () -> Boolean = { model.loadMore(ticket) }
    val onOpen: (String) -> Unit = { model.openDetail(ticket, it) }
    val onCopy: (
        String,
        String,
        Long,
        OrderListIdentity?,
    ) -> Unit = { id, no, round, identity -> model.copy(ticket, id, no, round, identity) }
    val onRetryAmounts: (
        String,
        Long,
        OrderListIdentity?,
    ) -> Unit = { id, round, identity -> model.retryAmounts(ticket, id, round, identity) }
    val onScrolled: (OrderAnchor) -> Unit = { model.onScrolled(ticket, it) }

    companion object {
        /** 页面根节点上的语义属性：本次组合的回调。 */
        val Key = SemanticsPropertyKey<OrderListActions>("OrderListActions")
    }
}
