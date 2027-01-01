package com.couli.feature.orders

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.couliCard
import com.couli.core.orders.OrderActionButton
import com.couli.core.orders.OrderAppealLookup
import com.couli.core.orders.OrderAppealResult
import com.couli.core.orders.OrderDetail
import com.couli.core.orders.OrderDetailActions
import com.couli.core.orders.OrderErrorAction
import com.couli.core.orders.OrderTexts
import com.couli.core.orders.PriceCompareEntry
import com.couli.core.orders.WhyNoRebate
import com.couli.generated.Routes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 订单详情（OrderDetail 路由；设计稿 orders.detail、orders.shareDetail；app-order-detail.md）：状态卡（[StatusCard]：状态、一个醒目金额、说明）、
 * 商品卡（卡底整行「查看商品」）、订单进度、【问问 AI】和【订单帮助】整行卡，分享单末尾另有「收益看板」（路由可用时）与【联系客服】；底部固定栏
 * 只放【去提现】（整宽白底、内容限宽）。断网时顶部黄条带【重试】。30701 显示空态不重试；「问问 AI」只在 Agent 可用的构建与环境里显示（APP-10 G27，带 {order_id}，不自动发送）。
 * 大屏内容限宽 600 居中。
 */
@Composable
fun OrderDetailScreen(config: OrderDetailConfig) {
    val model: OrderDetailViewModel = viewModel { OrderDetailViewModel(config, createSavedStateHandle()) }
    model.update(config)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.controller.onResumed() }
    val state by model.controller.state.collectAsStateWithLifecycle()
    val noMask = remember { MutableStateFlow(false) }
    val masked by (config.mask?.hidden ?: noMask).collectAsStateWithLifecycle()
    val texts = config.texts
    val detail = state.detail.takeIf { state.phase !in BLANK_PHASES }
    // 渲染时的版本（普通值，R2-01、R3-02）：底栏回调只拿它比较，不在执行时读最新状态
    val version = state.version
    val (cardButtons, barButtons) =
        state.actions?.takeIf { detail != null }?.let(OrderUi::splitActions)
            ?: (emptyList<OrderActionButton>() to emptyList())
    val hasBar = barButtons.isNotEmpty()
    Box(modifier = Modifier.fillMaxSize().background(CouliColors.backgroundCanvas).testTag(OrderTags.DETAIL_PAGE)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Column(modifier = Modifier.widthIn(max = OrderUi.MAX_WIDTH.dp).fillMaxSize().statusBarsPadding()) {
                    NavBar(
                        // 取到数据才知道是不是分享单：之前先写「订单详情」
                        title = texts.text(if (detail?.summary?.isShare == true) "order_detail.title_share" else "order_detail.title"),
                        backLabel = texts.text("order_detail.back"),
                        onBack = config.onBack,
                        modifier = Modifier.testTag(OrderTags.DETAIL_BACK),
                    )
                    when {
                        state.phase == OrderDetailPhase.LOADING -> DetailSkeleton(texts)
                        state.phase == OrderDetailPhase.NOT_FOUND -> DetailNotFound(texts)
                        state.phase == OrderDetailPhase.ERROR -> DetailError(model, texts, state)
                        detail != null -> DetailContent(model, config, state, detail, masked, cardButtons, hasBar, Modifier.weight(1f))
                    }
                }
            }
            if (hasBar) {
                DetailBottomBar(texts, barButtons) { model.controller.action(version, it) }
            }
        }
        state.toast?.let { toast ->
            ToastHost(texts.text(toast.key), toast.id, toast.error, OrderTags.DETAIL_TOAST) { model.controller.consumeToast(toast.id) }
        }
    }
}

private val BLANK_PHASES = setOf(OrderDetailPhase.LOADING, OrderDetailPhase.NOT_FOUND, OrderDetailPhase.ERROR)

@Composable
private fun DetailNotFound(texts: OrderTexts) {
    Box(modifier = Modifier.fillMaxWidth().testTag(OrderTags.DETAIL_EMPTY)) {
        EmptyState(title = texts.text("error.${OrderErrorAction.NOT_FOUND}"), icon = CouliIcons.orders)
    }
}

@Composable
private fun DetailError(
    model: OrderDetailViewModel,
    texts: OrderTexts,
    state: OrderDetailSnapshot,
) {
    val view = state.error
    // 渲染时的版本与会话身份（普通值，R2-01、R3-02；APP-09 共性第 63 条）
    val version = state.version
    val owner = state.owner
    Box(modifier = Modifier.fillMaxWidth().testTag(OrderTags.DETAIL_ERROR)) {
        ErrorState(
            title = texts.text("order_list.load_failed"),
            message = view?.let { OrderErrorAction.message(texts, it) },
            // 42901 禁用期内【重试】置灰（与执行层同一份禁用期）
            retry =
                StateAction(
                    texts.text("order_list.retry"),
                    enabled = !state.blocked,
                ) { model.controller.retry(version, owner) },
        )
    }
}

