package com.couli.app.search

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.SearchSubmitCandidate
import com.couli.app.clipboard.SearchSubmitShown
import com.couli.app.clipboard.SearchTypingPasteEntry
import com.couli.app.clipboard.SearchTypingPasteResult
import com.couli.app.discovery.AppProductFavorites
import com.couli.app.discovery.FavoriteKey
import com.couli.app.home.AppHome
import com.couli.app.home.LinkCheckPage
import com.couli.app.me.AppMe
import com.couli.app.orders.AppOrders
import com.couli.app.orders.PendingPageLifecycle
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.share.AppShare
import com.couli.app.share.detailShareCheck
import com.couli.app.trade.AppTrade
import com.couli.app.trade.TradeDraftTexts
import com.couli.app.variantBuyIntentNotice
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.clipboard.ParseInputService
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.ProductDetailState
import com.couli.core.designsystem.SnackbarAnchor
import com.couli.core.designsystem.snackbarAnchor
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiClientPageApi
import com.couli.core.network.PageApi
import com.couli.core.network.SessionIdentity
import com.couli.core.orders.PendingTrackCards
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateCheck
import com.couli.feature.product.ProductDetailController
import com.couli.feature.product.ProductDetailScreen
import com.couli.feature.product.ProductPageActions
import com.couli.feature.product.ProductPageConfig
import com.couli.feature.product.ProductPhase
import com.couli.feature.product.ProductPurchaseSlots
import com.couli.feature.product.ProductSnapshot
import com.couli.feature.product.TrendAccess
import com.couli.feature.product.UnbuyableProduct
import com.couli.feature.search.SearchConfigPort
import com.couli.feature.search.SearchController
import com.couli.feature.search.SearchHistory
import com.couli.feature.search.SearchLinkOutcome
import com.couli.feature.search.SearchLinkPort
import com.couli.feature.search.SearchLinkStart
import com.couli.feature.search.SearchPageActions
import com.couli.feature.search.SearchPageConfig
import com.couli.feature.search.SearchPasteAction
import com.couli.feature.search.SearchPurchaseSlots
import com.couli.feature.search.SearchScreen
import com.couli.feature.search.SearchSubmit
import com.couli.feature.trade.CardPatch
import com.couli.feature.trade.OpenPurchaseController
import com.couli.feature.trade.PurchaseDirectionBanner
import com.couli.feature.trade.PurchaseEnv
import com.couli.feature.trade.PurchaseOverlay
import com.couli.feature.trade.PurchaseReturnSheet
import com.couli.feature.trade.PurchaseStop
import com.couli.feature.trade.PurchaseTimeoutBanner
import com.couli.feature.trade.purchaseAppMissing
import com.couli.feature.trade.purchaseButton
import com.couli.feature.trade.purchaseDirection
import com.couli.feature.trade.purchaseHidden
import com.couli.feature.trade.searchPurchaseButton
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject

/**
 * App 侧的搜索与商品详情（APP-06a）：
 * - 网络经 ApiClient（[ApiClientPageApi]，请求带页面归属）；配置经 ConfigStore（search_status 三层、刷新、确认编号，回调切到主线程）；
 * - 路由：Search（可选 q、platform）、ProductDetail（platform、product_key 必填，item_ref 原样透传，routes.json）；跨页跳转只经 Router；
 * - 页面世代：页面所在的回退栈条目一离开回退栈（[followBackStack]，同一条主线程消息），立即作废该页在途请求（APP-05a 共性第 9 条；
 *   ViewModel 清理只是兜底）；
 * - 详情判定上下文：{ loggedIn = 有会话, privacy = basic（基本模式）/ consented }；
 * - 购买（APP-06b）：每个发起页（详情、搜索结果）一份 feature:trade 的 OpenPurchaseController（[AppTrade.purchaseController]）：open
 *   （8 秒超时、同键重试、可取消加载层）、TradeJump、AuthSheet、JumpTip；按 open 响应更新卡片；页面出栈时作废。没有接 [trade]（只测外壳的
 *   单测）时只发出购买意图。
 * 只在主线程使用。
 */
