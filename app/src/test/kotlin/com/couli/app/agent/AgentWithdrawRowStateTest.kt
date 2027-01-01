package com.couli.app.agent

import com.couli.core.agent.AgentCall
import com.couli.core.agent.AgentContractPort
import com.couli.core.agent.AgentErrorCodes
import com.couli.core.agent.AgentHttpResult
import com.couli.core.agent.AgentIdentity
import com.couli.core.agent.AgentJson
import com.couli.core.agent.AgentRateGate
import com.couli.core.network.CallEpochs
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 【撤回 AI 服务同意】出不出的状态（BR-AI-13 细则），只补真实设置页用例（AgentWithdrawRowShownTest）没有走到的时刻：结果回来之前、设置页开着时条件变了、
 * 撤回之后查不到、撤回之后又同意、会员读不出账号。
 */
class AgentWithdrawRowStateTest {
    private var identity = identity()
    private var eligible = true
    private var sendable = true
    private var now = 0L
    private var forced = 0
    private val port = FakePort()
    private val gate = AgentRateGate({ now }, { identity })
    private val state =
        AgentWithdrawRowState(CoroutineScope(Dispatchers.Unconfined), gate, { port }, { identity }, { eligible }, { sendable }, {
            forced +=
                1
        })
    private val shown get() = state.shown.value

    @Test
    fun nothingShowsUntilTheFirstAnswer() {
        state.enter()
        assertEquals(1, port.asked.size)
        assertFalse("结果没回来：先不出", shown)
        port.answer(AgentHttpResult.network())
        assertTrue("查不到：出", shown)
    }

    @Test
    fun theLastAnswerStaysWhileAskingAgain() {
        state.enter()
        port.answer(ok())
        state.leave()
        state.enter()
        assertEquals("再进再查", 2, port.asked.size)
        assertTrue("同一归属沿用上一次的结果，不闪", shown)
        port.answer(failure(AgentErrorCodes.UNAVAILABLE))
        assertFalse(shown)
    }

    @Test
    fun anEarlierAnswerDoesNotReplaceALaterOne() {
        state.enter()
        val first = port.asked.single()
        state.leave()
        state.enter()
        port.answer(ok())
        first.complete(failure(AgentErrorCodes.UNAVAILABLE))
        assertTrue("先发的后到：不算", shown)
    }

    @Test
    fun theRowFollowsTheConditionsWhileThePageIsOpen() {
        eligible = false
        state.enter()
        assertEquals("不具备条件：不查", 0, port.asked.size)
        eligible = true
        state.sync()
        assertEquals("具备了：查一次", 1, port.asked.size)
        port.answer(ok())
        assertTrue(shown)
        eligible = false
        state.sync()
        assertFalse("又不具备：马上收起", shown)
        eligible = true
        state.sync()
        assertEquals("同一次进入不重复查", 1, port.asked.size)
    }

    @Test
    fun aClosedPageDoesNotAsk() {
        state.sync()
        state.enter()
        port.answer(ok())
        state.leave()
        identity = identity(account = "b", epoch = 2)
        state.sync()
        assertEquals("设置页没开：换了归属也不查", 1, port.asked.size)
        assertFalse("上一个归属的结果不沿用", shown)
    }

    @Test
    fun changingTheOwnerDropsTheQueryInFlight() {
        state.enter()
        val old = identity
        identity = identity(account = "b", epoch = 2)
        state.sync()
        assertEquals("旧归属的查询取消", listOf<Any>(old), port.cancelled)
        assertEquals("按新归属重新查", 2, port.asked.size)
    }

    /** 身份正在变（退出登录、撤回还没落定）：先不查也不出；落定后查一次。 */
    @Test
    fun theQueryWaitsWhileTheIdentityIsChanging() {
        sendable = false
        state.enter()
        assertEquals(0, port.asked.size)
        assertFalse(shown)
        sendable = true
        state.sync()
        assertEquals(1, port.asked.size)
        port.answer(ok())
        assertTrue(shown)
    }

    /** 交出去之后、写出之前身份开始变，没真正发出去：不当成查不到，落定后再查一次。 */
    @Test
    fun aQueryHeldBackBeforeItWasWrittenIsAskedAgain() {
        state.enter()
        sendable = false
        assertFalse("写出前核对：不放行", port.calls.last().sendAllowed())
        port.answer(AgentHttpResult.notSentResult())
        assertFalse("不当成查不到", shown)
        assertEquals("还在变：不查", 1, port.asked.size)
        sendable = true
        state.sync()
        assertEquals("落定后再查", 2, port.asked.size)
        port.answer(failure(AgentErrorCodes.CONSENT, consentType = AgentErrorCodes.CONSENT_AI))
        assertFalse(shown)
    }