/** 没给 [OrderDetailConfig.askAiVisible] 时的常量「可见」。 */
private val ASK_AI_ALWAYS: StateFlow<Boolean> = MutableStateFlow(true)

@Suppress("LongParameterList") // 页面状态、渲染时快照与卡内按钮逐项给
@Composable
private fun DetailContent(
    model: OrderDetailViewModel,
    config: OrderDetailConfig,
    state: OrderDetailSnapshot,
    detail: OrderDetail,
    masked: Boolean,
    cardButtons: List<OrderActionButton>,
    bottomBar: Boolean,
    modifier: Modifier,
) {
    val texts = config.texts
    // 有底栏时由底栏处理导航栏（不变）；无底栏时滚动内容底部 max(导航栏, 24)，滚到底末卡不落入系统导航区（r1 S2-3）
    val navigation = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottom = if (bottomBar) CouliSpacing.space6 else max(navigation, CouliSpacing.space6)
    // 渲染时的版本与会话身份（普通值）：回调只拿它们比较（R3-02）
    val version = state.version
    val owner = state.owner
    val controller = model.controller
    // 换了数据就收起比价摘要（半屏里的【查看完整说明】带渲染时的版本）
    var helpOpen by remember(version) { mutableStateOf(false) }
    val helpFocus = remember { FocusRequester() }
    val actions = state.actions ?: OrderDetailActions.of(detail)
    val handlers =
        DetailHandlers(
            onHelp = { helpOpen = true },
            onAppeal = { controller.openAppeal(version) },
            onAction = { controller.action(version, it) },
            onRefresh = { controller.retry(version, owner) },
            onToggleMask = { config.mask?.toggle() },
            onContact = { controller.contactService(version) },
        )
    val status =
        StatusCardModel(
            detail = detail,
            why = WhyNoRebate.of(detail),
            help = PriceCompareEntry.of(detail, config.env.helpLinks(), Routes.all)?.anchor,
            helpFocus = helpFocus,
            actions = actions,
            appealResult = (state.appeal as? OrderAppealLookup.Loaded)?.latest?.takeIf { it.result != OrderAppealResult.PROCESSING },
            cardButtons = cardButtons,
            masked = masked,
            blocked = state.blocked,
            now = config.clock(),
        )
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, top = CouliSpacing.space2, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        state.staleAt?.let {
            // 【重试】遵守会话级 42901 禁用期（置灰、执行层也拦）；成功后更新内容与缓存、提示条消失
            StaleBanner(
                texts,
                it,
                config.clock(),
                OrderTags.DETAIL_STALE,
                outer = PaddingValues(0.dp),
                retry = StateAction(texts.text(OrderUi.RETRY_KEY), enabled = !state.blocked) { controller.retry(version, owner) },
                retryTag = OrderTags.DETAIL_STALE_RETRY,
            )
        }
        StatusCard(texts, status, handlers)
        ProductCard(texts, detail, onViewProduct = { controller.viewProduct(version) }, onCopy = { controller.copy(version) })
        TimelineCard(texts, detail, config.clock(), masked)
        // 【问问 AI】（APP-10 G27；APP-08v O31：时间线之后的整行卡）；入口关闭（agent.entry.visible=false、Agent 不可用）时不绘制（R1-04、G56）
        val askShown by (config.askAiVisible ?: ASK_AI_ALWAYS).collectAsStateWithLifecycle()
        config.askAi?.takeIf { askShown }?.let { ask ->
            DetailEntryRow(texts.text("order_detail.ask_ai"), CouliIcons.chat, OrderTags.ASK_AI, onClick = ask)
        }
        DetailEntryRow(texts.text("order_list.find_entry"), CouliIcons.help, OrderTags.ORDER_HELP) {
            controller.openOrderHelp(version)
        }
        if (detail.summary.isShare) ShareEntries(config, controller, version, contact = OrderDetailActions.writable(detail))
    }
    if (helpOpen) {
        PriceCompareSheet(
            texts,
            restore = helpFocus,
            onArticle = {
                helpOpen = false
                controller.openHelp(version)
            },
            onDismiss = { helpOpen = false },
        )
    }
}

