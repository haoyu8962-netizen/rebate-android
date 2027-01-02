package com.couli.app.trade

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.AppRouting
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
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
import com.couli.feature.trade.OpenPurchaseController
import com.couli.feature.trade.PurchaseEnv
import com.couli.feature.trade.TradeOperations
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
 * 打开淘宝网页授权之后 App 被系统回收，授权回来时只接着走发起它的那一次购买（BR-ID-10、BR-ID-17）；别的购买不自动买、不删，授权照常完成，提示再点一次。
 * 真实的购买执行器、授权管理页、网页授权器、尝试记录与 Router 本地记录，只替换网络与浏览器；「新进程」是同一份本地存储上重新构造的一套。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class AppTradeAuthStarterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences("webcode-starter-test", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private class Call(
        val call: ApiCall,
        val result: CompletableDeferred<ApiResult>,
    )

    private val calls = mutableListOf<Call>()
    private val api =
        object : PageApi {
            override suspend fun send(call: ApiCall): ApiResult = Call(call, CompletableDeferred()).also { calls += it }.result.await()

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
    private var who = MEMBER

    @After fun close() = scope.cancel()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun sent(operation: String) = calls.filter { it.call.operationId == operation }

    private fun Call.succeed(data: String) {
        result.complete(ApiResult.Success(json(data), "trace-1", call.idempotencyKey))
        idle()
    }

    private fun Call.fail(
        code: Int,
        data: String = "{}",
    ) {
        val effect = ErrorEffect(code, ErrorEffectKind.PAGE_ACTION, ReplayMode.NONE, registerPending = false)
        result.complete(ApiResult.Failure(code, "", json(data), "trace-1", effect, call.idempotencyKey))
        idle()
    }

    /** 一个进程：自己的路由、收件箱与购买接线，共用落盘的记录。 */
    private inner class Process(
        startedAt: Long,
    ) {
        private val routing =
            AppRouting(
                context,
                EnvironmentGate { EnvironmentStartupReconciler.Outcome.CLEANED_AND_RECORDED }.also { it.settleAtStartup() },
            ).also {
                it.session.value = SessionState.LOGGED_IN
                idle()
            }
        private val inbox = WebCodeInbox()
        private val attempts = SharedPreferencesWebCodeAttempts(prefs)
        private val browser = RecordingLauncher()
        private val returns = TestReturnSignal()
        val trade =
            AppTrade(
                api = api,
                store = null,
                routing = routing,
                tracker = Provider { error("not used") },
                baichuan = UnavailableBaichuan(),
                webCode =
                    BrowserWebCodeAuthorizer(
                        launcher = browser,
                        inbox = inbox,
                        attempts = attempts,
                        returns = returns,
                        clock = { startedAt + 1_000L },
                        accountTag = { who.account?.let(::webCodeAccountTag) },
                    ),
                ports = ports,
                sessionAccount = { who.account },
                sessionIdentity = { who },
                webCodeAttempts = attempts,
                webCodeInbox = inbox,
                webCodeGate = WebCodeOrphanGate { WebCodeOrphanStartup.READY },
                processStartedAtMillis = startedAt,
            )
        val toast get() =
            trade.webCodeOverlay.value.toast
                ?.key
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

        fun page(): OpenPurchaseController = trade.purchaseController(env, scope)

        /** 在新的一页点购买 [card]，被要求先授权淘宝；还没点【去授权】。 */
        fun buyNeedsAuthorisation(
            card: JsonObject,
            state: String,
        ): OpenPurchaseController {
            val page = page()
            page.buy(card, null)
            idle()
            sent(TradeOperations.OPEN_LINK).last().fail(AUTH_REQUIRED, authContext(state))
            assertEquals("前提：等着的是这次购买", card["link_id"], trade.pending.peek()?.get("link_id"))
            return page
        }

        /** 点【去授权】，打开了淘宝网页授权。 */
        fun goToTaobao(page: OpenPurchaseController) {
            page.authorize()
            idle()
            assertOpened()
        }

        /** 授权管理页点淘宝的【去授权】，打开了淘宝网页授权。 */
        fun goToTaobaoFromAuthManage(state: String) {
            val manage = trade.authManageController(scope)
            manage.load()
            idle()
            sent(TradeOperations.LIST_UNION_BINDINGS).last().succeed("""{"items":[{"platform":"taobao","status":"unbound"}]}""")
            manage.authorize("taobao")
            idle()
            sent(TradeOperations.GET_UNION_AUTH_URL).last().succeed(authContext(state))
            assertOpened()
        }

        private fun assertOpened() = assertEquals("前提：打开一次网页授权", 1, browser.opened.size)

        /** 没授权完就切回凑狸；浏览器里的授权页还留着。 */
        fun returnWithoutFinishing(page: OpenPurchaseController) {
            returns.stopped()
            page.onBackground()
            idle()
            page.onForeground()
            returns.started()
            idle()
            assertNull("前提：这次购买已经放下", trade.pending.peek())
            page.dismissDialog()
        }

        fun comeBack(callback: WebCodeCallback) {
            trade.onUnclaimedWebCode(callback)
            idle()
        }

        /** [card] 没有被自动购买：没有票、不认领、没有新的 open；等着的 [waiting] 原样留着。 */
        fun assertNotBought(
            card: JsonObject,
            waiting: JsonObject?,
        ) {
            val opens = sent(TradeOperations.OPEN_LINK).size
            assertNull("不留恢复票", trade.coldResume.peek())
            assertFalse("打开它的详情也不认领", page().claimColdAuthResume(card))
            idle()
            assertEquals("不发 open", opens, sent(TradeOperations.OPEN_LINK).size)
            assertNotNull("前提：有等着的购买", waiting)
            assertEquals("等着的购买原样留着", waiting, trade.pending.peek())
        }
    }

    /** 系统回收了 App；之后授权回跳冷启动，还是同一次登录（本进程的登录序号从头数）。 */
    private fun restart(): Process {
        who = MEMBER.copy(loginEpoch = 0L)
        return Process(SECOND_START)
    }

    /** [state] 那次授权完成了，绑定成功。 */
    private fun Process.authorised(state: String) {
        comeBack(WebCodeCallback.Code(CODE, state))
        sent(TradeOperations.BIND_UNION).single().succeed(ACTIVE)
    }

    /** [state] 那次授权完成了：不买 [card]，只提示再点一次。 */
    private fun assertOnlyAuthorised(
        state: String,
        card: JsonObject,
    ) {
        val restarted = restart()
        val waiting = restarted.trade.pending.peek()
        restarted.authorised(state)
        restarted.assertNotBought(card, waiting)
        assertEquals("提示再点一次", "auth.taobao.completed_tap_again", restarted.toast)
    }

    /** 买第一件打开了授权页，没完成就回来；又点了第二件，还没点它的【去授权】，App 被回收。 */
    private fun leftTheFirstForTheSecond() {
        val first = Process(FIRST_START)
        val page = first.buyNeedsAuthorisation(CARD, STATE)
        first.goToTaobao(page)
        first.returnWithoutFinishing(page)
        first.buyNeedsAuthorisation(OTHER_CARD, OTHER_STATE)
    }

    @Test
    fun anOldAuthorisationDoesNotBuyAnotherProduct() {
        leftTheFirstForTheSecond()
        assertOnlyAuthorised(STATE, OTHER_CARD)
    }

    @Test
    fun anOldAuthorisationThatWasNotFinishedKeepsTheOtherPurchase() {
        leftTheFirstForTheSecond()
        val restarted = restart()
        val waiting = restarted.trade.pending.peek()
        restarted.comeBack(WebCodeCallback.Incomplete(STATE))
        restarted.assertNotBought(OTHER_CARD, waiting)
        assertNull("不提示", restarted.toast)
        assertEquals("不提交绑定", 0, sent(TradeOperations.BIND_UNION).size)
    }

    @Test
    fun anOldAuthorisationThatExpiredKeepsTheOtherPurchase() {
        leftTheFirstForTheSecond()
        val restarted = restart()
        val waiting = restarted.trade.pending.peek()
        restarted.comeBack(WebCodeCallback.Code(CODE, STATE))
        sent(TradeOperations.BIND_UNION).single().fail(STATE_EXPIRED)
        restarted.assertNotBought(OTHER_CARD, waiting)
        assertEquals("error.30104", restarted.toast)
    }

    /** 同一件商品又点了一次购买：之前那次的授权不替新的这次买。 */
    @Test
    fun anOldAuthorisationDoesNotBuyTheSameProductTappedAgain() {
        val first = Process(FIRST_START)
        val page = first.buyNeedsAuthorisation(CARD, STATE)
        first.goToTaobao(page)
        first.returnWithoutFinishing(page)
        first.buyNeedsAuthorisation(CARD, OTHER_STATE)
        assertOnlyAuthorised(STATE, CARD)
    }

    /** 第一页的授权说明开着，另一页又点了别的商品；回到第一页点【去授权】：授权是第一件的，不拿它去买另一件。 */
    @Test
    fun anAuthorisationStartedAfterAnotherPageTookTheSlotDoesNotBuyThatProduct() {
        val first = Process(FIRST_START)
        val page = first.buyNeedsAuthorisation(CARD, STATE)
        first.buyNeedsAuthorisation(OTHER_CARD, OTHER_STATE)
        first.goToTaobao(page)
        assertOnlyAuthorised(STATE, OTHER_CARD)
    }

    /** 从授权管理页发起的授权：此刻正好有一条购买在等，也不替它买（BR-ID-17「从授权管理主动发起的不重放 open」）。 */
    @Test
    fun anAuthorisationStartedFromAuthManageBuysNothing() {
        val first = Process(FIRST_START)
        first.buyNeedsAuthorisation(CARD, STATE)
        first.goToTaobaoFromAuthManage(OTHER_STATE)
        assertOnlyAuthorised(OTHER_STATE, CARD)
    }

    /** 更新之前的版本打开的授权页：记录里没有是谁发起的，不自动购买，也不崩溃。 */
    @Test
    fun anAuthorisationStartedByAnOlderVersionBuysNothing() {
        Process(FIRST_START).buyNeedsAuthorisation(CARD, STATE)
        prefs.edit {
            putString("state_sha256", webCodeSha256(STATE))
            putLong("started_at", FIRST_START + 1_000L)
            putString("account_tag", webCodeSha256(checkNotNull(who.account)))
        }
        assertOnlyAuthorised(STATE, CARD)
    }

    /** 发起授权的那次购买还在等：授权回来接着买它一次。 */
    @Test
    fun theAuthorisationResumesThePurchaseThatStartedIt() {
        val first = Process(FIRST_START)
        first.goToTaobao(first.buyNeedsAuthorisation(CARD, STATE))
        val restarted = restart()
        restarted.authorised(STATE)
        assertNull("接着买，不提示", restarted.toast)
        val page = restarted.page()
        assertTrue("认领", page.claimColdAuthResume(CARD))
        assertFalse("只认领一次", page.claimColdAuthResume(CARD))
        idle()
        val (before, again) = sent(TradeOperations.OPEN_LINK).map { it.call }
        assertEquals("同一个 link", before.pathParams, again.pathParams)
        assertTrue("新的幂等键", before.idempotencyKey != again.idempotencyKey)
        assertNull("待办用掉", restarted.trade.pending.peek())
    }

    private companion object {
        const val STATE = "st_first"
        const val OTHER_STATE = "st_second"
        const val CODE = "c0de_cold_1"
        const val FIRST_START = 1_000_000L
        const val SECOND_START = 2_000_000L
        const val AUTH_REQUIRED = 30101
        const val STATE_EXPIRED = 30104
        const val ACTIVE = """{"platform":"taobao","status":"active"}"""
        val MEMBER = SessionIdentity(known = true, account = "fixture-member-a", loginEpoch = 1L, partition = "fixture-login-1")
        val CARD =
            json("""{"card_id":"c1","product_key":"tb:1","platform":"taobao","title":"milk","link_id":"link-1","availability":"ok"}""")
        val OTHER_CARD =
            json("""{"card_id":"c2","product_key":"tb:2","platform":"taobao","title":"tea","link_id":"link-2","availability":"ok"}""")

        fun authContext(state: String) =
            """{"auth_url":"https://oauth.taobao.com/authorize?state=$state","state":"$state","auth_methods":["web_code"]}"""

        fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    }
}
