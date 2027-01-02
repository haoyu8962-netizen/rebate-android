package com.couli.feature.home

import androidx.compose.ui.graphics.ImageBitmap
import com.couli.core.designsystem.DisclaimerKeys
import com.couli.core.designsystem.ProductCardData
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.RebateKind
import com.couli.core.home.HomeAdLabel
import com.couli.core.home.HomeBadge
import com.couli.core.home.HomeCall
import com.couli.core.home.HomeCard
import com.couli.core.home.HomeDraftTexts
import com.couli.core.home.HomeErrors
import com.couli.core.home.HomeFailKind
import com.couli.core.home.HomeFailure
import com.couli.core.home.HomeIdentity
import com.couli.core.home.HomeJson
import com.couli.core.home.HomeLevel
import com.couli.core.home.HomePage
import com.couli.core.home.HomeSchedule
import com.couli.core.home.HomeShowing
import com.couli.core.home.HomeSourceEvent
import com.couli.core.home.HomeSourcePolicy
import com.couli.core.home.HomeSourceStep
import com.couli.core.home.HomeSpm
import com.couli.core.home.NoticeFilter
import com.couli.core.home.NoticeItem
import com.couli.core.home.PopupPolicy
import com.couli.core.home.RouteTarget
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ResultSignals
import com.couli.core.router.PlacementTargets
import com.couli.core.router.RouteParams
import com.couli.core.wallet.SendProbe
import com.couli.generated.Routes
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 首页控制器（03 §6.2 渲染流程，TECH-10 / 12，G14、G16）：一个身份一个实例。
 *
 * - **身份**在构造时固定（[identity]：身份档 + 账号 + 登录世代 + 隐私 / 环境世代 + 环境）；拉取、写 LKG、写关闭记录、写弹窗计数、渲染回调都只用这一份，
 *   读「当前身份」只用于比较。归属变化时 App 同步调 [invalidate] 作废本实例，并按新身份**重建**（不是只刷新展示）。
 * - **三级兜底**按 [HomeSourcePolicy]：有 LKG 立即显示；无 LKG 等网络 1.5 秒，超时先显示包内默认；Release 没有网络来源（[HomeDeps.port] 为 null）时不等。
 *   同一首页的页面拉取按请求序号只收最新一次；下拉刷新发出后，之前在途的冷启动拉取结果只写 LKG、不替换当前屏。
 * - 每次异步等待（网络、读 LKG、图片、计时）结束后先复核本实例仍有效、身份未变、渲染世代未变。
 * - **42901**：三个首页接口共享 [HomeDeps.gate]；响应到达先写限流（复核归属之后），再决定隐藏卡片；执行层经发送前闸门同样拦截。
 * - **弹窗**只在冷启动的渲染里安排（下拉刷新不安排，替换页面时清掉旧候选与图片）；图片加载成功、首页可见、没有阻挡项才弹；真正显示后才计数。
 * - 回调一律带渲染时的票据（[HomeRenderTicket] 等），执行时只比较。
 * 只在主线程使用。
 */
