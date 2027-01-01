package com.couli.feature.wallet

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.IdentityVerdict
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.SessionIdentity
import com.couli.core.wallet.AccountRisk
import com.couli.core.wallet.EarningsEntry
import com.couli.core.wallet.HelpLink
import com.couli.core.wallet.SendProbe
import com.couli.core.wallet.WalletError
import com.couli.core.wallet.WalletErrors
import com.couli.core.wallet.WalletJson
import com.couli.core.wallet.WalletRoutes
import com.couli.core.wallet.WalletSummary
import com.couli.core.wallet.WithdrawTap
import com.couli.generated.Routes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 钱包页的一次状态快照。[staleAt] 非 null = 显示的是上次的数据（WalletStale）。 */
data class WalletSnapshot(
    val phase: String = LOADING,
    val summary: WalletSummary? = null,
    val staleAt: Long? = null,
    /** [staleAt] 的原因是断网或超时（「网络不可用，以下为…」）；false 为其他读取失败（中性的「更新于 HH:mm」，共性第 38 条）。 */
    val staleNetwork: Boolean = true,
    val error: Notice? = null,
    val refreshing: Boolean = false,
    val version: Long = 0,
    /** 一次性提示（点【提现】得到「提现已暂停」时）。 */
    val toast: Notice? = null,
    /** 账号的风控状态；没有暂停、还没读到或读不到时为 null。 */
    val risk: AccountRisk? = null,
) {
    companion object {
        const val LOADING = "loading"
        const val CONTENT = "content"
        const val ERROR = "error"
    }
}

/**
 * 钱包页执行器（Wallet 路由；BR-FUND-18、BR-TEXT-01，brief §2.2，G10、G11、G20、G22、G23）。
 * - 摘要只取服务端字段（[com.couli.core.wallet.WalletSummaryView]）；进入、下拉、回到本页（返回、回前台）各取一次，不轮询；
 * - 断网缓存（G22）：只有传输层失败才用缓存，显示 WalletStale（role=status）；5xxxx 不用缓存，显示错误态带 trace6；成功时更新缓存（按账号隔离）；
 * - 【提现】（BR-WDR-05 细则）：每次点都先问 getWithdrawRules，账号提现冻结留在本页提示，其余进提现页（[WithdrawTap]）；
 * - 有风控暂停时另取账号的风控状态，写原因与到期时间（BR-TEXT-23 细则）；取不到就只写「提现已暂停」；
 * - 42901：读请求共享禁用期（下拉、【重试】置灰，执行层也拦）；10405 强制进入强更。
 * 请求绑定页面与会话世代；会话换代时同步清掉已显示的摘要并按新会话重取。只在主线程使用。
 */
