package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanSdkPort
import com.couli.core.tradejump.SdkBaichuanAdapter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// TB-APP-AUTH-AND 评审 r3（D10-3946）在购买页上的用例（真实 SdkBaichuanAdapter，只换掉 SDK 端口）：
// - pw13（R3-1）：离开页面之后令牌到 → 不提交 bindings；
// - pw14 / pw15（Z1，第一轮）：中转页还没弹浮层就进了后台（绑定层报 CODE_NOT_PERMITTED）→ AuthSheet 回到可点、不是授权失败，再点照常走 sdk_token；
// - pw16 / pw17（Z1，第二轮）：Interrupted：收起弹层、不再自动拉起、向服务端查询一次，未授权给二选一。
//   中转页的 onStop 与凑狸页面的 ON_STOP 谁先到不定，两种次序都有：pw14 / pw16 页面先进后台，pw15 / pw17 结果先到。
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseSdkFixR3Test {
    private val api = FakeTradeApi()
    private val web = FakeWebCode()
    private val env = FakeEnv()
    private val port = Port()
    private var keySeq = 0

    private class Port : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
        val appKeys = mutableListOf<String>()
        val successes = mutableListOf<(String, String?) -> Unit>()
        val errors = mutableListOf<(Int, String?) -> Unit>()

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
            errors += onError
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) = onDone(true)
    }

    private lateinit var adapter: SdkBaichuanAdapter

    private fun TestScope.controller(): OpenPurchaseController {
        adapter =
            SdkBaichuanAdapter(port, activity = { "front" }, currentUserId = { "u-1001" }, main = StandardTestDispatcher(testScheduler))
        adapter.initialize()
        port.inits.single()()
        runCurrent()
        return OpenPurchaseController(
            api = api,
            executor = TradeJumpExecutor(FakePorts(), adapter, { }, { testScheduler.currentTime }, { TradeFixtures.NOW }),
            ports = FakePorts(),
            env = env,
            pending = MemoryPurchasePending(),
            counter = AuthSheetCounter(),
            tips = JumpTipService(api) { "session" },
            webCode = web,
            baichuan = adapter,
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            keyGenerator = { "key-${++keySeq}" },
        )
    }

    private fun opens() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }

    private fun binds() = api.calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    private fun queries() = api.calls.filter { it.call.operationId == TradeOperations.LIST_UNION_BINDINGS }

    private fun authContext(
        state: String,
        appKey: String,
    ): String =
        """{"auth_url":"https://oauth.example.test/a","state":"$state","auth_methods":["sdk_token","web_code"],""" +
            """"sdk_app_key":"$appKey"}"""

    /** 点购买 → 30101 →【去授权】→ 已拉起中转页。 */
    private fun TestScope.launchFirst(c: OpenPurchaseController) {
        env.card = TradeFixtures.card()
        c.buy(env.card!!, null)
        runCurrent()
        api.fail(api.last(TradeOperations.OPEN_LINK), 30101, authContext("st_01", KEY_1))
        runCurrent()
        c.authorize()
        runCurrent()
        assertEquals(listOf(KEY_1), port.appKeys)
        assertEquals(PurchaseDialog.AuthSheet("taobao", busy = true), c.state.value.dialog)
    }

    /** 第一轮拿到令牌、bindings 30104、第二轮已拉起中转页。 */
    private fun TestScope.launchSecond(c: OpenPurchaseController) {
        launchFirst(c)
        port.successes.single()("fixture-first-token", "3600")
        runCurrent()
        api.fail(binds().single(), 30104)
        runCurrent()
        api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), authContext("st_02", KEY_2))
        runCurrent()
        assertEquals("第二轮已拉起", listOf(KEY_1, KEY_2), port.appKeys)
    }

    /** 中转页还没弹浮层就进了后台，随后回来。[pageFirst]：凑狸页面的 ON_STOP 排在这次授权的结果前面。 */
    private fun TestScope.homeBeforeTheOverlay(
        c: OpenPurchaseController,
        pageFirst: Boolean,
    ) {
        adapter.onActivityPaused()
        if (pageFirst) c.onBackground()
        port.errors.last()(BaichuanSdkPort.CODE_NOT_PERMITTED, null)
        adapter.onOverlayGone()
        runCurrent()
        if (!pageFirst) c.onBackground()
        c.onForeground()
        adapter.onActivityResumed()
        advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 2)
        runCurrent()
    }

    @Test
    fun pw13_aTokenAfterLeavingThePageIsNotSubmitted() =
        runTest {
            val c = controller()
            launchFirst(c)
            c.leave()
            port.successes.single()("fixture-token", "3600")
            runCurrent()
            assertEquals("页面已离开：令牌到了也不调 bindings", 0, binds().size)
        }

    @Test
    fun pw14_homeBeforeTheOverlayOnTheFirstRoundLeavesTheSheetClickable() = runTest { assertFirstRoundClickable(pageFirst = true) }

    @Test
    fun pw15_theSameWhenTheResultArrivesBeforeThePageStops() = runTest { assertFirstRoundClickable(pageFirst = false) }

    private fun TestScope.assertFirstRoundClickable(pageFirst: Boolean) {
        val c = controller()
        launchFirst(c)
        homeBeforeTheOverlay(c, pageFirst)
        assertEquals("AuthSheet 回到可点，不显示授权失败", PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
        assertEquals("第一轮：不查询", 0, queries().size)
        assertEquals("不再自动拉起", listOf(KEY_1), port.appKeys)
        c.authorize()
        runCurrent()
        assertEquals("再点照常走 sdk_token 拉起（不排除）", listOf(KEY_1, KEY_1), port.appKeys)
        assertTrue("没有改走 web_code", web.urls.isEmpty())
    }

    @Test
    fun pw16_homeBeforeTheOverlayOnTheSecondRoundIsInterrupted() = runTest { assertSecondRoundInterrupted(pageFirst = true) }

    @Test
    fun pw17_theSameOnTheSecondRoundWhenTheResultArrivesBeforeThePageStops() = runTest { assertSecondRoundInterrupted(pageFirst = false) }

    private fun TestScope.assertSecondRoundInterrupted(pageFirst: Boolean) {
        val c = controller()
        launchSecond(c)
        homeBeforeTheOverlay(c, pageFirst)
        assertNull("收起弹层（不是回到可点，也不是授权失败）", c.state.value.dialog)
        assertEquals("向服务端查询恰一次", 1, queries().size)
        api.succeed(queries().single(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
        runCurrent()
        assertEquals("未授权：二选一", PurchaseDialog.AuthDeclined("taobao", failed = false), c.state.value.dialog)
        assertEquals("不再自动拉起", listOf(KEY_1, KEY_2), port.appKeys)
        assertTrue("没有改走 web_code", web.urls.isEmpty())
    }

    /** 等授权时关掉说明：这次授权作废，之后到的令牌不提交；再点【重试】是新的一次授权。[secondRound]：换过授权上下文再拉起的那次。 */
    private fun TestScope.assertClosingCancels(secondRound: Boolean) {
        val c = controller()
        if (secondRound) launchSecond(c) else launchFirst(c)
        val bound = binds().size
        c.dismissDialog()
        runCurrent()
        val choice = PurchaseDialog.AuthDeclined("taobao", failed = false)
        assertEquals("给二选一", choice, c.state.value.dialog)
        port.successes.last()("fixture-late-token", "3600")
        runCurrent()
        assertEquals("关掉之后到的令牌不提交", bound, binds().size)
        assertEquals("二选一还在", choice, c.state.value.dialog)
        c.onBackground()
        c.onForeground()
        advanceTimeBy(SdkBaichuanAdapter.CANCEL_TIMEOUT_MILLIS * 2)
        runCurrent()
        assertEquals("也不查授权", 0, queries().size)
        assertEquals("不自动再发 open", 1, opens().size)
        val launched = port.appKeys.size
        c.retryPurchase()
        runCurrent()
        api.fail(opens().last(), 30101, authContext("st_03", KEY_1))
        runCurrent()
        c.authorize()
        runCurrent()
        assertEquals("重新拉起一次", launched + 1, port.appKeys.size)
        port.successes.last()("fixture-new-token", "3600")
        runCurrent()
        assertEquals("新的令牌照常提交", bound + 1, binds().size)
    }

    @Test
    fun pw18_closingTheSheetWhileWaitingCancelsTheAuthorisation() = runTest { assertClosingCancels(secondRound = false) }

    @Test
    fun pw19_closingTheSheetWhileWaitingOnTheSecondRoundCancelsIt() = runTest { assertClosingCancels(secondRound = true) }

    private companion object {
        const val KEY_1 = "fixture-sdk-app-key"
        const val KEY_2 = "fixture-sdk-app-key-2"
    }
}
