// 错误码、秒数是契约 / 业务规则取值（error-codes、BR-ID-05），按值直接写
@file:Suppress("MagicNumber", "ReturnCount") // 本地校验、归属失效、各结果逐项提前返回

package com.couli.feature.login

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.RestrictedRecheck
import com.couli.core.network.SessionEnd
import com.couli.core.network.SessionScopeRaw
import com.couli.core.network.SessionTokens
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** 登录执行器要 App 提供的出口（生产实现是 App 的 AppLogin，接 Router、导航栈与强更状态；集成测试用同一份接口）。 */
@Suppress("TooManyFunctions") // 每个出口一个函数（APP-05b 加了暂缓与登出归属）
interface LoginHost {
    /** 强更状态（[AfterLoginUpdate]：supported / below / unknown / checking），取这一刻的值。 */
    fun updateState(): String

    /** 本机有没有持久化的 pending_action。 */
    fun hasPendingAction(): Boolean

    /** 关闭登录页，回到发起页（恢复 pending_action、进强更页之前都先出栈：原意图不压在登录页上，受限登录也不停在验证码页）。 */
    fun closeLogin()

    /** 交给 Router 守卫恢复 pending_action（Router.onPrerequisiteCompleted：重新过一次守卫，执行一次后删除）。 */
    fun resumePending()

    /** 删除 pending_action，不执行。 */
    fun discardPending()

    /** 进入强更页（网络层已按受限会话进强更时这里是幂等的确认）。执行器先 [closeLogin] 再调它。 */
    fun enterForceUpdate()

    /** 会话建立或结束（登录成功、登出）：守卫的会话状态、各模块据此刷新；Router 随之按当前状态处理满足条件的 pending_action。 */
    fun sessionChanged()

    /**
     * 只同步会话状态，不恢复 pending_action（APP-05a 共性第 10 条）：已作废的登录尝试（用户已取消、页面已出栈）在会话确已保存或被
     * 清除时用——守卫的会话状态、强更页照常同步，待办留给有效的流程处理。
     */
    fun sessionSynced()

    /** 登出或原会话被清除：Router 清 pending_action、作废推送回查（Router.onSessionEnded）。 */
    fun sessionEnded()

    /**
     * 登出收尾（APP-05a 共性第 25 条）：只清原会话（登录世代不晚于 [loginEpoch]）归属的待办与回查；原会话已被别处清掉之后用户新建的
     * pending_action 保留。缺省按旧口径 [sessionEnded]。在 ApiClient 的会话锁里执行，不得回调 ApiClient。
     */
    fun sessionEndedThrough(loginEpoch: Long) = sessionEnded()

    /**
     * 完成了登录这一前置步骤、但暂缓执行待办（APP-05b 共性第 3 条：第三方新号要先看绑手机引导，老用户要先查清 phone_bound）：只把有效
     * 待办的计时重置为此刻，不恢复。缺省什么都不做。
     */
    fun prerequisiteDoneHeld() = Unit

    /**
     * 暂缓的待办可以继续了（APP-05b：第三方老用户的 phone_bound 已查清）：按最新会话状态同步守卫，再经 Router 守卫恢复（不再重置计时，
     * 需要手机号的目标由守卫先进绑手机页）。缺省 [resumePending]。
     */
    fun heldPendingReady() = resumePending()

    /**
     * 第三方老用户的 phone_bound 没能查清（getMe 失败、回包不是布尔）：解除这次登录的暂缓，让待办重新经过 Router（APP-05b 共性第 14 条）——
     * 只需登录的目标正常恢复；需要手机号的目标按「未验证」保留（不自动拉起绑手机页）。缺省什么都不做。
     */
    fun heldPendingUnverified() = Unit

    /**
     * 这次登录尝试有效地完成了（会话已保存、尝试未作废），在关闭登录页之前调用（APP-04 共性第 66 条：等待中的桥调用 auth.login 据此
     * 以 logged_in = true 结算，并绑定这次登录保存的登录世代 [loginEpoch]）。缺省什么都不做。
     */
    fun loginCompleted(loginEpoch: Long) = Unit
}

/** 第三方登录的一次尝试：尝试序号与它的请求归属（[LoginService.beginThirdParty]）。 */
internal class AttemptTicket(
    val issued: Long,
    val owner: CallOwnership,
    /** 尝试开始时捕获的上次登录方式修订号（G29）：成功后带它写方式，期间被撤回清掉或写进更新的方式就写不回来。 */
    val methodRevision: Long? = null,
)

/**
 * 发码结果。[stateRaw]：code_sent / rate_limited / field_error / … / stale（页面已换号或离开，忽略）/ busy（已有在途请求）/
 * countdown_active（这个号码上次成功发码的 60 秒还没到：不再发出，页面直接进验证码步继续输入已收到的码，共性第 5 条）。
 * [phone] 规范化后的号码；[trace6] 外壳 trace_id 后 6 位（通用错误态附注，BR-TEXT-14）。
 */
data class SendCodeOutcome(
    val stateRaw: String,
    val countdownSec: Int,
    val textKey: String?,
    val field: String?,
    val phone: String?,
    val trace6: String = "",
    /** 要经 Router 打开的页面（绑手机发码 10007 stage=cooling → DeleteAccount，APP-05b 共性第 16 条）；没有为 null。 */
    val route: String? = null,
)

/**
 * 手机号页【继续输入验证码】入口（共性第 5、12、16 条）：与【获取验证码】（重新发码，[LoginService.sendCode]）分开。这个号码有仍在
 * 有效期内、或可能已送达（发码结果不确定，如 50401）的验证码时为 [CONTINUE]，不论此刻能不能重发；否则为 [SEND]（没有可继续的码）。
 */
data class PhoneEntry(
    val kind: String,
    val phone: String?,
    /** 进入验证码步后的重发倒计时：成功发码的 60 秒还没到时为剩余秒数；其余为 0（重新获取另按发码限流禁用）。 */
    val countdownSec: Int,
) {
    companion object {
        const val CONTINUE = "continue_code"
        const val SEND = "send"
    }
}

