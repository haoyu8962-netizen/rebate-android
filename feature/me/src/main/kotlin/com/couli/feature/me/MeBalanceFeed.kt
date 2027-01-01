package com.couli.feature.me

import com.couli.core.me.Me
import com.couli.core.me.RiskPenalty
import com.couli.core.me.RiskStanding
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.wallet.SendProbe
import com.couli.core.wallet.WalletJson
import com.couli.core.wallet.WalletSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 余额卡用的钱包摘要，只属于 [identity]；[summary] 为 null 时页面用资料里的三项。 */
data class MeBalanceState(
    val identity: MeIdentity? = null,
    val summary: WalletSummary? = null,
    val pending: Boolean = false,
    /** 取过并有了结果（读到或读不到）；还没有过时页面先不画资料里没有的那几行。 */
    val answered: Boolean = false,
    /** 手上的资料比 [summary] 新：取它之后，不论哪个页面又读到过资料。 */
    val outdated: Boolean = false,
)

/**
 * 「我的」余额卡的钱包摘要（规格 app-me §3；getWalletSummary）。每读到一次资料取一次，只收最新一次；读不到不提示，页面退回资料里的数。
 * 摘要记着自己是照哪一份资料取的：任何页面读到新资料，它就算旧的（[accepted]）。
 * 已封禁、说不清原处罚的申诉中、冷静期受限会话和强更期间不取，手上的也丢掉。发起的那次进入离开、换账号、重新登录后，在途的取消、晚到的不用。
 * 只放内存；只在主线程使用。
 */
@Suppress("TooManyFunctions") // 读取、重试、资料更新与读取失败、会话受限、离开、换代各一个入口
class MeBalanceFeed(
    private val deps: MeDeps,
) {
    private val mutable = MutableStateFlow(MeBalanceState())
    val state: StateFlow<MeBalanceState> = mutable.asStateFlow()

    @Volatile private var seq = 0L
    private var owner: CallOwnership? = null
    private var page: MeReader? = null

    /** 收下过几份资料；[basis] 是手上这份摘要对应的那一份。 */
    private var profiles = 0L
    private var basis = 0L

    /** 收到过几次封禁答复（10006）；发起读取资料时记下，[accepted] 按它分辨那份资料是不是封禁答复之后才去读的。 */
    var bans = 0L
        private set

    /** 收到过封禁答复，之后还没重新去读、读到资料：手上的资料已经说不准，先不取摘要。 */
    private var banned = false

    /**
     * 资料仓库收下了一份新资料（不论哪个页面读的，在它显示之前调）：手上与在途的摘要都算旧的；这个账号现在不该取的直接丢掉。[asOf] 是发起那次读取时的
     * [bans]：封禁答复之前就发出去的，晚到了也不算「读到了新资料」。
     */
    fun accepted(
        identity: MeIdentity,
        me: Me,
        asOf: Long,
    ) {
        profiles += 1
        if (asOf == bans) banned = false
        if (banned || !asks(identity, me)) drop() else mutable.value = state.value.copy(outdated = true)
    }

    /** 资料没能再读到，不会再有新摘要来换掉旧的：改按手上的资料显示。旧摘要不让提现的留着，不因为读取失败放宽。 */
    fun refreshFailed() {
        val last = state.value
        val stale = last.outdated && !last.pending && last.summary?.allowsWithdraw == true
        if (stale) mutable.value = last.copy(summary = null)
    }

    /** 刚读到新资料：取对应的摘要。上一次的留到结果回来，取不到就不再用它。 */
    fun load(
        identity: MeIdentity,
        page: MeReader,
    ) {
        read(identity, page, estimateOnly = false)
    }

    /** 预估那一块的【重试】：只重取摘要；又失败时保持原样。返回是否发出。 */
    fun retryEstimate(
        identity: MeIdentity,
        page: MeReader,
    ): Boolean = read(identity, page, estimateOnly = true)

    private fun asks(
        identity: MeIdentity,
        me: Me,
    ): Boolean = deps.env.allowsMessageBadge() && RiskStanding.penalty(me.risk, deps.env.enteredBy10006(identity)) in ASKING

    private fun allowed(
        identity: MeIdentity,
        page: MeReader,
    ): Boolean {
        val me = deps.repo.meOf(identity)
        return me != null && !banned && page.reading() && identity.member && identity.current(deps.env) && asks(identity, me)
    }

    @Suppress("ReturnCount") // 不该取、限流中各自提前返回
    private fun read(
        identity: MeIdentity,
        page: MeReader,
        estimateOnly: Boolean,
    ): Boolean {
        if (!allowed(identity, page)) {
            drop()
            return false
        }
        cancel()
        val last = state.value.takeIf { it.identity == identity } ?: MeBalanceState(identity)
        val kept = last.summary
        val gate = deps.gates.read
        if (gate.active) {
            settle(identity, kept.takeIf { estimateOnly }, basis)
            return false
        }
        val request = ++seq
        val asked = profiles
        val probe = gate.probe()
        // 网络线程只核对本次请求与已发布的身份
        val identities = deps.env.identityFlow
        val call = CallOwnership(deps.api.epochs(), sendAllowed = probe::allowed) { seq == request && identities.value == identity }
        owner = call
        this.page = page
        mutable.value = last.copy(pending = true)
        deps.service.launch {
            val result = deps.api.send(ApiCall(OPERATION, ownership = call, expectedAccount = identity.account))
            if (seq != request) return@launch
            owner = null
            // 先看这次答复还算不算数，不算的连限流与强更都不处理
            if (!allowed(identity, page)) {
                drop()
                return@launch
            }
            val fresh = summary(result, probe)
            if (fresh != null) settle(identity, fresh, asked) else settle(identity, kept.takeIf { estimateOnly }, basis)
        }
        return true
    }

    private fun summary(
        result: ApiResult,
        probe: SendProbe,
    ): WalletSummary? {
        val summary = (result as? ApiResult.Success)?.let { WalletJson.summary(it.data) }
        // 限流与强更照统一处理；提示不用，用户没有主动操作
        if (summary == null) MeReadFailure.handle(result, probe, deps.gates.read, deps.env) { 0L }
        return summary
    }

    private fun settle(
        identity: MeIdentity,
        summary: WalletSummary?,
        profile: Long,
    ) {
        basis = profile
        mutable.value = MeBalanceState(identity, summary, answered = true, outdated = profile != profiles)
    }

    /** [page] 这一次进入结束：取消它在途的读取，已显示的照留。 */
    fun release(page: MeReader) {
        if (this.page !== page) return
        cancel()
        mutable.value = state.value.copy(pending = false)
    }

    /** 身份没变，但会话作用域或版本状态可能变了：现在不该取的，手上与在途的都丢掉。 */
    fun sync() {
        if (state.value.identity != null && !deps.env.allowsMessageBadge()) drop()
    }

    /** 收到封禁答复：摘要不再用；在它之后重新去读、读到资料之前也不再取，预估的【重试】改为重读资料。 */
    fun banned() {
        bans += 1
        banned = true
        drop()
    }

    /** 换代：清空并取消在途。 */
    fun reset() {
        banned = false
        drop()
    }

    private fun drop() {
        cancel()
        mutable.value = MeBalanceState()
    }

    private fun cancel() {
        seq += 1
        page = null
        val call = owner ?: return
        owner = null
        deps.api.cancelOwned(call)
    }

    private companion object {
        const val OPERATION = "getWalletSummary"

        /** 申诉中说不清原处罚的也可能是封禁，不取。 */
        val ASKING = setOf(RiskPenalty.NONE, RiskPenalty.FROZEN)
    }
}
