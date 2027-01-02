package com.couli.feature.product

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.BuyButton
import com.couli.core.designsystem.BuyButtonModel
import com.couli.core.designsystem.BuyButtonOverride
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.DETAIL_TITLE_TAG
import com.couli.core.designsystem.EmptyState
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ErrorState
import com.couli.core.designsystem.ErrorStateFocus
import com.couli.core.designsystem.MappedProductCard
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.ProductCardTexts
import com.couli.core.designsystem.ProductDetailView
import com.couli.core.designsystem.SnackbarAnchor
import com.couli.core.designsystem.StateAction
import com.couli.core.designsystem.couliFocusTarget
import com.couli.core.designsystem.snackbarAnchor
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** 详情页的文案（App 给：契约字典 → 草稿表）。 */
interface ProductTexts : ProductCardTexts {
    override fun format(
        key: String,
        vars: Map<String, String>,
    ): String
}

/** 详情页的出口（App 给）。 */
@Suppress("LongParameterList") // 各出口逐项给，都有缺省
class ProductPageActions(
    val onBack: () -> Unit = {},
    /** 【购买】：交给 App 层的购买流程（APP-06b：feature:trade 的 OpenPurchaseController，open、外跳、授权）。 */
    val onBuyIntent: (product: JsonObject, publicMode: Boolean) -> Unit = { _, _ -> },
    /** 搜相似商品（BR-PRICE-08）：经 Router 打开同平台搜索，有标题时用标题预填。 */
    val onSimilar: (product: JsonObject) -> Unit = {},
    /** 30143 商品信息已失效：【重新搜索】经 Router 打开 Search。 */
    val onResearch: () -> Unit = {},
    /** 【问问 AI】经 Router 打开 AgentChat（App 给；null 不绘制）。 */
    val onAskAi: (() -> Unit)? = null,
    /**
     * 【问问 AI】此刻是否绘制（App 订阅 `agent.entry.visible` / Agent 可用性，运行中变化随之更新，Android R1-04、共性第 39 条）；null 时只看 [onAskAi]。
     * 为 false 时不绘制按钮，也没有可点的回退回调。
     */
    val askAiVisible: StateFlow<Boolean>? = null,
    /**
     * 底栏组合胶囊左段【分享赚】（商品详情 v3、ProductPublic-v2；APP-13s F1）：App 只在本构建的 Router 能打开 ProductShare 时给（since 有值，
     * 或 Debug / Staging 的路由可用性覆盖打开）；null 不绘制（内测、Release 看不到入口，AC-S1-138）。参数为此刻的商品卡。
     */
    val onShare: ((product: JsonObject) -> Unit)? = null,
    /** 【客服】打开统一客服；没有接入时为 null，不绘制。与 AI 开没开放无关。 */
    val onCustomerService: (() -> Unit)? = null,
)

/** 没给 [ProductPageActions.askAiVisible] 时的常量「可见」。 */
private val ASK_AI_ALWAYS: StateFlow<Boolean> = MutableStateFlow(true)

