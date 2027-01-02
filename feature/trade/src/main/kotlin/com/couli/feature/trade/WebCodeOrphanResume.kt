// 错误码是契约取值（contracts/error-codes.yaml），按码直接写
@file:Suppress("MagicNumber")

package com.couli.feature.trade

import com.couli.core.network.ApiResult
import com.couli.core.network.IdentityVerdict
import com.couli.core.network.SessionIdentity
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * 「绑定变化」信号（设计稿 §3.2 AuthManage、§6.4 第 5 步 active 行、§6.5）：冷启动 / 晚到回跳绑定成功后发出，授权管理页收到后再 load() 一次。
 * 进程里一份（App 的 AppTrade 持有）；只在主线程使用（订阅表可在通知途中增删）。
 */
class BindingChanges {
    /** 每次订阅一个独立的登记项（同一个 listener 订阅两次也各自退订）。 */
    private class Entry(
        val listener: () -> Unit,
    )

    private val entries = CopyOnWriteArrayList<Entry>()

    /** 绑定变了：同步通知全部订阅者。 */
    fun notifyChanged() {
        entries.forEach { it.listener() }
    }

    /** 登记订阅；返回取消订阅。 */
    fun subscribe(listener: () -> Unit): () -> Unit {
        val entry = Entry(listener)
        entries += entry
        return { entries.remove(entry) }
    }
}

/**
 * 冷启动恢复槽（设计稿 §6.4 第 6 步；D10-3681 C-4）：只在内存，只放 1 张 [Ticket]。
 * - [offer]：登记（新的覆盖旧的）；这件商品本人已经自己买过（[takeOver]）就不收；
 * - [takeOver]：本人自己买了这件商品，他的那张票作废；
 * - [claim]：卡片的 link_id 或 product_key 与槽位一致、且没到 deadline → 取走并返回（同一张只能被认领一次），否则 null；
 * - [takeExpired]：过了 deadline 还没人认领 → 取走并返回一次（调用方据此只提示 auth.taobao.completed_tap_again，不自动打开任何页面）；
 * - [peek]：没到期的那张；[clear]：退出登录、切换账号、切换环境时作废；[drop]：认出是别的登录留下的，只作废这一张；
 * - [subscribe]：变化通知（D10-3690）。登记、认领成功、到期取出、作废了一张票时，在锁外同步通知全部订阅者；发起页据此试认领一次（「票刚登记」）。
 * 「到期」= 此刻晚于 deadline（deadline 那一毫秒仍可认领）。线程安全。
 */
