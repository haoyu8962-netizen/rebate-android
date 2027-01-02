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
import com.couli.feature.trade.JumpPorts
import com.couli.feature.trade.PurchaseEnv
import com.couli.feature.trade.PurchasePending
import com.couli.feature.trade.PurchasePendingOwner
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.UnavailableWebCodeAuthorizer
import com.couli.feature.trade.WebCodeCallback
import com.couli.feature.trade.WebCodeInbox
import com.couli.feature.trade.WebCodeOrphanGate
import com.couli.feature.trade.WebCodeOrphanStartup
import com.couli.feature.trade.webCodeAccountTag
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
 * 购买去授权、App 被系统回收、授权回来：落盘的购买待办只给登记它的那一次登录（BR-ID-10、BR-ID-17）。真实的购买执行器登记待办、真实的 Router
 * 本地记录、真实的回跳处理；「新进程」是同一份本地存储上重新构造的一套。切换环境之后到的授权结果不告诉任何人。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class AppTradePurchaseOwnerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private class Call(
        val call: ApiCall,
        val result: CompletableDeferred<ApiResult>,
    )

    private val calls = mutableListOf<Call>()
    private var epochs = CallEpochs(0, 0)
    private val api =
        object : PageApi {
            override suspend fun send(call: ApiCall): ApiResult = Call(call, CompletableDeferred()).also { calls += it }.result.await()

            override fun cancelOwned(owner: CallOwnership) = Unit

            override fun epochs(): CallEpochs = epochs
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
    private val attempts = TaggedWebCodeAttempts()
    private var who = A

    @After fun close() = scope.cancel()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun sent(operation: String) = calls.filter { it.call.operationId == operation }

    /** 一个进程：自己的路由、自己的购买接线，共用落盘的记录。 */
    private inner class Process {
        val routing =
            AppRouting(
                context,
                EnvironmentGate { EnvironmentStartupReconciler.Outcome.CLEANED_AND_RECORDED }.also { it.settleAtStartup() },
            ).also {
                it.session.value = SessionState.LOGGED_IN
                idle()
            }
        var notified = 0
        val trade =
            AppTrade(
                api = api,
                store = null,
                routing = routing,
                tracker = Provider { error("not used") },
                baichuan = UnavailableBaichuan(),
                webCode = UnavailableWebCodeAuthorizer,
                ports = ports,
                sessionAccount = { who.account },
                sessionIdentity = { who },
                webCodeAttempts = attempts,
                webCodeInbox = WebCodeInbox(),
                webCodeGate = WebCodeOrphanGate { WebCodeOrphanStartup.READY },
                processStartedAtMillis = PROCESS_START,
            ).also { trade -> trade.bindingChanges.subscribe { notified += 1 } }
        val toast get() = trade.webCodeOverlay.value.toast
        private val env =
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

        fun page() = trade.purchaseController(env, scope)

        /** 此刻这次登录点购买、被要求先授权淘宝。 */
        fun buyNeedsAuthorisation() {
            page().buy(CARD, null)
            idle()
            needsAuthorisation(sent(TradeOperations.OPEN_LINK).single())
        }

        /** [open] 得到「先授权淘宝」。 */
        fun needsAuthorisation(open: Call) {
            val data = json("""{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["web_code"]}""")
            val effect = ErrorEffect(AUTH_REQUIRED, ErrorEffectKind.PAGE_ACTION, ReplayMode.NONE, registerPending = false)
            open.result.complete(ApiResult.Failure(AUTH_REQUIRED, "", data, "trace-1", effect, open.call.idempotencyKey))
            idle()
            assertNotNull("前提：登记了购买待办", trade.pending.peek())
        }

        /** 此刻这次登录自己发起过的授权回来了；有等着的待办就是它发起的。 */
        fun authorisationComesBack(callback: WebCodeCallback = WebCodeCallback.Code(CODE, STATE)) {
            val purchase = trade.pending.peek()?.let(PurchasePendingOwner::purchaseOf)
            attempts.record(STATE, PROCESS_START - 1_000L, webCodeAccountTag(checkNotNull(who.account)), purchase)
            trade.onUnclaimedWebCode(callback)
            idle()
        }

        fun bound() {
            val bind = sent(TradeOperations.BIND_UNION).single()
            bind.result.complete(ApiResult.Success(json(ACTIVE), "trace-1", bind.call.idempotencyKey))
            idle()
        }

        /** 现在打开同一件商品：不会自己接着买。 */
        fun assertNotResumed(opens: Int) {
            assertNull("不留恢复票", trade.coldResume.peek())
            assertFalse("不认领", page().claimColdAuthResume(CARD))
            idle()
            assertEquals("不发 open", opens, sent(TradeOperations.OPEN_LINK).size)
            assertNull("待办丢弃", trade.pending.peek())
        }
    }

    /** [now] 是重启之后的登录：[A] 的购买不接着买，只告诉现在的人授权完成了、再点一次。 */
    private fun thePurchaseIsNotResumedFor(now: SessionIdentity) {
        Process().buyNeedsAuthorisation()
        who = now
        val restarted = Process()
        assertNotNull("前提：待办还在本地", restarted.trade.pending.peek())
        restarted.authorisationComesBack()
        restarted.bound()
        restarted.assertNotResumed(opens = 1)
        assertEquals("auth.taobao.completed_tap_again", restarted.toast?.key)
        assertEquals("授权状态照常更新", 1, restarted.notified)
    }

    @Test
    fun anotherMemberDoesNotResumeThePurchase() = thePurchaseIsNotResumedFor(B)

    /** 重启之后本进程的登录序号从头数，可能恰好相同；持久化的登录世代不同就不是同一次登录。 */
    @Test
    fun signingInAgainDoesNotResumeThePurchase() = thePurchaseIsNotResumedFor(A.copy(partition = "fixture-login-2"))

    /** 冷启动回来的凭证只以发起授权的那个会员交出（03 §4.2「固定账号核对」）。 */
    @Test
    fun theBindingIsPinnedToTheMember() {
        Process().authorisationComesBack()
        assertEquals(listOf(MEMBER_A), sent(TradeOperations.BIND_UNION).map { it.call.expectedAccount })
    }

    @Test
    fun theSameLoginResumesThePurchaseOnceAfterARestart() {
        Process().buyNeedsAuthorisation()
        who = A.copy(loginEpoch = 0L)
        val restarted = Process()
        restarted.authorisationComesBack()
        restarted.bound()
        val page = restarted.page()
        assertTrue("同一次登录：认领", page.claimColdAuthResume(CARD))
        assertFalse("只认领一次", page.claimColdAuthResume(CARD))
        idle()
        val (first, again) = sent(TradeOperations.OPEN_LINK).map { it.call }
        assertEquals("同一个 link", first.pathParams, again.pathParams)
        assertEquals("以登记时的会员发", MEMBER_A, again.expectedAccount)
        assertTrue("新的幂等键", first.idempotencyKey != again.idempotencyKey)
        assertNull("待办用掉", restarted.trade.pending.peek())
    }

    /**
     * 重启后授权回来、还在确认的时候，用户刚点的另一件商品也要授权：之前那次的结果不动它、不拿它去买，只提示再点一次。
     */
    @Test
    fun aResultDoesNotTouchThePurchaseStartedInTheMeantime() {
        Process().buyNeedsAuthorisation()
        who = A.copy(loginEpoch = 0L)
        val restarted = Process()
        val page = restarted.page()
        page.buy(OTHER_CARD, null)
        idle()
        restarted.authorisationComesBack()
        restarted.needsAuthorisation(sent(TradeOperations.OPEN_LINK).last())
        val waiting = restarted.trade.pending.peek()
        assertEquals("前提：现在等着的是另一件", OTHER_CARD["link_id"], waiting?.get("link_id"))
        restarted.bound()
        assertNull("不留恢复票", restarted.trade.coldResume.peek())
        assertEquals("另一件的待办不动", waiting, restarted.trade.pending.peek())
        assertEquals("auth.taobao.completed_tap_again", restarted.toast?.key)
        assertEquals("授权状态照常更新", 1, restarted.notified)
        assertEquals("没有再发 open", 2, sent(TradeOperations.OPEN_LINK).size)
    }

    /** 等着接着买的时候，用户在另一页又点了同一件、还要再授权一次：旧的那张票不再用，新的待办留给那一页。 */
    @Test
    fun aTicketIsNotUsedOnceTheSameProductIsBoughtAgain() {
        Process().buyNeedsAuthorisation()
        who = A.copy(loginEpoch = 0L)
        val restarted = Process()
        restarted.authorisationComesBack()
        restarted.bound()
        assertNotNull("前提：等着接着买", restarted.trade.coldResume.peek())
        val detail = restarted.page()
        restarted.page().buy(CARD, null)
        idle()
        restarted.needsAuthorisation(sent(TradeOperations.OPEN_LINK).last())
        val waiting = restarted.trade.pending.peek()
        assertFalse("不认领", detail.claimColdAuthResume(CARD))
        idle()
        assertEquals("没有再发 open", 2, sent(TradeOperations.OPEN_LINK).size)
        assertEquals("新的待办不动", waiting, restarted.trade.pending.peek())
    }

    /** B 自己的授权没完成：A 留下的购买丢弃，不对 B 说「没完成授权」。 */
    @Test
    fun anIncompleteAuthorisationOfAnotherMemberSaysNothing() {
        Process().buyNeedsAuthorisation()
        who = B
        val restarted = Process()
        restarted.authorisationComesBack(WebCodeCallback.Incomplete(STATE))
        assertNull("不提示", restarted.toast)
        restarted.assertNotResumed(opens = 1)
    }

    /** 旧版本落盘的待办没有归属：丢弃，不接着买，也不崩溃。 */
    @Test
    fun aPendingWithoutAnOwnerIsDropped() {
        val process = Process()
        assertTrue("前提：写进本地记录", process.routing.router.registerAction(PurchasePending.ACTION, json(LEGACY_PENDING)))
        process.authorisationComesBack()
        process.bound()
        process.assertNotResumed(opens = 0)
        assertEquals("auth.taobao.completed_tap_again", process.toast?.key)
    }

    /** 提交之后切换了环境：结果属于旧环境那套服务器，不提示、不更新授权状态、不接着买。 */
    private fun aResultAfterAnEnvironmentSwitchSaysNothing(result: ApiResult) {
        val process = Process()
        val cleaners = EnvironmentSwitchCleanerRegistry()
        process.trade.connectEnvironmentCleanup(cleaners)
        process.buyNeedsAuthorisation()
        process.authorisationComesBack()
        assertTrue("前提：正在确认", process.trade.webCodeOverlay.value.confirming)
        epochs = CallEpochs(0, 1)
        cleaners.cleanAll(AppEnvironment.TEST, AppEnvironment.STAGING)
        sent(TradeOperations.BIND_UNION).single().result.complete(result)
        idle()
        assertFalse("浮层已收起", process.trade.webCodeOverlay.value.confirming)
        assertNull("不提示", process.toast)
        assertEquals("不通知授权变化", 0, process.notified)
        assertNull("不留恢复票", process.trade.coldResume.peek())
    }

    @Test
    fun aBindingConfirmedAfterAnEnvironmentSwitchSaysNothing() =
        aResultAfterAnEnvironmentSwitchSaysNothing(ApiResult.Success(json(ACTIVE), "trace-1", null))

    @Test
    fun aBindingFailedAfterAnEnvironmentSwitchSaysNothing() =
        aResultAfterAnEnvironmentSwitchSaysNothing(ApiResult.TransportFailure("disconnect", null, null, false))

    private companion object {
        const val MEMBER_A = "fixture-member-a"
        const val STATE = "st_cold_1"
        const val CODE = "c0de_cold_1"
        const val PROCESS_START = 1_000_000L
        const val AUTH_REQUIRED = 30101
        const val ACTIVE = """{"platform":"taobao","status":"active"}"""
        const val LEGACY_PENDING =
            """{"kind":"auth","link_id":"link-1","platform":"taobao","client_owner":"page-dead#1","product_key":"tb:1"}"""
        val A = SessionIdentity(known = true, account = MEMBER_A, loginEpoch = 1L, partition = "fixture-login-1")
        val B = SessionIdentity(known = true, account = "fixture-member-b", loginEpoch = 1L, partition = "fixture-login-2")
        val CARD =
            json("""{"card_id":"c1","product_key":"tb:1","platform":"taobao","title":"milk","link_id":"link-1","availability":"ok"}""")
        val OTHER_CARD =
            json("""{"card_id":"c2","product_key":"tb:2","platform":"taobao","title":"tea","link_id":"link-2","availability":"ok"}""")

        fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    }
}