/** 详情页配置。[platform] / [productKey] / [itemRef] 是路由参数（routes.json ProductDetail）。 */
@Suppress("LongParameterList") // 执行器依赖、文案、路由参数与出口逐项给
class ProductPageConfig(
    val api: PageApi,
    val texts: ProductTexts,
    val platform: String,
    val productKey: String,
    val itemRef: String?,
    /** 详情判定上下文 { loggedIn, privacy }（取这一刻的值）。 */
    val context: () -> JsonObject,
    val actions: ProductPageActions = ProductPageActions(),
    val bindLeave: (leave: () -> Unit) -> Unit = {},
    val clock: () -> Long = System::currentTimeMillis,
    /** 只给取价时间判断「是不是当天」用（BR-PRICE-11）：App 给服务端校准后的时钟。42901 禁用期、分享连点等计时仍用 [clock]。 */
    val displayClock: () -> Long = clock,
    /**
     * 平台的入账开关 credit.enabled.<platform>（BR-FUND-04、BR-TEXT-04）：true 开、false 关、null 拿不到（锁定契约的 /v1/config 还没有
     * 下发这个开关，TODO(N-27)）。详情页已不展示口径与入账说明（BR-PRICE-03 细则），这个开关与 [CreditNote] 目前没有界面在用，待单独清理。
     */
    val creditEnabled: (platform: String) -> Boolean? = { null },
    /** 购买流程的界面（App 给，APP-06b）：浮层、底栏上方提示条与购买按钮覆盖。缺省没有。 */
    val purchase: ProductPurchaseSlots = ProductPurchaseSlots(),
    /** 执行器建好后交给 App（按 open 响应更新卡片、30144 重取卡片）。 */
    val bindController: (ProductDetailController) -> Unit = {},
    /** 订阅配置变化（features.platform_status，主线程回调），返回取消订阅（APP-06a 共性第 27 条）。 */
    val subscribeConfig: (listener: () -> Unit) -> (() -> Unit) = { { } },
    /** 进程被回收后自动恢复本页：先等本轮版本检查结果（最长 5 秒，03 §4.4，APP-06a 共性第 28 条）再取详情；没有给时不等。 */
    val restoreGate: (suspend () -> Unit)? = null,
    /**
     * 进程内的卡片种子（APP-07 G09：剪贴板 parse 只有 1 张卡时）：首次进入直接以这张卡显示，不重取详情，详情与购买沿用它的 link_id
     * （entry_source=parse）。之后的【重试】、重新加载照常取详情；进程被回收后恢复本页没有种子，按路由参数取详情。
     */
    val seed: JsonObject? = null,
    val feedbackEnabled: () -> Boolean = { true },
    /** 此刻的登录世代（登录、退出、换号都会变）：反馈草稿只属于打开它的那次登录。 */
    val loginEpoch: () -> Long = { 0L },
    val favorite: (() -> ProductFavoriteControl)? = null,
    val priceTrend: TrendAccess? = null,
    /** 京东「PLUS 会员购买部分商品可能无返利」的开关；配置没给或为 false 都不显示。 */
    val jdPlusNote: () -> Boolean = { false },
    /** 这次运行里已经知道本页商品买不了时的错误码（BR-PRICE-14）；没有为 null。进页与按响应更新时都先看它。 */
    val unbuyable: () -> Int? = { null },
)

/** 购买流程的界面插槽（App 用 feature:trade 的组件填；feature 之间不互相依赖）。 */
class ProductPurchaseSlots(
    /** 浮层（加载层、确认框、半屏、轻提示）；参数是购买按钮的焦点（弹层关闭后回到它）。 */
    val overlay: @Composable (buyFocus: FocusRequester) -> Unit = {},
    /** 底栏上方的提示条（超时【重试】）。 */
    val banner: @Composable () -> Unit = {},
    /** 紧贴底栏的去向说明；只在这件商品此刻可买时画。 */
    val direction: @Composable () -> Unit = {},
    /** 购买按钮覆盖；没有为 null。 */
    val button: @Composable () -> BuyButtonOverride? = { null },
    /** 此刻没有能走的购买路（没装淘宝、又没有淘口令）：不画购买按钮，说明在 [direction] 里。 */
    val buyHidden: @Composable () -> Boolean = { false },
    /** 没装平台 App：不出【分享赚】（2026-12-06 X-23）。 */
    val shareHidden: @Composable () -> Boolean = { false },
)

/**
 * 入账说明「确认收货后随联盟月度结算入账」的显示判定（BR-TEXT-04、F-PROD-05，A-R1-08）；商品详情页不再展示它（BR-PRICE-03 细则、app-product-detail 规格），
 * 目前没有界面在用，待单独清理。判定：有返利的商品显示（normal、price_compare_risk、
 * 金额未知的 amount_unknown，以及返利从无到有、口径待补的临时展示状态；返利确定为 0 的不显示），入账开关明确关闭（credit.enabled.<platform>=off）时不显示；不写天数与日期。
 */
object CreditNote {
    const val TEXT_KEY = "product.credit_note"
    private val REBATE_BASES = setOf("normal", "price_compare_risk", "amount_unknown")