@Suppress("TooManyFunctions") // 一个槽位的登记、认领、作废、通知逐项一个函数，共用同一把锁
class ColdAuthResume(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * [linkId] 是购买待办里的 link_id（认领后 open 打它，BR-ID-17「同一 link_id」）；[deadlineMillis] = 待办续时之后再加 10 分钟。
     * [account] 与 [login]：登记这张票的那一次登录（会员账号与登录世代），票只给它（[isFor]）。
     */
    data class Ticket(
        val linkId: String,
        val productKey: String?,
        val platform: String,
        val deadlineMillis: Long,
        val account: String? = null,
        val login: Long = 0L,
    ) {
        /** [who] 就是登记这张票的那一次登录。没记下是谁的票谁都不给。 */
        fun isFor(who: SessionIdentity): Boolean = who.known && account != null && who.account == account && who.loginEpoch == login

        /** 票等的就是这件商品：link_id 或 product_key 一致。 */
        fun matches(
            linkId: String?,
            productKey: String?,
        ): Boolean = (linkId != null && linkId == this.linkId) || (productKey != null && productKey == this.productKey)

        fun expired(now: Long): Boolean = now > deadlineMillis
    }

    /** 这次运行里某一次登录自己买过的一件商品。 */
    private data class Bought(
        val account: String,
        val login: Long,
        val linkId: String,
        val productKey: String?,
    )

    /** 每次订阅一个独立的登记项（同一个 listener 订阅两次也各自退订）。 */
    private class Entry(
        val listener: () -> Unit,
    )

    private val lock = Any()
    private var ticket: Ticket? = null

    /** [ticket] 对应的那条授权待办。 */
    private var purchase: JsonObject? = null

    /** 买过的商品 → 最近一次买的时刻；过了 [BOUGHT_WINDOW_MILLIS] 的在写入、读取时去掉。 */
    private val bought = mutableMapOf<Bought, Long>()
    private val entries = CopyOnWriteArrayList<Entry>()

    /** 登记订阅；返回取消订阅。通知在调用 [offer] / [takeOver] / [claim] / [takeExpired] / [clear] / [drop] 的线程上同步发出（不持锁）。 */
    fun subscribe(listener: () -> Unit): () -> Unit {
        val entry = Entry(listener)
        entries += entry
        return { entries.remove(entry) }
    }

    /**
     * 登记 [ticket] 与它对应的授权待办 [purchase]，返回收没收下。票等的是 App 重启之前点的购买；这次运行里本人已经自己买过同一件（[takeOver]），
     * 那一次就不再需要接着买。
     */
    fun offer(
        ticket: Ticket,
        purchase: JsonObject,
    ): Boolean {
        val accepted =
            synchronized(lock) {
                bought.values.removeAll { clock() - it > BOUGHT_WINDOW_MILLIS }
                val taken =
                    bought.keys.any {
                        it.account == ticket.account && it.login == ticket.login &&
                            ticket.matches(it.linkId, it.productKey)
                    }
                if (!taken) {
                    this.ticket = ticket
                    this.purchase = purchase
                }
                !taken
            }
        if (accepted) changed()
        return accepted
    }

    /**
     * [who] 这一次登录自己买了这件商品（BR-ID-10 自动执行只 1 次）：他这件商品的票作废，之后 [BOUGHT_WINDOW_MILLIS] 内也不再收；别的商品、别的登录的
     * 票不动。返回此刻的购买待办 [record] 是不是作废的那张票对应的：是就由调用方一起删掉。
     */
    fun takeOver(
        who: SessionIdentity,
        linkId: String,
        productKey: String?,
        record: JsonObject?,
    ): Boolean {
        val account = who.account?.takeIf { who.known } ?: return false
        var dropped = false
        val waited =
            synchronized(lock) {
                bought.values.removeAll { clock() - it > BOUGHT_WINDOW_MILLIS }
                bought[Bought(account, who.loginEpoch, linkId, productKey)] = clock()
                dropped = ticket?.let { it.isFor(who) && it.matches(linkId, productKey) } == true
                (dropped && waitsFor(record)).also { if (dropped) release() }
            }
        if (dropped) changed()
        return waited
    }

    /** 此刻的购买待办 [record] 就是槽里那张票对应的授权待办；没有了、过期了、换成别的购买都不是。 */
    fun waitsFor(record: JsonObject?): Boolean = synchronized(lock) { ticket != null && record != null && record == purchase }

    fun peek(): Ticket? = synchronized(lock) { ticket?.takeIf { !it.expired(clock()) } }

    fun claim(
        linkId: String?,
        productKey: String?,
    ): Ticket? =
        synchronized(lock) {
            val held = ticket?.takeIf { !it.expired(clock()) && it.matches(linkId, productKey) }
            if (held != null) release()
            held
        }?.also { changed() }

    fun takeExpired(): Ticket? =
        synchronized(lock) {
            val held = ticket?.takeIf { it.expired(clock()) }
            if (held != null) release()
            held
        }?.also { changed() }

    fun clear() {
        val dropped =
            synchronized(lock) {
                val had = ticket != null
                release()
                bought.clear()
                had
            }
        if (dropped) changed()
    }

    /** 作废 [stale] 这一张；槽里已经是别的票就不动。 */
    fun drop(stale: Ticket) {
        val dropped =
            synchronized(lock) {
                (ticket == stale).also { if (it) release() }
            }
        if (dropped) changed()
    }

    /** 票和它对应的待办一起放掉；调用方持锁。 */
    private fun release() {
        ticket = null
        purchase = null
    }

    private fun changed() {
        entries.forEach { it.listener() }
    }

    private companion object {
        /**
         * 自己买过之后还要记多久：买的那一刻可能还有一次更早的授权在等，它的待办最多再活 10 分钟（BR-ID-10；state 也是 10 分钟有效，BR-ID-17），
         * 最后一刻授权成功换来的票再活 [WebCodeOrphanHandler.RESUME_WINDOW_MILLIS]。两段相加是 20 分钟，第 20 分钟整仍算；再往后这次授权已经
         * 换不来票。时钟往回拨时照样留着。
         */
        const val BOUGHT_WINDOW_MILLIS = 10 * 60 * 1000L + WebCodeOrphanHandler.RESUME_WINDOW_MILLIS
    }
}