@Suppress("TooManyFunctions", "LargeClass") // 三级兜底、数据源、公告、弹窗、下拉刷新的入口集中在一个控制器
class HomeController(
    val identity: HomeIdentity,
    private val deps: HomeDeps,
    /** HomePreview：只读（不写 LKG、计数、关闭记录，不发埋点），草稿 popup 立即弹一次（G24 ⑤⑥）。 */
    val preview: Boolean = false,
    private val searchTop: Boolean = false,
) {
    val id: Long = NEXT.incrementAndGet()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val policy = HomeSourcePolicy()

    /** 本实例仍有效（网络线程的发送前闸门也读它）。 */
    @Volatile
    var alive: Boolean = true
        private set

    /**
     * 本机写入的世代票据（共性第 23 条，R1-01）：构造时（身份固定时）取一次；写 LKG、关闭记录、弹窗计数都带它，存储在与清理共用的锁里核对。
     * 撤回同意、切换环境的清理推进世代后，本实例已经排进 IO 的写入也会被拒（只取消协程挡不住已在等锁的同步写入）。
     */
    private val lkgTicket = deps.lkg?.ticket(identity.scope, identity.partition)
    private val prefsTicket = deps.prefs?.ticket()

    private var renderGen = 0L
    private var page: HomePage? = null
    private val mutable = MutableStateFlow(HomeUiState(HomeRenderTicket(id, 0L)))
    val state: StateFlow<HomeUiState> = mutable.asStateFlow()

    /** 页面拉取的请求序号（只收最新一次）与最近一次写进 LKG 的序号。 */
    private var pageSeq = 0L
    private var writtenSeq = 0L
    private var started = false
    private var endsAt = Long.MAX_VALUE
    private var endTimer: (() -> Unit)? = null

    /** 冷启动阶段（还没下拉刷新）：只在这一阶段的渲染里安排弹窗（共性第 2 条）。 */
    private var coldPhase = true
    private var interacted = false
    private val owners = mutableSetOf<CallOwnership>()
    private var coldTimer: (() -> Unit)? = null
    private var noticeTimer: (() -> Unit)? = null
    private var badgeTimer: (() -> Unit)? = null
    private var windowTimer: (() -> Unit)? = null
    private var popupTimer: (() -> Unit)? = null
    private val products = mutableMapOf<String, ProductState>()
    private val cardSeq = mutableMapOf<String, Long>()
    private val apiNotices = mutableMapOf<String, List<NoticeItem>>()
    private val memoryClosed = mutableSetOf<String>()
    private var candidate: PopupCandidate? = null

    /** 本页自己打开、还在显示的弹层（[overlayShown] / [overlayGone]）。 */
    private val overlays = mutableSetOf<Any>()
    private var popupSerial = 0L
    private var popupCounted = false
    private var shownThisColdStart = false
    private var toastSerial = 0L

    /** 列表滚动位置（返回首页、切 Tab 回来保持，G23；内容替换后回到顶部）。 */
    var scrollIndex: Int = 0
    var scrollOffset: Int = 0

    /** 列表已经为它回过顶部的那条头部提示的编号；与滚动位置放在一起，列表重建（切 Tab、子页返回、旋转）后同一条不再回顶。 */
    var revealedHeader: Long? = null

    /** 商品卡口径说明弹层的文案（界面取）。 */
    val cardTexts: com.couli.core.designsystem.ProductCardTexts get() = deps.cardTexts

    /** banner 当前帧（切 Tab、从子页返回保持，G23）。 */
    val bannerFrames: MutableMap<String, Int> = mutableMapOf()

    /** 今日精选横着滑到哪一件（按商品记；从详情返回、切 Tab 回来保持）。换页、换一组后从第一件开始。 */
    private class RowPosition(
        val index: Int,
        val key: String,
        val offset: Int,
    )

    private val rowPositions = mutableMapOf<String, RowPosition>()

    fun saveRowPosition(
        sectionId: String,
        items: List<HomeProductUi>,
        index: Int,
        offset: Int,
    ) {
        items.getOrNull(index)?.let { rowPositions[sectionId] = RowPosition(index, it.key, offset) }
    }

    /** 上次停的那一件现在的序号与像素偏移；那一件已经不在了，就停在它后面那一件。 */
    fun rowPosition(
        sectionId: String,
        items: List<HomeProductUi>,
    ): Pair<Int, Int> {
        val saved = rowPositions[sectionId] ?: return 0 to 0
        val index = if (items.getOrNull(saved.index)?.key == saved.key) saved.index else items.indexOfFirst { it.key == saved.key }
        return if (index >= 0) index to saved.offset else saved.index.coerceIn(0, maxOf(items.lastIndex, 0)) to 0
    }

    /**
     * 今日精选的几组：看过的组留着，可以来回换。每组件数 [size] 与第一组取到时相同；[spare] 是已经取到、还没凑满一组的。
     * [cursor] 接着取的位置，null 表示服务端没有更多了。
     */
    private class Picks(
        val groups: List<List<HomeProductUi>>,
        val cursor: String?,
        val shown: Int = 0,
        val spare: List<HomeProductUi> = emptyList(),
        val loading: Boolean = false,
        val size: Int = groups.first().size,
    ) {
        val items: List<HomeProductUi> get() = groups[shown]
        val known: List<HomeProductUi> get() = groups.flatten() + spare

        /** 不用联网就能换到的下一组；要先联网，或者根本没有，为 null。 */
        fun next(): Picks? =
            when {
                shown < groups.lastIndex -> {
                    Picks(groups, cursor, shown + 1, spare, size = size)
                }

                spare.size >= size -> {
                    Picks(
                        groups.plusElement(spare.take(size).slotted()),
                        cursor,
                        groups.size,
                        spare.drop(size),
                        size = size,
                    )
                }

                cursor == null && groups.size > 1 -> {
                    Picks(groups, null, 0, spare, size = size)
                }

                else -> {
                    null
                }
            }

        fun loading(value: Boolean) = Picks(groups, cursor, shown, spare, value, size)

        fun fetched(
            fresh: List<HomeProductUi>,
            next: String?,
        ) = Picks(groups, next, shown, spare + fresh, loading, size)

        /**
         * 收起 [gone] 的商品：同一组里后面的往前补；正看的这组先用已经取到的补足。整组都没了就看下一组，一件都不剩为 null。
         */
        fun without(gone: (HomeProductUi) -> Boolean): Picks? {
            if (known.none(gone)) return this
            val rest = spare.filterNot(gone).toMutableList()
            val kept =
                groups.mapIndexed { index, group ->
                    val left = group.filterNot(gone)
                    val fill = if (index == shown && left.size < group.size) rest.take(group.size - left.size) else emptyList()
                    rest.subList(0, fill.size).clear()
                    (left + fill).slotted()
                }
            val alive = kept.filter { it.isNotEmpty() }
            val at = kept.take(shown).count { it.isNotEmpty() }
            return if (alive.isEmpty()) null else Picks(alive, cursor, at.coerceAtMost(alive.lastIndex), rest, loading, size)
        }
    }

    private val picks = mutableMapOf<String, Picks>()

    /** 这次使用里已经知道买不了（BR-PRICE-14）。预览给运营看原样，不收；进不了详情的卡没有记录可对。 */
    private fun gone(item: HomeProductUi): Boolean {
        val goods = item.tap?.target?.routeParams
        val platform = (goods?.get("platform") as? JsonPrimitive)?.content
        val key = (goods?.get("product_key") as? JsonPrimitive)?.content
        return !preview && platform != null && key != null && deps.unbuyable(platform, key)
    }

    /** 出画面之前收起买不了的，后面的往前补、坑位重新连着编；别的商品和看到哪里都不动。 */
    private fun dropGone() {
        products.keys.toList().forEach { id ->
            val data = products.getValue(id)
            if (data.items.any(::gone)) products[id] = data.having(data.items.filterNot(::gone).slotted())
        }
        picks.keys.toList().forEach { id ->
            val left = picks.getValue(id).without(::gone)
            if (left == null) picks.remove(id) else picks[id] = left
        }
    }

    /** 物料流里取到的全收起了而服务端还有：接着取，不让整块就此消失。商品池收完就隐藏。 */
    private fun refillFeeds() {
        products.toList().forEach { (id, data) ->
            val more = data.cursor?.takeIf { data.items.isEmpty() && !data.loading && !data.failed }
            if (more != null && isFeed(id) && id !in resumeProducts) loadProducts(id, more, emptyRefetches = 1)
        }
    }

    private fun picksOf(sectionId: String): Picks? =
        picks[sectionId] ?: products[sectionId]?.takeIf { it.items.isNotEmpty() }?.let { Picks(listOf(it.items), it.cursor) }

    private class ProductState(
        val items: List<HomeProductUi> = emptyList(),
        val cursor: String? = null,
        val loading: Boolean = false,
        /** 实际失败（错误码与 trace_id，R2-04）；没失败为 null。 */
        val error: HomeFailure? = null,
        val loaded: Boolean = false,
        /** 因为没有网络一件都没取到；重试进行中保持为真，结果回来再定（断网块不闪）。 */
        val offline: Boolean = false,
    ) {
        val failed: Boolean get() = error != null

        fun having(items: List<HomeProductUi>) = ProductState(items, cursor, loading, error, loaded, offline)
    }

    /** 公告 api 来源的失败（卡隐藏、不提示，G10；只留实际错误码，R2-04）。 */
    private val noticeErrors = mutableMapOf<String, HomeFailure>()

    /**
     * 冷启动或替换页面后被 42901 拦下、到期要自动重做的首屏加载（R2-03）：商品池 / 信息流的 section id 与公告的 section id。
     * 商品池 / 信息流记的是「尚未取得商品的加载链」被拦下的那一次请求：原游标与已用掉的空页续取次数（D10-607 D4，r1 S1），到期原样续上。
     */
    private val resumeProducts = mutableMapOf<String, PendingLoad>()
    private val resumeNotices = mutableSetOf<String>()

    /** 本渲染世代已经发过首次请求的公告卡。 */
    private val startedNotices = mutableSetOf<String>()

    /** 尚未取得商品的加载链被 42901 拦下的那次请求：[cursor] 原游标（首取为 null），[emptyRefetches] 这次请求已占用的空页续取次数。 */
    private class PendingLoad(
        val cursor: String?,
        val emptyRefetches: Int,
    )

    /** 共享禁用期（R2-03）：[HomeDeps.gate] 的 blocked 订阅结果；[wake] 每次到期 +1。 */
    private var rateLimited = false
    private var wake = 0L

    /** 触发 StateLoadFailed 的那次页面失败（R2-04）。 */
    private var pageFailure: HomeFailure? = null

    /** 断网块的【重试】正在重取整页：仍然断网时不再另弹提示（那一块已经说了）。 */
    private var retryingOffline = false

    /** 候选与图片可以复用；[shownSerial] 是当前这一次显示申请的实例编号（每次重新申请都换新的，R1-06），没有显示中的为 0。 */
    private class PopupCandidate(
        val card: HomeCard.Popup,
        val renderGen: Long,
        var image: ImageBitmap? = null,
        var loading: Boolean = false,
        var shownSerial: Long = 0L,
    )

    init {
        // 可见性与阻挡项持续订阅（作用域随本实例作废而取消，共性第 18、20、21 条）
        scope.launch {
            deps.signals.visible
                .drop(1)
                .collect { visible ->
                    // 退到后台时计时会停、系统时间也可能改过：回来先按此刻重算起止时间
                    if (visible) recompute()
                    onSignals()
                }
        }
        scope.launch {
            deps.signals.blockerChanges
                .drop(1)
                .collect { onSignals() }
        }
        // 共享禁用期（R2-03，共性第 34 条）：页面订阅；到期时把被拦下的自动动作恢复（首屏加载直接重做，触底加载由仍在组合中的触底项按原票据再试）
        scope.launch {
            deps.gate.blocked.collect { blocked ->
                val was = rateLimited
                rateLimited = blocked
                when {
                    was && !blocked -> resumeGated()
                    was != blocked -> publish()
                }
            }
        }
    }

    /** 本实例仍有效、身份未变（主线程核对；网络线程只读 [alive]）。 */
    fun owned(): Boolean = alive && deps.host.identity() == identity && (!searchTop || deps.clock() < endsAt)

    // ---------------------------------------------------------------- 冷启动

    /** 首页冷启动（本身份第一次显示）：读 LKG → 三级兜底。HomePreview 不调它（用 [showDraft]）。 */
    fun start() {
        if (started || preview || searchTop) return
        started = true
        coldStart()
    }

    /** 每个搜索页单独持有一次，在结果出现时才请求。不读写首页缓存，不回退到包内首页。 */
    fun loadSearchTop() {
        val port = deps.port ?: return
        val pending = searchTop && !started
        if (!pending || !owned() || deps.gate.active) return
        started = true
        val call = homeCall(deps.gate.probe())
        scope.launch {
            val response = port.getPage(SEARCH_PAGE_KEY, call)
            if (!owned()) return@launch
            val disable = ResultSignals.disableMillis(response)
            if (disable > 0) deps.gate.start(disable)
            val raw = (response as? ApiResult.Success)?.data as? JsonObject ?: return@launch
            showPlacement(raw)
        }
    }

    private fun showPlacement(raw: JsonObject) {
        val now = deps.clock()
        val placement = activePlacement(raw, now) ?: return
        val page =
            searchTopPage(placement.raw, deps.platform, deps.appVersion) {
                PlacementTargets.opens(it.route, it.routeParams, deps.routes(), deps.webAllowed)
            }
        // 一条能用的都没有：不显示，只记下原因
        if (page.kept.isEmpty()) return reportDropped(page)
        endsAt = placement.end
        endTimer = deps.timers.after(endsAt - now) { invalidate() }
        render(page, HomeShowing.NETWORK)
    }

    private fun coldStart() {
        pageFailure = null
        coldPhase = true
        interacted = false
        shownThisColdStart = false
        scope.launch {
            val text = withContext(deps.io) { runCatching { deps.lkg?.read(identity.scope) }.getOrNull() }
            if (!owned()) return@launch
            val lkgPage = text?.let { HomeJson.parseText(it, deps.platform, deps.appVersion) }
            apply(policy.on(HomeSourceEvent.ColdStart(hasLkg = text != null)), lkgPage)
            if (text != null && lkgPage?.renderable != true) {
                // LKG 文件损坏：当作没有 LKG（G16），删掉。只删读到的这一份，带票据与接受顺序（R2-01：期间落盘的较新结果不被删）
                val store = deps.lkg
                val ticket = lkgTicket
                if (!preview && store != null && ticket != null) {
                    val order = store.reserve()
                    withContext(deps.io) { runCatching { store.discard(ticket, order, text) } }
                }
                if (!owned()) return@launch
                apply(policy.on(HomeSourceEvent.LkgLoaded(valid = false)), null)
            }
            if (deps.port == null) {
                // Release 没有网络来源（G02）：不白等 1.5 秒（H03 同口径）
                apply(policy.on(HomeSourceEvent.Timer1500), null)
                return@launch
            }
            if (policy.showing == HomeShowing.NONE) {
                coldTimer =
                    deps.timers.after(COLD_WAIT_MS) {
                        if (owned()) apply(policy.on(HomeSourceEvent.Timer1500), null)
                    }
            }
            fetchPage(pull = false)
        }
    }

    /** StateLoadFailed 的【重试】：按同一身份重新走三级兜底。 */
    fun retryLoadFailed(ticket: HomeRenderTicket) {
        if (!current(ticket) || !state.value.loadFailed) return
        if (deps.gate.active) {
            // 禁用期内【重试】置灰；仍被调到（旧帧）时只提示一次 42901（R2-03）
            showToast(HomeErrors.message(HomeErrors.RATE_LIMITED, null))
            return
        }
        coldTimer?.invoke()
        coldStart()
    }

    /** HomePreview：用当前环境换来的草稿渲染（只读）；草稿 popup 立即弹一次。 */
    fun showDraft(page: HomePage) {
        if (!preview || !owned()) return
        render(page, HomeShowing.NETWORK)
    }

    // ---------------------------------------------------------------- 页面拉取

    private fun fetchPage(pull: Boolean) {
        val port = deps.port ?: return
        val seq = ++pageSeq
        val probe = deps.gate.probe()
        val call = homeCall(probe)
        scope.launch {
            val result = port.getPage(PAGE_KEY, call)
            if (!owned()) return@launch
            settlePage(seq, pull, result, probe)
        }
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod") // 结算按结果逐项
    private fun settlePage(
        seq: Long,
        pull: Boolean,
        result: ApiResult,
        probe: SendProbe,
    ) {
        // 先处理这个响应自己的限流（共性第 22、34 条：已复核归属）
        val disable = ResultSignals.disableMillis(result)
        if (disable > 0) deps.gate.start(disable)
        val parsed =
            (result as? ApiResult.Success)?.data?.let { it as? JsonObject }?.let {
                HomeJson.parse(
                    it,
                    deps.platform,
                    deps.appVersion,
                )
            }
        if (seq != pageSeq) {
            // 被更新的拉取（下拉刷新）取代：只写 LKG，不替换当前屏。迟到的 10405 也不在这里结算（D10-618：10405 只由网络层 Update.on10405 一处结算）
            if (parsed?.renderable == true && seq > writtenSeq) writeLkg(parsed, seq)
            return
        }
        if (pull) mutable.value = mutable.value.copy(refreshing = false)
        pageFailure = if (parsed?.renderable == true) null else HomeErrors.failure(result, probe.gated(result))
        val event =
            when {
                parsed?.renderable == true -> HomeSourceEvent.NetworkOk(valid = true)

                result is ApiResult.Success -> HomeSourceEvent.NetworkFail(HomeFailKind.INVALID_PAGE)

                probe.gated(
                    result,
                ) -> HomeSourceEvent.NetworkFail(HomeFailKind.HTTP_42901, (deps.gate.remainingMillis() / MILLIS).toString())

                else -> HomeSourceEvent.NetworkFail(failKind(result), (disable / MILLIS).takeIf { it > 0 }?.toString())
            }
        val step = policy.on(event)
        apply(step, parsed, seq)
        retryingOffline = false
        // 有没有网络的结论变了：断网块跟着出现或收起
        publish()
    }

    private fun failKind(result: ApiResult): String =
        when (result) {
            is ApiResult.Failure -> {
                when {
                    result.code == ResultSignals.RATE_LIMITED -> HomeFailKind.HTTP_42901
                    result.code == FORCE_UPDATE_CODE -> HomeFailKind.CODE_10405
                    result.code / SERVER_DIVISOR == SERVER_CLASS -> HomeFailKind.HTTP_5XX
                    else -> HomeFailKind.OTHER
                }
            }

            is ApiResult.TransportFailure -> {
                if (result.kind == TIMEOUT) HomeFailKind.TIMEOUT else HomeFailKind.OFFLINE
            }

            else -> {
                HomeFailKind.OTHER
            }
        }

    /** 执行策略的动作（[candidatePage] 是这一步可能要显示的页面）。 */
    @Suppress("CyclomaticComplexMethod") // 动作逐项
    private fun apply(
        step: HomeSourceStep,
        candidatePage: HomePage?,
        seq: Long = 0L,
    ) {
        for (action in step.actions) {
            when {
                action == HomeSourcePolicy.SHOW_LKG && candidatePage?.renderable == true -> {
                    render(candidatePage, HomeShowing.LKG)
                }

                action == HomeSourcePolicy.SHOW_NETWORK && candidatePage != null -> {
                    render(candidatePage, HomeShowing.NETWORK)
                }

                action == HomeSourcePolicy.WRITE_LKG && candidatePage != null -> {
                    writeLkg(candidatePage, seq)
                }

                action == HomeSourcePolicy.SHOW_DEFAULT -> {
                    showDefault()
                }

                action == HomeSourcePolicy.SHOW_LOAD_FAILED -> {
                    coldTimer?.invoke()
                    page = null
                    renderGen += 1
                    clearSectionState()
                    publish(showing = HomeShowing.LOAD_FAILED)
                }

                // HomeSourcePolicy.FORCE_UPDATE（10405）：页面不再自己进强更，只认网络层 Update.on10405 的结论（D10-618，03 §4.2 一处结算）

                action.startsWith(HomeSourcePolicy.TOAST_ERROR) -> {
                    toastRefreshFailed()
                }
            }
        }
    }

    private fun showDefault() {
        val bundled = HomeJson.parseText(deps.bundled(), deps.platform, deps.appVersion)
        if (bundled?.renderable == true) {
            render(bundled, HomeShowing.DEFAULT)
        } else {
            apply(policy.on(HomeSourceEvent.DefaultLoaded(valid = false)), null)
        }
    }

    @Suppress("ReturnCount") // 预览、归属、序号、没有存储依次提前返回
    private fun writeLkg(
        target: HomePage,
        seq: Long,
    ) {
        // 只写服务端下发的页面 JSON；预览、写之前复核（A 的在途响应不写 B 的 LKG）
        if (preview || !owned() || seq < writtenSeq) return
        val store = deps.lkg ?: return
        val ticket = lkgTicket ?: return
        writtenSeq = seq
        val text = target.raw.toString()
        // 接受顺序在接受结果的这一刻（主线程）取（R2-01，共性第 32 条）：两次写入逆序拿到存储锁时，存储在锁内拒绝较早接受的那一次
        val order = store.reserve()
        scope.launch {
            withContext(deps.io) { runCatching { store.write(ticket, order, text) } }
        }
    }

    // ---------------------------------------------------------------- 渲染

    private fun render(
        target: HomePage,
        level: String,
    ) {
        val since = deps.clock()
        renderGen += 1
        page = target
        clearSectionState()
        scrollIndex = 0
        scrollOffset = 0
        bannerFrames.clear()
        // 替换页面：清掉旧的候选弹窗与图片就绪状态；只在冷启动阶段安排新的（共性第 2 条）
        closePopupUi()
        candidate = target.popup?.takeIf { coldPhase && !shownThisColdStart && live(it) }?.let { PopupCandidate(it, renderGen) }
        reportDropped(target)
        publish(showing = level)
        loadSections()
        publish()
        scheduleNoticeExpiry()
        scheduleBadgeExpiry()
        scheduleWindows(since)
        preparePopup()
    }

    /** 在起止时间内的卡各自取首屏数据；已经取过（或在途）的不重取。没到开始时刻的到点再取。 */
    private fun loadSections() {
        val now = deps.clock()
        page?.cards.orEmpty().filter { live(it.schedule, now) }.forEach { card ->
            when {
                card.isProducts -> if (card.id !in products) loadProducts(card.id, cursor = null)
                card is HomeCard.NoticeBar && card.apiSource -> if (startedNotices.add(card.id)) loadNotices(card.id)
            }
        }
    }

    private val HomeCard.isProducts: Boolean
        get() = this is HomeCard.ProductScroll || this is HomeCard.ProductGrid || this is HomeCard.FeedInfinite

    /** 按本机时刻过滤（BR-TEXT-29）；预览要能看到还没到时间的草稿，不过滤。 */
    private fun live(
        schedule: HomeSchedule,
        now: Long,
    ): Boolean = preview || schedule.liveAt(now)

    private fun live(popup: HomeCard.Popup): Boolean = preview || popup.liveAt(deps.clock())

    /** 换页（或进 StateLoadFailed）：各卡的数据、失败与待恢复的加载都属于旧渲染世代，一并清掉。 */
    private fun clearSectionState() {
        products.clear()
        picks.clear()
        rowPositions.clear()
        cardSeq.clear()
        apiNotices.clear()
        noticeErrors.clear()
        resumeProducts.clear()
        resumeNotices.clear()
        startedNotices.clear()
    }

    private fun reportDropped(target: HomePage) {
        if (preview || identity.basic) return
        target.dropped.forEach { drop ->
            if (deps.dedupe.shouldSend(target.version, drop.id.orEmpty(), drop.reason)) {
                deps.host.reportCardError(drop.type.orEmpty(), drop.version, target.version, drop.reason)
            }
        }
    }

    private fun publish(showing: String = mutable.value.showing) {
        dropGone()
        val ticket = HomeRenderTicket(id, renderGen)
        val current = page
        val cards = if (current == null) emptyList() else cardsUi(current, ticket, showing)
        val productKeys = cards.flatMap { ui -> productsOf(ui).map { it.data.disclaimerKeys } }
        val errors = products.mapNotNull { (id, data) -> data.error?.let { id to it } }.toMap() + noticeErrors
        mutable.value =
            mutable.value.copy(
                render = ticket,
                showing = showing,
                productsPending = productKeys.isEmpty() && products.values.any { it.loading && !it.offline },
                pageVersion = current?.version,
                cards = cards,
                disclaimers = disclaimers(productKeys),
                dropped = current?.dropped.orEmpty(),
                rateLimited = rateLimited,
                loadFailedMessage = if (showing == HomeShowing.LOAD_FAILED) (pageFailure ?: HomeErrors.failure(null)).message else null,
                sectionErrors = errors,
            )
    }

    private fun productsOf(ui: HomeCardUi): List<HomeProductUi> =
        when (ui) {
            is HomeCardUi.ProductScroll -> ui.items
            is HomeCardUi.ProductGrid -> ui.items
            is HomeCardUi.Feed -> ui.items
            else -> emptyList()
        }

    private fun disclaimers(keys: List<List<String>>): List<String> {
        if (keys.isEmpty()) return emptyList()
        val price = DisclaimerKeys.listFooterPriceKey(keys)
        val rebate = keys.flatten().filter { it == DisclaimerKeys.REBATE_ESTIMATE || it == DisclaimerKeys.REBATE_COMPARE }.distinct()
        return (listOfNotNull(price) + rebate).mapNotNull { DisclaimerKeys.text(it) }
    }

    /** 包内、缓存和联网条目共用，保留原坑位和渲染票据，不向帮助中心转交旧参数。 */
    private fun entryTap(
        ticket: HomeRenderTicket,
        id: String,
        slot: Int,
        target: RouteTarget,
    ): HomeTap =
        if (target.route == "FindOrder") {
            HomeTap(ticket, id, slot, RouteTarget("Help", null), HomeDraftTexts.text(HomeDraftTexts.ORDER_HELP))
        } else {
            HomeTap(ticket, id, slot, target)
        }

    private fun cardsUi(
        target: HomePage,
        ticket: HomeRenderTicket,
        showing: String,
    ): List<HomeCardUi> {
        val now = deps.clock()
        val cards = target.cards.filter { live(it.schedule, now) }
        val shelves = cards.filter { it.isProducts }
        val states = shelves.map { products[it.id] }
        val canRetry = !rateLimited && !mutable.value.refreshing && states.none { it?.loading == true }
        if (!searchTop && shelves.isNotEmpty() && states.all { it?.offline == true }) {
            // 商品全都因为断网没取到：在第一块商品的位置说一次，别的商品块不再各说各的
            val block = HomeCardUi.Offline(shelves.first().id, ticket, canRetry)
            return cards.mapNotNull { card ->
                if (card.isProducts) block.takeIf { card === shelves.first() } else cardUi(card, ticket, now)
            }
        }
        val shown = cards.mapNotNull { cardUi(it, ticket, now) }
        // 第一次打开就没有网络：包内默认首页没有商品块，在最后说明，不让整页只剩入口
        val unreachable = !searchTop && shelves.isEmpty() && pageOffline(showing)
        return if (unreachable) shown + HomeCardUi.Offline(HomeListKeys.OFFLINE, ticket, canRetry) else shown
    }

    /** 正显示包内默认首页，而且是因为没有网络。 */
    private fun pageOffline(showing: String): Boolean = showing == HomeShowing.DEFAULT && pageFailure?.offline == true

    @Suppress("CyclomaticComplexMethod", "LongMethod") // 8 种卡逐项映射
    private fun cardUi(
        card: HomeCard,
        ticket: HomeRenderTicket,
        now: Long,
    ): HomeCardUi? =
        when (card) {
            is HomeCard.Banner -> {
                liveItems(card.items, now) { it.schedule }.takeIf { it.isNotEmpty() }?.let { items ->
                    HomeCardUi.Banner(
                        card.id,
                        card.heightRatio.toFloat(),
                        card.autoplayMs,
                        items.map { (index, item) ->
                            val tap = entryTap(ticket, card.id, index + 1, item.action)
                            HomeBannerFrame(
                                image = item.image,
                                adLabel = HomeAdLabel.of(card.adLabel, item.adLabel),
                                description =
                                    tap.titleOverride ?: item.alt?.takeIf { it.isNotEmpty() }
                                        ?: HomeDraftTexts.text(HomeDraftTexts.BANNER_IMAGE),
                                tap = tap,
                            )
                        },
                    )
                }
            }

            is HomeCard.IconGrid -> {
                liveItems(card.items, now) { it.schedule }.takeIf { it.isNotEmpty() }?.let { items ->
                    HomeCardUi.IconGrid(
                        card.id,
                        card.columns,
                        items.map { (index, item) ->
                            val tap = entryTap(ticket, card.id, index + 1, item.action)
                            HomeIconCell(
                                item.icon,
                                tap.titleOverride ?: item.title,
                                badgeText(item.badge, now),
                                tap,
                                HomeAdLabel.of(card.adLabel, item.adLabel),
                                dot = (item.badge as? HomeBadge.Dot)?.liveAt(now) == true,
                            )
                        },
                    )
                }
            }

            is HomeCard.ActivityEntry -> {
                liveItems(card.items, now) { it.schedule }.takeIf { it.isNotEmpty() }?.let { items ->
                    HomeCardUi.Activity(
                        card.id,
                        items.map { (index, item) ->
                            val tap = entryTap(ticket, card.id, index + 1, item.action)
                            HomeActivityCell(
                                item.image,
                                tap.titleOverride ?: item.title,
                                item.subtitle.takeIf { tap.titleOverride == null },
                                tap,
                                HomeAdLabel.of(card.adLabel, item.adLabel),
                            )
                        },
                    )
                }
            }

            is HomeCard.NoticeBar -> {
                val items = if (card.apiSource) apiNotices[card.id].orEmpty() else card.items
                val view = NoticeFilter.view(card.id, items, closedKeys(), now)
                if (view.hidden) {
                    null
                } else {
                    HomeCardUi.Notice(
                        card.id,
                        card.scroll,
                        view.items.mapIndexed { index, item ->
                            val tap = item.target?.let { entryTap(ticket, card.id, index + 1, it) }
                            HomeNoticeLine(
                                itemId = item.itemId,
                                text = tap?.titleOverride ?: item.text,
                                close =
                                    if (item.closable) {
                                        HomeNoticeClose(
                                            ticket,
                                            card.id,
                                            item.itemId,
                                            item.contentVersion,
                                            identity.epochs,
                                            persistCloses(),
                                        )
                                    } else {
                                        null
                                    },
                                tap = tap,
                            )
                        },
                        card.adLabel,
                    )
                }
            }

            is HomeCard.ProductScroll -> {
                picksOf(card.id)?.let { picks ->
                    val more = card.moreAction?.let { entryTap(ticket, card.id, 0, it) }?.takeIf { routable(it.target) }
                    HomeCardUi.ProductScroll(card.id, card.title, more, picks.items, swap(card.id, picks, ticket))
                }
            }

            is HomeCard.ProductGrid -> {
                products[card.id]?.items?.takeIf { it.isNotEmpty() }?.let { items ->
                    HomeCardUi.ProductGrid(card.id, card.title, card.columns, items)
                }
            }

            is HomeCard.FeedInfinite -> {
                val data = products[card.id]
                if (data == null || (data.items.isEmpty() && !data.failed)) {
                    null
                } else {
                    HomeCardUi.Feed(
                        card.id,
                        data.items,
                        data.failed,
                        data.loading,
                        data.cursor != null,
                        HomeFeedTicket(ticket, card.id),
                        error = data.error?.message,
                        rateLimited = rateLimited,
                        wake = wake,
                    )
                }
            }

            is HomeCard.Popup -> {
                null
            }
        }

    /** 还在起止时间内的条目，带原来的序号（坑位不因前面的过期而变）。 */
    private fun <T> liveItems(
        items: List<T>,
        now: Long,
        schedule: (T) -> HomeSchedule,
    ): List<IndexedValue<T>> = items.withIndex().filter { live(schedule(it.value), now) }

    /**
     * 【更多】能不能打开（契约 section_product_scroll：去不了的 more_action 客户端不显示）：路由在本端可用，参数合生成的 schema。
     * 只管【更多】：金刚区、轮播、说明卡指向没放行的页面时照常显示，点了由 Router 进「请升级」页（03 §4.4）。
     */
    private fun routable(target: RouteTarget): Boolean =
        target.route in deps.routes() &&
            // 这两类页面不收参数，Router 丢掉后照常打开
            (
                target.route in RouteParams.dropAllParamsRoutes || target.route in RouteParams.silentDropRoutes ||
                    Routes.spec(target.route)?.let { RouteParams.isValid(it, target.routeParams) } == true
            )

    /** 关闭记录只在完整模式的正式首页落盘；基本模式（只读）与预览只在本次页面内存里隐藏（H10 同口径）。 */
    private fun persistCloses(): Boolean = !preview && !identity.basic

    /** 预览不套用设备级关闭记录（运营核对草稿要看到全部公告，只读）；基本模式照常读、不写。 */
    private fun closedKeys(): Set<String> = memoryClosed + (if (preview) emptySet() else deps.prefs?.closedKeys().orEmpty())

    // ---------------------------------------------------------------- 商品池与信息流（G03、G13）

    @Suppress("LongMethod", "CyclomaticComplexMethod") // 结果逐项结算（成功、本地限流、实际失败、强更、到期恢复）
    private fun loadProducts(
        sectionId: String,
        cursor: String?,
        emptyRefetches: Int = 0,
    ) {
        val port = deps.port
        val previous = products[sectionId]
        if (port == null) {
            // 没有端口（HomePreview 等调用方未给）：不发，卡隐藏（G03）
            products[sectionId] = ProductState(loaded = true)
            return
        }
        val seq = (cardSeq[sectionId] ?: 0L) + 1
        cardSeq[sectionId] = seq
        val gen = renderGen
        resumeProducts.remove(sectionId)
        products[sectionId] =
            ProductState(
                previous?.items.orEmpty(),
                previous?.cursor,
                loading = true,
                loaded = previous?.loaded == true,
                offline = previous?.offline == true,
            )
        val probe = deps.gate.probe()
        val call = homeCall(probe)
        scope.launch {
            val result = port.listSectionItems(if (searchTop) SEARCH_PAGE_KEY else PAGE_KEY, sectionId, cursor, call)
            if (!owned() || gen != renderGen || cardSeq[sectionId] != seq) return@launch
            // 先处理 42901（共性第 4 条），再决定隐藏
            val disable = ResultSignals.disableMillis(result)
            if (disable > 0) deps.gate.start(disable)
            // 10405：不在页面结算，强更与否只认网络层 Update.on10405 的结论（D10-618）；这里照常按失败隐藏卡片、记 sectionErrors
            val data = (result as? ApiResult.Success)?.data as? JsonObject
            val items = data?.get(ITEMS) as? JsonArray
            // 按此刻还留着的商品算（BR-PRICE-14）：请求在路上时，已有的可能已经收起、甚至一件不剩
            dropGone()
            val kept = products[sectionId]?.items.orEmpty()
            // 卡上没有商品的加载链（r1 S1）：首取、D4 空页续取，或翻页途中商品全收起了（后两种带游标）
            val chain = kept.isEmpty()
            val gated = probe.gated(result)
            products[sectionId] =
                when {
                    items != null -> {
                        // 坑位按画出来的顺序连着编：残缺卡不占坑位
                        val mapped = mutableListOf<HomeProductUi>()
                        items.forEach { element ->
                            product(sectionId, element, kept.size + mapped.size + 1)?.let(mapped::add)
                        }
                        val next = nextCursor(data)
                        val all = kept + mapped
                        // D10-607 D4：这张卡还没有任何商品、这页空但带游标 → 不等触底接着取，最多 EMPTY_PAGE_REFETCH_MAX 次（之后按空卡隐藏）；
                        // 已有商品时照常等触底。商品池卡同样适用，取到一页商品后不翻页（D6）。
                        // 有商品但整页都被滤掉的也接着取（含翻页）：画面没变，触底项不会再触发一次
                        val nothing = all.isEmpty() || (items.isNotEmpty() && mapped.isEmpty())
                        if (nothing && next != null && emptyRefetches < EMPTY_PAGE_REFETCH_MAX) {
                            loadProducts(sectionId, next, emptyRefetches + 1)
                            return@launch
                        }
                        // 取到上限仍是空的：游标不留，回到首页不再往下取（[refillFeeds]）；换页、换身份后从头来
                        ProductState(all, next.takeIf { all.isNotEmpty() }, loaded = true)
                    }

                    gated -> {
                        // 被本地限流拦下（没有发出，R2-03）：不算失败、不显示错误；首屏到期由控制器重做，翻页保留游标，到期由仍在组合中的触底项再试
                        if (chain) resumeProducts[sectionId] = PendingLoad(cursor, emptyRefetches)
                        ProductState(
                            kept,
                            previous?.cursor,
                            loaded = previous?.loaded == true,
                            offline = previous?.offline == true,
                        )
                    }

                    else -> {
                        // 实际失败：保留错误码与 trace_id（R2-04）。商品池首屏被服务端 42901 拦下也在到期后重做（卡片没有别的入口）
                        // 带游标的加载链中途被服务端 42901 拦下（r1 S1）：两种数据源都按原游标与已用次数到期续上；信息流这时不当失败显示（卡仍隐藏、没有触底入口）
                        val failure = HomeErrors.failure(result)
                        val refetch = chain && failure.rateLimited && cursor != null
                        val resume = refetch || (chain && failure.rateLimited && !isFeed(sectionId))
                        if (resume) resumeProducts[sectionId] = PendingLoad(cursor, emptyRefetches)
                        val shown = failure.takeUnless { refetch && isFeed(sectionId) }
                        ProductState(kept, cursor, error = shown, loaded = true, offline = failure.offline && kept.isEmpty())
                    }
                }
            publish()
            // 拦下之后、结算之前禁用期已经到期（订阅已经发过到期通知）：现在就恢复
            if (gated && !deps.gate.active) resumeGated()
        }
    }

    private fun isFeed(sectionId: String): Boolean = page?.cards?.firstOrNull { it.id == sectionId } is HomeCard.FeedInfinite

    /**
     * 禁用期到期（R2-03，共性第 34 条）：被拦下的首屏加载（商品池、信息流、公告）在本渲染世代内重做；[wake] +1 让仍在组合中的信息流触底项用原渲染票据再试
     * （[loadMore] 照旧核对票据、禁用期、在途与失败）。【重试】随 [rateLimited] 恢复可点。
     */
    private fun resumeGated() {
        if (!alive || deps.gate.active) return
        wake += 1
        resumeProducts.toList().forEach { (id, pending) ->
            resumeProducts.remove(id)
            if (products[id]?.loading != true) loadProducts(id, pending.cursor, pending.emptyRefetches)
        }
        resumeNotices.toList().forEach { id ->
            resumeNotices -= id
            loadNotices(id)
        }
        publish()
    }

    @Suppress("ReturnCount") // 形状与残缺卡
    private fun product(
        sectionId: String,
        element: kotlinx.serialization.json.JsonElement,
        slot: Int,
    ): HomeProductUi? {
        val json = element as? JsonObject ?: return null
        val platform = (json["platform"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val status = deps.purchaseStatus(platform)
        val mapped = ProductCardMapper.map(json, deps.cardTexts, deps.clock(), purchaseStatus = status)
        if (incomplete(json, mapped.data, status)) return null
        val key = (json["product_key"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val itemRef = (json["item_ref"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val card = page?.cards?.firstOrNull { it.id == sectionId } ?: return null
        val itemLabel = (json["ad_label"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val tap =
            key?.let {
                val params =
                    linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
                        "platform" to JsonPrimitive(platform),
                        "product_key" to JsonPrimitive(it),
                    )
                itemRef?.let { ref -> params["item_ref"] = JsonPrimitive(ref) }
                HomeTap(HomeRenderTicket(id, renderGen), sectionId, slot, RouteTarget(PRODUCT_DETAIL, JsonObject(params)))
            }
        val stable = key ?: (json["link_id"] as? JsonPrimitive)?.content ?: "$sectionId-$slot"
        return HomeProductUi(stable, mapped.data, HomeAdLabel.of(card.adLabel, itemLabel), tap).takeUnless(::gone)
    }

    /**
     * 残缺卡（BR-PRICE-08 细则「残缺卡不出」）：没有价格、没有返利金额（含暂无返利），或标题和主图都没有的不画，也不补降级卡。
     * 返利是登录后才看得到的（游客卡）、平台还没开放返利而不显示金额的，不是没取到，照常画。
     */
    private fun incomplete(
        json: JsonObject,
        data: ProductCardData,
        status: String?,
    ): Boolean {
        val rebate =
            if (status == ProductCardMapper.PURCHASE_NOT_LAUNCHED) {
                ProductCardMapper.map(json, deps.cardTexts, deps.clock()).data.rebate
            } else {
                data.rebate
            }
        val noRebate = rebate.kind == RebateKind.NONE || rebate.kind == RebateKind.UNKNOWN
        return data.price == null || noRebate || (data.title.isBlank() && data.imageUrl == null)
    }

    /**
     * 断网块的【重试】：第一次打开就没有网络（显示的是包内默认首页）时重取整页，否则把因为断网没取到的商品块一起重取。
     */
    @Suppress("ReturnCount") // 条件依次提前返回
    fun retryOffline(ticket: HomeRenderTicket) {
        if (!current(ticket) || mutable.value.refreshing) return
        if (deps.gate.active) {
            showToast(HomeErrors.message(HomeErrors.RATE_LIMITED, null))
            return
        }
        if (pageOffline(mutable.value.showing)) {
            retryingOffline = true
            pullPage()
            return
        }
        products.filterValues { it.offline && !it.loading }.keys.forEach { loadProducts(it, cursor = null) }
        publish()
    }

    /** 搜索页顶部的运营位只展示一组。 */
    private fun swap(
        sectionId: String,
        picks: Picks,
        ticket: HomeRenderTicket,
    ): HomeSwap? {
        val local = picks.next() != null
        if (searchTop || (!local && picks.cursor == null)) return null
        return HomeSwap(ticket, sectionId, picks.shown, enabled = !picks.loading && (local || !rateLimited))
    }

    /**
     * 【换一组】：先用已经取到的，不够一组再用服务端给的游标接着取。正看的那一组在新的一组凑满之前不动；
     * 后面凑不满一组时，看过几组就回到第一组，只有一组就说没有更多、收起按钮。
     */
    @Suppress("ReturnCount") // 条件依次提前返回
    fun swapGroup(swap: HomeSwap) {
        if (!current(swap.render)) return
        val picks = picksOf(swap.sectionId) ?: return
        if (picks.loading || picks.shown != swap.group) return
        interacted(swap.render)
        if (showNextGroup(swap.sectionId, picks) || picks.cursor == null) return
        if (deps.gate.active) {
            say(HomeErrors.message(HomeErrors.RATE_LIMITED, null))
            return
        }
        fetchGroup(swap.sectionId, picks)
    }

    private fun showNextGroup(
        sectionId: String,
        from: Picks,
    ): Boolean {
        val next = from.next() ?: return false
        picks[sectionId] = next
        rowPositions.remove(sectionId)
        publish()
        return true
    }

    private fun fetchGroup(
        sectionId: String,
        from: Picks,
    ) {
        val port = deps.port ?: return
        val gen = renderGen
        picks[sectionId] = from.loading(true)
        publish()
        scope.launch {
            var now = from
            var failure: HomeFailure? = null
            var requests = 0
            while (failure == null && now.cursor != null && now.spare.size < now.size) {
                if (requests++ > EMPTY_PAGE_REFETCH_MAX) {
                    now = now.fetched(emptyList(), next = null)
                    break
                }
                val probe = deps.gate.probe()
                val result = port.listSectionItems(PAGE_KEY, sectionId, now.cursor, homeCall(probe))
                if (!owned() || gen != renderGen) return@launch
                val disable = ResultSignals.disableMillis(result)
                if (disable > 0) deps.gate.start(disable)
                val data = (result as? ApiResult.Success)?.data as? JsonObject
                val items = data?.get(ITEMS) as? JsonArray
                if (items == null) {
                    failure = HomeErrors.failure(result, probe.gated(result))
                } else {
                    now = now.fetched(freshItems(sectionId, items, now.known), nextCursor(data))
                }
            }
            val settled = now.loading(false)
            picks[sectionId] = settled
            when {
                failure != null -> say(if (failure.rateLimited) failure.message else HomeDraftTexts.text(HomeDraftTexts.TIMEOUT))
                !showNextGroup(sectionId, settled) -> say(HomeDraftTexts.text(HomeDraftTexts.NO_MORE))
            }
            publish()
        }
    }

    /** 这一页里没出现过的商品。 */
    private fun freshItems(
        sectionId: String,
        items: JsonArray,
        known: List<HomeProductUi>,
    ): List<HomeProductUi> {
        val seen = known.mapTo(mutableSetOf()) { it.key }
        return items.mapIndexedNotNull { index, element -> product(sectionId, element, known.size + index + 1) }.filter { seen.add(it.key) }
    }

    private fun nextCursor(data: JsonObject): String? = (data[NEXT_CURSOR] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** 信息流触底：加载下一页（一页失败只停在【重试】）。 */
    @Suppress("ReturnCount") // 条件依次提前返回
    fun loadMore(ticket: HomeFeedTicket) {
        // 禁用期内触底：不发；到期时 [resumeGated] 让仍在组合中的触底项按原票据再调一次（R2-03）
        if (!current(ticket.render) || deps.gate.active) return
        val data = products[ticket.sectionId] ?: return
        if (data.loading || data.failed || data.cursor == null) return
        loadProducts(ticket.sectionId, data.cursor)
        publish()
    }

    /** 信息流【重试】：受同一截止时间约束（被限流时提示一次 42901）。 */
    @Suppress("ReturnCount") // 条件依次提前返回
    fun retryFeed(ticket: HomeFeedTicket) {
        if (!current(ticket.render)) return
        val data = products[ticket.sectionId] ?: return
        if (data.loading || !data.failed) return
        if (deps.gate.active) {
            showToast(HomeErrors.message(HomeErrors.RATE_LIMITED, null))
            return
        }
        loadProducts(ticket.sectionId, data.cursor.takeIf { data.items.isNotEmpty() })
        publish()
    }

    // ---------------------------------------------------------------- 公告（G10、G11）

    private fun loadNotices(sectionId: String) {
        val gen = renderGen
        val probe = deps.gate.probe()
        val owner = CallOwnership(identity.epochs, sendAllowed = { probe.allowed() && alive }, stillOwned = { alive })
        owners += owner
        scope.launch {
            val result =
                deps.api.send(
                    ApiCall(LIST_ARTICLES, query = NOTICE_QUERY, ownership = owner, expectedAccount = identity.account),
                )
            owners -= owner
            if (!owned() || gen != renderGen) return@launch
            // 42901 先写进共享闸门，再按失败隐藏（共性第 4 条）
            val disable = ResultSignals.disableMillis(result)
            if (disable > 0) deps.gate.start(disable)
            val items = ((result as? ApiResult.Success)?.data as? JsonObject)?.get(ITEMS) as? JsonArray
            val gated = probe.gated(result)
            if (items == null) {
                // 失败：卡隐藏、不提示（G10），保留实际错误码与 trace_id（R2-04）；被 42901（本地或服务端）拦下的到期重做（R2-03）
                val failure = HomeErrors.failure(result, gated)
                if (gated) noticeErrors -= sectionId else noticeErrors[sectionId] = failure
                if (failure.rateLimited) resumeNotices += sectionId
            } else {
                noticeErrors -= sectionId
            }
            apiNotices[sectionId] =
                items.orEmpty().mapNotNull { element ->
                    val summary = element as? JsonObject ?: return@mapNotNull null
                    if ((summary["category"] as? JsonPrimitive)?.content != NOTICE) return@mapNotNull null
                    HomeJson.noticeItem(summary["notice"])
                }
            publish()
            scheduleNoticeExpiry()
            if (gated && !deps.gate.active) resumeGated()
        }
    }

    /** 关闭一条公告：按渲染时的三元组记录（设备级，不受账号影响；撤回同意、切换环境之后的旧回调不落盘）。 */
    fun closeNotice(close: HomeNoticeClose) {
        if (close.render.controllerId != id) return
        val key = NoticeFilter.closeKey(close.sectionId, close.itemId, close.contentVersion)
        if (close.persist) {
            val ticket = prefsTicket
            val store = deps.prefs
            if (ticket != null && store != null &&
                deps.api.epochs() == close.epochs
            ) {
                store.addClosed(ticket, store.reserve(), key, deps.clock())
            }
        } else {
            memoryClosed += key
        }
        if (alive && close.render.renderGen == renderGen) {
            memoryClosed += key
            publish()
        }
    }

    /** 页面停留时在最近的 end_at 到期时重算（不轮询网络）。 */
    private fun scheduleNoticeExpiry() {
        noticeTimer?.invoke()
        noticeTimer = null
        val current = page ?: return
        val now = deps.clock()
        val next =
            current.cards
                .filterIsInstance<HomeCard.NoticeBar>()
                .mapNotNull { card ->
                    val items = if (card.apiSource) apiNotices[card.id].orEmpty() else card.items
                    NoticeFilter.view(card.id, items, closedKeys(), now).nextExpiryMs
                }.minOrNull() ?: return
        val gen = renderGen
        noticeTimer =
            deps.timers.after((next - now).coerceAtLeast(0L)) {
                if (owned() && gen == renderGen) {
                    publish()
                    scheduleNoticeExpiry()
                }
            }
    }

    /**
     * 金刚区徽标的 expire_at（契约 `$defs/badge`，D10-2998）：照公告条做法，页面停留时在最近一个仍显示的徽标（文字或红点）到期时重算一次（本机时钟，
     * 不轮询网络）；到点只隐藏徽标、保留条目。none 不显示，不排重算。
     */
    private fun scheduleBadgeExpiry() {
        badgeTimer?.invoke()
        badgeTimer = null
        val current = page ?: return
        val now = deps.clock()
        val next =
            current.cards
                .filterIsInstance<HomeCard.IconGrid>()
                .flatMap { card -> card.items.mapNotNull { it.badge.takeUnless { badge -> badge is HomeBadge.None }?.expireMs } }
                .filter { it > now }
                .minOrNull() ?: return
        val gen = renderGen
        badgeTimer =
            deps.timers.after(next - now) {
                if (owned() && gen == renderGen) {
                    publish()
                    scheduleBadgeExpiry()
                }
            }
    }

    /**
     * 区块、条目、弹窗的起止时间（BR-TEXT-29）：停留在首页跨过最近的一个时刻时重算一次，不轮询网络。[since] 是这一轮开始算的时刻：
     * 算到一半跨过的时刻也排上，立刻再算一次。首页看不见时不算，回来会重算。
     */
    private fun scheduleWindows(since: Long) {
        windowTimer?.invoke()
        windowTimer = null
        if (preview) return
        val next = page?.nextChangeMs(since) ?: return
        val gen = renderGen
        windowTimer =
            deps.timers.after((next - deps.clock()).coerceAtLeast(0L)) {
                if (owned() && gen == renderGen && deps.signals.visible.value) recompute()
            }
    }

    /** 按此刻重算所有随时间变的内容：到点的收起、开始的出现（并取数），显示中的弹窗过期就关。 */
    private fun recompute() {
        if (!owned() || page == null) return
        val since = deps.clock()
        loadSections()
        publish()
        refillFeeds()
        publish()
        expirePopup()
        scheduleNoticeExpiry()
        scheduleBadgeExpiry()
        scheduleWindows(since)
    }

    private fun expirePopup() {
        val c = candidate ?: return
        if (!live(c.card)) {
            closePopupUi()
            candidate = null
        } else {
            mutable.value.popup?.let { mutable.value = mutable.value.copy(popup = it.copy(tap = popupTap(c.card))) }
        }
    }

    /** 点弹窗图片去哪；预览按第一个条目。 */
    private fun popupTap(card: HomeCard.Popup): HomeTap? {
        val action = if (preview) card.items.firstOrNull()?.action else card.actionAt(deps.clock())
        return action?.let { entryTap(HomeRenderTicket(id, renderGen), card.id, 1, it) }
    }

    // ---------------------------------------------------------------- 弹窗（G14）

    @Suppress("ReturnCount") // 条件依次提前返回
    private fun preparePopup() {
        val c = candidate ?: return
        if (identity.basic) {
            candidate = null
            return
        }
        if (c.image != null || c.loading) {
            recheckPopup()
            return
        }
        val loader = deps.images
        if (loader == null) {
            candidate = null
            return
        }
        c.loading = true
        scope.launch {
            val bitmap = runCatching { loader.load(c.card.image) }.getOrNull()
            c.loading = false
            // 图片回来后复核：仍是这一个候选、渲染世代未变、本实例仍有效
            if (!owned() || candidate !== c || c.renderGen != renderGen) return@launch
            if (bitmap == null) {
                // 图片加载失败：不弹、不计数（G14 ⑨）
                candidate = null
                return@launch
            }
            c.image = bitmap
            recheckPopup()
        }
    }

    private fun blockersNow(): Set<String> {
        val blockers = deps.signals.blockers().toMutableSet()
        if (!deps.signals.visible.value) blockers += HOME_NOT_VISIBLE
        if (overlays.isNotEmpty()) blockers += HOME_OVERLAY
        return blockers
    }

    /** 本页自己打开的弹层（商品口径说明等，R1-05）：出现时登记，消失时注销；都立即复核弹窗（显示中的收起，等待中的继续等）。 */
    fun overlayShown(token: Any) {
        if (overlays.add(token)) onSignals()
    }

    fun overlayGone(token: Any) {
        if (overlays.remove(token)) onSignals()
    }

    @Suppress("ReturnCount") // 复核条件依次提前返回
    private fun recheckPopup() {
        popupTimer?.invoke()
        popupTimer = null
        val c = candidate ?: return
        val image = c.image ?: return
        if (mutable.value.popup != null || !owned() || c.renderGen != renderGen) return
        if (!live(c.card)) {
            // 等图片或等阻挡结束的这段时间里过期了
            candidate = null
            return
        }
        val blockers = blockersNow()
        val now = deps.clock()
        val decision =
            if (preview) {
                // 草稿 popup 立即弹一次（忽略每日次数与时间段），仍要求可见、没有阻挡项
                blockers.isEmpty()
            } else {
                PopupPolicy
                    .decide(
                        c.card,
                        identity.level,
                        now,
                        deps.prefs?.shownToday(c.card.id, now) ?: 0,
                        shownThisColdStart,
                        blockers,
                        imageLoaded = true,
                    ).show
            }
        if (decision) {
            popupCounted = false
            // 每次申请显示都是一个新的弹窗实例：旧实例迟到的关闭、显示、点击回调都对不上（R1-06，共性第 17、28 条）
            popupSerial += 1
            c.shownSerial = popupSerial
            mutable.value =
                mutable.value.copy(
                    popup =
                        HomePopupUi(
                            HomePopupTicket(HomeRenderTicket(id, renderGen), popupSerial, c.card.id),
                            image,
                            popupTap(c.card),
                            c.card.adLabel,
                            c.card.alt,
                        ),
                )
            return
        }
        if (blockers.isNotEmpty()) {
            // 阻挡项还在：等它们结束（变化通知 + 每秒复核一次），不排队到后台补弹
            popupTimer = deps.timers.after(POPUP_RECHECK_MS) { if (owned()) recheckPopup() }
        } else {
            // 次数、时间段、本次冷启动已弹：这一次冷启动不再弹
            candidate = null
        }
    }

    /** 可见性或阻挡项变化：显示中的弹窗遇到「不可见 / 其他弹层」收起；等待中的复核。 */
    private fun onSignals() {
        if (!alive) return
        val shown = mutable.value.popup
        if (shown != null && blockersNow().isNotEmpty()) {
            closePopupUi()
            if (!popupCounted) {
                // 还没真正显示（未计数）：退回「图片已就绪、等阻挡项结束」（H28 同口径）
                popupTimer = deps.timers.after(POPUP_RECHECK_MS) { if (owned()) recheckPopup() }
            } else {
                candidate = null
            }
            return
        }
        recheckPopup()
    }

    /** 弹窗界面真正出现（对话框内容已组合）：这时才 +1（G14 ⑤）并记下本次冷启动已弹。 */
    @Suppress("ReturnCount") // 票据、复核依次提前返回
    fun popupShown(ticket: HomePopupTicket) {
        val shown = mutable.value.popup ?: return
        if (shown.ticket != ticket || popupCounted || !owned()) return
        if (blockersNow().isNotEmpty()) {
            // 真正显示之前再复核一次（R1-05）：其间出现了阻挡（首页自己的说明弹层等），收起、不计数，等阻挡结束再申请新实例
            onSignals()
            return
        }
        popupCounted = true
        shownThisColdStart = true
        val write = prefsTicket
        val store = deps.prefs
        if (!preview && write != null && store != null) store.markShown(write, store.reserve(), ticket.sectionId, deps.clock())
    }

    /** 关闭按钮、返回键、点遮罩：只关这一个弹窗实例（共性第 17 条）。 */
    fun closePopup(ticket: HomePopupTicket) {
        if (mutable.value.popup?.ticket != ticket) return
        closePopupUi()
        candidate = null
    }

    /** 点图片：执行 items[0].action（Router，in_app），执行即关闭。 */
    fun tapPopup(ticket: HomePopupTicket) {
        val shown = mutable.value.popup ?: return
        if (shown.ticket != ticket || !owned()) return
        val action = shown.tap?.target?.takeIf { candidate?.shownSerial == ticket.serial }
        closePopup(ticket)
        action?.let { deps.host.open(it, HomeSpm.of(ticket.sectionId, 1)) }
    }

    private fun closePopupUi() {
        popupTimer?.invoke()
        popupTimer = null
        candidate?.shownSerial = 0L
        if (mutable.value.popup != null) mutable.value = mutable.value.copy(popup = null)
    }

    // ---------------------------------------------------------------- 交互

    /** 卡片点击：经 Router（in_app）；捕获的是渲染时的票据，执行时只比较。 */
    fun open(tap: HomeTap) {
        if (!current(tap.render)) return
        interacted(tap.render)
        val spm = if (searchTop) "search.${tap.sectionId}.${tap.slot}" else HomeSpm.of(tap.sectionId, tap.slot)
        deps.host.open(tap.target, spm)
    }

    /** 用户在首页滚动或点击过（G16 ③：之后到达的网络版不再替换当前屏）。 */
    fun interacted(ticket: HomeRenderTicket) {
        if (!current(ticket) || interacted) return
        interacted = true
        policy.on(HomeSourceEvent.UserInteracted)
    }

    /** 下拉刷新：被本地限流拦下时结束刷新动画并提示一次 42901；Release 没有网络来源时只结束动画。 */
    @Suppress("ReturnCount") // 条件依次提前返回
    fun refresh(ticket: HomeRenderTicket) {
        if (!current(ticket) || preview || searchTop) return
        if (deps.port == null) return
        if (deps.gate.active) {
            showToast(HomeErrors.message(HomeErrors.RATE_LIMITED, null))
            return
        }
        pullPage()
    }

    private fun pullPage() {
        coldPhase = false
        policy.on(HomeSourceEvent.PullRefresh)
        mutable.value = mutable.value.copy(refreshing = true)
        publish()
        fetchPage(pull = true)
    }

    /** 刷新失败（X-26）：限流说限流那一句，其余只说网络不稳定；已显示的内容不动。 */
    private fun toastRefreshFailed() {
        val failure = pageFailure
        if (retryingOffline && failure?.offline == true) return
        showToast(if (failure?.rateLimited == true) failure.message else HomeDraftTexts.text(HomeDraftTexts.TIMEOUT))
    }

    private fun showToast(message: String) {
        say(message)
        mutable.value = mutable.value.copy(refreshing = false)
    }

    /** 只弹提示，不动正在进行的下拉刷新（它由自己的结果结束）。 */
    private fun say(message: String) {
        toastSerial += 1
        mutable.value = mutable.value.copy(toast = HomeToast(toastSerial, message))
    }

    fun consumeToast(toastId: Long) {
        if (mutable.value.toast?.id == toastId) mutable.value = mutable.value.copy(toast = null)
    }

    private fun current(ticket: HomeRenderTicket): Boolean = ticket.controllerId == id && ticket.renderGen == renderGen && owned()

    private fun homeCall(probe: SendProbe): HomeCall =
        HomeCall(
            anonymous = identity.basic,
            expectedAccount = identity.account,
            allowed = { probe.allowed() && alive },
            stillOwned = { alive },
            loginEpoch = identity.partition,
            epochs = identity.epochs,
        )

    // ---------------------------------------------------------------- 作废

    /**
     * 作废本实例（会话失效、登出、换账号、撤回同意、切换环境、预览出栈的同步出口）：在途的首页与数据源请求、已排程的弹窗与计时、数据源分页一并作废；
     * 正在显示的弹窗立即关闭且不计数（还没 +1 的不再 +1）。
     */
    fun invalidate() {
        if (!alive) return
        alive = false
        endTimer?.invoke()
        if (searchTop) mutable.value = HomeUiState(HomeRenderTicket(id, renderGen))
        policy.on(HomeSourceEvent.IdentityChanged)
        coldTimer?.invoke()
        noticeTimer?.invoke()
        badgeTimer?.invoke()
        windowTimer?.invoke()
        popupTimer?.invoke()
        candidate = null
        owners.toList().forEach { deps.api.cancelOwned(it) }
        owners.clear()
        scope.cancel()
        mutable.value = mutable.value.copy(popup = null, refreshing = false, toast = null)
    }

    /** 当前显示的页面版本与来源级别（G31：诊断信息「首页版本」）；没有显示中的页面为 null。 */
    fun currentVersion(): Pair<Int, String>? {
        val shown = mutable.value
        val version = shown.pageVersion ?: return null
        return if (shown.showing in setOf(HomeShowing.NETWORK, HomeShowing.LKG, HomeShowing.DEFAULT)) version to shown.showing else null
    }

    companion object {
        private val NEXT = AtomicLong(0L)

        const val PAGE_KEY = "home"

        /** D10-607 D4：空页带游标时自己接着取的上限（首取 1 次 + 至多 3 次）。 */
        const val EMPTY_PAGE_REFETCH_MAX = 3
        const val COLD_WAIT_MS = 1_500L
        const val POPUP_RECHECK_MS = 1_000L
        const val HOME_NOT_VISIBLE = "home_not_visible"
        const val HOME_OVERLAY = "home_overlay"
        const val LIST_ARTICLES = "listArticles"
        const val NOTICE_QUERY = "category=notice"
        const val PRODUCT_DETAIL = "ProductDetail"
        private const val NOTICE = "notice"
        private const val ITEMS = "items"
        private const val NEXT_CURSOR = "next_cursor"
        private const val MILLIS = 1_000L
        private const val FORCE_UPDATE_CODE = 10405
        private const val SERVER_DIVISOR = 10_000
        private const val SERVER_CLASS = 5
        private const val TIMEOUT = "timeout"

        /** 金刚区格上显示的徽标文字：只有 kind = text 且本机时刻未到 expire_at 才显示。 */
        private fun badgeText(
            badge: HomeBadge?,
            nowMs: Long,
        ): String? = (badge as? HomeBadge.Text)?.takeIf { it.liveAt(nowMs) }?.text
    }
}

/** 坑位按画出来的位置从 1 连着编。 */
private fun List<HomeProductUi>.slotted() = mapIndexed { index, item -> item.copy(tap = item.tap?.copy(slot = index + 1)) }
