package com.couli.feature.trade

import com.couli.core.network.ApiResult
import com.couli.core.network.IdentityVerdict
import com.couli.core.network.ResultSignals
import com.couli.core.network.RetryAfterGate
import com.couli.core.network.SessionIdentity
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope

/**
 * 授权管理页的授权进度（BR-ID-17 细则「授权结果只以服务端响应为准」、app-auth-manage §2），App 进程里一份。凭证已提交、结果没到的平台
 * 是「正在确认授权结果」，离开本页再进来仍在确认。
 * - 几个页面同时只有一次授权：点【去授权】时 [claim]，还在拉起（凭证没回来）或已在确认，别的页都不能再发起；取消、失败、页面离开时 [end]；
 * - 已提交的绑定在 [scope] 里等结果，不随页面取消；
 * - 结果只交给当时最上面、看得见的那一页（[deliver]），别的页回到可见时自己刷新；没有这样的页就交给发起的那一页，由它判断回来要不要说；
 * - 每一条都记着点【去授权】时的账号与登录世代：换了账号、退出后重新登录，旧的确认与结果都不算数；会话身份暂时读不出时仍算在确认，不放行第二次；
 * - 平台被停用（30153）也记在这里：更早发出的列表查询盖不掉它，之后发出的查询说了算；
 * - 授权相关请求的 42901 也记在这里：打开着的每一页一起置灰，换一页打开，Retry-After 没到照样不能发起；
 * - 停用与限流都记在点【去授权】的那次登录名下（[refused]），记的时候暂时不知道是谁也一样；确认换了登录就不算（会话身份的判定见 [SessionIdentity]）。
 * 只在主线程使用。
 */