/** 冷启动 / 晚到回跳的启动闸门结论（设计稿 §6.4 第 1 步）。 */
enum class WebCodeOrphanStartup {
    /** 环境 settled、隐私已同意、会话已恢复且已登录、版本检查有结果且不低于最低版本。 */
    READY,

    /** 基本模式（隐私没同意完整功能）。 */
    BASIC_MODE,

    /** 未登录。 */
    LOGGED_OUT,

    /** 低于最低版本（强更）。 */
    BELOW_MIN_VERSION,

    /** 等满 [WebCodeOrphanHandler.VERSION_WAIT_MILLIS] 版本检查仍没有结果（D10-3681 B-4：不提交 bindings、丢弃这次回跳）。 */
    VERSION_UNKNOWN,
}

/** 启动闸门（App 给）：等环境、隐私、会话、版本检查都有结论；版本检查最多等 [versionWaitMillis]，仍未知返回 VERSION_UNKNOWN。 */
fun interface WebCodeOrphanGate {
    suspend fun await(versionWaitMillis: Long): WebCodeOrphanStartup
}

/** 冷启动 / 晚到回跳在前台的提示（App 给；文案按键取，TradeTexts）。 */
interface WebCodeOrphanUi {
    /** 不可关闭的轻量浮层「正在确认授权结果」（auth.confirming）：提交 bindings 期间 true，结束后 false。 */
    fun confirming(shown: Boolean)

    /** 轻提示（文案键）；[traceId] 只在 5xxxx 时给，提示末尾带 trace6（与购买页同一个码的提示一致，A-R3-04）。 */
    fun toast(
        key: String,
        traceId: String? = null,
    )
}

/** App 层的冷启动 / 晚到回跳浮层状态（AppTrade 对外；界面按它画不可关闭的「正在确认」浮层与轻提示）。 */
data class WebCodeOrphanOverlay(
    val confirming: Boolean = false,
    val toast: PurchaseToast? = null,
)

