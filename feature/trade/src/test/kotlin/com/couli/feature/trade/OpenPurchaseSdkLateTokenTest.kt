package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanAuthResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// TB-APP-AUTH-AND，D10-3738 Q1 取乙：购买页上 SDK 判了取消（超时）之后晚到的令牌（OpenPurchaseController.onLateSdkToken）。
// - 判取消之后购买页照现有口径换成二选一（关闭授权：【重试】【仍去购买（无返利）】）；
// - l01：二选一还显示、用户还没点任何一项时到的令牌：接手，照常用那次授权上下文的 state 提交 bindings，二选一收起；
// - l02：用户已点【仍去购买（无返利）】之后到的令牌：丢弃，不提交；
// - l03：用户已点【重试】之后到的令牌：丢弃，不提交、不存；重试是新的一次授权，再点【去授权】重新调 SDK，提交的是新令牌。
// D10-3745 补的三条（授权管理页那一条在 AuthManageSdkLateTokenTest）：
// - l04：晚到令牌绑定成功后不自动再发 open，只提示 auth.taobao.completed_tap_again，用户再点一次购买；
// - l05：提交期间复用确认中（auth.confirming），bindings 失败走现有失败分支；
// - l06：用户用返回键或遮罩关掉二选一之后到的令牌：丢弃，不提交、不存。
// 晚到令牌提交遇到瞬时错误、用户点【重试】重新查授权状态：
// - l07：查到已授权：与直接绑定成功同一句提示（auth.taobao.completed_tap_again），不自动再发 open；中间又失败一次也一样；
// - l08：查到仍未授权：授权失败的二选一，不提示完成；
// - l09：查询在途时换了账号：查到已授权也不对新账号说授权完成，不发 open；l10：点【重试】之前换了账号：只收起弹窗，不查询。
// 适配层那一侧（判取消、lateToken 返回 true 交出一次 / 返回 false 丢弃）见 SdkBaichuanAdapterTest 的 c06、c07。
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseSdkLateTokenTest {
    private val api = FakeTradeApi()
    private val ports = FakePorts()
    private val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.Cancelled)
    private val web = FakeWebCode()
    private val env = FakeEnv()
    private val pending = MemoryPurchasePending()
    private var keySeq = 0

    private fun TestScope.controller(): OpenPurchaseController {
        val executor = TradeJumpExecutor(ports, baichuan, { }, { testScheduler.currentTime }, { TradeFixtures.NOW })
        return OpenPurchaseController(
            api = api,
            executor = executor,
            ports = ports,
            env = env,
            pending = pending,
            counter = AuthSheetCounter(),
            tips = JumpTipService(api) { "session" },
            webCode = web,
            baichuan = baichuan,
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            keyGenerator = {
                keySeq += 1
                "key-$keySeq"
            },
            browserNoticeMillis = 0L,
        )
    }

    private fun opens() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }

    private fun binds() = api.calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.raw(key: String): String? = (get(key) as? JsonPrimitive)?.content

    // 30101 的授权上下文：先 sdk_token 后 web_code，带下发的联盟 appkey（sdk_token 要有它才算本端能执行）。
    private fun authContext(state: String): String =
        """{"auth_url":"$AUTH_URL","state":"$state","auth_methods":["sdk_token","web_code"],"sdk_app_key":"$APP_KEY"}"""

    // 点购买 → 30101 → AuthSheet →【去授权】→ SDK 判取消 → 二选一（关闭授权）。
    private fun TestScope.cancelledToChoice(c: OpenPurchaseController) {
        env.card = TradeFixtures.card()
        c.buy(env.card!!, null)
        runCurrent()
        api.fail(opens().last(), 30101, authContext(state = "st_01"))
        runCurrent()
        assertEquals(PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
        c.authorize()
        runCurrent()
        assertEquals("先走 sdk_token", 1, baichuan.authorizations)
        assertEquals("判取消：照现有口径换成二选一", PurchaseDialog.AuthDeclined("taobao", failed = false), c.state.value.dialog)
        assertEquals("取消不发 bindings", 0, binds().size)
    }

    @Test
    fun l01_aLateTokenWhileTheChoiceIsStillUntouchedIsSubmittedAndTheChoiceCloses() =
        runTest {
            val c = controller()
            cancelledToChoice(c)
            assertTrue("二选一还显示、用户还没点：接手", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            assertEquals("晚到的令牌照常提交一次 bindings", 1, binds().size)
            val body = obj(binds().single().call.body!!)
            assertEquals("sdk_token", body.raw("auth_method"))
            assertEquals("用判取消的那次授权上下文的 state", "st_01", body.raw("state"))
            assertEquals(LATE_TOKEN, body.raw("access_token"))
            assertEquals("7200", body.raw("expires_in"))
            assertFalse("二选一收起", c.state.value.dialog is PurchaseDialog.AuthDeclined)
            api.succeed(binds().single(), """{"platform":"taobao","status":"active"}""")
            runCurrent()
            assertNull("绑定成功后不再有弹层", c.state.value.dialog)
            assertEquals("没有再调 SDK", 1, baichuan.authorizations)
        }

    @Test
    fun l02_aLateTokenAfterBuyWithoutRebateIsDropped() =
        runTest {
            val c = controller()
            cancelledToChoice(c)
            c.buyWithoutRebate()
            runCurrent()
            assertEquals("【仍去购买（无返利）】发出无返利的 open", 2, opens().size)
            assertEquals("true", obj(opens().last().call.body!!).raw("no_rebate"))
            assertFalse("已点【仍去购买（无返利）】：丢弃", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            assertEquals("不提交", 0, binds().size)
            assertEquals("无返利的 open 照常在途，不受晚到令牌影响", PurchasePhase.LOADING, c.state.value.phase)
            assertNull(c.state.value.dialog)
            assertEquals("没有别的请求", 2, api.calls.size)
        }

    @Test
    fun l03_aLateTokenAfterRetryIsDroppedAndTheRetryIsANewAuthorization() =
        runTest {
            val c = controller()
            cancelledToChoice(c)
            c.retryPurchase()
            runCurrent()
            assertEquals("【重试】是一次新的点击", 2, opens().size)
            api.fail(opens().last(), 30101, authContext(state = "st_02"))
            runCurrent()
            assertEquals("用户主动重试：AuthSheet 照常弹出", PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
            assertFalse("已点【重试】：上一次授权的令牌丢弃", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            assertEquals("不提交", 0, binds().size)
            assertEquals("AuthSheet 不受影响，仍可点", PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
            // 新的一次授权：重新调 SDK，提交的是新令牌和新 state，旧令牌没有被存下来用
            baichuan.auth = BaichuanAuthResult.Token(NEW_TOKEN, 3600)
            c.authorize()
            runCurrent()
            assertEquals("重新调 SDK", 2, baichuan.authorizations)
            assertEquals(1, binds().size)
            val body = obj(binds().single().call.body!!)
            assertEquals(NEW_TOKEN, body.raw("access_token"))
            assertEquals("st_02", body.raw("state"))
        }

    // D10-3745 ①：晚到令牌绑定成功后不自动再发 open，只提示授权完成（已有文案键 auth.taobao.completed_tap_again），让用户再点一次购买。
    @Test
    fun l04_aBoundLateTokenOnlyAsksTheUserToTapBuyAgainAndOpensNothing() =
        runTest {
            val c = controller()
            cancelledToChoice(c)
            assertTrue("二选一还显示、用户还没点：接手", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            assertEquals("晚到的令牌照常提交一次 bindings", 1, binds().size)
            api.succeed(binds().single(), """{"platform":"taobao","status":"active"}""")
            runCurrent()
            assertEquals("绑定成功后不自动再发 open", 1, opens().size)
            assertEquals(
                "只提示授权完成、请再点一次购买",
                COMPLETED_TAP_AGAIN_KEY,
                c.state.value.toast
                    ?.key,
            )
            assertNull("没有弹层", c.state.value.dialog)
            assertEquals("没有再调 SDK", 1, baichuan.authorizations)
            // 用户再点一次购买：才发一次普通的 open（不是无返利）
            c.buy(env.card!!, null)
            runCurrent()
            assertEquals("用户再点一次购买才发 open", 2, opens().size)
            assertNull("不是无返利的 open", obj(opens().last().call.body!!).raw("no_rebate"))
        }

    // D10-3745 ②：晚到令牌提交期间复用「确认中」（AuthSheet 的 confirming，界面取 auth.confirming）；bindings 失败走现有的失败分支。
    // 这里用 50001：照现有分支是「授权结果查不到」，带 trace6，不当成没授权，【重试】重新查授权状态。
    @Test
    fun l05_aLateTokenIsSubmittedUnderConfirmingAndABindFailureTakesTheExistingBranch() =
        runTest {
            val c = controller()
            cancelledToChoice(c)
            assertTrue("二选一还显示、用户还没点：接手", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            assertEquals("晚到的令牌照常提交一次 bindings", 1, binds().size)
            assertEquals(
                "提交期间：确认中（不可关闭、不可再点）",
                PurchaseDialog.AuthSheet("taobao", busy = true, confirming = true),
                c.state.value.dialog,
            )
            api.fail(binds().single(), 50001)
            runCurrent()
            assertEquals(
                "bindings 5xxxx：现有失败分支（授权结果查不到，带 trace6）",
                PurchaseDialog.AuthCheckFailed("taobao", "error.50001", FakeTradeApi.TRACE, afterBind = true),
                c.state.value.dialog,
            )
            assertEquals("不自动再发 open", 1, opens().size)
            c.recheckAuth()
            runCurrent()
            assertEquals(
                "【重试】照现有分支重新查授权状态",
                TradeOperations.LIST_UNION_BINDINGS,
                api.calls
                    .last()
                    .call.operationId,
            )
            assertEquals("没有再调 SDK", 1, baichuan.authorizations)
        }

    // D10-3745 ③：用户用返回键或点遮罩关掉二选一（dismissDialog）= 离开这次授权，之后到的令牌丢弃：不发 bindings，也不存。
    @Test
    fun l06_aLateTokenAfterTheChoiceWasDismissedIsDroppedAndNotKept() =
        runTest {
            val c = controller()
            cancelledToChoice(c)
            c.dismissDialog()
            runCurrent()
            assertNull("返回键 / 遮罩：二选一关掉", c.state.value.dialog)
            assertFalse("已关掉二选一：丢弃", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            assertEquals("不提交", 0, binds().size)
            assertNull("也不弹任何层", c.state.value.dialog)
            assertEquals("没有别的请求", 1, api.calls.size)
            // 不存：用户再点购买 → 30101 → AuthSheet，没点【去授权】之前不提交；点了重新调 SDK，提交的是新令牌和新 state
            c.buy(env.card!!, null)
            runCurrent()
            assertEquals("用户再点一次购买", 2, opens().size)
            api.fail(opens().last(), 30101, authContext(state = "st_02"))
            runCurrent()
            assertEquals(PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
            assertEquals("旧令牌没有被存下来自动提交", 0, binds().size)
            baichuan.auth = BaichuanAuthResult.Token(NEW_TOKEN, 3600)
            c.authorize()
            runCurrent()
            assertEquals("重新调 SDK", 2, baichuan.authorizations)
            assertEquals(1, binds().size)
            val body = obj(binds().single().call.body!!)
            assertEquals(NEW_TOKEN, body.raw("access_token"))
            assertEquals("st_02", body.raw("state"))
        }

    // 晚到令牌已接手、提交得到 50001：停在「授权结果查不到」，等用户点【重试】。
    private fun TestScope.lateBindFailedOnce(c: OpenPurchaseController) {
        cancelledToChoice(c)
        assertTrue("二选一还显示、用户还没点：接手", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
        runCurrent()
        api.fail(binds().single(), 50001)
        runCurrent()
        assertTrue("授权结果查不到，给【重试】", c.state.value.dialog is PurchaseDialog.AuthCheckFailed)
        assertNull("还没有结果，不提示完成", c.state.value.toast)
    }

    private fun queries() = api.calls.filter { it.call.operationId == TradeOperations.LIST_UNION_BINDINGS }

    private fun bindings(status: String) = """{"items":[{"platform":"taobao","status":"$status"}]}"""

    @Test
    fun l07_aRetryThatFindsTheBindingActiveAsksTheUserToTapBuyAgain() =
        runTest {
            val c = controller()
            env.member = MEMBER_A
            lateBindFailedOnce(c)
            c.recheckAuth()
            runCurrent()
            // 重试又遇到一次瞬时错误：仍给【重试】，再查到已授权时提示不丢
            api.fail(queries().last(), 50001)
            runCurrent()
            assertTrue(c.state.value.dialog is PurchaseDialog.AuthCheckFailed)
            c.recheckAuth()
            runCurrent()
            assertEquals(2, queries().size)
            api.succeed(queries().last(), bindings("active"))
            runCurrent()
            assertEquals(
                "与直接绑定成功同一句提示",
                COMPLETED_TAP_AGAIN_KEY,
                c.state.value.toast
                    ?.key,
            )
            assertNull("弹层收起", c.state.value.dialog)
            assertEquals("不自动再发 open", 1, opens().size)
            assertEquals("令牌只提交过一次", 1, binds().size)
            assertEquals("没有再调 SDK", 1, baichuan.authorizations)
            c.buy(env.card!!, null)
            runCurrent()
            assertEquals("用户再点一次购买才发 open", 2, opens().size)
            assertNull("不是无返利的 open", obj(opens().last().call.body!!).raw("no_rebate"))
        }

    @Test
    fun l08_aRetryThatFindsNoBindingShowsTheAuthFailedChoiceWithoutTheCompletedToast() =
        runTest {
            val c = controller()
            env.member = MEMBER_A
            lateBindFailedOnce(c)
            c.recheckAuth()
            runCurrent()
            api.succeed(queries().single(), bindings("revoked"))
            runCurrent()
            assertEquals("授权失败的二选一", PurchaseDialog.AuthDeclined("taobao", failed = true), c.state.value.dialog)
            assertNull("不提示完成", c.state.value.toast)
            assertEquals("不发 open", 1, opens().size)
        }

    @Test
    fun l09_aBindingResultThatArrivesAfterTheAccountChangedIsNotAnnounced() =
        runTest {
            // 查询在途时换了账号
            val c = controller()
            env.member = MEMBER_A
            lateBindFailedOnce(c)
            c.recheckAuth()
            runCurrent()
            env.member = MEMBER_B
            api.succeed(queries().single(), bindings("active"))
            runCurrent()
            assertNull("不对新账号说授权完成", c.state.value.toast)
            assertNull("没有弹层", c.state.value.dialog)
            assertEquals("不发 open", 1, opens().size)
        }

    @Test
    fun l10_aRetryTappedAfterTheAccountChangedIsNotAnnounced() =
        runTest {
            val c = controller()
            env.member = MEMBER_A
            lateBindFailedOnce(c)
            env.member = MEMBER_B
            c.recheckAuth()
            runCurrent()
            assertEquals("换了账号：不查授权状态", 0, queries().size)
            assertNull("弹窗收起", c.state.value.dialog)
            assertNull("新账号的授权状态不当成这次授权完成", c.state.value.toast)
            assertEquals("不发 open", 1, opens().size)
        }

    @Test
    fun l11_aLateTokenThatArrivesAfterTheAccountChangedIsDropped() =
        runTest {
            val c = controller()
            env.member = MEMBER_A
            cancelledToChoice(c)
            env.member = MEMBER_B
            assertFalse("上一个人的令牌不替新账号提交", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            assertEquals(0, binds().size)
        }

    // 身份读不出时点了二选一，弹窗会留着（可以再点），但这一下已经算用户做了选择：晚到的令牌不再接手（D10-3738）
    private fun TestScope.tapWithUnknownIdentity(tap: (OpenPurchaseController) -> Unit) {
        val c = controller()
        env.member = MEMBER_A
        cancelledToChoice(c)
        env.identityKnown = false
        tap(c)
        runCurrent()
        env.identityKnown = true
        assertEquals("二选一还在", PurchaseDialog.AuthDeclined("taobao", failed = false), c.state.value.dialog)
        assertFalse("用户已点过其中一项：丢弃", c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
        runCurrent()
        assertEquals("不提交", 0, binds().size)
    }

    @Test
    fun l15_aRetryTappedWhileTheIdentityIsUnknownCountsAsAChoice() = runTest { tapWithUnknownIdentity { it.retryPurchase() } }

    @Test
    fun l16_buyingWithoutRebateTappedWhileTheIdentityIsUnknownCountsAsAChoice() =
        runTest {
            tapWithUnknownIdentity { it.buyWithoutRebate() }
        }

    @Test
    fun l12_aDirectBindingThatArrivesAfterTheAccountChangedIsNotAnnounced() =
        runTest {
            val c = controller()
            env.member = MEMBER_A
            cancelledToChoice(c)
            assertTrue(c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            env.member = MEMBER_B
            api.succeed(binds().single(), """{"platform":"taobao","status":"active"}""")
            runCurrent()
            assertNull("不对新账号说授权完成", c.state.value.toast)
            assertNull("确认中收起", c.state.value.dialog)
            assertEquals("不发 open", 1, opens().size)
        }

    @Test
    fun l13_aBindingThatFailsAfterTheAccountChangedShowsNothingToTheNewAccount() =
        runTest {
            val replies =
                listOf<(FakeTradeApi.Pending) -> Unit>(
                    { api.fail(it, 50001, "{}") },
                    { api.fail(it, 30153, "{}") },
                    { api.succeed(it, """{"platform":"taobao","status":"revoked"}""") },
                )
            for (reply in replies) {
                val c = controller()
                env.member = MEMBER_A
                cancelledToChoice(c)
                assertTrue(c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
                runCurrent()
                env.member = MEMBER_B
                reply(binds().last())
                runCurrent()
                assertNull("新账号看不到上一个人的失败、重试或无返利购买", c.state.value.dialog)
                assertNull(c.state.value.toast)
                c.leave()
                api.calls.clear()
                baichuan.authorizations = 0
            }
        }

    @Test
    fun l14_everyAuthorizationRequestIsPinnedToTheAccountThatTappedBuy() =
        runTest {
            val c = controller()
            env.member = MEMBER_A
            lateBindFailedOnce(c)
            assertEquals("绑定只以发起人的身份发出", MEMBER_A, binds().single().call.expectedAccount)
            c.recheckAuth()
            runCurrent()
            assertEquals("查授权状态也一样", MEMBER_A, queries().single().call.expectedAccount)
        }

    private companion object {
        const val MEMBER_A = "fixture-member-a"
        const val MEMBER_B = "fixture-member-b"
        const val APP_KEY = "fixture-sdk-app-key"
        const val AUTH_URL = "https://oauth.example.test/a"
        const val LATE_TOKEN = "fixture-late-sdk-token"
        const val NEW_TOKEN = "fixture-new-sdk-token"
        const val COMPLETED_TAP_AGAIN_KEY = "auth.taobao.completed_tap_again"
    }
}