@Suppress("TooManyFunctions", "ReturnCount", "ComplexCondition") // 页面每个入口一个函数；逐项提前返回
class WalletController(
    private val deps: WalletDeps,
    private val scope: CoroutineScope,
) {
    private var left = false
    private var seq = 0L
    private var ids = 0L
    private val owners = mutableListOf<CallOwnership>()

    /**
     * 本页的固定身份（APP-09 共性第 65 条）：构造时一次性取得，只在会话换代通知里随清空一起重建；摘要请求、缓存的读写都只用它，当前会话只用于和它
     * 比较——令牌已在 IO 线程换成别的账号、清空通知还没执行时，不以新账号的身份读取，也不把摘要写进 / 读出别的账号的缓存。
     */
    private var pageIdentity = deps.env.identitySnapshot()
    private var pageOwner = FormOwner.of(pageIdentity)

    /** 与 [pageOwner] 同一份快照里的持久化登录世代（缓存分区，F-X-17，FU-AND-0717）：读写缓存只按它，不在写入时读当前世代。 */
    private val pagePartition: String? get() = pageIdentity.partition

    /**
     * 最近一次加载因身份中止（未知期建的页、本进程登录世代已变而新身份还没确认；FU-AND-0717 第 3 轮）：停在可重试的错误态，身份确认（App 下发 /
     * 【重试】的一份快照）后补取。
     */
    var identityAborted: Boolean = false
        private set

    /** 有一次整页读取还没有结果（被预估区【重试】取代的也算，直到有读取结果）。 */
    private var pageReadPending = false

    /** 当前显示的摘要属于哪个会话世代（按钮执行前核对）。 */
    private var shownEpoch = Long.MIN_VALUE

    /** 本会话最近一次成功取得摘要的时刻（内存，APP-09 共性第 32 条：断网保留旧摘要时的「更新时间」不依赖磁盘缓存是否写成功）。 */
    private var lastSuccessAt: Long? = null

    private val mutable = MutableStateFlow(WalletSnapshot())
    val state: StateFlow<WalletSnapshot> = mutable.asStateFlow()
    private val s: WalletSnapshot get() = mutable.value

    val blocked: StateFlow<Boolean> get() = deps.gates.read.blocked

    private val asking = MutableStateFlow(false)

    /** 点了【提现】、正在问 getWithdrawRules：按钮显示加载，期间不再受理。 */
    val withdrawing: StateFlow<Boolean> = asking.asStateFlow()

    /** 这次点【提现】的序号与请求归属；作废后迟到的答复不提示、不跳转。 */
    private var tapSeq = 0L
    private var tapOwner: CallOwnership? = null

    /** 交给导航去打开提现页的时刻；回到本页、换账号时清掉。 */
    private var openedAt: Long? = null

    /** 账号风控状态读取的序号：只收最新一次。 */
    private var riskSeq = 0L

    val alive: Boolean get() = !left

    init {
        // 提现成功的钱包失效通知（APP-09 共性第 53 条，Android R3-02，BR-WDR-04、G19）：只收本会话（账号与世代都一致）的通知
        scope.launch {
            deps.walletDirty.dirty.collect { (account, epoch) ->
                // 与本页固定身份比较（共性第 65 条），并核对它仍是当前会话
                val owner = pageOwner
                // F-X-22（窄修三核对）：本会话的提现成功通知在身份暂时读不出时也收（同一登录世代、快照没有确认换代），不因一次读取失败漏刷新余额
                val same = deps.env.sessionEpoch() == owner.epoch && owner.verdict(deps.env.identitySnapshot()) != IdentityVerdict.CHANGED
                if (!left && epoch == owner.epoch && account == owner.account && owner.account != null && same) invalidate()
            }
        }
    }

    /**
     * 摘要已失效（提现成功）：作废并取消成功之前发出的摘要请求（它们可能取得扣款前的余额），再重取；被限流时按旧数据状态结算（更新时间、42901、
     * 重试、【提现】置灰，共性第 46 条）。
     */
    private fun invalidate() {
        seq += 1
        cancelAll()
        load()
    }

    fun load(refresh: Boolean = false) = read(refresh, estimateOnly = false)

    /** [estimateOnly]：预估区【重试】触发的读取（[retryEstimate]），失败只影响预估区；成功与整页读取一样整份更新。 */
    private fun read(
        refresh: Boolean,
        estimateOnly: Boolean,
    ) {
        if (left) return
        if (!deps.env.loggedIn()) {
            update { WalletSnapshot(version = it.version + 1) }
            return
        }
        if (identityMissing()) {
            identityFailed()
            return
        }
        identityAborted = false
        if (deps.gates.read.active) {
            gated()
            return
        }
        val request = ++seq
        if (!estimateOnly) pageReadPending = true
        val page = pageOwner
        val epoch = page.epoch
        update { if (it.summary == null) it.copy(phase = WalletSnapshot.LOADING, error = null) else it.copy(refreshing = refresh) }
        // 本请求的发送前限流闸门（共性第 62 条）：被它拦下时记下原因，回调按原因结算
        val probe = deps.gates.read.probe()
        val owner =
            CallOwnership(deps.api.epochs(), sendAllowed = probe::allowed) {
                !left && seq == request && deps.env.sessionEpoch() == epoch
            }.also { owners += it }
        scope.launch {
            // 网络层按 expectedAccount 在读取凭据前核对账号仍是本页身份（共性第 65 条）
            val result = deps.api.send(ApiCall(OPERATION, ownership = owner, expectedAccount = page.account))
            owners -= owner
            if (left || seq != request || pageOwner != page) return@launch
            // 仍是当前请求而本进程登录世代已变（换代还没确认，FU-AND-0717 第 3 轮）：不停在加载中，进可重试的错误态（旧摘要不显示）
            if (deps.env.sessionEpoch() != epoch) {
                identityFailed()
                return@launch
            }
            pageReadPending = false
            onResult(result, epoch, probe, estimateOnly)
        }
    }

    /** 有风控暂停时取这个账号的风控状态（规格 app-wallet §4）；回来之前保留上一次的，读不到就清掉（只写「提现已暂停」）。 */
    private fun readRisk() {
        val request = ++riskSeq
        val page = pageOwner
        scope.launch {
            val risk = deps.env.accountRisk(page)
            if (left || riskSeq != request || pageOwner != page || deps.env.sessionEpoch() != page.epoch) return@launch
            update { it.copy(risk = risk) }
        }
    }

    @Suppress("ReturnCount") // 成功、作废、缓存三个出口
    private fun onResult(
        result: ApiResult,
        epoch: Long,
        probe: SendProbe,
        estimateOnly: Boolean,
    ) {
        val summary = (result as? ApiResult.Success)?.let { WalletJson.summary(it.data) }
        if (summary != null) {
            // 按本页固定身份写缓存（共性第 65 条），不按响应到达时读到的账号
            deps.cache?.write(pageOwner.account, summary, deps.clock(), pagePartition)
            lastSuccessAt = deps.clock()
            shownEpoch = epoch
            val paused = summary.riskPausedReason != null
            update {
                WalletSnapshot(
                    WalletSnapshot.CONTENT,
                    summary,
                    version = it.version + 1,
                    toast = it.toast,
                    risk = it.risk.takeIf { paused },
                )
            }
            if (paused) readRisk() else riskSeq += 1
            return
        }
        val error = WalletErrors.of(result)
        if (error.kind == WalletError.CANCELLED) {
            // 本请求被发送前限流拒绝（共性第 62 条）：按拒绝原因结算，不看回调时刻的禁用期（可能已到期）
            if (probe.gated(error)) rateLimited(epoch, estimateOnly)
            update { it.copy(refreshing = false) }
            return
        }
        failed(error, epoch, estimateOnly, loadFailedNotice(result, ++ids, error), stale = marksStaleData(result))
    }

    /** [estimateOnly]：只由预估区【重试】触发的读取。[stale]：旧数据标成「网络不可用，以下为…」（[marksStaleData]），否则显示 [message]。 */
    private fun failed(
        error: WalletError,
        epoch: Long,
        estimateOnly: Boolean,
        message: Notice,
        stale: Boolean,
    ) {
        if (error.kind == WalletError.RETRY_AFTER) deps.gates.read.start(error.disableMillis)
        if (error.kind == WalletError.FORCE_UPDATE) deps.env.forceUpdate()
        val shown = s.summary?.takeIf { shownEpoch == epoch }
        if (estimateOnly && shown != null) {
            // 规格 app-wallet §2 预估区：只有这一块说没取到，余额主卡、【提现】与原有的提示条维持原样
            update { it.copy(refreshing = false) }
            return
        }
        val transport = error.kind == WalletError.TRANSPORT
        // 只有传输层失败才用缓存（G22）；5xxxx 不用缓存、不伪装成余额为 0
        val cached = if (transport && shown == null) deps.cache?.read(pageOwner.account, pagePartition) else null
        when {
            shown != null -> {
                // 已有旧数据时读取失败：保留数据并标更新时间（共性第 38 条，含 5xxxx、42901、坏数据），时间取内存里最近一次成功（或之前已显示的缓存时间）。
                // 断网一律进 stale（共性第 32 条）；其余用中性文案，独立显示错误（带 trace6）与【重试】，旧数据不再算「当前」，【提现】置灰（共性第 30 条）
                val at = s.staleAt ?: lastSuccessAt ?: deps.clock()
                val shownError = message.takeUnless { stale }
                update { it.copy(staleAt = at, staleNetwork = stale, refreshing = false, error = shownError, version = it.version + 1) }
            }

            cached != null -> {
                shownEpoch = epoch
                update {
                    WalletSnapshot(
                        WalletSnapshot.CONTENT,
                        cached.summary,
                        cached.fetchedAt,
                        staleNetwork = stale,
                        error = message.takeUnless { stale },
                        version = it.version + 1,
                    )
                }
            }

            else -> {
                update { WalletSnapshot(WalletSnapshot.ERROR, error = message, version = it.version + 1) }
            }
        }
    }

    /**
     * 读取被共享限流短路（APP-09 共性第 46 条）：同样结算——保留的摘要转为旧数据状态（最近成功时间的「更新于 HH:mm」、42901 提示与【重试】、
     * 【提现】置灰），没有摘要的进错误态；下一次成功读取后恢复。
     */
    private fun gated() {
        rateLimited(pageOwner.epoch, estimateOnly = false)
    }

    private fun rateLimited(
        epoch: Long,
        estimateOnly: Boolean,
    ) {
        val error = WalletError(WalletError.RETRY_AFTER, "error.42901")
        failed(error, epoch, estimateOnly, Notice(error.textKey, ++ids), stale = false)
    }

    /**
     * 页面身份没建立（F-AND-28，APP-09 共性第 65 条）：已登录，但构造（或会话换代重建）时账号读不出（凭据暂时不可读、会话读不出）。这是可恢复的
     * 初始化失败：不以 expectedAccount = null 发请求、不读写缓存、不发布正常钱包数据，也不会因此永久拒收本会话的提现成功通知。
     */
    private fun identityMissing(): Boolean = pageOwner.account == null && deps.env.loggedIn()

    /** 身份没建立：显示错误态与【重试】（不发请求）。 */
    private fun identityFailed() {
        identityAborted = true
        shownEpoch = Long.MIN_VALUE
        val message = loadFailedNotice(ApiResult.LocalReject(LocalRejectReason.SESSION_UNREADABLE), ++ids)
        update { WalletSnapshot(WalletSnapshot.ERROR, error = message, version = it.version + 1) }
    }

    /** 本页固定身份与一份快照的比较（[SessionIdentity.verdictFor]，含持久化世代；FU-AND-0717 第 3 轮唯一的判定）。只比较，不赋值。 */
    fun verdict(identity: SessionIdentity): IdentityVerdict = identity.verdictFor(pageIdentity)

    /**
     * 统一的页面恢复入口（F-X-19 补充三 ②；FU-AND-0717 第 3 轮）：[identity] 是 App 这次检查的那份快照（或【重试】取的一份），不另读。[changed] 或已确认换代
     * 按它清空重取（同 [onSessionChanged]）；第一次确认（未知期建的页、分区第一次确认）按它接管页面身份，加载曾因身份中止的补取；同一身份而加载曾中止的
     * 补取；未知不动。
     */
    fun onIdentity(
        identity: SessionIdentity,
        changed: Boolean = false,
    ) {
        if (left) return
        val verdict = if (changed) IdentityVerdict.CHANGED else verdict(identity)
        when (verdict) {
            IdentityVerdict.CHANGED -> {
                onSessionChanged(identity)
            }

            IdentityVerdict.ADOPT -> {
                pageIdentity = identity
                pageOwner = FormOwner.of(identity)
                if (identityAborted) load()
            }

            IdentityVerdict.SAME -> {
                if (identityAborted) load()
            }

            IdentityVerdict.UNKNOWN -> {
                Unit
            }
        }
    }

    /** 下拉刷新、【重试】与回到本页（禁用期内不发，但按限流结算显示）。 */
    fun refresh(): Boolean {
        if (left) return false
        // 加载因身份中止：先取一份快照走统一的恢复入口（第一次确认接管、换代按它重建；仍未知停在可重试的错误态）
        if (identityAborted) {
            onIdentity(deps.env.identitySnapshot())
            if (identityAborted) {
                identityFailed()
                return false
            }
            if (!deps.gates.read.active) return true
        }
        if (deps.gates.read.active) {
            if (deps.env.loggedIn()) gated()
            return false
        }
        load(refresh = true)
        return true
    }

    /** 页面上的【重试】：上一次还在取时不重复发。 */
    fun retry() {
        if (s.refreshing || s.phase == WalletSnapshot.LOADING) return
        refresh()
    }

    /**
     * 预估区的【重试】：重取同一个接口，失败时只有预估区说没取到（BR-TEXT-10 细则「金额缺失」）。整页读取还没有结果时点的（如提现成功后正在重取），
     * 取代的是那次整页读取，失败仍按整页算。
     */
    fun retryEstimate() {
        if (s.refreshing || s.summary == null || deps.gates.read.active) return
        read(refresh = true, estimateOnly = !pageReadPending)
    }

    // ---------------------------------------------------------------- 按钮（回调带渲染时的版本）

    /**
     * 【提现】：待抵扣、提现关闭、余额取不到、读取失败留下的旧数据不受理；断网显示上次数据时照常可点（规格 app-wallet §1），提现页自己重新取资格。
     * 先问 getWithdrawRules 再定去向，从点到打开只受理一次；读请求在禁用期内不发，直接进提现页由它显示。
     */
    fun withdraw(version: Long) {
        if (current(version) == null || !withdrawAllowed() || asking.value || justOpened()) return
        if (deps.gates.read.active) {
            openWithdraw()
            return
        }
        val request = ++tapSeq
        val page = pageOwner
        val probe = deps.gates.read.probe()
        val owner =
            CallOwnership(deps.api.epochs(), sendAllowed = probe::allowed) {
                !left && tapSeq == request && deps.env.sessionEpoch() == page.epoch
            }
        tapOwner = owner
        asking.value = true
        scope.launch {
            val result = deps.api.send(ApiCall(WithdrawController.RULES_OPERATION, ownership = owner, expectedAccount = page.account))
            if (tapSeq != request) return@launch
            tapOwner = null
            asking.value = false
            if (left || pageOwner != page || deps.env.sessionEpoch() != page.epoch) return@launch
            onRules(result, probe)
        }
    }

    /** 按最新的摘要与错误状态，此刻能不能去提现页。 */
    private fun withdrawAllowed(): Boolean = s.error == null && s.summary?.allowsWithdraw == true

    private fun openWithdraw() {
        openedAt = deps.clock()
        deps.env.open(WalletRoutes.WITHDRAW, EMPTY)
    }

    /** 刚交给导航、还没离开本页。只挡 [OPEN_WINDOW_MILLIS]：导航没走成、人还停在本页时，【提现】仍能再点。 */
    private fun justOpened(): Boolean = openedAt?.let { deps.clock() - it in 0 until OPEN_WINDOW_MILLIS } == true

    private fun onRules(
        result: ApiResult,
        probe: SendProbe,
    ) {
        if (result !is ApiResult.Success) {
            val error = WalletErrors.of(result)
            if (error.kind == WalletError.RETRY_AFTER) deps.gates.read.start(error.disableMillis)
            if (error.kind == WalletError.FORCE_UPDATE) deps.env.forceUpdate()
            // 强更有自己的页面；会话结束、环境切换等作废的请求不再跳转（被限流拦下的照读取失败进提现页）
            val dropped = error.kind == WalletError.CANCELLED && !probe.gated(error)
            if (dropped || error.kind == WalletError.FORCE_UPDATE) return
        }
        val tap = WithdrawTap.of(result)
        val notice = tap.noticeKey
        if (tap.opensWithdraw) {
            // 等答复期间摘要可能已经刷新：此刻不能提现就不跳转
            if (withdrawAllowed()) openWithdraw()
        } else if (notice != null) {
            update { it.copy(toast = Notice(notice, ++ids)) }
        }
    }

    /** 页面被盖住或退到后台：作废正在等答复的那次点击，回来也不补跳（APP-09 共性第 57 条）。 */
    fun onVisible(visible: Boolean) {
        if (visible) openedAt = null else dropTap()
    }

    private fun dropTap() {
        tapSeq += 1
        tapOwner?.let(deps.api::cancelOwned)
        tapOwner = null
        asking.value = false
    }

    fun openRecords() = deps.env.open(WalletRoutes.WITHDRAW_RECORDS, EMPTY)

    fun openOrders() = deps.env.open(WalletRoutes.ORDER_LIST, EMPTY)

    fun openLedger() = deps.env.open(WalletRoutes.LEDGER, EMPTY)

    fun openRiskNotice() = deps.env.open(WalletRoutes.RISK_NOTICE, EMPTY)

    /** 收款账号：没实名的由路由守卫先带去实名。 */
    fun openPayout() = deps.env.open(WalletRoutes.PAYOUT_ACCOUNT, EMPTY)

    fun openHome() = deps.env.open(WalletRoutes.HOME, EMPTY)

    /** 提现规则文章（与提现页同一个入口）；后台没配置时为 null，不显示这一行。 */
    fun helpTarget(): HelpLink.Target? =
        HelpLink.target(
            deps.env.configData()?.get(WithdrawController.HELP_LINKS) as? JsonObject,
            HelpLink.WITHDRAW_RULES,
            Routes.all,
        )

    fun openHelp() {
        helpTarget()?.let { deps.env.open(it.route, it.params) }
    }

    fun openEarnings() {
        if (earningsVisible()) deps.env.open(WalletRoutes.EARNINGS, EMPTY)
    }

    /** 收益看板入口（G20）：flag 为 true 且 Earnings 在本端本版本可用（现在三端 since 都为 null，入口不显示）。 */
    fun earningsVisible(): Boolean {
        val flags = (deps.env.configData()?.get("features") as? JsonObject)?.get("flags") as? JsonObject
        val flag = (flags?.get(EARNINGS_FLAG) as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
        return EarningsEntry.visible(flag, deps.env.earningsSince(), deps.env.appVersion())
    }

    fun toggleMask() {
        deps.mask?.toggle()
    }

    fun consumeToast(id: Long) {
        if (s.toast?.id == id) update { it.copy(toast = null) }
    }

    private fun current(version: Long): WalletSummary? =
        s.summary?.takeIf { !left && s.version == version && shownEpoch == deps.env.sessionEpoch() }

    /** 会话换代：作废在途请求，同步清掉已显示的摘要（版本加 1，旧按钮回调失效），再按新会话重取。 */
    fun onSessionChanged() = onSessionChanged(deps.env.identitySnapshot())

    /** 会话换代，按调用方那一份快照 [identity] 重建页面身份（App 下发的就是它这次检查用的那份，FU-AND-0717 第 3 轮：不另读一次）。 */
    fun onSessionChanged(identity: SessionIdentity) {
        if (left) return
        // 新页面状态（已清空）的固定身份在此一次性取得（共性第 65 条）
        pageIdentity = identity
        pageOwner = FormOwner.of(identity)
        shownEpoch = Long.MIN_VALUE
        seq += 1
        riskSeq += 1
        cancelAll()
        dropTap()
        openedAt = null
        update { WalletSnapshot(version = it.version + 1) }
        load()
    }

    fun leave() {
        if (left) return
        left = true
        seq += 1
        riskSeq += 1
        cancelAll()
        dropTap()
    }

    private fun cancelAll() {
        val cancelled = owners.toList()
        owners.clear()
        cancelled.forEach(deps.api::cancelOwned)
    }

    private inline fun update(change: (WalletSnapshot) -> WalletSnapshot) {
        mutable.value = change(mutable.value)
    }

    companion object {
        const val OPERATION = "getWalletSummary"
        const val EARNINGS_FLAG = "earnings.dashboard.visible"

        /** 打开提现页之后这段时间内的点击算同一次（与详情页【分享赚】同一时长）。 */
        private const val OPEN_WINDOW_MILLIS = 1_000L
        val EMPTY = JsonObject(emptyMap())
    }
}
