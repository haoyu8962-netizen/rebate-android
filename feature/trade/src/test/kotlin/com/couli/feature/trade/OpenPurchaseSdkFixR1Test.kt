package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanSdkPort
import com.couli.core.tradejump.SdkBaichuanAdapter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// TB-APP-AUTH-AND 评审 r1 修复（D10-3889）在页面上的用例：
// - F1 / F4：购买页 + 真实 SdkBaichuanAdapter（只换掉 SDK 端口）：中转页结束（onOverlayGone）后静默 8 秒判取消、二选一出现；之后晚到的令牌经
//   购买页授权协程上的 BaichuanLateTokenSink 到 onLateSdkToken，照常提交 bindings。购买页不挂 sink、或适配层不读协程上下文，令牌都会落到缺省
//   去向（丢弃），本用例红；
// - F2：30104 恢复（state 失效）后再次授权判了取消，晚到令牌配的是刷新后的 state，不是最初那份；
// - 上一次 sdk_token 授权的晚到令牌只归那一次：之后改走 web_code 又取消，也不能套到后一次的二选一上；
// - F6：本端原因没拉起（NotLaunched）照常显示授权失败，同页再点仍走 sdk_token（购买页、授权管理页各一条）。
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseSdkFixR1Test {
    private val api = FakeTradeApi()
    private val web = FakeWebCode()
    private val env = FakeEnv()
    private var keySeq = 0

    /** 只换掉 SDK 的端口：浮层调起记下回调，logout 当场成功。 */
    private class FakePort : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
        val appKeys = mutableListOf<String>()
        val successes = mutableListOf<(String, String?) -> Unit>()

        override fun init(
            onSuccess: () -> Unit,
            onFailure: (code: Int, msg: String?) -> Unit,
        ) {
            inits += onSuccess
        }

        override fun showAuth(
            activity: Any,
            appKey: String,
            onSuccess: (token: String, expire: String?) -> Unit,
            onError: (code: Int, msg: String?) -> Unit,
        ) {
            appKeys += appKey
            successes += onSuccess
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) = onDone(true)
    }

    private fun TestScope.controller(baichuan: BaichuanAdapter): OpenPurchaseController {
        val executor = TradeJumpExecutor(FakePorts(), baichuan, { }, { testScheduler.currentTime }, { TradeFixtures.NOW })
        return OpenPurchaseController(
            api = api,
            executor = executor,
            ports = FakePorts(),
            env = env,
            pending = MemoryPurchasePending(),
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

    private fun authContext(
        state: String,
        appKey: String = APP_KEY,
    ): String = """{"auth_url":"$AUTH_URL","state":"$state","auth_methods":["sdk_token","web_code"],"sdk_app_key":"$appKey"}"""

    /** 点购买 → 30101 → AuthSheet →【去授权】。 */
    private fun TestScope.toAuthorize(c: OpenPurchaseController) {
        env.card = TradeFixtures.card()
        c.buy(env.card!!, null)
        runCurrent()
        api.fail(opens().last(), 30101, authContext(state = "st_01"))
        runCurrent()
        assertEquals(PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
        c.authorize()
        runCurrent()
    }

    // ---------------------------------------------------------------- F1 / F4：真实适配层端到端

    @Test
    fun r1_01_withTheRealAdapterTheChoiceAppearsAfterTheOverlayIsGoneAndTheLateTokenIsSubmitted() =
        runTest {
            val port = FakePort()
            val main = StandardTestDispatcher(testScheduler)
            val adapter = SdkBaichuanAdapter(port, activity = { "front" }, currentUserId = { "u-1001" }, main = main)
            adapter.initialize()
            port.inits.single()()
            runCurrent()
            val c = controller(adapter)
            toAuthorize(c)
            assertEquals("真的调起了浮层，带着下发的 key", listOf(APP_KEY), port.appKeys)
            assertEquals("浮层在：AuthSheet 忙碌", PurchaseDialog.AuthSheet("taobao", busy = true), c.state.value.dialog)
            // 中转页结束（AuthSheet 的 Dialog 窗口拿走焦点，主窗口没有焦点事件；计时只看「浮层已消失」）
            adapter.onOverlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS - 1)
            runCurrent()
            assertTrue("不到 8 秒：AuthSheet 仍在", c.state.value.dialog is PurchaseDialog.AuthSheet)
            advanceTimeBy(1)
            runCurrent()
            assertEquals("8 秒静默判取消：二选一出现", PurchaseDialog.AuthDeclined("taobao", failed = false), c.state.value.dialog)
            assertEquals("取消不发 bindings", 0, binds().size)
            // 晚到的令牌：经授权协程上的 sink 交到购买页
            port.successes.single()(LATE_TOKEN, "7200")
            runCurrent()
            assertEquals("晚到令牌经发起页的 sink 照常提交一次 bindings", 1, binds().size)
            val body = obj(binds().single().call.body!!)
            assertEquals(LATE_TOKEN, body.raw("access_token"))
            assertEquals("st_01", body.raw("state"))
        }

    // ---------------------------------------------------------------- F2

    @Test
    fun r1_02_afterA30104RecoveryTheLateTokenUsesTheRefreshedState() =
        runTest {
            val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.Token(FIRST_TOKEN, 3600))
            val c = controller(baichuan)
            toAuthorize(c)
            assertEquals("第一轮 sdk_token 拿到令牌、提交 bindings", 1, binds().size)
            // 30104（没有 reason：state 失效）→ 重新取授权上下文：新 state、新 sdk_app_key；这一轮 SDK 判取消
            baichuan.auth = BaichuanAuthResult.Cancelled
            api.fail(binds().single(), 30104)
            runCurrent()
            api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), authContext(state = "st_02", appKey = APP_KEY_2))
            runCurrent()
            assertEquals("恢复后用刷新回来的 key 再授权", listOf(APP_KEY, APP_KEY_2), baichuan.appKeys)
            assertEquals("判取消：二选一", PurchaseDialog.AuthDeclined("taobao", failed = false), c.state.value.dialog)
            assertTrue(c.onLateSdkToken(BaichuanAuthResult.Token(LATE_TOKEN, 7200)))
            runCurrent()
            assertEquals(2, binds().size)
            val body = obj(binds().last().call.body!!)
            assertEquals(LATE_TOKEN, body.raw("access_token"))
            assertEquals("晚到令牌配判取消那次（刷新后）的 state，不是最初的 st_01", "st_02", body.raw("state"))
        }

    // ---------------------------------------------------------------- 令牌只归它自己那次授权

    @Test
    fun r1_05_aTokenOfAnEarlierSdkAuthorizationIsNotUsedForALaterCancelledWebCodeOne() =
        runTest {
            val port = FakePort()
            val adapter =
                SdkBaichuanAdapter(port, activity = { "front" }, currentUserId = { "u-1001" }, main = StandardTestDispatcher(testScheduler))
            adapter.initialize()
            port.inits.single()()
            runCurrent()
            val c = controller(adapter)
            toAuthorize(c)
            adapter.onOverlayGone()
            advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS)
            runCurrent()
            assertEquals("前提：第一次 SDK 授权判了取消", PurchaseDialog.AuthDeclined("taobao", failed = false), c.state.value.dialog)
            c.retryPurchase()
            runCurrent()
            web.result = AuthStepResult.Cancelled
            api.fail(opens().last(), 30101, """{"auth_url":"$AUTH_URL","state":"st_02","auth_methods":["web_code"]}""")
            runCurrent()
            c.authorize()
            runCurrent()
            assertEquals("前提：第二次走网页授权", 1, web.urls.size)
            val choice = c.state.value.dialog
            assertEquals("前提：网页授权取消，出现二选一", PurchaseDialog.AuthDeclined("taobao", failed = false), choice)
            port.successes.single()(LATE_TOKEN, "7200")
            runCurrent()
            assertEquals("第一次的令牌不配第二次的 state 提交", 0, binds().size)
            assertSame("二选一原样留着", choice, c.state.value.dialog)
            c.retryPurchase()
            runCurrent()
            assertEquals("【重试】照常可点", 3, opens().size)
        }

    // ---------------------------------------------------------------- F6

    @Test
    fun r1_03_aLocalRefusalShowsAuthFailureButTheSamePageStillUsesSdkToken() =
        runTest {
            val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.NotLaunched)
            val c = controller(baichuan)
            toAuthorize(c)
            assertEquals("先走 sdk_token", 1, baichuan.authorizations)
            assertEquals("本端原因没拉起：照常显示授权失败", PurchaseDialog.AuthDeclined("taobao", failed = true), c.state.value.dialog)
            c.retryPurchase()
            runCurrent()
            api.fail(opens().last(), 30101, authContext(state = "st_02"))
            runCurrent()
            baichuan.auth = BaichuanAuthResult.Token(FIRST_TOKEN, 3600)
            c.authorize()
            runCurrent()
            assertEquals("同页再点仍走 sdk_token（不排除）", 2, baichuan.authorizations)
            assertTrue("没有改走 web_code", web.urls.isEmpty())
            assertEquals(FIRST_TOKEN, obj(binds().single().call.body!!).raw("access_token"))
        }

    @Test
    fun r1_04_authManageAfterALocalRefusalStillUsesSdkToken() =
        runTest {
            val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.NotLaunched)
            val executor = TradeJumpExecutor(FakePorts(), baichuan, { }, { 0L }, { TradeFixtures.NOW })
            val c = AuthManageController(api, executor, FakePorts(), web, baichuan, backgroundScope, { "bind-key-${++keySeq}" }, { 0L })
            c.load()
            runCurrent()
            api.succeed(api.calls.last(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
            runCurrent()
            for (round in 1..2) {
                c.authorize("taobao")
                runCurrent()
                api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), authContext(state = "st_0$round"))
                runCurrent()
                val toast = c.state.value.toast
                assertEquals("第 $round 次照常显示授权失败", AuthManageController.AUTH_FAILED_KEY, toast?.key)
                assertNull(c.state.value.busyPlatform)
            }
            assertEquals("本端原因不排除：同一页再点仍走 sdk_token", 2, baichuan.authorizations)
            assertTrue("没有改走 web_code", web.urls.isEmpty())
        }

    private companion object {
        const val APP_KEY = "fixture-sdk-app-key"
        const val APP_KEY_2 = "fixture-sdk-app-key-2"
        const val AUTH_URL = "https://oauth.example.test/a"
        const val FIRST_TOKEN = "fixture-first-sdk-token"
        const val LATE_TOKEN = "fixture-late-sdk-token"
    }
}