@Suppress("TooManyFunctions", "LongParameterList") // 两个页面的配置、路由出口与回退栈同步集中在一处
class AppSearch(
    private val client: ApiClient,
    private val store: ConfigStore,
    private val routing: AppRouting,
    private val privacy: () -> PrivacyState,
    private val api: PageApi = ApiClientPageApi(client),
    val trade: AppTrade? = null,
    /** 剪贴板识别（APP-07）：SearchTyping 的「粘贴查返利」与 parse 卡片种子；没有接（只测外壳的单测）时不显示粘贴入口。 */
    internal val clipboard: AppClipboard? = null,
    /** 订单（APP-08）：发起购买的页面在外跳回到前台后显示同平台的待跟单卡（G07）；没有接时不显示。 */
    val orders: AppOrders? = null,
    private val enableHotWords: Boolean = false,
    val share: AppShare? = null,
    private val loginEpoch: () -> Long = { 0L },
) {
    internal val favorites = AppProductFavorites(client, routing, loginEpoch, api)

    /** 回退栈条目 id → 该页的购买执行器（随页面出栈作废）。 */
    private val purchases = mutableMapOf<String, PurchasePage>()

    /** 一个发起页的购买：执行器、它的协程作用域、卡片更新的落点。 */
    private inner class PurchasePage(
        trade: AppTrade,
        private val entryId: String,
        page: String,
    ) : PurchaseEnv {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var product: ProductDetailController? = null
            private set
        var search: SearchController? = null
        val controller: OpenPurchaseController = trade.purchaseController(this, scope, page)

        /** 轻提示要让开的位置：一页一个，不随重组重建。 */
        val toastAnchor = SnackbarAnchor()
        private val owner = trade

        /** 正在为哪张卡打开搜相似。 */
        private var similarTo: JsonObject? = null

        /** 本页是详情时的那件商品（平台、product_key）。 */
        var goods: Pair<String, String>? = null

        /** 列表上的购买停在平台一侧、由本页（详情）说明的原因：商品就绪后说一次。 */
        var toExplain: PurchaseStop? = null

        /** 为了说明原因打开本页（详情）的那个列表页（回退栈条目 id）。 */
        var openedFrom: String? = null

        private val mutableMissing = MutableStateFlow(false)

        /** 本机明确没装这件商品的平台 App（查不出来不算）：点购买之前就说明去向。同意隐私政策之前不查。 */
        val missing: StateFlow<Boolean> = mutableMissing.asStateFlow()

        private var cardReadyWatch: Job? = null
        private var unsubscribeColdResume: (() -> Unit)? = null

        fun checkInstalled() {
            val platform = goods?.first?.takeIf { privacy() == PrivacyState.CONSENTED }
            mutableMissing.value = platform != null && owner.installed(platform) == OpenPurchaseController.INSTALLED_FALSE
        }

        /**
         * 详情页的执行器建好了（D10-3690 接入点 1）：记下它；之后详情卡每次就绪（进入内容态）、恢复槽每次有变化（票刚登记）都试认领一次冷启动恢复槽
         * （[claimColdResume]）。回到前台那一次由 [ProductDetailRoute] 的 ON_START 调 [AppSearch.claimColdAuthResume]。恢复槽的通知切到主线程，
         * 页面离开（[release]）之后已排进主线程的也不再认领。就绪时还有 [toExplain] 的，接着说明原因。
         */
        fun bindProduct(detail: ProductDetailController) {
            product = detail
            cardReadyWatch?.cancel()
            cardReadyWatch =
                scope.launch {
                    // 打开详情才知道下架、没有返利的也记下，列表一起拿掉（BR-PRICE-14、BR-PRICE-08）；算在开始取商品时的那次登录上
                    launch {
                        var session = owner.unbuyable.session()
                        launch {
                            detail.state.map { it.phase }.distinctUntilChanged().collect {
                                if (it == ProductPhase.LOADING) session = owner.unbuyable.session()
                            }
                        }
                        detail.state.map(::unbuyableCodeOf).distinctUntilChanged().filterNotNull().collect { code ->
                            goods?.let { (platform, key) -> owner.unbuyable.record(platform, key, code, session) }
                            dropUnbuyable()
                        }
                    }
                    detail.state
                        .map { it.phase == ProductPhase.CONTENT && it.product != null }
                        .distinctUntilChanged()
                        .collect { ready -> if (ready && !claimColdResume()) explain() }
                }
            if (unsubscribeColdResume == null) {
                val active = AtomicBoolean(true)
                val unsubscribe = owner.coldResume.subscribe { main.post { if (active.get()) claimColdResume() } }
                unsubscribeColdResume = {
                    active.set(false)
                    unsubscribe()
                }
            }
        }

        /**
         * 用此刻的详情卡试认领一次冷启动恢复槽（设计稿 §6.4 第 6 步）：卡没就绪不试；前台、无在途请求或弹窗、link_id / product_key 对上等条件由
         * [OpenPurchaseController.claimColdAuthResume] 判，同一张票只能被认领一次。认领了返回 true。
         */
        fun claimColdResume(): Boolean {
            val card =
                product
                    ?.state
                    ?.value
                    ?.takeIf { it.phase == ProductPhase.CONTENT }
                    ?.product
            return card != null && controller.claimColdAuthResume(card)
        }

        private fun explain() {
            val stop = toExplain ?: return
            val card = product?.state?.value?.product ?: return
            toExplain = null
            controller.explain(card, stop)
        }

        /**
         * 这件商品买不了（BR-PRICE-14、BR-PRICE-08）：记下来，这次运行里搜索与详情都按它显示；详情只留标题与原因，列表移走这张卡并说明原因
         * （[silent] 时只移走）。
         */
        override fun cannotBuy(
            card: JsonObject,
            code: Int,
            silent: Boolean,
        ) {
            val platform = card.text("platform")
            val key = card.text("product_key")
            if (platform != null && key != null) owner.unbuyable.record(platform, key, code)
            product?.cannotBuy(code)
            search?.refuse(card, code, silent)
            dropUnbuyable()
        }

        override fun unbuyable(card: JsonObject): Boolean = unbuyableCode(card.text("platform"), card.text("product_key")) != null

        /** 没装平台 App、平台维护中：列表先打开这件商品的详情，原因在详情里说（app-search「外跳前的说明」）；进不了详情的卡在本页说。 */
        @Suppress("ReturnCount") // 本页就是详情、进不了详情、已打开详情
        override fun explainInDetail(
            card: JsonObject,
            stop: PurchaseStop,
        ): Boolean {
            if (product != null) return false
            val platform = card.text("platform") ?: return false
            val key = card.text("product_key") ?: return false
            openProduct(platform, key, card.text("item_ref"), Explaining(platform to key, stop, entryId))
            return true
        }

        /** 提示里、详情底栏上的【搜相似商品】。 */
        fun similar(card: JsonObject) {
            similarTo = card
            controller.similar(card)
            similarTo = null
        }

        override fun loggedIn(): Boolean = owner.loggedIn()

        override fun account(): String? = owner.account()

        override fun identity(): SessionIdentity = owner.identity()

        override fun basicMode(): Boolean = privacy() != PrivacyState.CONSENTED

        override fun requestConsent() = owner.requestConsent()

        override fun platformStatus(platform: String): String? = owner.platformStatus(platform)

        override fun markPlatformStatus(
            platform: String,
            status: String,
        ) = owner.markPlatformStatus(platform, status)

        override fun updateCard(
            target: JsonObject,
            transform: (JsonObject) -> JsonObject,
        ) {
            product?.updateProduct { if (CardPatch.sameCard(it, target)) transform(it) else it }
            search?.updateItem({ CardPatch.sameCard(it, target) }, transform)
        }

        override fun open(
            route: String,
            params: JsonObject,
        ) {
            if (route == SEARCH_ROUTE) routing.similarOrigins.put(similarTo ?: controller.currentCard, params)
            owner.open(route, params)
        }

        override fun contactService() = owner.customerService(PRODUCT_ROUTE)

        /**
         * 详情：静默重取本页商品（不进加载态）；搜索卡：按这张卡的 product_key + item_ref 重取（A-R1-07 / 09）。两处都按执行器给的 [merge]
         * 落到页面（补齐价格只补未知字段、重新加载带版本校验，A-R2-02）。
         */
        override fun refetchCard(
            target: JsonObject,
            merge: (current: JsonObject, fresh: JsonObject) -> JsonObject,
        ) {
            product?.refreshCard(merge) ?: search?.refetchItem(target, merge)
        }

        /**
         * 外跳已执行：回到前台后拉一次待跟单卡，只显示同平台那一张（APP-08 G07）。列表打开来说明原因的详情，用户可能退回列表才去平台 App：列表
         * 也等这同一次，哪一页先等到他回来就由哪一页拉（BR-ATTR-21）。
         */
        override fun jumped(platform: String) {
            val jump = orders?.pendingFor(entryId)?.jumped(platform) ?: return
            openedFrom?.takeIf { it in purchases }?.let { orders.pendingFor(it)?.expect(jump) }
        }

        fun release() {
            unsubscribeColdResume?.invoke()
            unsubscribeColdResume = null
            owner.release(controller)
            scope.cancel()
        }
    }

    @Suppress("ReturnCount") // 没接购买、没有条目、已有 / 新建
    private fun purchase(
        entryId: String?,
        route: String,
    ): PurchasePage? {
        val trade = trade ?: return null
        val id = entryId ?: return null
        return purchases.getOrPut(id) {
            PurchasePage(trade, id, route).also { page ->
                bind(LEAVE_PURCHASE_PREFIX + id) {
                    purchases.remove(id)
                    page.release()
                }
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())

    /** 要在详情里说明原因的那件商品（平台、product_key）。 */
    private class Explaining(
        val goods: Pair<String, String>,
        val stop: PurchaseStop,
        /** 发起的列表页（回退栈条目 id）。 */
        val from: String,
    )

    /** 刚从列表打开、还没被详情认领的说明；下一个新打开的详情页认领，不是它的作废。 */
    private var explaining: Explaining? = null

    /** 详情页 [entryId] 的购买；新打开的那一次记下是哪件商品，并认领 [explaining]。 */
    private fun detailPurchase(
        entryId: String?,
        platform: String,
        key: String,
    ): PurchasePage? {
        val opening = entryId !in purchases
        val page = purchase(entryId, PRODUCT_ROUTE)
        if (opening && page != null) {
            page.goods = platform to key
            explaining?.takeIf { it.goods == page.goods }?.let {
                page.toExplain = it.stop
                page.openedFrom = it.from
            }
            explaining = null
            page.scope.launch { routing.privacy.collect { page.checkInstalled() } }
        }
        return page
    }

    /** 这次运行里已经知道这件商品买不了时的错误码。 */
    private fun unbuyableCode(
        platform: String?,
        key: String?,
    ): Int? = if (platform != null && key != null) trade?.unbuyable?.code(platform, key) else null

    /** 详情页此刻显示的是买不了的商品时的错误码。 */
    private fun unbuyableCodeOf(shown: ProductSnapshot): Int? =
        when {
            shown.phase == ProductPhase.ERROR && shown.errorCode == ProductDetailController.OFF_SHELF -> shown.errorCode
            shown.phase == ProductPhase.NO_REBATE -> UnbuyableProduct.NO_REBATE
            else -> shown.product?.let(UnbuyableProduct::code)
        }

    /** 又知道了一件买不了的商品：开着的搜索页都把它拿掉，回退栈里同一件商品的详情也照买不了显示。 */
    private fun dropUnbuyable() =
        purchases.values.toList().forEach { page ->
            page.search?.dropHidden()
            page.goods?.let { (platform, key) -> unbuyableCode(platform, key) }?.let { page.product?.cannotBuy(it) }
        }

    /**
     * 进程级搜索历史（FU-AND-SEARCH-LINK-OWNER）：关键词请求的写出通知（网络线程）在这里切回主线程记账，不挂在页面的 viewModelScope 上——
     * 已写出的搜索离页、ViewModel 清理之后照样记下。
     */
    private val history = SearchHistory(onMain = ::onMainThread)

    /** 搜索框提交的链接 / 口令识别（POST /v1/inputs/parse，与粘贴同一个服务与请求形状）。 */
    private val parser = ParseInputService(api)

    /** 回退栈条目 id → 该页的作废入口。 */
    private val leaves = mutableMapOf<String, () -> Unit>()

    /** Agent 页（APP-10 G27）：商品详情【问问 AI】的来源票据（回退栈条目 → 页面构造时固定的归属）；AppModule 在建好 AppAgent 后接上，没接时只打开 AgentChat。 */
    var agent: com.couli.app.agent.AppAgent? = null
    private val askSources = mutableMapOf<String, com.couli.core.agent.AgentContextSource>()

    private val mutableNotice = MutableStateFlow<String?>(null)

    /** 购买意图的提示（只在 debug / staging 有文字，release 为 null）。 */
    val notice: StateFlow<String?> = mutableNotice.asStateFlow()

    /** 搜索页用的配置端口：ConfigStore 的回调在拉取线程上，这里切到主线程。 */
    val configPort: SearchConfigPort =
        object : SearchConfigPort {
            override fun statusLayers(): JsonObject = store.searchStatusLayers()

            override fun refresh() = store.requestFresh()

            override fun issuedMark(): Long = store.issuedFetchId

            override fun appliedMark(): Long = store.appliedFetchId

            override fun platformStatus(platform: String): String? = this@AppSearch.platformStatus(platform)

            override fun subscribe(listener: () -> Unit): () -> Unit {
                // 取消订阅之后已排进主线程的通知也不再回调（页面已离开）
                val active = AtomicBoolean(true)
                val unsubscribe = store.subscribe { main.post { if (active.get()) listener() } }
                // 点击结果确认的平台状态（50301）变了也重新映射卡片（A-R1-06）
                val unsubscribeStatus = trade?.subscribeStatus { main.post { if (active.get()) listener() } }
                return {
                    active.set(false)
                    unsubscribe()
                    unsubscribeStatus?.invoke()
                }
            }
        }

    /** 回退栈变了（主线程、同一条消息里）：已登记的页面条目不在栈里了 → 立即作废它的在途请求（含购买执行器）。 */
    fun followBackStack(entries: List<NavBackStackEntry>) {
        if (entries.isEmpty()) return
        share?.followBackStack(entries)
        followBackStackIds(entries.map { it.id }.toSet())
    }

    /**
     * [followBackStack] 的主体（按条目 id）：不在 [ids] 里的已登记页面立即调它的出栈出口——搜索页同时作废执行器、滚动恢复任务与位置记录
     * （SearchViewModel，A-R2-04），购买执行器作废在途请求。
     */
    internal fun followBackStackIds(ids: Set<String>) {
        if (ids.isEmpty() || leaves.isEmpty()) return
        val gone = leaves.keys.filter { it.removePrefix(LEAVE_PURCHASE_PREFIX) !in ids }
        gone.forEach { id -> leaves.remove(id)?.invoke() }
        askSources.keys.retainAll(ids)
        routing.similarOrigins.retain(ids)
    }

    fun searchConfig(
        destination: RouteDestination,
        entryId: String?,
        onBack: () -> Unit,
    ): SearchPageConfig = searchConfig(destination, entryId, null, onBack)

    internal fun searchConfig(
        destination: RouteDestination,
        entryId: String?,
        home: AppHome?,
        onBack: () -> Unit,
    ): SearchPageConfig {
        val params = params(destination)
        val purchase = purchase(entryId, SEARCH_ROUTE)
        return SearchPageConfig(
            api = api,
            config = configPort,
            texts = searchTexts(privacy()),
            history = history,
            showSuggestions = enableHotWords && privacy() == PrivacyState.CONSENTED,
            resultHeader = home?.let { host -> { host.searchTopController()?.let { SearchTopHeader(host, it) } } },
            query = params.text("q"),
            platform = params.text("platform"),
            excluded = routing.similarOrigins.claim(entryId, params.text("q"), params.text("platform")),
            actions =
                SearchPageActions(
                    onBack = onBack,
                    onOpenProduct = { platform, key, itemRef -> openProduct(platform, key, itemRef) },
                    onBuyIntent = { card, spm ->
                        purchase?.controller?.buy(card, spm)
                            ?: buyIntent(card, context().let { ProductDetailState.map(card, it).publicMode })
                    },
                    // 移走买不了的卡后的【搜相似商品】：用移走的那张卡构造参数（BR-PRICE-14）
                    onSimilar = { card -> purchase?.similar(card) ?: openSimilar(card) },
                ),
            bindLeave = { leave -> bind(entryId, leave) },
            bindInputClear = { clear -> clipboard?.bindInputClear(entryId, clear) },
            purchase = purchase?.let(::searchSlots) ?: SearchPurchaseSlots(),
            bindController = { controller -> purchase?.search = controller },
            unbuyable = { card -> unbuyableCode(card.text("platform"), card.text("product_key")) != null },
            restoreGate = ::awaitUpdateCheck,
            // 「粘贴查返利」（APP-07）：基本模式不读剪贴板，不显示
            pasteEntry =
                clipboard?.takeIf { privacy() == PrivacyState.CONSENTED }?.let { board ->
                    { SearchTypingPasteEntry(board) }
                },
            pasteAction =
                clipboard?.takeIf { privacy() == PrivacyState.CONSENTED }?.let { board ->
                    { searchPasteAction(board) }
                },
            // 粘贴结果（30132）：不依赖搜索阶段显示，仍只认本页发起的结果（A-R2-02）
            pasteResult =
                clipboard?.let { board ->
                    { fill -> SearchTypingPasteResult(board, entryId, fill) }
                },
            linkSubmit = clipboard?.let { board -> entryId?.let { origin -> linkSubmit(board, origin) } },
        )
    }

    /** 已在主线程就当场执行，否则投递到主线程（历史记账用）。 */
    private fun onMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    /**
     * 输入框提交先识别链接 / 口令（FU-AND-SEARCH-LINK-SUBMIT，D10-640）：提交时读此刻的隐私结论，不是已同意（基本模式 BR-ATTR-29、未决定）不识别；
     * 候选按手动粘贴的口径本地抽取（普通词、非白名单链接不上传，照关键词搜）；候选在 42901 共享禁用期中停止本次提交（评审 S1-3）。是候选时，
     * 搜索页作废旧提交之后调 [SearchLinkStart.Recognize.begin]：由剪贴板发号（[AppClipboard.beginSearchSubmit]，D10-768），归属从此只看这个号。
     * 只有识别关着的平台的链接时同样走这条路：在本机说不支持，不当关键词发出去。
     */
    private fun linkSubmit(
        board: AppClipboard,
        origin: String,
    ): SearchLinkPort =
        SearchLinkPort { text ->
            val consented = privacy() == PrivacyState.CONSENTED
            val candidate = if (consented) board.searchSubmitCandidate(text) else null
            when {
                !consented || (candidate == null && !board.namesProduct(text)) -> null
                candidate?.blocked == true -> SearchLinkStart.Blocked
                else -> SearchLinkStart.Recognize { ClipboardSearchSubmit(board, origin, text, candidate, board.beginSearchSubmit(origin)) }
            }
        }

    /**
     * 剪贴板发号的一次识别提交 [id]（D10-768）：持有判定、名下请求的归属、作废都交剪贴板（[AppClipboard.stillOwned]、
     * [AppClipboard.searchSubmitOwnership]、[AppClipboard.dropSearchSubmit]）；识别 1 次，结果交剪贴板现有的出口（发起页 = 本页条目：详情、
     * 卡片列表、30132 / 30131 / 买不了的提示，D10-651、D10-656），只有识别失败（5xxxx、网络异常）才回落关键词搜。
     */
    private inner class ClipboardSearchSubmit(
        private val board: AppClipboard,
        private val origin: String,
        private val text: String,
        /** 为 null 时 [text] 里只有识别关着的平台的链接：没有能上传的。 */
        private val candidate: SearchSubmitCandidate?,
        private val id: Long,
    ) : SearchSubmit {
        private val held = board.searchSubmitTicket(id)

        /** 提交时的登录 / 隐私 / 环境身份（与发号同一主线程回合取定，评审 r1 S0-3）。 */
        private val identity = board.searchSubmitIdentity()

        /** 提交时的会员账号（同一回合取定；游客为 null）：识别请求固定它（03 §4.2）。 */
        private val account = board.searchSubmitAccount()

        override fun owned(): Boolean = held()

        override fun sameIdentity(): Boolean = identity()

        override fun ownership(
            live: () -> Boolean,
            onWritten: ((Boolean) -> Unit)?,
        ) = board.searchSubmitOwnership(id, live, onWritten)

        override fun drop() = board.dropSearchSubmit(id)

        /** 识别 1 次并按剪贴板出口呈现；发送前（写出前守卫）与呈现前都只问 [owned]（失效即丢弃，[SearchLinkOutcome.Handled] 不回落、不预填）。 */
        @Suppress("ReturnCount") // 已作废、几条链接、平台关着三个出口
        override suspend fun recognize(): SearchLinkOutcome {
            if (!owned()) return SearchLinkOutcome.Handled
            // 几条链接：进逐条核对，由那一页带着原文自己查一次；搜索框里的字不动
            if (board.severalLinks(text)) {
                board.openLinkCheck(origin, text)
                return SearchLinkOutcome.Handled
            }
            if (candidate == null) {
                board.tellClosed(origin, text, copied = false)
                return SearchLinkOutcome.Handled
            }
            val session = board.unbuyable?.session()
            val outcome = parser.parse(candidate.upload, board.searchSubmitOwnership(id), candidate.title, expectedAccount = account)
            val action = outcome.action
            return when {
                outcome.dropped || !owned() -> SearchLinkOutcome.Handled
                action == null -> SearchLinkOutcome.Fallback
                else -> board.presentSearchSubmit(origin, action, candidate.title, candidate.sources, session).toLinkOutcome()
            }
        }
    }

    /** 剪贴板出口的呈现结果 → 搜索页的结局：没有呈现（识别失败）回落关键词；30131 带标题时预填；其余已处理。 */
    private fun SearchSubmitShown?.toLinkOutcome(): SearchLinkOutcome =
        when {
            this == null -> SearchLinkOutcome.Fallback
            prefill != null -> SearchLinkOutcome.Prefill(prefill)
            else -> SearchLinkOutcome.Handled
        }

    private fun searchSlots(page: PurchasePage): SearchPurchaseSlots {
        val texts = trade?.texts ?: TradeDraftTexts
        return SearchPurchaseSlots(
            overlay = { PurchaseOverlay(page.controller, texts, buyFocus = null, toastAnchor = page.toastAnchor) },
            // 列表不插待跟单卡（BR-ATTR-21）；回前台照常拉取，由 [PendingPageLifecycle] 管
            banner = {
                Column(Modifier.snackbarAnchor(page.toastAnchor)) { PurchaseTimeoutBanner(page.controller, texts) }
            },
            button = { card ->
                val state by page.controller.state.collectAsStateWithLifecycle()
                // 42901 置灰本页每一张卡（共性第 36 条）；加载、未安装提示只给正在购买的那张卡
                searchPurchaseButton(state, texts, card, page.controller.currentCard) { page.controller.copyTpwd(it) }
            },
        )
    }

    private fun productSlots(
        page: PurchasePage,
        entryId: String?,
        platform: String,
    ): ProductPurchaseSlots {
        val texts = trade?.texts ?: TradeDraftTexts
        return ProductPurchaseSlots(
            overlay = { focus ->
                PurchaseOverlay(page.controller, texts, focus, page.toastAnchor)
                PurchaseReturnSheet(page.controller, texts, focus)
            },
            // 这一条插在内容与底栏之间，它的上沿就是轻提示要让开的位置：不遮购买按钮。
            // 待跟单卡（设计稿 ProductPendingTrack：内容与底栏之间）+ 超时提示条；去向说明紧贴底栏，在它们下面
            banner = {
                Column(Modifier.snackbarAnchor(page.toastAnchor)) {
                    PendingCards(entryId)
                    PurchaseTimeoutBanner(page.controller, texts)
                }
            },
            direction = {
                val state by page.controller.state.collectAsStateWithLifecycle()
                val missing by page.missing.collectAsStateWithLifecycle()
                purchaseDirection(state, platform, missing)?.let { PurchaseDirectionBanner(it, platform, texts) }
            },
            button = {
                val state by page.controller.state.collectAsStateWithLifecycle()
                purchaseButton(state, texts) { page.controller.copyTpwd(it, PRODUCT_BUY_SPM) }
            },
            buyHidden = {
                val state by page.controller.state.collectAsStateWithLifecycle()
                val missing by page.missing.collectAsStateWithLifecycle()
                purchaseHidden(state, platform, missing)
            },
            shareHidden = {
                val state by page.controller.state.collectAsStateWithLifecycle()
                val missing by page.missing.collectAsStateWithLifecycle()
                purchaseAppMissing(state, platform, missing)
            },
        )
    }

    /** 发起页的待跟单卡（APP-08 G07）：外跳回到前台后拉到的同平台那一张；没有接订单时不显示。 */
    @Composable
    private fun PendingCards(entryId: String?) {
        val page = orders?.pendingFor(entryId) ?: return
        PendingTrackCards(
            service = page.service,
            texts = orders.texts,
            onOrderHelp = page::openOrderHelp,
            modifier = Modifier.padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        )
    }

    /** 发起页的生命周期（ON_STOP：被盖住或进入后台，之后到达的响应只更新卡片；ON_START：拼多多授权回来后复查）。 */
    fun purchaseController(entryId: String?): OpenPurchaseController? = entryId?.let { purchases[it]?.controller }

    /**
     * 详情页回到前台（ON_START，执行器 onForeground 之后；D10-3690 接入点 1）：用此刻的详情卡试认领一次冷启动恢复槽。没接购买、没有这一页、
     * 卡没就绪或条件不满足为 false。
     */
    fun claimColdAuthResume(entryId: String?): Boolean = entryId?.let { purchases[it] }?.claimColdResume() == true

    /** 详情页回到前台：平台 App 可能刚装上或卸掉，重新看一次。 */
    fun checkInstalled(entryId: String?) {
        entryId?.let { purchases[it] }?.checkInstalled()
    }

    @Suppress("ReturnCount") // 路由参数不全即 null
    fun productConfig(
        destination: RouteDestination,
        entryId: String?,
        me: AppMe? = null,
        onBack: () -> Unit,
    ): ProductPageConfig? {
        val params = params(destination)
        val platform = params.text("platform") ?: return null
        val key = params.text("product_key") ?: return null
        val purchase = detailPurchase(entryId, platform, key)
        return ProductPageConfig(
            api = api,
            texts = SearchDraftTexts,
            platform = platform,
            productKey = key,
            itemRef = params.text("item_ref"),
            context = { context(platform) },
            actions =
                ProductPageActions(
                    onBack = onBack,
                    onBuyIntent = { product, publicMode ->
                        purchase?.controller?.buy(product, PRODUCT_BUY_SPM) ?: buyIntent(product, publicMode)
                    },
                    // 用回调传入的当前商品构造参数：首次进入详情、没点过购买也带 q 与 platform（A-R1-15）
                    onSimilar = { product -> purchase?.similar(product) ?: openSimilar(product) },
                    onResearch = { open(SEARCH_ROUTE, JsonObject(emptyMap())) },
                    // G27：带 {product_key}，不自动发送（附在用户发的第一条上）。入口开关 / Agent 不可用时不绘制、也不回退成直接打开 AgentChat（R1-04、G56）
                    onAskAi =
                        agent?.askEntry(askSources, entryId, { entryId in leaves }, JsonObject(mapOf("product_key" to JsonPrimitive(key)))),
                    askAiVisible = agent?.askVisibleState,
                    onCustomerService = trade?.let { t -> { t.customerService(PRODUCT_ROUTE) } },
                    onShare = share?.takeIf { it.entryAvailable() }?.let { s -> { product -> s.openFromDetail(platform, key, product) } },
                ),
            bindLeave = { leave -> bind(entryId, leave) },
            displayClock = client::serverNow,
            creditEnabled = ::creditEnabled,
            purchase = purchase?.let { productSlots(it, entryId, platform) } ?: ProductPurchaseSlots(),
            // 详情卡就绪、票刚登记时试认领冷启动恢复槽（D10-3690；搜索页不接，票到期照 C-4 只提示再点一次）
            bindController = { controller -> purchase?.bindProduct(controller) },
            unbuyable = { unbuyableCode(platform, key) },
            subscribeConfig = { listener ->
                val unsubscribe = configPort.subscribe(listener)
                // 游客撤回同意仍是公开态，商品卡可能完全没变，反馈入口也要随之关闭；登录、退出时反馈草稿要当场作废。
                val watch =
                    CoroutineScope(Dispatchers.Main.immediate).launch {
                        // 同级账号切换不会改变 session 枚举。Me 身份还包含账号和登录世代。
                        merge(
                            routing.privacy,
                            routing.session,
                            routing.update,
                            routing.router.heldReleases,
                            me?.identity ?: emptyFlow(),
                        ).collect { listener() }
                    }
                val dispose: () -> Unit = {
                    watch.cancel()
                    unsubscribe()
                }
                dispose
            },
            favorite = { favorites.page(FavoriteKey(platform, key), params.text("item_ref")) },
            priceTrend = TrendAccess({ privacy() == PrivacyState.CONSENTED }, { trade?.requestConsent() }),
            feedbackEnabled = { privacy() == PrivacyState.CONSENTED && featureFlag("product_feedback") == true },
            jdPlusNote = { featureFlag("jd_plus_note") == true },
            loginEpoch = loginEpoch,
            restoreGate = ::awaitUpdateCheck,
            // 剪贴板 parse 只有 1 张卡时的进程内种子（APP-07 G09）：沿用 parse 卡的 link_id
            seed = clipboard?.seeds?.claim(entryId, key),
        )
    }

    /**
     * 自动恢复页面（进程被回收后重开）先等本轮版本检查结果，最长 5 秒（03 §4.4，APP-06a 共性第 28 条）；之后由外壳按结论处理（below_min 进强更、
     * 清掉本页，本页的执行器随之作废，不发请求）。
     */
    private suspend fun awaitUpdateCheck() {
        withTimeoutOrNull(UPDATE_WAIT_MILLIS) { routing.update.first { it != UpdateCheck.CHECKING } }
    }

    /** 【搜相似商品】（没有购买执行器时）：同平台、原样标题（BR-PRICE-08），参数与执行器同一个函数。 */
    private fun openSimilar(product: JsonObject) {
        val params = OpenPurchaseController.similarParams(product)
        routing.similarOrigins.put(product, params)
        open(SEARCH_ROUTE, params)
    }

    /**
     * 平台入账开关 credit.enabled.<platform>（BR-FUND-04、BR-TEXT-04：off 时详情不显示入账说明）。锁定契约 9cd1e6f 的 /v1/config 没有
     * 下发它（04 §10 是服务端配置）；这里按 features.flags 里同名的布尔键读，没有即 null（详情照常显示）。TODO(N-27)：契约补字段后改读正式位置。
     */
    fun creditEnabled(platform: String): Boolean? = featureFlag("credit.enabled.$platform")

    private fun featureFlag(name: String): Boolean? {
        val flags = (store.snapshots.value.data["features"] as? JsonObject)?.get("flags") as? JsonObject ?: return null
        return (flags[name] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    }

    fun consumeNotice() {
        mutableNotice.value = null
    }

    /**
     * 平台购买状态 features.platform_status.<platform>（生效配置：当前 → LKG → 包内；APP-06a 共性第 27、31 条）。没有接购买（只测外壳的
     * 单测）时按生效配置直接读。
     */
    fun platformStatus(platform: String): String? = trade?.platformStatus(platform) ?: AppTrade.platformStatusIn(store, platform)

    /**
     * 详情判定上下文（ProductDetailState.map 的 context）：游客或基本模式为公开态；给了 [platform] 时带上此刻的平台购买状态（platformStatus，
     * 按钮禁用与 not_launched 隐藏返利金额，共性第 27、31 条）。
     */
    fun context(platform: String? = null): JsonObject =
        JsonObject(
            listOfNotNull(platform?.let(::platformStatus)?.let { "platformStatus" to JsonPrimitive(it) }).toMap() +
                contextBase(),
        )

    private fun contextBase(): Map<String, JsonElement> =
        JsonObject(
            mapOf(
                "loggedIn" to JsonPrimitive(routing.session.value != SessionState.GUEST),
                "privacy" to
                    JsonPrimitive(
                        if (privacy() ==
                            PrivacyState.BASIC_MODE
                        ) {
                            ProductDetailState.PRIVACY_BASIC
                        } else {
                            ProductDetailState.PRIVACY_CONSENTED
                        },
                    ),
            ),
        )

    /** 别的路由页（AuthManage）也用同一个回退栈出口作废在途请求。 */
    fun bindPageLeave(
        entryId: String?,
        leave: () -> Unit,
    ) = bind(entryId, leave)

    private fun bind(
        entryId: String?,
        leave: () -> Unit,
    ) {
        if (entryId != null) leaves[entryId] = leave
    }

    private fun openProduct(
        platform: String,
        productKey: String,
        itemRef: String?,
        explain: Explaining? = null,
    ) {
        explaining = explain
        val fields = linkedMapOf<String, JsonElement>("platform" to JsonPrimitive(platform), "product_key" to JsonPrimitive(productKey))
        itemRef?.let { fields["item_ref"] = JsonPrimitive(it) }
        open(PRODUCT_ROUTE, JsonObject(fields))
    }

    private fun open(
        route: String,
        params: JsonObject,
    ) {
        routing.router.open(RouteRequest(route, params, RouteSource.IN_APP))
    }

    /** 没有接购买执行器（只测外壳的单测）时的购买意图：debug / staging 提示一句，release 不提示。 */
    @Suppress("UnusedParameter") // 卡片与公开态只在接了购买执行器时用
    private fun buyIntent(
        product: JsonObject,
        publicMode: Boolean,
    ) {
        mutableNotice.value = variantBuyIntentNotice()
    }

    private fun params(destination: RouteDestination): JsonObject =
        runCatching { Json.parseToJsonElement(destination.paramsJson).jsonObject }.getOrNull() ?: JsonObject(emptyMap())

    private fun JsonObject.text(key: String): String? =
        (get(key) as? JsonPrimitive)
            ?.takeIf {
                it.isString
            }?.content
            ?.takeIf(String::isNotEmpty)

    companion object {
        const val SEARCH_ROUTE = "Search"
        const val PRODUCT_ROUTE = "ProductDetail"
        internal const val AGENT_ROUTE = "AgentChat"
        private const val LEAVE_PURCHASE_PREFIX = "purchase:"
        private const val UPDATE_WAIT_MILLIS = 5_000L

        /** 详情底栏购买按钮的 spm（页面.模块.坑位，03 §4.7）。 */
        const val PRODUCT_BUY_SPM = "product_detail.buy_bar.1"

        /** 同一张卡：card_id 相同；没有 card_id 时 product_key 相同（open 响应换了 link_id 也认得出）。 */
        internal fun sameCard(
            a: JsonObject,
            b: JsonObject,
        ): Boolean {
            fun JsonObject.key(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
            val id = a.key("card_id")
            return if (id != null) id == b.key("card_id") else a.key("product_key") != null && a.key("product_key") == b.key("product_key")
        }
    }
}

/** 【粘贴链接查返利】：与输入页的粘贴入口同一个动作、同样的置灰条件（42901 禁用期、识别在途）。 */
@Composable
private fun searchPasteAction(board: AppClipboard): SearchPasteAction {
    val blocked by board.blocked.collectAsStateWithLifecycle()
    val busy by board.busy.collectAsStateWithLifecycle()
    return SearchPasteAction(enabled = !blocked && !busy) { board.paste(ManualPasteAction.ENTRY_SEARCH_TYPING) }
}

/** Search 路由：真实搜索页（APP-06a）。 */
@Composable
fun SearchRoute(
    search: AppSearch,
    destination: RouteDestination,
    home: AppHome? = null,
    onBack: () -> Unit,
) {
    val entryId = (LocalLifecycleOwner.current as? NavBackStackEntry)?.id
    val config = search.searchConfig(destination, entryId, home, onBack)
    SearchPage(search.clipboard, entryId, config)
    config.purchase.overlay()
    PurchaseLifecycle(search.purchaseController(entryId))
    PendingPageLifecycle(search.orders?.pendingFor(entryId))
    BuyIntentNotice(search)
}

/** 搜索页；搜索框里提交了几条链接时，逐条核对盖在上面（[AppClipboard.linkCheck]）。 */
@Composable
internal fun SearchPage(
    board: AppClipboard?,
    entryId: String?,
    config: SearchPageConfig,
) {
    val check = board?.linkCheck(entryId)
    Box(Modifier.fillMaxSize()) {
        // 逐条核对盖在搜索输入页上面：下面那一页留着（返回时框里还是原文），但读屏读不到、也点不到
        Box(if (check == null) Modifier else Modifier.clearAndSetSemantics {}) {
            SearchScreen(config)
            Box(modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) { config.purchase.banner() }
        }
        if (board != null && check != null) {
            Box(Modifier.pointerInput(Unit) { detectTapGestures {} }) {
                LinkCheckPage(board, check, board::openSearch) { board.closeLinkCheck(entryId) }
            }
        }
    }
}

/** ProductDetail 路由：真实详情页（APP-06a）。参数不全（Router 已校验，这里兜底）时返回。 */
@Composable
fun ProductDetailRoute(
    search: AppSearch,
    destination: RouteDestination,
    me: AppMe? = null,
    onBack: () -> Unit,
) {
    val entryId = (LocalLifecycleOwner.current as? NavBackStackEntry)?.id
    val config = search.productConfig(destination, entryId, me, onBack)
    if (config == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val canShare = if (me != null && config.actions.onShare != null) detailShareCheck(me) else ({ false })
    ProductDetailScreen(config, canShare)
    // 回到前台：执行器先 onForeground，再看平台 App 装没装、试认领冷启动恢复槽（D10-3690）
    PurchaseLifecycle(
        search.purchaseController(entryId),
        onStart = {
            search.checkInstalled(entryId)
            search.claimColdAuthResume(entryId)
        },
    )
    PendingPageLifecycle(search.orders?.pendingFor(entryId))
    BuyIntentNotice(search)
}

/**
 * 发起页的生命周期交给购买执行器：ON_STOP（被盖住、进入后台）→ 之后的响应只更新卡片；ON_START → 授权回来后复查，然后调 [onStart]（详情页：试认领
 * 冷启动恢复槽）。
 */
@Composable
private fun PurchaseLifecycle(
    controller: OpenPurchaseController?,
    onStart: () -> Unit = {},
) {
    controller ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val started by rememberUpdatedState(onStart)
    DisposableEffect(lifecycle, controller) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> {
                        controller.onBackground()
                    }

                    Lifecycle.Event.ON_START -> {
                        controller.onForeground()
                        started()
                    }

                    else -> {
                        Unit
                    }
                }
            }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun BuyIntentNotice(search: AppSearch) {
    val notice by search.notice.collectAsStateWithLifecycle()
    val text = notice ?: return
    LaunchedEffect(text) {
        delay(NOTICE_MILLIS)
        search.consumeNotice()
    }
    CouliSnackbarHost { CouliSnackbar(message = text) }
}

private const val NOTICE_MILLIS = 2_000L