    fun visible(
        product: JsonObject,
        creditSwitch: Boolean?,
    ): Boolean {
        if (creditSwitch == false) return false
        val basis = (product["rebate_basis"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val max = (product["rebate_max_fen"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        // 返利从无到有、口径还没补上的临时展示状态（A-R2-01）也是有返利的商品
        val provisional = ProductCardMapper.provisionalRebate(product) && (max ?: 0L) > 0L
        return (basis in REBATE_BASES && max != 0L) || provisional
    }
}

/** 详情页 ViewModel：执行器随回退栈条目；清理时作废（出栈的同步出口由 App 经 [ProductPageConfig.bindLeave] 先调）。 */
class ProductDetailViewModel(
    initial: ProductPageConfig,
    saved: SavedStateHandle,
) : ViewModel() {
    var config: ProductPageConfig = initial
        private set
    val controller = ProductDetailController(initial.api, initial.context, viewModelScope, initial.unbuyable, initial.clock)

    internal val feedback = ProductFeedbackController(controller, viewModelScope) { config }
    internal val favorite = initial.favorite?.invoke()
    internal val trend = initial.priceTrend?.let { PriceTrendController(viewModelScope, initial, it) }

    /** 本 ViewModel 是进程被回收后按保存状态重建的（同一回退栈条目第二次建 ViewModel）。 */
    val restored: Boolean = saved.contains(K_CREATED)
    private var gone = false

    init {
        saved[K_CREATED] = true
        initial.bindLeave(::leave)
        initial.bindController(controller)
        viewModelScope.launch { controller.state.collect { syncAccess() } }
        val gate = initial.restoreGate
        if (restored && gate != null) {
            viewModelScope.launch {
                gate()
                if (!gone) controller.load(initial.platform, initial.productKey, initial.itemRef)
            }
        } else if (initial.seed != null && !restored) {
            controller.loadSeeded(initial.platform, initial.productKey, initial.itemRef, initial.seed)
        } else {
            controller.load(initial.platform, initial.productKey, initial.itemRef)
        }
    }

    fun update(next: ProductPageConfig) {
        config = next
    }

    fun syncAccess() {
        if (gone) return
        val snapshot = controller.state.value
        feedback.syncAccess()
        favorite?.sync(snapshot)
        trend?.sync(snapshot)
    }

    private fun leave() {
        if (gone) return
        gone = true
        feedback.leave()
        favorite?.leave()
        trend?.leave()
        controller.leave()
    }

    override fun onCleared() {
        leave()
        super.onCleared()
    }

    private companion object {
        const val K_CREATED = "product_vm_created"
    }
}

/** 测试与冒烟用的标记。 */
object ProductTags {
    const val PAGE = "product_page"
    const val BUY = "product_buy"
    const val SEARCH_SIMILAR = "product_search_similar"
    const val ERROR = "product_error"
    const val NO_REBATE = "product_no_rebate"
    const val RETRY = "product_retry"
    const val RESEARCH = "product_research"
    const val LOADING = "product_loading"
    const val DISCLAIMER = "product_disclaimer"
    const val ASK_AI = "product_ask_ai"
    const val SHARE = "product_share"
    const val ANCHORS = "product_anchors"
    const val PRICE_CARD = "product_price_card"
    const val PRICE_LABELS = "product_price_labels"
    const val COUPON = "product_coupon"
    const val COUPON_SHEET = "product_coupon_sheet"
    const val CUSTOMER_SERVICE = "product_customer_service"
    const val STORE = "product_store"
    const val TREND_LOADING = "product_trend_loading"
}

private object ProductKeys {
    const val NO_REBATE = "no_rebate.notice"
    const val SEARCH_SIMILAR = "btn.search_similar"
    const val SEARCH_BY_NAME = "btn.search_by_name"
    const val TITLE = "product.title"
    const val BACK = "product.back"
    const val ASK_AI = "product.ask_ai"

    /** 底栏【分享赚】：契约字典 share_hub.title「分享赚」（分享赚入口的名字，详情 v3 组合胶囊左段同一叫法）。 */
    const val SHARE = "share_hub.title"
    const val RESEARCH = "product.research"
    const val RETRY = "state.retry"
    const val GENERIC_ERROR = "error.50001"
    const val LOADING = "state.loading"

    /** 买不了的原因（契约字典 error.<code>）。 */
    fun cannotBuy(code: Int): String = "error.$code"
}

/** 商品详情（Product-v2、ProductJd、ProductDark、ProductPublic-v2 底栏、A11yFocusProduct；下架见 BR-PRICE-08）。 */
@Composable
fun ProductDetailScreen(
    config: ProductPageConfig,
    canShare: () -> Boolean = { true },
) {
    val model: ProductDetailViewModel = viewModel { ProductDetailViewModel(config, createSavedStateHandle()) }
    model.update(config)
    val state by model.controller.state.collectAsStateWithLifecycle()
    val texts = config.texts
    // 配置变化（platform_status）时重新判定按钮（APP-06a 共性第 27 条）
    DisposableEffect(model) {
        model.syncAccess()
        val unsubscribe =
            config.subscribeConfig {
                model.controller.refreshView()
                model.syncAccess()
            }
        onDispose(unsubscribe)
    }
    val buyFocus = remember { FocusRequester() }
    val noticeAnchor = remember { SnackbarAnchor() }
    // 系统返回 / 预测性返回交给导航（出栈即离开本页，与【返回】同一结果），本页不常开 BackHandler（android.md §1「返回」）；
    // 反馈半屏、优惠说明半屏、看大图是系统窗口，返回先关它们
    Box(Modifier.fillMaxSize()) {
        DetailPage(state, model, config, buyFocus, noticeAnchor, canShare)
        if (state.phase == ProductPhase.CONTENT) {
            ProductFeedbackOverlay(model.feedback, texts)
            DetailNotices(model.favorite, model.feedback, texts, noticeAnchor)
        }
    }
    if (state.phase == ProductPhase.CONTENT) config.purchase.overlay(buyFocus)
}

@Composable
private fun DetailPage(
    state: ProductSnapshot,
    model: ProductDetailViewModel,
    config: ProductPageConfig,
    buyFocus: FocusRequester,
    noticeAnchor: SnackbarAnchor,
    canShare: () -> Boolean,
) {
    val texts = config.texts
    // 顶部安全区整页让出；底部由底栏按 max(导航栏, 16) 处理（D9），左右由内容列与底栏内层各自让出（底栏白底铺满整宽，D14）
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CouliColors.backgroundCanvas)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .testTag(ProductTags.PAGE),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 系统导航栏（D1）；系统返回归导航，NavBar 只管图标
        NavBar(
            title = texts.text(ProductKeys.TITLE),
            backLabel = texts.text(ProductKeys.BACK),
            onBack = config.actions.onBack,
            handleSystemBack = false,
            modifier = Modifier.widthIn(max = CONTENT_MAX_WIDTH.dp).windowInsetsPadding(horizontalSafeArea),
        )
        when (state.phase) {
            ProductPhase.LOADING -> LoadingSkeleton(texts.text(ProductKeys.LOADING), Modifier.weight(1f))
            ProductPhase.ERROR -> ErrorContent(state, model, texts)
            ProductPhase.NO_REBATE -> NoRebateContent(state, model, texts)
            else -> Content(state, model, texts, buyFocus, noticeAnchor, canShare)
        }
    }
}

/**
 * 错误态（D11，GUIDE 空态 / 错误态版式）：30141 进页即下架只显示提示与【用商品名搜索】（BR-PRICE-08）；
 * 30143 商品信息已失效 +【重新搜索】；其余通用错误态（文案带 trace6，共性第 6 条）+【重试】（42901 限时禁用期间置灰，共性第 4 条）。
 */
@Composable
private fun ColumnScope.ErrorContent(
    state: ProductSnapshot,
    model: ProductDetailViewModel,
    texts: ProductTexts,
) {
    val trace = ResultSignals.trace6(state.traceId)
    val vars =
        mapOf(
            "trace6" to trace,
            "platform_name" to texts.text(ProductCardKeys.platform(model.controller.platformRaw)),
        )
    val plain =
        texts
            .format(
                state.errorTextKey ?: ProductKeys.GENERIC_ERROR,
                vars,
            ).ifEmpty { texts.format(ProductKeys.GENERIC_ERROR, vars) }
    // 追踪编号统一附上（共性第 12 条）：键里没有 {trace6} 的错误也带，已带的不重复。下架是商品的状态，不带编号
    val message = ResultSignals.withTrace6(plain, state.traceId)
    Box(
        modifier =
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
        contentAlignment = Alignment.TopCenter,
    ) {
        val stateModifier = Modifier.widthIn(max = CONTENT_MAX_WIDTH.dp).padding(top = CouliSpacing.space16).testTag(ProductTags.ERROR)
        // ErrorState 播报后移焦；下架与无返利的空态各播报一次。
        when (state.errorCode) {
            ProductDetailController.OFF_SHELF -> {
                ErrorAnnouncement(plain, null)
                EmptyState(
                    title = plain,
                    icon = CouliIcons.info,
                    action =
                        StateAction(texts.text(ProductKeys.SEARCH_BY_NAME)) {
                            val config = model.config
                            // 搜索按商品键过滤原商品，路由仍只带平台。
                            val origin =
                                buildMap {
                                    put("platform", JsonPrimitive(config.platform))
                                    if (config.productKey.isNotBlank()) {
                                        put("product_key", JsonPrimitive(config.productKey))
                                        put("availability", JsonPrimitive(OFF_SHELF))
                                    }
                                }
                            config.actions.onSimilar(JsonObject(origin))
                        },
                    modifier = stateModifier,
                )
            }

            ProductDetailController.REF_EXPIRED -> {
                ErrorState(
                    title = message,
                    retry = StateAction(texts.text(ProductKeys.RESEARCH), onClick = model.config.actions.onResearch),
                    modifier = stateModifier,
                    actionModifier = Modifier.testTag(ProductTags.RESEARCH),
                )
            }

            else -> {
                // 有错误码时说明句用该码的文案，没有时按断网、超时、其他分开写（BR-TEXT-14 通用状态键）
                val transport = transportFailureKeys(state.transportKind).takeIf { state.errorCode == ProductDetailController.NO_CODE }
                ErrorState(
                    title = texts.text(transport?.title ?: LOAD_FAILED_TITLE),
                    message = transport?.let { texts.text(it.message) } ?: message,
                    retry = StateAction(texts.text(ProductKeys.RETRY), enabled = !state.retryBlocked) { model.controller.retry() },
                    modifier = stateModifier,
                    actionModifier = Modifier.testTag(ProductTags.RETRY),
                )
            }
        }
    }
}

/** 进页就没有返利或不可推广（BR-PRICE-08）：只显示提示和搜索按钮。提示出现时读屏念一次。 */
@Composable
private fun ColumnScope.NoRebateContent(
    state: ProductSnapshot,
    model: ProductDetailViewModel,
    texts: ProductTexts,
) {
    val product = state.product ?: return
    val notice = texts.text(ProductKeys.NO_REBATE)
    val actionKey = if (product.textOf("title").isNullOrBlank()) ProductKeys.SEARCH_BY_NAME else ProductKeys.SEARCH_SIMILAR
    ErrorAnnouncement(notice, null)
    Box(
        modifier =
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
        contentAlignment = Alignment.TopCenter,
    ) {
        EmptyState(
            title = notice,
            icon = CouliIcons.info,
            action = StateAction(texts.text(actionKey)) { model.config.actions.onSimilar(product) },
            modifier = Modifier.widthIn(max = CONTENT_MAX_WIDTH.dp).padding(top = CouliSpacing.space16).testTag(ProductTags.NO_REBATE),
        )
    }
}

/** 停在页面上时商品下架：提示读完后把焦点移到底部按钮。 */
@Composable
private fun OffShelfFocus(
    offShelfLabel: String?,
    buyEnabled: Boolean,
    buyFocus: FocusRequester,
) {
    var wasBuyable by remember { mutableStateOf(false) }
    LaunchedEffect(offShelfLabel, buyEnabled) {
        val previousBuyable = wasBuyable
        wasBuyable = offShelfLabel == null && buyEnabled
        if (previousBuyable && offShelfLabel != null) {
            // 沿用错误态的播报等待时间，给下架提示留出读完的时间。
            delay(ErrorStateFocus.focusDelayMillis(offShelfLabel))
            runCatching { buyFocus.requestFocus() }
        }
    }
}

@Composable
private fun ColumnScope.Content(
    state: ProductSnapshot,
    model: ProductDetailViewModel,
    texts: ProductTexts,
    buyFocus: FocusRequester,
    noticeAnchor: SnackbarAnchor,
    canShare: () -> Boolean,
) {
    val product = state.product ?: return
    val view = state.view ?: return
    val card =
        ProductCardMapper.map(
            product,
            texts,
            model.config.displayClock(),
            buyEnabled = view.buyEnabled,
            purchaseStatus = view.purchaseStatus,
        )
    // BR-PRICE-14、BR-PRICE-08：买不了的商品只保留标题与一句原因。
    val offShelfLabel = UnbuyableProduct.code(product)?.let { texts.text(ProductKeys.cannotBuy(it)) }
    OffShelfFocus(offShelfLabel, view.buyEnabled, buyFocus)
    val scroll = rememberScrollState()
    val anchors = remember(scroll) { DetailAnchors(scroll) }
    if (offShelfLabel == null) {
        val sections = remember(model) { DetailSection.entries.filter { it != DetailSection.TREND || model.trend != null } }
        ProductAnchorTabs(anchors, sections, texts)
    }
    Column(
        modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier =
                Modifier
                    .widthIn(
                        max = CONTENT_MAX_WIDTH.dp,
                    ).fillMaxWidth()
                    .windowInsetsPadding(horizontalSafeArea)
                    .then(anchors.contentModifier),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            if (offShelfLabel == null) {
                ProductHero(
                    data = card.data,
                    urls = galleryUrls(product, card.data.imageUrl),
                    grayscale = false,
                    texts = texts,
                )
            }
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .detailContentPadding()
                        .padding(top = if (offShelfLabel != null) CouliSpacing.space4 else 0.dp),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            ) {
                if (offShelfLabel != null) {
                    BadgedTitle(
                        platformName = card.data.platformName,
                        title = card.data.title,
                        style = CouliTextStyles.bodySemibold,
                        maxLines = Int.MAX_VALUE,
                        platformCode = card.data.platformCode,
                        color = CouliColors.textSecondary,
                        modifier = Modifier.semantics(mergeDescendants = true) { heading() }.testTag(DETAIL_TITLE_TAG),
                    )
                    Text(
                        text = offShelfLabel,
                        style = CouliTypography.footnote,
                        color = CouliColors.textSecondary,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else {
                    val extras =
                        PriceCardExtras(
                            now = model.config.displayClock(),
                            plusNote = model.config.jdPlusNote(),
                            onCustomerService = model.config.actions.onCustomerService,
                        )
                    ProductPriceCard(card.data, product, texts, extras)
                    model.trend?.let { PriceTrendPanel(it, model.config, product, with(anchors) { Modifier.section(DetailSection.TREND) }) }
                    ProductFeedbackEntry(model.feedback, texts)
                    ProductStoreCard(product, texts, with(anchors) { Modifier.section(DetailSection.SHOP) })
                }
            }
        }
    }
    // 内容与底栏之间这一条的上沿（没有提示条时就是底栏的上沿）：轻提示放在它上方，不遮购买按钮
    Box(
        modifier =
            Modifier
                .snackbarAnchor(noticeAnchor)
                .widthIn(max = CONTENT_MAX_WIDTH.dp)
                .fillMaxWidth()
                .windowInsetsPadding(horizontalSafeArea),
    ) {
        model.config.purchase.banner()
    }
    // 与底栏一样铺满整宽，文字的限宽与安全区由说明自己处理
    if (cardState(card, view) == BuyButtonState.NORMAL) model.config.purchase.direction()
    BottomBar(card, view, model, texts, buyFocus, product, canShare)
}

internal fun JsonObject.textOf(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private const val OFF_SHELF = "off_shelf"

/** 卡片自己的按钮状态（不含购买流程的覆盖）。 */
private fun cardState(
    card: MappedProductCard,
    view: ProductDetailView,
): BuyButtonState =
    when {
        card.priceUnavailable || view.priceUnavailable -> BuyButtonState.RETRY_LATER

        // 平台维护 / 未开放（features.platform_status，共性第 27、31 条）：「稍后再试」/「X返利即将开放」禁用
        card.buyState == BuyButtonState.RETRY_LATER -> BuyButtonState.RETRY_LATER

        view.buyEnabled -> BuyButtonState.NORMAL

        else -> BuyButtonState.DISABLED
    }

/**
 * 底栏（D9）：【问问 AI】图标入口 +【购买】（价格不可用为「稍后再试」禁用，没有按钮键时禁用；买不了换成【搜相似商品】）。读屏按可见文字 + 返利区间
 * （A11yFocusProduct）。收藏位不绘制（G-D01，APP-16 插入）。
 */
@Composable
@Suppress("LongParameterList") // 详情卡展示数据与分享资格分开更新，资格变化不重取商品
private fun BottomBar(
    card: MappedProductCard,
    view: ProductDetailView,
    model: ProductDetailViewModel,
    texts: ProductTexts,
    buyFocus: FocusRequester,
    product: JsonObject,
    canShare: () -> Boolean,
) {
    val purchaseOverride = model.config.purchase.button()
    val cardState = cardState(card, view)
    // 购买流程的覆盖只在卡片本来可买时生效（卡片的禁用优先）
    val override = purchaseOverride?.takeIf { cardState == BuyButtonState.NORMAL }
    val buyState = override?.state ?: cardState
    val retryLater = override?.text?.takeIf { buyState == BuyButtonState.RETRY_LATER } ?: card.retryLaterText
    val base = override?.text?.takeIf { buyState == BuyButtonState.NORMAL } ?: card.data.buyBase
    val buy: () -> Unit = {
        model.controller.state.value.product
            ?.let { model.config.actions.onBuyIntent(it, view.publicMode) }
    }
    val entries = bottomEntries(model, texts, product)
    val shareGuard = remember(model) { ShareEntryGuard(model.config.clock) }
    val shareHidden = model.config.purchase.shareHidden()
    if (model.config.purchase.buyHidden() && cardState == BuyButtonState.NORMAL) {
        if (entries == null) BottomBarInset() else BottomBarFrame { inner -> Box(inner) { entries() } }
        return
    }
    BottomBarFrame { inner ->
        BottomBarLayout(
            modifier = inner,
            entries = entries,
        ) {
            if (product.textOf("availability") == OFF_SHELF) {
                CouliButton(
                    text = texts.text(ProductKeys.SEARCH_SIMILAR),
                    onClick = { model.config.actions.onSimilar(product) },
                    modifier = Modifier.fillMaxWidth().couliFocusTarget(buyFocus).testTag(ProductTags.SEARCH_SIMILAR),
                )
            } else {
                // 组合胶囊（商品详情 v3）：左段【分享赚】只在 App 给了 onShare 时绘制（Router 能打开 ProductShare）；下架的商品不给分享
                ShareAndBuy(
                    shareLabel = texts.text(ProductKeys.SHARE),
                    onShare = shareClick(product, model, shareGuard, canShare).takeIf { !shareHidden && shareAllowed(cardState, override) },
                ) { buyModifier ->
                    BuyButton(
                        base = base,
                        rebate = card.data.displayedRebate,
                        onClick = override?.onClick ?: buy,
                        modifier = buyModifier.couliFocusTarget(buyFocus).testTag(ProductTags.BUY),
                        context = BuyButtonModel.CONTEXT_DETAIL,
                        state = buyState,
                        // 覆盖文字（如「安装X后下单才有返利」）时不拼返利金额
                        amountHidden = override?.text != null,
                        retryLaterText = retryLater,
                        size = CouliButtonSize.STANDARD,
                        // 动词已含同卡返利金额（btn.buy.rebate）：不再拼后缀、读屏不再追加；购买流程换了文字时不算
                        amountVerbSpoken = card.data.amountVerbSpoken(base),
                    )
                }
            }
        }
    }
}

/** 入口关闭时不绘制、不回退成打开 AgentChat（R1-04、G56）。下架后不出收藏。 */
@Composable
private fun bottomEntries(
    model: ProductDetailViewModel,
    texts: ProductTexts,
    product: JsonObject,
): (@Composable () -> Unit)? {
    val askShown by (model.config.actions.askAiVisible ?: ASK_AI_ALWAYS).collectAsStateWithLifecycle()
    val ask =
        model.config.actions.onAskAi
            ?.takeIf { askShown }
    val favorite = model.favorite?.takeUnless { product.textOf("availability") == OFF_SHELF }
    if (ask == null && favorite == null) return null
    return {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            if (ask != null) BottomEntry(texts.text(ProductKeys.ASK_AI), ask, Modifier.testTag(ProductTags.ASK_AI))
            if (favorite != null) FavoriteEntry(favorite, texts)
        }
    }
}

/**
 * 【分享赚】只在购买按钮原样可买时出现：价格不可用、平台维护、下架时不出；购买按钮换了文字（【复制淘口令】）时与平台维护一样不出
 * （2026-12-06 X-23）。
 */
private fun shareAllowed(
    cardState: BuyButtonState,
    override: BuyButtonOverride?,
): Boolean {
    val degraded = override?.state == BuyButtonState.NORMAL && override.text != null
    return cardState == BuyButtonState.NORMAL && !degraded
}

/**
 * 【分享赚】的点击（APP-13s F1）：App 没给 onShare（Router 打不开 ProductShare）或此刻的卡已下架时为 null（不绘制）；点击交出点击这一刻的卡。
 * 连点合并：一次点击已经交给 Router 之后的短时间内再点不再打开第二个分享页（shopping-flow §3「生成在途时重复点击合并」）。
 */
private fun shareClick(
    product: JsonObject,
    model: ProductDetailViewModel,
    guard: ShareEntryGuard,
    canShare: () -> Boolean,
): (() -> Unit)? {
    val open = model.config.actions.onShare
    return if (open == null || !canShare() || product.textOf("availability") == OFF_SHELF) {
        null
    } else {
        {
            model.controller.state.value.product
                ?.let { current -> if (canShare() && current.textOf("availability") != OFF_SHELF && guard.accept()) open(current) }
        }
    }
}

/**
 * 底栏主按钮区（商品详情 v3 组合胶囊）：有【分享赚】时左段是描边次按钮、右段是购买按钮（占余宽）；没有时只有购买按钮（与改动前同一布局）。
 * [buy] 收到的 Modifier 已按有无分享段给好宽度。
 */
@Composable
private fun ShareAndBuy(
    shareLabel: String,
    onShare: (() -> Unit)?,
    buy: @Composable (Modifier) -> Unit,
) {
    if (onShare == null) {
        buy(Modifier)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        CouliButton(
            text = shareLabel,
            onClick = onShare,
            variant = CouliButtonVariant.SECONDARY,
            size = CouliButtonSize.STANDARD,
            modifier = Modifier.testTag(ProductTags.SHARE),
        )
        buy(Modifier.weight(1f))
    }
}

/**
 * 【分享赚】的连点合并：上一次被接受的点击之后 [windowMillis] 内的点击丢弃（第一下已经交给 Router 打开分享页，分享页自己持有本次的幂等键）。
 */
class ShareEntryGuard(
    private val clock: () -> Long,
    private val windowMillis: Long = SHARE_TAP_WINDOW_MILLIS,
) {
    private var last: Long? = null

    fun accept(): Boolean {
        val now = clock()
        val previous = last
        if (previous != null && now - previous in 0 until windowMillis) return false
        last = now
        return true
    }

    private companion object {
        const val SHARE_TAP_WINDOW_MILLIS = 1_000L
    }
}