    /** 设置页开着时 AI 助手答了没同意：马上收起，更早发出的查询不算；下次进来查到已同意才出。 */
    @Test
    fun beingToldThereIsNoConsentHidesTheRowUntilAnAnswerSaysOtherwise() {
        state.enter()
        port.answer(ok())
        state.leave()
        state.enter()
        state.onDenied()
        assertFalse(shown)
        port.answer(ok())
        assertFalse("更早发出的查询不算", shown)
        state.leave()
        state.enter()
        port.answer(AgentHttpResult.network())
        assertFalse("查不到：不出", shown)
        state.leave()
        state.enter()
        port.answer(ok())
        assertTrue("查到已同意：出", shown)
        state.leave()
        state.enter()
        port.answer(AgentHttpResult.network())
        assertTrue("之后查不到：照常出", shown)
    }

    /** 撤回成功后再进设置页而查不到：本机知道刚撤回，不再出；查到已同意（在别处又同意了）才出。 */
    @Test
    fun afterAWithdrawalOnlyAnAnswerBringsTheRowBack() {
        state.enter()
        port.answer(ok())
        identity = identity(consent = 1)
        state.onWithdrawn()
        state.sync()
        assertFalse(shown)
        assertEquals("撤回后不用再查", 1, port.asked.size)
        state.leave()
        state.enter()
        port.answer(AgentHttpResult.network())
        assertFalse("查不到：刚撤回，仍不出", shown)
        state.leave()
        state.enter()
        port.answer(ok())
        assertTrue("查到已同意：出", shown)
    }

    @Test
    fun agreeingAgainOnThisDeviceBringsTheRowBack() {
        identity = identity(consent = 1)
        state.onWithdrawn()
        state.onAgreed(identity)
        assertTrue(shown)
        state.enter()
        port.answer(AgentHttpResult.network())
        assertTrue("查不到：照常出", shown)
    }

    /** 同意之前发出的查询，同意之后才说「没同意」或「没开放」：不算。 */
    @Test
    fun anAnswerAskedBeforeAgreeingDoesNotHideTheRow() {
        val notAgreed = failure(AgentErrorCodes.CONSENT, consentType = AgentErrorCodes.CONSENT_AI)
        for (late in listOf(notAgreed, failure(AgentErrorCodes.UNAVAILABLE))) {
            state.enter()
            state.onAgreed(identity)
            port.answer(late)
            assertTrue("${late.code}", shown)
            state.leave()
        }
    }

    /** 会员却读不出账号：不以匿名身份去查，按查不到处理。 */
    @Test
    fun aMemberWithoutAReadableAccountIsNotAskedAnonymously() {
        identity = identity(account = null)
        state.enter()
        assertEquals(0, port.asked.size)
        assertTrue(shown)
    }

    /** 限流与强更是全 App 共用的事实：照常结算，这一行照常出。 */
    @Test
    fun sharedFactsAreStillSettled() {
        state.enter()
        port.answer(failure(AgentErrorCodes.RATE_LIMITED, retryAfter = "3"))
        assertTrue(shown)
        assertTrue("读取组禁用", gate.active)
        now += 3_000
        state.leave()
        state.enter()
        assertEquals("禁用期过了再查", 2, port.asked.size)
        port.answer(failure(AgentErrorCodes.FORCE_UPDATE))
        assertEquals("进强更一次", 1, forced)
        assertTrue(shown)
    }

    private fun identity(
        account: String? = "a",
        epoch: Long = 1,
        consent: Long = 0,
    ) = AgentIdentity("test", AgentIdentity.MEMBER, account, epoch, CallEpochs(0, 0), consent, 0)

    private fun ok() = AgentHttpResult(true, 200, 0, "", AgentJson.EMPTY, "", null)

    private fun failure(
        code: Int,
        retryAfter: String? = null,
        consentType: String = "",
    ) = AgentHttpResult(false, 200, code, "", JsonObject(mapOf("consent_type" to JsonPrimitive(consentType))), "", retryAfter)

    /** 只实现取当前会话；别的操作一旦被调用就报错。 */
    private class FakePort : AgentContractPort by unused() {
        val asked = mutableListOf<CompletableDeferred<AgentHttpResult>>()
        val calls = mutableListOf<AgentCall>()
        val cancelled = mutableListOf<Any>()

        override suspend fun currentSession(call: AgentCall): AgentHttpResult {
            calls += call
            call.onAbortable?.invoke { cancelled += call.identityKey }
            return CompletableDeferred<AgentHttpResult>().also { asked += it }.await()
        }

        fun answer(result: AgentHttpResult) {
            asked.last().complete(result)
        }
    }

    private companion object {
        fun unused(): AgentContractPort =
            Proxy.newProxyInstance(AgentContractPort::class.java.classLoader, arrayOf(AgentContractPort::class.java)) { _, method, _ ->
                error("不该调用 ${method.name}")
            } as AgentContractPort
    }
}
