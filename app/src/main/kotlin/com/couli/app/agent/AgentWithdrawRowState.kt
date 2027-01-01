package com.couli.app.agent

import com.couli.core.agent.AgentCall
import com.couli.core.agent.AgentConsentPolicy
import com.couli.core.agent.AgentContractPort
import com.couli.core.agent.AgentErrorCodes
import com.couli.core.agent.AgentGate
import com.couli.core.agent.AgentHttpResult
import com.couli.core.agent.AgentIdentity
import com.couli.core.agent.AgentSendErrorPolicy
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 设置页【撤回 AI 服务同意】出不出（BR-AI-13 细则）。每次进设置页、设置页开着时换了归属，各查一次 getCurrentAgentSession：
 * - 查得到：已同意 → 出；AI 助手没对这个人开放（30501、10001、10005）、没同意（10004 且 consent_type=ai_third_party）→ 不出；
 * - 查不到（断网、超时、限流、5xx、别的答复）→ 照常出，不挡住撤回；本机已知没同意的（[denied]）除外；
 * - 不具备条件（[eligible]：基本模式、本机已知没开放）→ 不查也不出；
 * - 身份正在变（[sendable] 为 false：退出登录、撤回的请求还没落定）→ 先不查，落定后的 [sync] 再查。没真正发出去的不算查过。
 * 结果回来之前沿用同一归属上一次的结果，没有就先不出。查询结果只管这一行：不弹 AI 同意、不导航、不提示，不记成「AI 同意失效」，也不解除它（AI 页照旧等本机
 * 重新同意）；限流与强更是全 App 共用的事实，照常结算。结果按归属核对，换了归属的一律丢弃。只在主线程使用（[AgentCall] 的两个核对除外）。
 */
@Suppress("LongParameterList") // 归属、条件与出口逐项
internal class AgentWithdrawRowState(
    private val scope: CoroutineScope,
    /** 读取组的 Retry-After 闸门：禁用期内不查。 */
    private val gate: AgentGate,
    private val port: () -> AgentContractPort?,
    /** 此刻的归属键（不含页面实例）；读不出为 null。 */
    private val owner: () -> AgentIdentity?,
    private val eligible: () -> Boolean,
    /** 此刻能不能发查询（网络线程也会问）。 */
    private val sendable: () -> Boolean,
    private val forceUpdate: () -> Unit,
) {
    private val mutable = MutableStateFlow(false)
    val shown: StateFlow<Boolean> = mutable.asStateFlow()

    /** 正开着的设置页个数（页面与行各登记一次）。 */
    private var open = 0

    /** 这次进设置页已经为谁查过。 */
    private var asked: AgentIdentity? = null
    private var serial = 0L
    private var answer: Pair<AgentIdentity, Boolean>? = null

    /** 取消正在路上的那次查询。 */
    private var abort: () -> Unit = {}

    /** 本机已知没同意 AI 服务的归属（在本机撤回成功、AI 助手答过没同意）；之后查到已同意、在本机重新同意才解除。 */
    private var denied: AgentIdentity? = null

    /** 设置主页面这一次显示的许可（共性第 24 条）：进内部子页、离开设置页即作废；撤回的结果只在它还有效时提示、打开前置页。 */
    var page: AtomicBoolean? = null

    fun enter() {
        open += 1
        if (open == 1) asked = null
        sync()
    }

    fun leave() {
        open -= 1
    }

    /** 身份、隐私、配置变化后同步（[AppAgent.sync]）。 */
    fun sync() {
        val now = owner()
        if (asked != null && asked != now) {
            abort()
            asked = null
        }
        val due = open > 0 && asked != now && sendable()
        if (now != null && due && eligible()) {
            asked = now
            ask(now)
        }
        publish()
    }

    /** 撤回成功（归属已换成撤回后的 AI 同意世代）：不再出，也不用再查。 */
    fun onWithdrawn() {
        onDenied()
        asked = denied
    }

    /** AI 助手答此刻的归属没同意：马上收起，更早发出的查询不再算数；下次进设置页照常查。 */
    fun onDenied() {
        serial += 1
        denied = owner()
        answer = denied?.let { it to false }
        publish()
    }

    /** 这个归属记录成功了 AI 同意；更早发出的查询不再算数。 */
    fun onAgreed(by: AgentIdentity) {
        serial += 1
        if (denied == by) denied = null
        answer = by to true
        publish()
    }

    private fun publish() {
        val now = owner()
        mutable.value = now != null && eligible() && answer?.let { it.first == now && it.second } == true
    }

    private fun ask(by: AgentIdentity) {
        val contract = port()
        // 会员却读不出账号：不以匿名身份去查，按查不到处理
        val unreadable = by.member && by.account == null
        if (contract == null || gate.active || unreadable) return settle(by, AgentHttpResult.notSentResult())
        serial += 1
        val request = serial
        val still = { owner() == by }
        val held = AtomicBoolean(false)
        val call =
            AgentCall(
                identityKey = by,
                anonymous = !by.member,
                sendAllowed = {
                    val admitted = eligible() && sendable()
                    if (!admitted) held.set(true)
                    admitted && still() && !gate.active
                },
                owner = still,
                // 不挂页面归属：控制器作废不取消这次查询；「AI 同意失效」只拦 AI 页自己的请求，不拦它，所以准入由上面自己核对
                pageOwned = false,
                onAbortable = { abort = it },
            )
        scope.launch {
            val result = contract.currentSession(call)
            if (request != serial || !still()) return@launch
            if (result.notSent && held.get()) {
                asked = null
                sync()
            } else {
                settle(by, result)
            }
        }
    }

    private fun settle(
        by: AgentIdentity,
        result: AgentHttpResult,
    ) {
        if (result.code == AgentErrorCodes.RATE_LIMITED) gate.start(AgentSendErrorPolicy.retryAfterMs(result.retryAfter))
        if (result.code == AgentErrorCodes.FORCE_UPDATE) forceUpdate()
        if (result.ok) denied = null
        answer = by to (agreed(result) ?: (denied != by))
        publish()
    }

    /** 此刻是不是「对这个人开放、而且已同意」；null = 查不到。 */
    private fun agreed(result: AgentHttpResult): Boolean? =
        when {
            result.ok -> true
            result.code in NOT_OPEN || AgentConsentPolicy.shows(result.code, result.consentType) -> false
            else -> null
        }

    private companion object {
        val NOT_OPEN = setOf(AgentErrorCodes.UNAVAILABLE, AgentErrorCodes.LOGIN, AgentErrorCodes.BIND_PHONE)
    }
}