/**
 * 无人认领的 web_code 回跳（设计稿 §6.4；D10-3681 B-4 / C-4）：进程被回收后冷启动回跳，或本次尝试已结束后才到的晚到回跳。
 * [handle] 逐步：
 * 1. [gate]（版本检查最多等 [VERSION_WAIT_MILLIS]）：基本模式、未登录、低于最低版本、版本仍未知 → 丢弃，不发任何请求；
 * 2. 核对 [attempts]：记录存在、sha256(state) 一致、accountTag 等于 [identity] 此刻账号的标签；不符静默丢弃；通过就删记录。身份只读这一次，之后
 *    提交、结果、待办都按它；暂时读不出是谁也丢弃，不发请求、不提示，待办不动（03 §4.2「身份未知默认不发」，凭证不保存，BR-ID-17）；
 * 3. [WebCodeCallback.Incomplete]（error=1，设计稿里的 Denied / Error）：冷启动（记录发起于 [processStartedAtMillis] 之前）且购买待办还在 →
 *    删待办、提示一次 error.20004；晚到回跳（本进程发起的）→ 什么都不做；
 * 4. [WebCodeCallback.Code]：[WebCodeOrphanUi.confirming] 显示，经 [flow] 的 submit 提交 bindings（新幂等键，请求体只有 state、auth_method、code；
 *    固定第 2 步那个账号，网络层取凭据时已经换了人就不发），结束后隐藏；
 * 5. 结果：active → [bindingChanges] 通知；冷启动且有效待办（kind=auth、platform=taobao、[PurchasePending.peek] 不为 null）→ stepDone 续时、
 *    向 [resume] 登记一张 deadline = 续时后 + 10 分钟的票，到期没人认领只提示 [COMPLETED_TAP_AGAIN_KEY]；没有有效待办（含一切晚到回跳）→
 *    只提示 [COMPLETED_TAP_AGAIN_KEY]，不重放 open。30104 / 20001 → 删待办、提示 error.30104；30151 / 30153 → 删待办、提示该码文案；
 *    30101 / 30102 带 auth_unavailable → 删待办、提示 error.<码>.auth_unavailable.auth_manage；42901 / 5xxxx / 传输失败 → 保留待办、提示网络或服务错误。
 * 6. 结果只算提交它的那一次登录、那一个环境的：等结果期间换了账号、退出、重新登录、切换了环境，或此刻读不出是谁，都不通知、不登记、不动待办、
 *    不提示（BR-ID-10、BR-ID-17、03 §4.5 ②）；等认领期间换了登录同样不提示。
 * 7. 购买待办只给登记它的那一次登录（[PurchasePendingOwner]）：别的登录留下的、没有归属的丢弃，按没有待办处理。只认发起这次授权的那一条：尝试记录里的
 *    标识（[WebCodeAttempt.purchase]）与待办的标识相同，并且收到回跳那一刻它就在等。标识对不上、任何一边没有标识（授权管理页发起的、旧版本留下的），
 *    或等闸门、等结果期间才换上来的，都是别的购买，不续时、不出票、不删，按没有待办处理；期间本人自己买了同一件，也不再出票（[ColdAuthResume.offer]）。
 * 不经 Router 打开任何页面，不调 open。待办只认淘宝授权待办（kind=auth、platform=taobao）；晚到回跳一律不动待办。
 * 两条表外的口径：200 但不是 active → 按授权未完成，删冷启动的有效待办、提示 error.20004；表里没有的其它业务码 → 保留待办、提示该码文案。
 */
