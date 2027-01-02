package com.couli.app.trade

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.AppRouting
import com.couli.core.config.AppEnvironment
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.config.EnvironmentSwitchCleanerRegistry
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.core.network.SessionIdentity
import com.couli.core.router.SessionState
import com.couli.core.tradejump.UnavailableBaichuan
import com.couli.feature.trade.ColdAuthResume
import com.couli.feature.trade.JumpPorts
import com.couli.feature.trade.PurchaseEnv
import com.couli.feature.trade.PurchasePendingOwner
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.UnavailableWebCodeAuthorizer
import com.couli.feature.trade.WebCodeCallback
import com.couli.feature.trade.WebCodeInbox
import com.couli.feature.trade.WebCodeOrphanGate
import com.couli.feature.trade.WebCodeOrphanStartup
import com.couli.feature.trade.webCodeAccountTag
import com.couli.feature.trade.webCodeStateSha256
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * FU-AND-TB-WEBCODE-B 测试：AppTrade 装配 orphan 处理器与冷启动恢复槽（设计稿 §3.1 WebCodeOrphanHandler 接线、§6.4、§6.5、§8）。
 * - 新增的构造参数都有缺省：照旧只传原有参数（UnavailableWebCodeAuthorizer）也能构造，回跳一律不提交；
 * - 接上尝试记录、收件箱、启动闸门后：无人认领的 Code → bindings（提交期间「正在确认」浮层）→ active：授权管理页再 load() 一次、有效待办登记恢复槽、
 *   发起页 [com.couli.feature.trade.OpenPurchaseController.claimColdAuthResume] 用待办里的 link_id 发 open；
 * - 退出登录（会话由已登录变为游客）或 [AppTrade.onSessionEnded]：清尝试记录、清空收件箱、作废恢复槽；
 * - 切换环境（D10-3690 口径 (7)，同 N-22 clearForEnvironmentSwitch）：登记进清理表后，清理时清空收件箱、作废恢复槽。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class AppTradeWebCodeOrphanWiringTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private class Call(
        val call: ApiCall,
        val result: CompletableDeferred<ApiResult>,
    )

    private val calls = mutableListOf<Call>()

    private val api =
        object : PageApi {
            override suspend fun send(call: ApiCall): ApiResult {
                val pending = Call(call, CompletableDeferred())
                calls += pending
                return pending.result.await()
            }

            override fun cancelOwned(owner: CallOwnership) = Unit

            override fun epochs(): CallEpochs = CallEpochs(0, 0)
        }

    private val ports =
        object : JumpPorts {
            override fun installed(platform: String): String = "unknown"

            override fun launchApp(
                type: String,
                value: String,
            ): Boolean = false

            override fun openBrowser(url: String): Boolean = true

            override fun copy(text: String): Boolean = true
        }

    /** 此刻的会员与第几次登录。 */
    private var user: String? = USER
    private var login = 1L

    private val attempts = TaggedWebCodeAttempts()
    private val inbox = WebCodeInbox()

    @After fun close() = scope.cancel()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun ops(): List<String> = calls.map { it.call.operationId }

    private fun count(op: String): Int = calls.count { it.call.operationId == op }

    private fun succeed(
        call: Call,
        data: String,
    ) = call.result.complete(ApiResult.Success(Json.parseToJsonElement(data), "trace-1", call.call.idempotencyKey))

    private fun routing(): AppRouting {
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.CLEANED_AND_RECORDED }.also { it.settleAtStartup() }
        return AppRouting(context, gate).also {
            it.session.value = SessionState.LOGGED_IN
            idle()
        }
    }

    /** 只传原有参数（与 AppTradeHeldResumeTest 等十几个旧测试同样的构造）。 */
    private fun legacyTrade(routing: AppRouting): AppTrade =
        AppTrade(
            api = api,
            store = null,
            routing = routing,
            tracker = Provider { error("not used") },
            baichuan = UnavailableBaichuan(),
            webCode = UnavailableWebCodeAuthorizer,
            ports = ports,
        )

    private fun trade(routing: AppRouting): AppTrade =
        AppTrade(
            api = api,
            store = null,
            routing = routing,
            tracker = Provider { error("not used") },
            baichuan = UnavailableBaichuan(),
            webCode = UnavailableWebCodeAuthorizer,
            ports = ports,
            sessionAccount = { user },
            sessionIdentity = { identity() },
            webCodeAttempts = attempts,
            webCodeInbox = inbox,
            webCodeGate = WebCodeOrphanGate { WebCodeOrphanStartup.READY },
            processStartedAtMillis = PROCESS_START,
        )

    private fun identity() = SessionIdentity(known = true, account = user, loginEpoch = login, partition = "fixture-login-$login")

    /** 此刻这次登录登记的淘宝授权待办。 */
    private fun authPending(): JsonObject = PurchasePendingOwner.stamp(obj(AUTH_PENDING), identity())

    private fun env(trade: AppTrade): PurchaseEnv =
        object : PurchaseEnv {
            override fun loggedIn(): Boolean = trade.loggedIn()

            override fun account(): String? = trade.account()

            override fun identity(): SessionIdentity = trade.identity()

            override fun platformStatus(platform: String): String? = "on"

            override fun updateCard(
                target: JsonObject,
                transform: (JsonObject) -> JsonObject,
            ) = Unit

            override fun open(
                route: String,
                params: JsonObject,
            ) = Unit

            override fun refetchCard(
                target: JsonObject,
                merge: (JsonObject, JsonObject) -> JsonObject,
            ) = Unit
        }

    /** 冷启动回跳的尝试记录：发起于本进程启动之前、当前账号，由此刻等着的那条待办发起（没有待办就没有）。 */
    private fun coldAttempt(trade: AppTrade? = null) {
        val purchase = trade?.pending?.peek()?.let(PurchasePendingOwner::purchaseOf)
        attempts.record(STATE, PROCESS_START - 1_000L, webCodeAccountTag(USER), purchase)
    }

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun t01_legacyConstructionStillWorksAndNeverSubmits() {
        val trade = legacyTrade(routing())
        assertNotNull("恢复槽已装配", trade.coldResume)
        assertNotNull("绑定变化信号已装配", trade.bindingChanges)
        trade.onUnclaimedWebCode(WebCodeCallback.Code(CODE, STATE))
        idle()
        assertTrue("缺省装配（没有尝试记录、闸门保守）：不发任何请求：${ops()}", calls.isEmpty())
        assertFalse(trade.webCodeOverlay.value.confirming)
    }

    @Test
    fun t02_anUnclaimedCodeSubmitsBindingsBehindTheConfirmingOverlay() {
        val trade = trade(routing())
        coldAttempt()
        trade.onUnclaimedWebCode(WebCodeCallback.Code(CODE, STATE))
        idle()
        assertEquals("提交 bindings 一次：${ops()}", 1, count(TradeOperations.BIND_UNION))
        val body = obj(calls.single().call.body!!)
        assertEquals("请求体恰好三项", setOf("state", "auth_method", "code"), body.keys)
        assertTrue("提交期间显示「正在确认」浮层", trade.webCodeOverlay.value.confirming)
        succeed(calls.single(), ACTIVE)
        idle()
        assertFalse("结束后浮层消失", trade.webCodeOverlay.value.confirming)
        assertEquals(
            "没有购买待办：只提示再点一次",
            "auth.taobao.completed_tap_again",
            trade.webCodeOverlay.value.toast
                ?.key,
        )
        trade.consumeWebCodeToast()
        assertNull("提示可消费", trade.webCodeOverlay.value.toast)
        assertEquals("不重放 open", 0, count(TradeOperations.OPEN_LINK))
    }

    @Test
    fun t03_aSuccessfulOrphanBindingReloadsAnOpenAuthManagePage() {
        val trade = trade(routing())
        val page = trade.authManageController(scope)
        page.load()
        idle()
        succeed(calls.last(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
        idle()
        coldAttempt()
        trade.onUnclaimedWebCode(WebCodeCallback.Code(CODE, STATE))
        idle()
        assertEquals("无人认领的 Code 提交 bindings：${ops()}", 1, count(TradeOperations.BIND_UNION))
        succeed(calls.last { it.call.operationId == TradeOperations.BIND_UNION }, ACTIVE)
        idle()
        assertEquals("授权管理页收到绑定变化，再 load() 一次", 2, count(TradeOperations.LIST_UNION_BINDINGS))
        assertEquals("不重放 open", 0, count(TradeOperations.OPEN_LINK))
    }

    @Test
    fun t04_aValidPendingBecomesAResumeTicketThatAPurchasePageClaims() {
        val trade = trade(routing())
        assertTrue(
            "登记淘宝授权待办（Router 的同一份记录）",
            trade.pending.register(authPending()),
        )
        coldAttempt(trade)
        trade.onUnclaimedWebCode(WebCodeCallback.Code(CODE, STATE))
        idle()
        assertEquals("无人认领的 Code 提交 bindings：${ops()}", 1, count(TradeOperations.BIND_UNION))
        succeed(calls.single(), ACTIVE)
        idle()
        val ticket = trade.coldResume.peek()
        assertNotNull("有效待办：登记恢复槽", ticket)
        assertEquals("link-old", ticket!!.linkId)
        val controller = trade.purchaseController(env(trade), scope)
        val card =
            obj("""{"card_id":"c1","product_key":"tb:1","platform":"taobao","title":"milk","link_id":"link-new","availability":"ok"}""")
        assertTrue("同一次登录：发起页认领（AppTrade 把恢复槽交给了执行器）", controller.claimColdAuthResume(card))
        assertFalse("只认领一次", controller.claimColdAuthResume(card))
        idle()
        assertEquals("只发一次 open", 1, count(TradeOperations.OPEN_LINK))
        val open = calls.lastOrNull { it.call.operationId == TradeOperations.OPEN_LINK }
        assertNotNull("发一次 open", open)
        assertEquals("open 的是待办里的 link_id", mapOf("link_id" to "link-old"), open!!.call.pathParams)
        assertEquals("以登记时的会员发", USER, open.call.expectedAccount)
        assertNull("认领时删掉购买待办", trade.pending.peek())
        trade.release(controller)
    }

    /** 会话一直是已登录（AppTrade 看不到游客状态），人却已经换了。 */
    private fun theTicketIsNotForWhoeverIsSignedInNow(
        whileBinding: Boolean,
        dropPending: Boolean,
        change: () -> Unit,
    ) {
        val trade = trade(routing())
        trade.pending.register(authPending())
        coldAttempt(trade)
        trade.onUnclaimedWebCode(WebCodeCallback.Code(CODE, STATE))
        idle()
        assertEquals("前提：提交 bindings", 1, count(TradeOperations.BIND_UNION))
        if (whileBinding) change()
        succeed(calls.single(), ACTIVE)
        idle()
        if (!whileBinding) {
            assertNotNull("前提：登记了恢复槽", trade.coldResume.peek())
            change()
        }
        if (dropPending) trade.pending.clear()
        val controller = trade.purchaseController(env(trade), scope)
        val card =
            obj("""{"card_id":"c1","product_key":"tb:1","platform":"taobao","title":"milk","link_id":"link-new","availability":"ok"}""")
        assertFalse("不认领别的登录留下的票", controller.claimColdAuthResume(card))
        idle()
        assertEquals("没有本人点击就不发 open：${ops()}", 0, count(TradeOperations.OPEN_LINK))
        assertNull("票作废", trade.coldResume.peek())
        trade.release(controller)
    }

    private fun switchAccount() {
        user = "user-2"
        login += 1
    }

    @Test
    fun t04b_anAccountSwitchedInDirectlyDoesNotGetTheTicket() =
        theTicketIsNotForWhoeverIsSignedInNow(whileBinding = false, dropPending = false, change = ::switchAccount)

    @Test
    fun t04c_theTicketIsRefusedEvenWhenThePendingIsGone() =
        theTicketIsNotForWhoeverIsSignedInNow(whileBinding = false, dropPending = true, change = ::switchAccount)

    @Test
    fun t04d_signingInAgainAsTheSameMemberDoesNotKeepTheTicket() =
        theTicketIsNotForWhoeverIsSignedInNow(whileBinding = false, dropPending = false) { login += 1 }

    /** 提交 bindings 期间换了人：这次授权不是他的，票也不算在他头上。 */
    @Test
    fun t04e_anAccountSwitchedInWhileBindingDoesNotGetTheTicket() =
        theTicketIsNotForWhoeverIsSignedInNow(whileBinding = true, dropPending = false, change = ::switchAccount)

    @Test
    fun t05_loggingOutClearsTheAttemptTheInboxAndTheResumeTicket() {
        val routing = routing()
        val trade = trade(routing)
        coldAttempt()
        inbox.deliver(WebCodeCallback.Code(CODE, STATE))
        trade.coldResume.offer(ColdAuthResume.Ticket("link-old", "tb:1", "taobao", Long.MAX_VALUE), authPending())
        routing.session.value = SessionState.GUEST
        idle()
        assertNull("退出登录：清尝试记录", attempts.current())
        val waiting = scope.async(start = CoroutineStart.UNDISPATCHED) { inbox.await(webCodeSha256(STATE)) }
        assertFalse("退出登录：收件箱已清空（等待拿不到旧回跳）", waiting.isCompleted)
        waiting.cancel()
        assertNull("退出登录：恢复槽作废", trade.coldResume.peek())
    }

    @Test
    fun t06_onSessionEndedClearsTheSameThingsForAnAccountSwitch() {
        val trade = trade(routing())
        coldAttempt()
        inbox.deliver(WebCodeCallback.Code(CODE, STATE))
        trade.onSessionEnded()
        assertNull("换账号：清尝试记录", attempts.current())
        val waiting = scope.async(start = CoroutineStart.UNDISPATCHED) { inbox.await(webCodeSha256(STATE)) }
        assertFalse("换账号：收件箱已清空", waiting.isCompleted)
        waiting.cancel()
    }

    @Test
    fun t07_anEnvironmentSwitchEmptiesTheInboxAndTheResumeSlot() {
        val trade = trade(routing())
        val cleaners = EnvironmentSwitchCleanerRegistry()
        trade.connectEnvironmentCleanup(cleaners)
        inbox.deliver(WebCodeCallback.Code(CODE, STATE))
        trade.coldResume.offer(ColdAuthResume.Ticket("link-old", "tb:1", "taobao", Long.MAX_VALUE), authPending())
        assertNotNull("前提：恢复槽里有票", trade.coldResume.peek())
        cleaners.cleanAll(AppEnvironment.TEST, AppEnvironment.STAGING)
        assertNull("切换环境：恢复槽作废", trade.coldResume.peek())
        assertNull("切换环境：收件箱已清空（下一轮取不到旧回跳）", inbox.takeUnclaimed(webCodeStateSha256(STATE)))
        val waiting = scope.async(start = CoroutineStart.UNDISPATCHED) { inbox.await(webCodeSha256(STATE)) }
        assertFalse("切换环境：等待者也拿不到旧回跳", waiting.isCompleted)
        waiting.cancel()
    }

    /** 评审 r1 F6：冷启动回跳的 bindings 返回 5xxxx → 浮层的提示带 traceId（界面据此显示 trace6，与购买页一致）；4xxxx 不带。 */
    @Test
    fun t08_aServerErrorToastCarriesTheTraceIdIntoTheOverlay() {
        val trade = trade(routing())
        listOf(50001 to "trace-5xx-1", 42901 to null).forEach { (code, expected) ->
            coldAttempt()
            trade.onUnclaimedWebCode(WebCodeCallback.Code(CODE, STATE))
            idle()
            val bind = calls.last { it.call.operationId == TradeOperations.BIND_UNION }
            val effect = ErrorEffect(code, ErrorEffectKind.PAGE_ACTION, ReplayMode.NONE, registerPending = false)
            bind.result.complete(ApiResult.Failure(code, "", JsonObject(emptyMap()), "trace-5xx-1", effect, bind.call.idempotencyKey))
            idle()
            val toast = trade.webCodeOverlay.value.toast
            assertNotNull("$code：有提示", toast)
            assertEquals("$code：提示里的 traceId", expected, toast!!.traceId)
            trade.consumeWebCodeToast()
        }
    }

    private companion object {
        const val USER = "user-1"
        const val STATE = "st_cold_1"
        const val CODE = "c0de_cold_1"
        const val AUTH_PENDING =
            """{"kind":"auth","link_id":"link-old","platform":"taobao","client_owner":"page-dead#1","product_key":"tb:1"}"""
        const val PROCESS_START = 1_000_000L
        const val ACTIVE = """{"platform":"taobao","status":"active"}"""
    }
}