/** 分享单末尾两行（设计稿 orders.shareDetail）：「收益看板」只在本端路由可用时出现；【联系客服】只在 [contact] 时出现（BR-TEXT-05）。 */
@Composable
private fun ShareEntries(
    config: OrderDetailConfig,
    controller: OrderDetailController,
    version: Long,
    contact: Boolean,
) {
    val texts = config.texts
    if (config.env.routeAvailable(OrderRoutes.EARNINGS)) {
        DetailEntryRow(
            texts.text("order_detail.earnings"),
            CouliIcons.barChart,
            OrderTags.DETAIL_EARNINGS,
            note = texts.text("order_detail.earnings.note"),
        ) { controller.openEarnings(version) }
    }
    if (contact) {
        DetailEntryRow(texts.text(OrderUi.CONTACT_KEY), CouliIcons.headset, OrderTags.DETAIL_SHARE_CONTACT) {
            controller.contactService(version)
        }
    }
}

/**
 * 底部固定栏（G-O06：只放状态固有的【去提现】）：白底整宽（≥600 仍铺满）+ 顶部 1 分隔线，内部按钮列限宽 600 居中；内边距 上 12 / 左右 16 /
 * 下 max(导航栏, 16)；通栏主按钮 48、17/600。按钮 tag 与回调（渲染时版本）不变。
 */
@Composable
private fun DetailBottomBar(
    texts: OrderTexts,
    buttons: List<OrderActionButton>,
    onAction: (OrderActionButton) -> Unit,
) {
    val navigation = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(modifier = Modifier.fillMaxWidth().background(CouliColors.backgroundSurface).testTag(OrderTags.DETAIL_BOTTOM_BAR)) {
        CouliDivider()
        Box(
            modifier = Modifier.fillMaxWidth().padding(top = CouliSpacing.space3, bottom = max(navigation, CouliSpacing.space4)),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.widthIn(max = OrderUi.MAX_WIDTH.dp).fillMaxWidth().padding(horizontal = CouliSpacing.space4),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            ) {
                buttons.forEach { button ->
                    CouliButton(
                        text = texts.text(actionLabelKey(button)),
                        onClick = { onAction(button) },
                        variant = CouliButtonVariant.PRIMARY,
                        modifier = Modifier.fillMaxWidth().testTag(OrderTags.DETAIL_ACTION_PREFIX + button.actionRaw),
                    )
                }
            }
        }
    }
}

/**
 * 加载骨架（O32，按真实结构摆三块）：状态卡（图标 + 标题行、一个大金额、一行小字）、商品卡（64 图 + 右列三行）、标题与 4 行进度（点 + 名称 + 时间）；
 * 读屏「加载中」，不画可见文字与假数据。
 */
@Composable
private fun DetailSkeleton(texts: OrderTexts) {
    val loading = texts.text("order_list.loading")
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, top = CouliSpacing.space2)
                .semantics { contentDescription = loading },
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        SkeletonCard {
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2), verticalAlignment = Alignment.CenterVertically) {
                Skeleton(Modifier.size(CouliSizes.iconMedium))
                Skeleton(Modifier.size(width = SKELETON_TITLE.dp, height = CouliSizes.iconMedium))
            }
            Skeleton(Modifier.size(width = SKELETON_AMOUNT.dp, height = SKELETON_VALUE.dp))
            Skeleton(Modifier.size(width = SKELETON_TIME.dp, height = SKELETON_LINE.dp))
        }
        SkeletonCard {
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                Skeleton(Modifier.size(THUMB.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                    Skeleton(Modifier.size(width = SKELETON_TITLE.dp, height = CouliSpacing.space4))
                    Skeleton(Modifier.size(width = SKELETON_LABEL.dp, height = SKELETON_LINE.dp))
                    Skeleton(Modifier.size(width = SKELETON_TITLE.dp, height = SKELETON_LINE.dp))
                }
            }
        }
        SkeletonCard {
            Skeleton(Modifier.size(width = SKELETON_TITLE.dp / 2, height = CouliSpacing.space4))
            repeat(TIMELINE_ROWS) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.size(CouliSpacing.space4), contentAlignment = Alignment.Center) {
                        Skeleton(Modifier.size(CouliSpacing.space2).clip(CircleShape))
                    }
                    Skeleton(Modifier.size(width = SKELETON_LABEL.dp, height = SKELETON_LINE.dp))
                    Spacer(Modifier.weight(1f))
                    Skeleton(Modifier.size(width = SKELETON_TIME.dp, height = SKELETON_LINE.dp))
                }
            }
        }
    }
}

@Composable
private fun SkeletonCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) { content() }
}

private const val SKELETON_TITLE = 140
private const val SKELETON_LABEL = 48
private const val SKELETON_AMOUNT = 180
private const val SKELETON_VALUE = 28
private const val SKELETON_LINE = 14
private const val SKELETON_TIME = 120
private const val THUMB = 64
private const val TIMELINE_ROWS = 4