@Suppress("LongParameterList") // 依赖逐项注入
class WebCodeOrphanHandler(
    /** 固定以某个会员账号提交 bindings 的授权流程。 */
    private val flow: (account: String) -> TaobaoAuthFlow,
    private val attempts: WebCodeAttemptStore,
    private val pending: PurchasePending,
    private val gate: WebCodeOrphanGate,
    private val resume: ColdAuthResume,
    private val bindingChanges: BindingChanges,
    private val ui: WebCodeOrphanUi,
    private val scope: CoroutineScope,
    private val processStartedAtMillis: Long,
    private val clock: () -> Long = System::currentTimeMillis,
    /** 此刻的会话身份。 */
    private val identity: () -> SessionIdentity = {
        SessionIdentity(known = true, account = null, loginEpoch = 0, partition = null)
    },
    /** 此刻的环境世代：切换环境即变。 */
    private val environment: () -> Long = { 0L },
) {
    @Suppress("ReturnCount") // 闸门、没有记录、读不出是哪个会员、记录不符四个出口
    suspend fun handle(callback: WebCodeCallback) {
        // 等闸门、等结果期间登记的是新的购买：先记下此刻等着的这条，动待办之前都核对还是它
        val waiting = pending.takeIf { !it.held }?.peek()
        // 第 1 步：启动闸门（D10-3681 B-4：版本仍未知也丢弃）
        if (gate.await(VERSION_WAIT_MILLIS) != WebCodeOrphanStartup.READY) return
        // 第 2 步：核对尝试记录（没有标签的记录与任何账号都不符）
        val attempt = attempts.current() ?: return
        val hash = webCodeStateSha256(callback.state)
        val who = identity()
        val account = who.account?.takeIf { who.known } ?: return
        if (attempt.stateSha256 != hash || attempt.accountTag != webCodeAccountTag(account)) return
        attempts.clearIfCurrent(hash)
        // 冷启动：记录发起于本进程启动之前；否则是本进程那次尝试结束后才到的晚到回跳
        val cold = attempt.startedAtMillis < processStartedAtMillis
        when (callback) {
            is WebCodeCallback.Incomplete -> {
                // 第 3 步：晚到回跳什么都不做（那次尝试已按取消或失败处理过）
                if (cold && taobaoAuthPending(waiting, attempt.purchase, who) != null) {
                    pending.clear()
                    ui.toast(INCOMPLETE_KEY)
                }
            }

            is WebCodeCallback.Code -> {
                submit(callback, waiting.takeIf { cold }, attempt.purchase, who, account)
            }
        }
    }

    /**
     * 第 4、5 步：确认浮层下提交 bindings，按结果表处理。[waiting]：收到回跳那一刻等着的待办，晚到回跳没有（设计稿 §6.4 第 7 步）；
     * [purchase]：发起这次授权的那条待办的标识。
     */
    private suspend fun submit(
        callback: WebCodeCallback.Code,
        waiting: JsonObject?,
        purchase: String?,
        who: SessionIdentity,
        account: String,
    ) {
        val startedIn = environment()
        ui.confirming(true)
        val result =
            try {
                flow(account).submit(TAOBAO, callback.state, AuthCredential.WebCode(callback.code))
            } finally {
                ui.confirming(false)
            }
        // 结果只算提交它的那一次登录、那一个环境的：确认不了就什么都不说、不留给此刻的人
        if (environment() != startedIn || !identity().isOwnedBy(account, who.loginEpoch)) return
        val record = taobaoAuthPending(waiting, purchase, who)
        when (result) {
            is ApiResult.Success -> {
                bound(result, record, who, account)
            }

            is ApiResult.Failure -> {
                failed(result, record)
            }

            else -> {
                // 传输失败等没有业务结果：保留待办
                ui.toast(OpenPurchaseController.NETWORK_KEY)
            }
        }
    }

    private fun bound(
        result: ApiResult.Success,
        record: JsonObject?,
        who: SessionIdentity,
        account: String,
    ) {
        if ((result.data as? JsonObject)?.text("status") != ACTIVE) {
            // 200 但不是 active：按授权未完成
            if (record != null) pending.clear()
            ui.toast(INCOMPLETE_KEY)
            return
        }
        bindingChanges.notifyChanged()
        val deadline = clock() + RESUME_WINDOW_MILLIS
        val ticket =
            record?.text("link_id")?.let {
                ColdAuthResume.Ticket(it, record.text("product_key"), TAOBAO, deadline, account, who.loginEpoch)
            }
        if (record == null || ticket == null || !resume.offer(ticket, record)) {
            // 没有有效待办，或本人已经自己买过这件：只提示，不续时、不重放 open（03 §4.5 ②）
            ui.toast(COMPLETED_TAP_AGAIN_KEY)
            return
        }
        pending.stepDone()
        watchExpiry(ticket)
    }

    /**
     * 到期还没人认领：还是登记它的那一次登录才提示再点一次（D10-3681 C-4：不自动打开商品页），否则只收起。deadline 那一毫秒仍可认领，所以多等 1 毫秒。
     */
    private fun watchExpiry(ticket: ColdAuthResume.Ticket) {
        scope.launch {
            delay((ticket.deadlineMillis - clock()).coerceAtLeast(0L) + 1L)
            if (resume.takeExpired()?.isFor(identity()) == true) ui.toast(COMPLETED_TAP_AGAIN_KEY)
        }
    }

    private fun failed(
        failure: ApiResult.Failure,
        record: JsonObject?,
    ) {
        val code = failure.code
        val key: String
        val dropPending: Boolean
        var traceId: String? = null
        when {
            code == TaobaoAuthFlow.STATE_OR_CREDENTIAL || code == 20001 -> {
                // state 过期或已用：不自动拉起授权
                key = STATE_EXPIRED_KEY
                dropPending = true
            }

            code == 30151 || code == 30153 -> {
                key = "error.$code"
                dropPending = true
            }

            (code == 30101 || code == 30102) && failure.data.text("reason") == AUTH_UNAVAILABLE -> {
                key = "error.$code.$AUTH_UNAVAILABLE.auth_manage"
                dropPending = true
            }

            code == 42901 -> {
                key = OpenPurchaseController.RATE_LIMITED_KEY
                dropPending = false
            }

            else -> {
                // 5xxxx 与表外的码：保留待办（用户再点购买时 open 按服务端实际的绑定状态处理）；5xxxx 带 trace6，同购买页
                val outcome = OpenErrorAction.map(code, failure.data)
                key = outcome.textKey ?: OpenPurchaseController.GENERIC_KEY
                traceId = failure.traceId.takeIf { outcome.showTrace6 }
                dropPending = false
            }
        }
        if (dropPending && record != null) pending.clear()
        ui.toast(key, traceId)
    }

    /**
     * [who] 这一次登录登记的、此刻有效的淘宝授权待办（kind=auth、platform=taobao，未过期），且还是 [waiting] 那一条、标识就是发起这次授权的 [purchase]；
     * 没有、是别的购买、或待办被暂缓（不读不清，FU-AND-0716 ①）为 null。别的登录登记的、没有归属的就地丢弃（BR-ID-10「切换账号时清除」），
     * 不看标识；这一次登录的别的购买不动。
     */
    private fun taobaoAuthPending(
        waiting: JsonObject?,
        purchase: String?,
        who: SessionIdentity,
    ): JsonObject? {
        val record =
            pending
                .takeIf { !it.held }
                ?.peek()
                ?.takeIf { it == waiting && it.text("kind") == OpenPurchaseController.PENDING_AUTH && it.text("platform") == TAOBAO }
        val mine = record != null && PurchasePendingOwner.verdict(record, who) == IdentityVerdict.SAME
        if (record != null && !mine) pending.clear()
        return record?.takeIf { mine && purchase != null && PurchasePendingOwner.purchaseOf(it) == purchase }
    }

    companion object {
        /** 版本检查最多等 5 秒（03 §4.4；D10-3681 B-4）。 */
        const val VERSION_WAIT_MILLIS: Long = 5_000L

        /** 恢复槽的有效期：待办续时之后再加 10 分钟。 */
        const val RESUME_WINDOW_MILLIS: Long = 10 * 60 * 1000L

        /** 「正在确认授权结果」（D10-3680，BR-TEXT-14；契约补键前走 TradeDraftTexts 草稿，TODO(N-28)）。 */
        const val CONFIRMING_KEY: String = "auth.confirming"

        /** 「淘宝授权已完成，请再点一次购买」（D10-3680 / D10-3577）。 */
        const val COMPLETED_TAP_AGAIN_KEY: String = "auth.taobao.completed_tap_again"

        /** 「授权未完成，请重新授权」。 */
        private const val INCOMPLETE_KEY = "error.20004"
        private const val STATE_EXPIRED_KEY = "error.30104"
        private const val AUTH_UNAVAILABLE = "auth_unavailable"
        private const val ACTIVE = "active"
        private const val TAOBAO = "taobao"
    }
}