/**
 * 登录页两个入口各自的 42901 禁用截止时刻（共性第 11 条，03 §4.2「按 Retry-After 禁用触发的按钮」）：发码收到 42901 只禁用发码入口，
 * 仍有效的验证码照样可以提交；登录收到 42901 才禁用登录按钮。两个截止时刻分开存，页面用 now 现算。
 */
class LoginRateLimits {
    private var sendUntil = 0L
    private var loginUntil = 0L

    fun limitSend(
        nowMillis: Long,
        millis: Long,
    ) {
        sendUntil = maxOf(sendUntil, nowMillis + millis.coerceAtLeast(0L))
    }

    fun limitLogin(
        nowMillis: Long,
        millis: Long,
    ) {
        loginUntil = maxOf(loginUntil, nowMillis + millis.coerceAtLeast(0L))
    }

    fun sendBlocked(nowMillis: Long): Boolean = nowMillis < sendUntil

    fun loginBlocked(nowMillis: Long): Boolean = nowMillis < loginUntil

    fun sendRemainingSec(nowMillis: Long): Int = ceilSeconds(sendUntil - nowMillis)

    fun loginRemainingSec(nowMillis: Long): Int = ceilSeconds(loginUntil - nowMillis)

    private fun ceilSeconds(millis: Long): Int = if (millis <= 0) 0 else ((millis + 999) / 1000).toInt()
}

/**
 * 登录结果。[stateRaw]：logged_in / [LoginErrorResult.stateRaw] 的取值 / stale / busy / agreement_required / code_incomplete。
 * [actions] 执行了的登录后计划；[inviteResult] invite_bind.result（受限登录或没有为 null）；[inviteCode] invite_bind.code；
 * [isNewUser] 服务端明确说这次登录新建了账号（受限登录不算）。
 */
data class LoginOutcome(
    val stateRaw: String,
    val textKey: String? = null,
    val field: String? = null,
    val disableMillis: Long = 0L,
    val actions: List<String> = emptyList(),
    val inviteResult: String? = null,
    val inviteCode: Int? = null,
    val trace6: String = "",
    val isNewUser: Boolean = false,
) {
    companion object {
        const val LOGGED_IN = "logged_in"
        const val STALE = "stale"
        const val BUSY = "busy"
        const val AGREEMENT_REQUIRED = "agreement_required"
        const val CODE_INCOMPLETE = "code_incomplete"
    }
}

/**
 * 短信登录的执行器（APP-05a；03 §4.2、§4.4；BR-ID-04、BR-ID-05、BR-ID-10；lessons：归属与世代、先持久化、等待后复核）：
 * - 发码：先按 normalize_phone 规范化，不合法本地给 20001 同一文案、不发出；同一号码在发码截止时间前不再发出（共性第 5 条）；
 *   成功按 60 秒倒计时，42901 按 Retry-After；
 * - 登录：手机号、6 位码、协议勾选时刻齐全才发；请求体带包内当前协议版本与勾选 / 确认时刻；受限登录不带邀请码；ApiClient 保存会话
 *   成功才算登录成功（session_save_failed / invalid_session_tokens 不算），之后按 [AfterLogin.plan] 依次执行；
 * - 归属（共性第 1 条）：发码与登录请求都带本次尝试的归属（[CallOwnership]）。换号、取消、离开页面、登出时 [invalidateAttempt]
 *   在同一把锁里推进尝试序号，并同步取消这次尝试已交给传输层的请求（[ApiClient.cancelOwned]）。ApiClient 在同一把锁里核对归属后才
 *   保存会话：迟到的旧登录响应不保存会话、不通知 Router、不恢复 pending_action；
 * - 登出：带当前会话调 logout（不论成败），回来时登录世代没变就清本机会话；世代变了要区分「已换成新会话」（不清，只通知会话变化）和
 *   「原会话已被清除」（10404、刷新失败清会话：照样完成 Router.sessionEnded 等清理，共性第 3 条）。
 * 页面在主线程调用；网络在 IO 线程。
 */