@Suppress("TooManyFunctions") // 占用、确认、停用、限流各自一组入口
class AuthConfirmations(
    internal val scope: CoroutineScope,
    private val identity: () -> SessionIdentity,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 一次授权，或回来后的一次查询。 */
    internal class Ticket(
        val platform: String,
        val owner: SessionIdentity,
        /** 发起授权的那一页；查询没有。 */
        val page: Page? = null,
    ) {
        /** 正在确认授权结果；false 是还在拉起授权，凭证没回来。 */
        var confirming = page == null
            internal set
    }

    /** 打开着的授权管理页。 */
    internal interface Page {
        /** 页面在前台、没被别的页盖住。 */
        val visible: Boolean

        fun onProgressChanged()

        /** [platform] 被停用。 */
        fun onBlocked(platform: String)

        /** [ticket] 的结果到了：本页在最上面，或没有看得见的页、这一次是本页发起的。 */
        fun onResult(
            ticket: Ticket,
            outcome: TaobaoAuthOutcome,
        )

        /** 结果到了，但没有交给本页。 */
        fun onResultElsewhere()

        /** 授权请求被限流，哪一页发的都算。 */
        fun onLimited()

        /** 退出登录、切换环境：这里记的都清掉了。 */
        fun onCleared()
    }

    private val tickets = mutableSetOf<Ticket>()

    /** 平台被停用的先后，每个平台、每次登录各记一份。 */
    private val blocks = mutableMapOf<Pair<String, SessionIdentity>, Long>()
    private var blockOrder = 0L
    private val pages = CopyOnWriteArrayList<Page>()
    private val gates = mutableMapOf<SessionIdentity, RetryAfterGate>()

    /** 此刻登录的这个人正在确认的平台。 */
    internal val platforms: Set<String>
        get() = tickets.filter { it.confirming && isCurrent(it.owner) }.mapTo(mutableSetOf()) { it.platform }

    /** 此刻登录的这个人有一次授权在进行（拉起中或确认中）。 */
    internal val busy: Boolean get() = tickets.any { isCurrent(it.owner) }

    /** 授权请求的 Retry-After 还剩多久；没有为 0。 */
    internal val limitedMillis: Long get() = gates.filterKeys(::isCurrent).values.maxOfOrNull { it.remainingMillis() } ?: 0L

    internal fun join(page: Page) {
        pages += page
    }

    internal fun part(page: Page) {
        pages -= page
    }

    /** [page] 里点了【去授权】，这个人是 [owner]：占住，直到 [end]。已有一次在进行时返回 null。 */
    internal fun claim(
        platform: String,
        owner: SessionIdentity,
        page: Page,
    ): Ticket? = if (busy) null else add(Ticket(platform, owner, page))

    /** 授权回来后开始查询；[owner] 是点【去授权】的那次登录。 */
    internal fun begin(
        platform: String,
        owner: SessionIdentity = identity(),
    ): Ticket = add(Ticket(platform, owner))

    private fun add(ticket: Ticket): Ticket {
        tickets += ticket
        changed()
        return ticket
    }

    /** 凭证交上去了（true），或这张凭证的结果已到、要重新授权（false）。 */
    internal fun confirming(
        ticket: Ticket,
        value: Boolean,
    ) {
        ticket.confirming = value
        changed()
    }

    /** [page] 以外的页正在拉起授权。 */
    internal fun launchingBeside(page: Page): Boolean = tickets.any { !it.confirming && it.page !== page && isCurrent(it.owner) }

    /** 这一次仍然有效：没有结束、没有被清掉，也没有换人。 */
    internal fun holds(ticket: Ticket): Boolean = ticket in tickets && isCurrent(ticket.owner)

    /** 结束这一次；已经作废的返回 false，结果不要再用。 */
    internal fun end(ticket: Ticket): Boolean {
        val valid = holds(ticket)
        if (tickets.remove(ticket)) changed()
        return valid
    }

    /** 停用记录此刻的位置：发出列表查询时取，拿结果时交给 [blockedSince]。 */
    internal fun blockMark(): Long = blockOrder

    /** [mark] 之后才知道被停用的平台：那之前发出的查询不算数。 */
    internal fun blockedSince(mark: Long): Set<String> =
        blocks.filter { (stop, order) -> order > mark && isConfirmed(stop.second) }.keys.mapTo(mutableSetOf()) { it.first }

    /** [ticket] 这次授权的请求被拒绝：限流、停用记在点【去授权】的那次登录名下。 */
    internal fun refused(
        ticket: Ticket,
        failure: ApiResult.Failure,
    ) {
        limit(ResultSignals.disableMillis(failure), ticket.owner)
        if (failure.code == BLOCKED_CODE) block(ticket.platform, ticket.owner)
    }

    /** 服务端对 [owner] 说 [platform] 已停用：打开着的页都改成停用。 */
    private fun block(
        platform: String,
        owner: SessionIdentity,
    ) {
        blockOrder += 1
        blocks[platform to owner] = blockOrder
        if (isConfirmed(owner)) pages.forEach { it.onBlocked(platform) }
    }

    /** 绑定的结果交给最上面那一页。 */
    internal fun deliver(
        ticket: Ticket,
        outcome: TaobaoAuthOutcome,
    ) {
        val limited = outcome.failure?.let(ResultSignals::disableMillis) ?: 0L
        val front = pages.lastOrNull { it.visible }
        if (limited <= 0L) pages.filter { it !== front }.forEach(Page::onResultElsewhere)
        (front ?: ticket.page?.takeIf { it in pages })?.onResult(ticket, outcome)
    }

    /** [owner] 的授权请求被限流：[millis] 内不能再发起，打开着的页一起置灰。 */
    private fun limit(
        millis: Long,
        owner: SessionIdentity,
    ) {
        if (millis <= 0L) return
        gates.getOrPut(owner) { RetryAfterGate(clock) }.start(millis)
        pages.forEach(Page::onLimited)
    }

    /** 退出登录、切换账号、切换环境：全部作废。 */
    fun clear() {
        tickets.clear()
        blocks.clear()
        gates.clear()
        changed()
        pages.forEach(Page::onCleared)
    }

    private fun changed() = pages.forEach(Page::onProgressChanged)

    private fun isConfirmed(owner: SessionIdentity): Boolean = identity().isSame(owner)

    /** 此刻登录的是 [owner] 这一次登录；暂时不知道是谁时也算。 */
    internal fun isCurrent(owner: SessionIdentity): Boolean = identity().let { !it.known || it.isSame(owner) }

    internal companion object {
        /** 该平台的返利已停用（contracts/error-codes.yaml）。 */
        const val BLOCKED_CODE = 30153

        /** 同一个账号的同一次登录；这一份身份未知时为 false。 */
        fun SessionIdentity.isSame(owner: SessionIdentity): Boolean = verdictFor(owner, trackPartition = false) == IdentityVerdict.SAME

        /** 请求被拒绝时服务端给的错误；没有拿到响应为 null。 */
        val TaobaoAuthOutcome.failure: ApiResult.Failure?
            get() = (this as? TaobaoAuthOutcome.RequestFailed)?.result as? ApiResult.Failure
    }
}