@Suppress("TooManyFunctions", "LongParameterList") // 发码、登录、登出与各自的本地判定集中在一处
class LoginService(
    private val client: ApiClient,
    private val tokens: SessionTokens,
    private val host: LoginHost,
    /** 没有指明展示版本时上报的协议版本（见 [login] 的 legal）。 */
    val legal: LegalVersions = LegalVersions(1, 1),
    /**
     * 会话级作用域（共性第 13 条）：登出及其收尾在这里执行，不随设置页等页面的生命周期取消。App 给主线程的 App 级作用域（收尾要通知
     * Router）；缺省是独立的后台作用域（单测）。
     */
    private val sessionScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /**
     * 待绑定邀请码（APP-17c，G21）：App 由 Hilt 单例提供，与剪贴板、登录页小字行是同一个实例；必填、没有缺省值（不得另建第二份）。
     * 短信登录在发出前取走、确定没建号的失败再放回（[login]）；第三方登录、绑手机、受限登录都不读不清。
     */
    val pendingInvite: PendingInviteCode,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 某个号码的发码截止时刻与种类（code_sent：成功发码后的重发倒计时；rate_limited：42901 的 Retry-After）。 */
    private data class SendDeadline(
        val untilMillis: Long,
        val kind: String,
    )

    /** 发码截止时间，按规范化后的手机号（共性第 5 条）：所有发码入口都经 [sendCode]；随执行器存活（App 内一个），关页再进照样生效。 */
    private val deadlines = mutableMapOf<String, SendDeadline>()

    /**
     * 已发出、或可能已送达的验证码的有效期截止时刻（按规范化号码，共性第 12、16 条）：发码成功，或发码结果不确定（50401 依赖超时等，
     * 短信可能已送达）时记下；登录成功（码已用掉）或服务端回 code_expired 时删除。码是否有效最终由服务端判定。
     */
    private val issuedCodes = mutableMapOf<String, Long>()

    /** 尝试序号：换号、离开页面、登出时推进；旧请求的响应据此作废。只在 [attemptLock] 下写。 */
    @Volatile
    private var serial = 0L

    /** 作废尝试与 ApiClient 保存会话共用的同步区（[CallOwnership.commitLock]）。 */
    private val attemptLock = Any()

    /** 本次尝试已发出请求的归属（[invalidateAttempt] 时据此取消传输）。 */
    private val owners = mutableListOf<CallOwnership>()

    /** 作废尝试时要同步通知的一方（第三方登录：本地授权尝试按「离开」终止，迟到的回调只丢弃）。只在主线程登记。 */
    private val invalidationListeners = mutableListOf<() -> Unit>()

    /**
     * 最近一次登录响应确已保存时、在 ApiClient 的保存同步区里记下的登录世代（APP-04 共性第 68 条、APP-05a 共性第 24 条）：登录后计划
     * 与桥调用 auth.login 的结算绑定这一代，不在之后另读「当前世代」。只在 [attemptLock] 下写。
     */
    @Volatile
    private var savedEpoch: Long? = null

    /** 第三方登录在途（与短信登录互斥）。 */
    @Volatile
    internal var thirdPartyBusy = false
        set(value) {
            field = value
            publishBusy()
        }
    private var sending = false
        set(value) {
            field = value
            publishBusy()
        }
    private var loggingIn = false
        set(value) {
            field = value
            publishBusy()
        }

    private val mutableBusyState = MutableStateFlow(false)

    /**
     * [busy] 的可观察形式（FU-AND-0724 G28：剪贴板互斥模态「登录任务」的来源）：发码、短信登录、第三方登录任一在途为 true，三者都结束为 false；
     * 在改变在途标记的同一线程、同一步里更新。
     */
    val busyState: StateFlow<Boolean> = mutableBusyState.asStateFlow()

    private fun publishBusy() {
        mutableBusyState.value = sending || loggingIn || thirdPartyBusy
    }

    @Volatile
    private var loggingOut = false

    /** 正在进行的登出（会话作用域里；重复点击共用同一次）。只在调用方线程（主线程）读写。 */
    private var logoutJob: Deferred<Boolean>? = null

    /** 正由登录流程处理的会话的登录世代（保存之后、登录后计划执行完之前；共性第 14 条，App 的会话通知据此不重复恢复待办）。 */
    @Volatile
    private var flowEpoch: Long? = null

    /**
     * 登录世代为 [loginEpoch] 的会话此刻归登录流程管（保存之后、登录后计划执行完之前，含登录触发的受限会话复查）：这期间到达的会话
     * 状态通知（复查刷新成 full 等）只同步状态，不另行恢复待办——有效的流程自己交 Router 恢复，被取消的复查不恢复（共性第 10、14、19 条）。
     * 网络层的通知在复查返回之前就已排进主线程，所以复查触发的通知一定在流程结束前处理。流程结束后，同一会话由冷启动或版本恢复触发的
     * 刷新（触发来源不是登录尝试）照常经守卫恢复待办。
     */
    fun ownsSession(loginEpoch: Long): Boolean = loginEpoch == flowEpoch

    val busy: Boolean get() = sending || loggingIn || thirdPartyBusy

    /** 正在登出（网络层这期间清会话的跳登录 Effect 由 App 忽略：登出本来就回到游客）。 */
    val loggingOutNow: Boolean get() = loggingOut

    /**
     * 换了手机号、取消、离开登录页：在途的发码与登录结果不再改页面、不保存会话；已交给传输层的请求同步取消（归属核对此时已返回 false，
     * 之后的重试、续发也由 ApiClient 的归属核对结束）。
     */
    fun invalidateAttempt() {
        synchronized(attemptLock) { serial += 1 }
        val cancelled = synchronized(owners) { owners.toList().also { owners.clear() } }
        cancelled.forEach(client::cancelOwned)
        invalidationListeners.toList().forEach { it() }
    }

    /** 作废尝试时同步回调（第三方登录登记，APP-05b）。 */
    internal fun onAttemptInvalidated(listener: () -> Unit) {
        invalidationListeners += listener
    }

    /**
     * 第三方登录的一次尝试（APP-05b 共性第 1 条）：与短信登录共用尝试序号与保存同步区。[stillBound] 是调用方在开始时固定的会话、隐私、
     * 环境归属的复核（另一账号的会话在授权等待中保存、登出、撤回同意、切换环境 → false）；归属的隐私 / 环境世代取开始这一刻，整个
     * 尝试的两个请求都用这一份，不会被重新绑定到新上下文。
     */
    internal fun beginThirdParty(
        stillBound: () -> Boolean,
        onSaved: (loginEpoch: Long) -> Unit,
    ): AttemptTicket {
        val issued = serial
        val owner =
            CallOwnership(
                client.inFlight.epochs(),
                commitLock = attemptLock,
                onSessionSaved = { epoch ->
                    savedEpoch = epoch
                    onSaved(epoch)
                },
            ) { serial == issued && stillBound() }
        synchronized(owners) { owners += owner }
        return AttemptTicket(issued, owner, lastLoginMethod?.revision)
    }

    /** 暂缓的待办可以继续了（第三方老用户 phone_bound 已查清；引导结束）：同步会话状态并经 Router 守卫恢复，不再重置计时。 */
    internal fun resumeHeldPending() = host.heldPendingReady()

    /** 第三方老用户 phone_bound 没查清：解除暂缓，经守卫按「未验证」恢复（共性第 14 条）。 */
    internal fun releaseHeldUnverified() = host.heldPendingUnverified()

    /** 尝试仍有效（没有被换号、离页、登出作废）。 */
    internal fun ticketValid(ticket: AttemptTicket): Boolean = ticket.issued == serial

    internal fun releaseTicket(ticket: AttemptTicket) = release(ticket.owner)

    /** 发码截止时间（共性第 5 条）：绑手机发码与短信登录共用同一份按规范化号码的截止时间。 */
    internal fun sendGate(phone: String): Pair<Long, String>? = active(phone)?.let { it.untilMillis to it.kind }

    internal fun recordSendGate(
        phone: String,
        untilMillis: Long,
        kind: String,
    ) {
        deadlines[phone] = SendDeadline(untilMillis, kind)
    }

    /** 这个号码（任意写法）距可以再发码还有几秒；0 = 可以发。 */
    fun resendRemainingSec(rawPhone: String): Int {
        val phone = PhoneNumber.normalize(rawPhone).normalized ?: return 0
        return active(phone)?.let { ceilSec(it.untilMillis - clock()) } ?: 0
    }

    /**
     * 这个号码（任意写法）的发码 42901 限流还剩几秒；0 = 没有限流（共性第 21 条：页面的「获取验证码是否禁用」按规范化号码读这里，
     * 换号即切换，换回旧号码时旧限制仍然生效）。
     */
    fun sendLimitedRemainingSec(rawPhone: String): Int {
        val phone = PhoneNumber.normalize(rawPhone).normalized ?: return 0
        val gate = active(phone)?.takeIf { it.kind == SmsCountdown.STATE_RATE_LIMITED } ?: return 0
        return ceilSec(gate.untilMillis - clock())
    }

    /** 这个号码（任意写法）已收到的验证码还有几秒有效；没有或已过期为 0。 */
    fun issuedCodeRemainingSec(rawPhone: String): Int {
        val phone = PhoneNumber.normalize(rawPhone).normalized ?: return 0
        val until = issuedCodes[phone] ?: return 0
        val now = clock()
        if (now >= until) {
            issuedCodes.remove(phone)
            return 0
        }
        return ceilSec(until - now)
    }

    /**
     * 手机号页【继续输入验证码】（共性第 5、12、16 条）：只看这个号码有没有仍在有效期内（含结果不确定、可能已送达）的码，不以「此刻能否
     * 重发」为条件——发码倒计时中、42901 限流中、已可重发时都一样可以回验证码步，不发码、不作废旧码。没有可继续的码为 [PhoneEntry.SEND]。
     */
    fun continueEntry(rawPhone: String): PhoneEntry {
        val phone = PhoneNumber.normalize(rawPhone).normalized
        if (phone == null || issuedCodeRemainingSec(phone) <= 0) return PhoneEntry(PhoneEntry.SEND, null, 0)
        val gate = active(phone)
        val countdown = if (gate?.kind == SmsCountdown.STATE_SENT) ceilSec(gate.untilMillis - clock()) else 0
        return PhoneEntry(PhoneEntry.CONTINUE, phone, countdown)
    }

    /**
     * 号码本地校验（坑 20：先校验、再弹协议确认框）：不合法给与服务端 20001 phone_invalid 同一文案的 field_error，不发短信、不计频控
     * （BR-ID-05）；合法为 null。
     */
    fun phoneCheck(rawPhone: String): SendCodeOutcome? {
        if (PhoneNumber.normalize(rawPhone).normalized != null) return null
        val local = LoginErrorMapper.map(LoginErrorMapper.SEND_SMS_CODE, 20001, phoneInvalidData())
        return SendCodeOutcome(local.stateRaw, 0, local.textKey, LoginErrorMapper.FIELD_PHONE, null)
    }

    /**
     * 发码之前不经网络就能给出的结果（同步，页面据此不进 loading）：号码不合法；同一号码截止前不再发出——成功发码的倒计时内为
     * [STATE_COUNTDOWN]（页面直接进验证码步用已收到的码，G06 的 CONTINUE 分支），42901 的禁用期内照旧禁用。都不是为 null（要发码）。
     */
    fun localSendOutcome(rawPhone: String): SendCodeOutcome? {
        phoneCheck(rawPhone)?.let { return it }
        val phone = PhoneNumber.normalize(rawPhone).normalized ?: return null
        val gate = active(phone) ?: return null
        val remaining = ceilSec(gate.untilMillis - clock())
        return if (gate.kind == SmsCountdown.STATE_SENT) {
            SendCodeOutcome(STATE_COUNTDOWN, remaining, null, null, phone)
        } else {
            SendCodeOutcome(SmsCountdown.STATE_RATE_LIMITED, remaining, RATE_LIMITED_KEY, null, phone)
        }
    }

    suspend fun sendCode(rawPhone: String): SendCodeOutcome {
        localSendOutcome(rawPhone)?.let { return it }
        val phone = PhoneNumber.normalize(rawPhone).normalized ?: return requireNotNull(phoneCheck(rawPhone))
        if (sending) return SendCodeOutcome(LoginOutcome.BUSY, 0, null, null, null)
        val issued = serial
        val body = JsonObject(mapOf("phone" to JsonPrimitive(phone), "purpose" to JsonPrimitive("login"))).toString()
        val owner = ownerFor(issued)
        sending = true
        val result =
            try {
                // 登录发码（purpose=login）不能被读不出的旧会话挡住：身份未知也不带令牌照发（03 §4.2 声明名单）
                client.send(ApiCall(LoginErrorMapper.SEND_SMS_CODE, body = body, ownership = owner, sendsWhenIdentityUnknown = true))
            } finally {
                sending = false
                release(owner)
            }
        return sent(result, phone, issued)
    }

    private fun sent(
        result: ApiResult,
        phone: String,
        issued: Long,
    ): SendCodeOutcome {
        val stale = issued != serial
        when (result) {
            is ApiResult.Success -> {
                val data = result.data as? JsonObject ?: JsonObject(emptyMap())
                val countdown = SmsCountdown.fromMillis(0, 0L, data)
                // 发码已被服务端受理：不论页面是否还在，这个号码的截止时间都要记下（换号再换回来也不能绕过）
                deadlines[phone] = SendDeadline(clock() + countdown.countdownSec * MILLIS, SmsCountdown.STATE_SENT)
                issuedCodes[phone] = clock() + codeValiditySec(data) * MILLIS
                if (stale) return staleSend()
                return SendCodeOutcome(countdown.stateRaw, countdown.countdownSec, null, null, phone)
            }

            is ApiResult.Failure -> {
                val mapped = LoginErrorMapper.ofEffect(LoginErrorMapper.SEND_SMS_CODE, result.code, result.effect)
                val countdown = SmsCountdown.fromMillis(result.code, result.effect.disableMillis ?: 0L, result.data)
                if (countdown.stateRaw == SmsCountdown.STATE_RATE_LIMITED) {
                    deadlines[phone] = SendDeadline(clock() + countdown.countdownSec * MILLIS, SmsCountdown.STATE_RATE_LIMITED)
                }
                if (result.code in UNCERTAIN_CODES) mayHaveSent(phone)
                if (stale) return staleSend()
                return SendCodeOutcome(
                    countdown.stateRaw,
                    countdown.countdownSec,
                    mapped.textKey,
                    mapped.field,
                    phone,
                    trace6(result.traceId),
                )
            }

            else -> {
                // 共性第 16、22 条：分清「请求还没写出」（LocalReject：核对不放行、写出前被作废，服务端没收到）与「已写出但结果未知」
                // （TransportFailure：超时、断连、没有信封，以及写出之后因换号、离开页面被取消的 cancelled）。后者短信可能已送达：
                // 不论这次尝试是否已作废，都按号码记下可以继续输入的期限（换回这个号码时仍可输入实际收到的码）；旧请求不改当前页面
                if (writtenWithoutResult(result)) mayHaveSent(phone)
                if (stale) return staleSend()
                val failed = transportFailure(result)
                return SendCodeOutcome(failed.stateRaw, 0, failed.textKey, null, phone, failed.trace6)
            }
        }
    }

    /**
     * 发码请求已写出、没拿到确定结果（共性第 22 条）：传输层只在请求已交给连接（网络拦截器放行之后）才给 [ApiResult.TransportFailure]，
     * 写出之前结束的一律是 [ApiResult.LocalReject]（不计入）。
     */
    private fun writtenWithoutResult(result: ApiResult): Boolean = result is ApiResult.TransportFailure

    /** 发码结果不确定（共性第 16 条）：按验证码有效期缺省值记下「可能已送达」，已有更晚的截止时刻不缩短。 */
    private fun mayHaveSent(phone: String) {
        val until = clock() + CODE_VALIDITY_SEC * MILLIS
        issuedCodes[phone] = maxOf(issuedCodes[phone] ?: 0L, until)
    }

    /**
     * 短信登录。[consentAtMillis]：勾选或确认框同意的时刻（[AgreementState.consentAtMillis]）；[restricted]：从强更页进入的受限登录
     * （APP-02c 已有的来源标记，不进路由参数，rule-gaps ROUTE-01）。邀请码只带待绑定码 [pendingInvite]（G18；APP-17a 删了手填框）。
     *
     * 上次登录方式（G05、G29）：尝试开始时捕获 [lastLoginMethod] 的修订号，会话真实保存、尝试仍有效、登录后计划执行完（LOGGED_IN）才带着
     * 捕获值写 sms（受限登录也写）；失败、保存失败、保存后被作废都不写。
     *
     * 待绑定码（G07、G18）：号码、验证码、同意时刻、BUSY 全部本地判定通过之后，在交给 ApiClient 之前的同一同步段里 [PendingInviteCode.takeForRequest]
     * 取走本次那一份（之后到 ApiClient 的第一步之间没有挂起点），带码前仍过 [InviteField.wireValue] 的长度兜底；结算时不清理容器（请求在途时
     * 新写入的码留给下一次）。确定没有建号的两种失败把取走的码放回（BR-INV-04 细则，负责人 2026-12-23）：整次调用从没写出过
     * （[neverSent]）、验证码错误或过期（[codeRefused]）；其余失败与结果未知的都不放回。受限登录不读也不清。
     */
    @Suppress("ReturnCount")
    suspend fun login(
        rawPhone: String,
        code: String,
        consentAtMillis: Long?,
        restricted: Boolean,
        legal: LegalVersions = this.legal,
    ): LoginOutcome {
        val phone =
            PhoneNumber.normalize(rawPhone).normalized ?: run {
                val local = LoginErrorMapper.map(LoginErrorMapper.LOGIN_BY_SMS, 20001, phoneInvalidData())
                return LoginOutcome(local.stateRaw, local.textKey, LoginErrorMapper.FIELD_PHONE)
            }
        if (!CodeInput.accept(code).complete) return LoginOutcome(LoginOutcome.CODE_INCOMPLETE, field = LoginErrorMapper.FIELD_CODE)
        // 未勾选协议不能登录（BR-ID-04）：页面先弹确认框
        if (consentAtMillis == null || consentAtMillis <= 0L) return LoginOutcome(LoginOutcome.AGREEMENT_REQUIRED)
        if (loggingIn) return LoginOutcome(LoginOutcome.BUSY)
        val issued = serial
        val methodRevision = lastLoginMethod?.revision
        val fields =
            mutableMapOf(
                "phone" to JsonPrimitive(phone),
                "code" to JsonPrimitive(code),
                "legal_versions" to
                    JsonObject(mapOf("privacy" to JsonPrimitive(legal.privacy), "agreement" to JsonPrimitive(legal.agreement))),
                "consent_at" to JsonPrimitive(Instant.ofEpochMilli(consentAtMillis).toString()),
            )
        // 取走与发出之间不得有挂起点（ownerFor、client.send 的第一步都是同步的）
        val invite = if (restricted) null else pendingInvite.takeForRequest()
        invite?.let { InviteField.wireValue(it.code, restricted = false) }?.let { fields["invite_code"] = JsonPrimitive(it) }
        val result = sendLogin(JsonObject(fields).toString(), issued, invite)
        if (result is ApiResult.Success) {
            // 码已用掉：手机号页不再提供「继续输入」
            issuedCodes.remove(phone)
            return loggedIn(result, issued, restricted, method = LastLoginMethod.SMS, methodRevision = methodRevision)
        }
        if (issued != serial) return LoginOutcome(LoginOutcome.STALE)
        if (result is ApiResult.Failure) {
            val mapped = LoginErrorMapper.ofEffect(LoginErrorMapper.LOGIN_BY_SMS, result.code, result.effect)
            // 过期的、注册被拦下时已经核销的码都不能再用；重发的冷却时间不变
            if (mapped.stateRaw in CODE_SPENT) issuedCodes.remove(phone)
            return LoginOutcome(mapped.stateRaw, mapped.textKey, mapped.field, mapped.disableMillis, trace6 = trace6(result.traceId))
        }
        return transportFailure(result)
    }

    /** 发出登录请求；确定没有建号的失败把 [invite] 放回（见 [login]）。 */
    private suspend fun sendLogin(
        body: String,
        issued: Long,
        invite: PendingInviteCode.Taken?,
    ): ApiResult {
        // 整次调用有没有写出过：校时重签、重新注册设备后的重放被本机拦下时，前面那次服务端可能已经受理
        val everWritten = AtomicBoolean()
        // 共性第 1 条：归属。作废后 ApiClient 在保存令牌之前就结束这次调用（call_cancelled），旧响应不保存会话
        val owner = ownerFor(issued) { everWritten.set(true) }
        loggingIn = true
        // 协程被取消（离开页面）时 send 抛出，没有结果
        var result: ApiResult? = null
        try {
            return client.send(ApiCall(LoginErrorMapper.LOGIN_BY_SMS, body = body, ownership = owner)).also { result = it }
        } finally {
            loggingIn = false
            release(owner)
            if (invite != null && (neverSent(result, everWritten.get()) || codeRefused(result))) pendingInvite.putBack(invite)
        }
    }

    /** 请求在本机就结束、从头到尾没写出过：服务端没收到。[result] 为 null = 没有结果（协程被取消）。连不上网、超时按结果未知，不算。 */
    private fun neverSent(
        result: ApiResult?,
        everWritten: Boolean,
    ): Boolean = !everWritten && (result == null || result is ApiResult.LocalReject)

    /** 验证码错误或过期：服务端先验验证码、再建号，这两种没有建号也没有绑定。其余错误码不能这样断定。 */
    private fun codeRefused(result: ApiResult?): Boolean = result is ApiResult.Failure && result.code in CODE_REFUSED

    /**
     * 登出（settings.logout；规划/01 F-ACC-05）：返回 true = 本机已回到游客。logout 请求失败（断网等）照样清本机会话
     * （TODO(N-26) INTEGRATION-02：服务端会话只能等过期，规则未写失败时是否提示）。
     *
     * 共性第 13 条：请求与收尾都在 [sessionScope] 里执行，调用方（设置页）离开、被重建而取消时只是不再等结果，登出照常完成，本机会话与
     * 待办照样按原会话世代清理并通知 Router。登出进行中再次调用共用同一次。
     */
    suspend fun logout(): Boolean {
        val running = logoutJob?.takeIf { it.isActive } ?: sessionScope.async { performLogout() }.also { logoutJob = it }
        return running.await()
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // logout 请求的任何失败（含作用域被取消）都照常收尾
    private suspend fun performLogout(): Boolean {
        // 先于作废尝试：正被登录请求取走的待绑定码不因登出时的取消而放回（BR-INV-04 细则）
        pendingInvite.forfeitTaken()
        invalidateAttempt()
        val epoch = tokens.loginEpoch
        loggingOut = true
        try {
            if (client.activeSessionScope() != null) client.send(ApiCall(LOGOUT))
        } catch (error: Exception) {
            // 请求异常或被取消：不影响本机清理（下面不再挂起）
        } finally {
            loggingOut = false
        }
        return finishLogout(epoch)
    }

    /**
     * 登出收尾（不挂起，取消也不会打断；共性第 3、13、23 条）：交给 ApiClient 在保存登录的同一把锁里核对原会话的登录世代并删除，
     * Router 的清理（[LoginHost.sessionEnded]）作为绑定原会话的收尾在同一把锁里执行——核对与删除之间插进来的新登录要么先保存
     * （这里按「已换成新会话」不清、不清待办），要么因世代已变而保存失败，不会出现「核对通过、新会话保存、随即被删」。
     */
    private fun finishLogout(epoch: Long): Boolean {
        // 共性第 25 条：Router 的清理绑定原会话（登出开始时的登录世代），原会话已被别处清掉时也只清它归属的待办
        val ended = client.clearSessionIf(epoch) { host.sessionEndedThrough(epoch) }
        // 已换成新会话（新登录）：不清新会话，只通知会话变化
        host.sessionChanged()
        return ended != SessionEnd.REPLACED
    }

    /**
     * 登录响应已保存会话之后的流程。这一代会话在流程期间归登录流程管（[ownsSession]）：App 的会话状态通知只同步、不另行恢复待办；
     * 流程结束（有效或作废）后交还：之后冷启动、版本恢复触发的受限会话刷新成 full 由通知经守卫恢复（共性第 14、19 条）。
     */
    @Suppress("LongParameterList") // 结果、尝试、来源与上次登录方式的捕获值逐项给
    private suspend fun loggedIn(
        result: ApiResult.Success,
        issued: Long,
        restricted: Boolean,
        hold: Boolean = false,
        method: String,
        methodRevision: Long?,
    ): LoginOutcome {
        // 这次登录保存的那一代（保存同步区里记下；APP-04 共性第 68 条）。没有记下（不应发生）按此刻的登录世代
        val epoch = savedEpoch ?: tokens.loginEpoch
        flowEpoch = epoch
        val outcome =
            try {
                runLoggedIn(result, issued, restricted, hold)
            } finally {
                if (flowEpoch == epoch) flowEpoch = null
            }
        // G05：只在这次尝试有效地登录成功后写（受限登录也写）；带开始时捕获的修订号，撤回清理或更新的方式之后到的旧成功写不回来（G29）
        if (outcome.stateRaw == LoginOutcome.LOGGED_IN && methodRevision != null) lastLoginMethod?.record(method, methodRevision)
        return outcome
    }

    /**
     * 第三方登录响应已由 ApiClient 保存会话之后（APP-05b）：沿用短信登录的登录后计划、世代检查与受限会话复查。[hold] = true 时
     * （第三方新号先看绑手机引导；老用户先查清 phone_bound，共性第 2、3 条）：待办只重置计时、暂缓执行，会话变化只同步、不顺带恢复。
     */
    internal suspend fun finishThirdPartyLogin(
        result: ApiResult.Success,
        ticket: AttemptTicket,
        hold: Boolean,
        provider: String,
    ): LoginOutcome =
        loggedIn(
            result,
            ticket.issued,
            restricted = false,
            hold = hold,
            method = provider,
            methodRevision = ticket.methodRevision,
        )

    /** 第三方登录这次保存的登录世代（保存同步区里记下）。 */
    internal fun lastSavedEpoch(): Long? = savedEpoch

    private suspend fun runLoggedIn(
        result: ApiResult.Success,
        issued: Long,
        restricted: Boolean,
        hold: Boolean,
    ): LoginOutcome {
        // ApiClient 已核对归属并保存成功（作废的尝试在保存前就以 call_cancelled 结束）；再确认本机确有会话
        val scope = client.activeSessionScope() ?: return LoginOutcome(LoginErrorMapper.STATE_SERVICE_ERROR, GENERIC_KEY)
        if (issued != serial) {
            // 保存之后、回到这里之前被作废：会话确已建立，只同步会话状态，不关页、不恢复待办（共性第 10 条）
            host.sessionSynced()
            return LoginOutcome(LoginOutcome.STALE)
        }
        val data = result.data as? JsonObject ?: JsonObject(emptyMap())
        val isNew = (data["is_new_user"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
        var actions = AfterLogin.plan(scope, isNew, host.updateState(), host.hasPendingAction())
        if (AfterLoginAction.REFRESH_RESTRICTED in actions) {
            actions = recheckRestricted(issued, isNew) ?: return recheckEnded(issued)
        }
        // 第三方登录暂缓待办（只对正常会话；受限会话、强更沿用 APP-05a 的计划）
        val held = hold && AfterLoginAction.RESUME_PENDING in actions
        if (held) actions = actions.map { if (it == AfterLoginAction.RESUME_PENDING) HOLD_PENDING_THIRD_PARTY else it }
        execute(actions, held)
        val bind = (data["invite_bind"] as? JsonObject)?.takeUnless { restricted }
        val inviteResult = (bind?.get("result") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val inviteCode = (bind?.get("code") as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        return LoginOutcome(
            LoginOutcome.LOGGED_IN,
            actions = actions,
            inviteResult = inviteResult,
            inviteCode = inviteCode,
            isNewUser = isNew && !restricted,
        )
    }

    /**
     * 共性第 4、10 条：deletion_only 与 supported 并存——结论未定，先不动待办。带本次尝试的归属显式复查受限会话（单飞刷新），再按最新的
     * 作用域与强更结论重新计划；仍是 deletion_only 且 supported 时输出 hold_pending（待办保留，交给 Router 随强更结论决定）。
     * 复查没有完成（取消、会话已清或换代、暂时失败）返回 null，由 [recheckEnded] 收尾。
     */
    private suspend fun recheckRestricted(
        issued: Long,
        isNew: Boolean,
    ): List<String>? {
        val owner = ownerFor(issued)
        recheck =
            try {
                withContext(Dispatchers.IO) { client.refreshRestrictedSession(owner) }
            } finally {
                release(owner)
            }
        if (issued != serial || recheck != RestrictedRecheck.DONE) return null
        val scope = client.activeSessionScope() ?: return null
        val again = AfterLogin.plan(scope, isNew, host.updateState(), host.hasPendingAction())
        val replanned = again.filter { it != AfterLoginAction.REFRESH_RESTRICTED && it != AfterLoginAction.SAVE_SESSION }.toMutableList()
        if (AfterLoginAction.REFRESH_RESTRICTED in again) replanned += AfterLoginAction.HOLD_PENDING
        return listOf(AfterLoginAction.SAVE_SESSION, AfterLoginAction.REFRESH_RESTRICTED) + replanned
    }

    private var recheck: RestrictedRecheck? = null

    /** 受限会话复查没有完成：已作废的只同步会话状态（不恢复、不消费待办）；会话被清的回 session_expired；暂时失败保留会话与待办。 */
    private fun recheckEnded(issued: Long): LoginOutcome {
        host.sessionSynced()
        if (issued != serial || recheck == RestrictedRecheck.CANCELLED) return LoginOutcome(LoginOutcome.STALE)
        return when {
            client.activeSessionScope() == null -> {
                LoginOutcome(LoginErrorMapper.STATE_SESSION_EXPIRED, SESSION_EXPIRED_KEY)
            }

            recheck == RestrictedRecheck.TRANSIENT -> {
                // 受限会话还在、结论未定：保留待办，关闭登录页（受限会话下的页面由守卫按受限处理），不打开待办
                execute(listOf(AfterLoginAction.SAVE_SESSION, AfterLoginAction.REFRESH_RESTRICTED, AfterLoginAction.HOLD_PENDING))
                LoginOutcome(
                    LoginOutcome.LOGGED_IN,
                    actions = listOf(AfterLoginAction.SAVE_SESSION, AfterLoginAction.REFRESH_RESTRICTED, AfterLoginAction.HOLD_PENDING),
                )
            }

            else -> {
                LoginOutcome(LoginOutcome.STALE)
            }
        }
    }

    /**
     * 执行登录后计划（共性第 2 条）：先删要丢弃的待办（免得会话变化的路由同步把它执行掉）→ 明确移除登录页（含从强更页进入的受限登录）
     * → 通知会话变化 → 交 Router 恢复待办，或进入 / 同步强更页。
     */
    private fun execute(
        actions: List<String>,
        held: Boolean = false,
    ) {
        // 先报告登录完成（关闭登录页之前：等待中的桥调用 auth.login 不会把这次关页当成「离开」）
        flowEpoch?.let(host::loginCompleted)
        if (AfterLoginAction.DISCARD_PENDING in actions) host.discardPending()
        host.closeLogin()
        if (held) {
            // 第三方登录：登录这一步完成（重置计时），待办暂缓；会话状态只同步，不顺带恢复（APP-05b 共性第 2、3 条）
            host.prerequisiteDoneHeld()
            host.sessionSynced()
            return
        }
        host.sessionChanged()
        actions.forEach { action ->
            when (action) {
                AfterLoginAction.RESUME_PENDING -> host.resumePending()
                AfterLoginAction.ENTER_FORCE_UPDATE -> host.enterForceUpdate()
            }
        }
    }

    private fun ownerFor(
        issued: Long,
        onWritten: ((Boolean) -> Unit)? = null,
    ): CallOwnership =
        CallOwnership(
            client.inFlight.epochs(),
            commitLock = attemptLock,
            onSessionSaved = { epoch ->
                savedEpoch = epoch
                smsSessionSaved?.invoke(epoch)
            },
            onWritten = onWritten,
        ) {
            serial == issued
        }.also { synchronized(owners) { owners += it } }

    /**
     * 短信登录的会话确已保存时（保存同步区里）调用，参数是保存的登录世代（APP-05b 共性第 8 条：短信登录的会话手机号已知已绑，App 据此
     * 记下 phone_bound = true，冷启动等没有记录的会话才按「未验证」先查 getMe）。不得回调 ApiClient。
     */
    @Volatile
    var smsSessionSaved: ((loginEpoch: Long) -> Unit)? = null

    /**
     * 上次登录方式（APP-17a，G05）：App 由 Hilt 单例提供，短信与第三方登录共用这一份；没有接（非 App 的旧夹具）时不记。
     */
    @Volatile
    var lastLoginMethod: LastLoginMethodStore? = null

    private fun release(owner: CallOwnership) {
        synchronized(owners) { owners.remove(owner) }
    }

    private fun active(phone: String): SendDeadline? {
        val found = deadlines[phone] ?: return null
        if (clock() >= found.untilMillis) {
            deadlines.remove(phone)
            return null
        }
        return found
    }

    private fun staleSend() = SendCodeOutcome(LoginOutcome.STALE, 0, null, null, null)

    private fun transportFailure(result: ApiResult): LoginOutcome =
        when (result) {
            is ApiResult.LocalReject -> {
                // 隐私、环境、会话世代在等待中变了：本次作废，页面不提示；其余本地拒绝（设备未就绪等）按通用错误提示
                if (result.reason in STALE_REASONS) LoginOutcome(LoginOutcome.STALE) else LoginOutcome(SERVICE_ERROR, GENERIC_KEY)
            }

            // 登录响应缺令牌或令牌没能保存：不算登录成功（lessons 40、APP-03b 19）；作废、换代后到达的同样不算，页面不提示
            is ApiResult.SessionNotSaved -> {
                if (result.reason in STALE_REASONS) {
                    LoginOutcome(LoginOutcome.STALE)
                } else {
                    LoginOutcome(SERVICE_ERROR, GENERIC_KEY, trace6 = trace6(result.traceId))
                }
            }

            is ApiResult.TransportFailure -> {
                when (result.kind) {
                    KIND_CANCELLED -> LoginOutcome(LoginOutcome.STALE)
                    KIND_NO_ENVELOPE -> LoginOutcome(SERVICE_ERROR, GENERIC_KEY)
                    else -> LoginOutcome(LoginErrorMapper.STATE_NETWORK_ERROR, NETWORK_RETRY_KEY)
                }
            }

            is ApiResult.SessionEnded -> {
                LoginOutcome(LoginErrorMapper.STATE_SESSION_EXPIRED, SESSION_EXPIRED_KEY)
            }

            else -> {
                LoginOutcome(SERVICE_ERROR, GENERIC_KEY)
            }
        }

    companion object {
        /** 发码入口的本地结果（三端对齐名）：倒计时还没结束，同一个号码不再发码。 */
        const val STATE_COUNTDOWN = "countdown_active"

        /** 第三方登录：待办计时已重置、暂缓执行（等绑手机引导结束或 phone_bound 查清，APP-05b）。 */
        const val HOLD_PENDING_THIRD_PARTY = "hold_pending_third_party"

        /** 受限会话复查后仍受限（三端对齐名，同 [AfterLoginAction.HOLD_PENDING]）。 */
        const val HOLD_PENDING = AfterLoginAction.HOLD_PENDING

        /** 验证码有效期缺省秒数（BR-ID-05）。 */
        const val CODE_VALIDITY_SEC = 300
        const val GENERIC_KEY = "error.50001"

        /** 没有响应或断网（BR-TEXT-14 表 C）；收到响应但不是统一外壳的仍用 [GENERIC_KEY]。短信登录与第三方登录共用。 */
        internal const val NETWORK_RETRY_KEY = "login.network_retry"
        const val SESSION_EXPIRED_KEY = "error.10404"
        internal const val RATE_LIMITED_KEY = "error.42901"
        private const val SERVICE_ERROR = LoginErrorMapper.STATE_SERVICE_ERROR
        private const val LOGOUT = "logout"

        /** [ApiResult.TransportFailure.kind] 的取值（core:network HttpTransport 的 KIND_*）。 */
        private const val KIND_CANCELLED = "cancelled"
        internal const val KIND_NO_ENVELOPE = "no_envelope"
        private const val MILLIS = 1000L
        private const val TRACE_TAIL = 6
        private const val MAX_CODE_VALIDITY_SEC = 3600
        private val STALE_REASONS =
            setOf(LocalRejectReason.CALL_CANCELLED, LocalRejectReason.SESSION_CHANGED)

        /** 发码结果不确定的业务码（短信可能已送达，共性第 16 条）：50401 依赖超时、50001 服务端错误。 */
        private val UNCERTAIN_CODES = setOf(50401, 50001)

        /** 短信登录的验证码错误、过期（[codeRefused]）。 */
        private val CODE_REFUSED = setOf(20002, 20003)

        /** 登录得到这些结果之后，已收到的验证码不能再用（BR-ID-05）。 */
        private val CODE_SPENT = setOf(LoginErrorMapper.STATE_CODE_EXPIRED, LoginErrorMapper.STATE_REGISTRATION_BLOCKED)

        private fun ceilSec(millis: Long): Int = if (millis <= 0) 0 else ((millis + MILLIS - 1) / MILLIS).toInt()

        private fun trace6(traceId: String?): String = traceId?.takeLast(TRACE_TAIL).orEmpty()

        /** 发码成功响应的 expires_in_sec（契约 SendSmsCodeData，BR-ID-05：300）；缺失或不合法按 300。 */
        private fun codeValiditySec(data: JsonObject): Int =
            (data["expires_in_sec"] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.intOrNull
                ?.takeIf { it in 1..MAX_CODE_VALIDITY_SEC } ?: CODE_VALIDITY_SEC

        private fun phoneInvalidData(): JsonObject =
            JsonObject(
                mapOf(
                    "fields" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(LoginErrorMapper.FIELD_PHONE))),
                    "reason" to JsonPrimitive(PhoneNumber.REASON_INVALID),
                ),
            )

        /** 受限会话作用域（守卫的会话状态用）。 */
        fun isRestricted(scope: String?): Boolean = scope == SessionScopeRaw.DELETION_ONLY
    }
}
