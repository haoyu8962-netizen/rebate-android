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

// TB-APP-AUTH-AND D10-3917 在购买页上的用例（真实 SdkBaichuanAdapter，只换掉 SDK 端口）：30104 恢复后自动起的第二轮到达时凑狸页面还没 onResume
// - pw01：窗口内回到前台 → 调起恰一次，用户不用再点；pw02：窗口内没回前台 → NotLaunched、showAuth 没有第二次、同页再点仍走 sdk_token；
// - 许可作废（ON_STOP，共性第 31 条）再回来不拉起。第一轮 AuthSheet 回到可点、再点照常调起（D10-3929）：等待中 pw08、show() 复核 pw05；第二轮走
//   Interrupted（D10-3935）：等待中 pw03、show() 复核 pw09；Interrupted 之后未授权 pw03 / pw09、已授权 pw11、回前台才查 pw12；
// - 与 2000 ms 的边界：pw06 / pw07（第一轮，没回来是授权失败，1999 ms 回来是回到可点）、pw10（第二轮，没回来同样是授权失败）；
// - pw04：等待期间页面离开（leave 不取消协程），之后 onResume 不拉起。
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseSdkResumeWaitTest {
    private val api = FakeTradeApi()
    private val web = FakeWebCode()
    private val env = FakeEnv()
    private val port = Port()
    private var front: Any? = "front"
    private var keySeq = 0

    private class Port : BaichuanSdkPort {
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

        val heldLogouts = mutableListOf<(Boolean) -> Unit>()
        var holdLogout = false

        override fun logout(onDone: (succeeded: Boolean) -> Unit) {
            if (holdLogout) heldLogouts += onDone else onDone(true)
        }
    }

    private fun TestScope.adapter(): SdkBaichuanAdapter {
        val main = StandardTestDispatcher(testScheduler)
        val adapter = SdkBaichuanAdapter(port, activity = { front }, currentUserId = { "u-1001" }, main = main)
        adapter.initialize()
        port.inits.single()()
        runCurrent()
        return adapter
    }

    private fun TestScope.controller(adapter: SdkBaichuanAdapter): OpenPurchaseController =
        OpenPurchaseController(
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
            browserNoticeMillis = 0L,
        )

    private fun opens() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }

    private fun binds() = api.calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    private fun authContext(
        state: String,
        appKey: String,
    ): String =
        """{"auth_url":"https://oauth.example.test/a","state":"$state","auth_methods":["sdk_token","web_code"],""" +
            """"sdk_app_key":"$appKey"}"""

    /** 点购买 → 30101 → 第一轮拿到令牌 → bindings 30104 → 刷新授权上下文 → 第二轮到达，凑狸页面还没 onResume。 */
    private fun TestScope.toSecondRound(
        c: OpenPurchaseController,
        adapter: SdkBaichuanAdapter,
    ) {
        env.card = TradeFixtures.card()
        c.buy(env.card!!, null)
        runCurrent()
        api.fail(opens().last(), 30101, authContext("st_01", KEY_1))
        runCurrent()
        c.authorize()
        runCurrent()
        assertEquals(listOf(KEY_1), port.appKeys)
        // 拉起中转页：凑狸页面 onPause（没有 ON_STOP：中转页透明）
        adapter.onActivityPaused()
        front = null
        port.successes.single()("fixture-first-token", "3600")
        runCurrent()
        api.fail(binds().single(), 30104)
        runCurrent()
        api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), authContext("st_02", KEY_2))
        runCurrent()
        assertEquals("还没 onResume：没有第二次调起", listOf(KEY_1), port.appKeys)
        assertEquals("AuthSheet 仍忙碌", PurchaseDialog.AuthSheet("taobao", busy = true), c.state.value.dialog)
    }

    /** 点购买 → 30101 →【去授权】→ 停在换人先 logout。 */
    private fun TestScope.toLogout(c: OpenPurchaseController) {
        port.holdLogout = true
        env.card = TradeFixtures.card()
        c.buy(env.card!!, null)
        runCurrent()
        api.fail(opens().last(), 30101, authContext("st_01", KEY_1))
        runCurrent()
        c.authorize()
        runCurrent()
        assertEquals(1, port.heldLogouts.size)
        assertEquals(PurchaseDialog.AuthSheet("taobao", busy = true), c.state.value.dialog)
    }

    private fun TestScope.resume(adapter: SdkBaichuanAdapter) {
        front = "front"
        adapter.onActivityResumed()
        runCurrent()
    }

    private fun queries() = api.calls.filter { it.call.operationId == TradeOperations.LIST_UNION_BINDINGS }

    /** 点购买 → 30101 → AuthSheet。 */
    private fun TestScope.toSheet(c: OpenPurchaseController) {
        env.card = TradeFixtures.card()
        c.buy(env.card!!, null)
        runCurrent()
        api.fail(opens().last(), 30101, authContext("st_01", KEY_1))
        runCurrent()
        assertEquals(PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
    }

    /** 到第二轮、且停在换人先 logout（两轮之间会话 reset 过）。 */
    private fun TestScope.toSecondRoundLogout(
        c: OpenPurchaseController,
        adapter: SdkBaichuanAdapter,
    ) {
        toSheet(c)
        c.authorize()
        runCurrent()
        port.successes.single()("fixture-first-token", "3600")
        runCurrent()
        port.holdLogout = true
        adapter.onSessionReset()
        runCurrent()
        api.fail(binds().single(), 30104)
        runCurrent()
        api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), authContext("st_02", KEY_2))
        runCurrent()
        assertEquals("reset 一次、第二轮换人先 logout 一次", 2, port.heldLogouts.size)
    }

    /** Interrupted：收起弹层、不拉起、向服务端查询一次；未授权给二选一（不是授权失败）。同 FollowUp0607Test c31_c39 的口径。 */
    private fun TestScope.assertInterruptedThenUnbound(c: OpenPurchaseController) {
        assertEquals("许可只认用户那一下：进过后台就不自动拉起", listOf(KEY_1), port.appKeys)
        assertNull("收起弹层（不是回到可点，也不是授权失败）", c.state.value.dialog)
        assertEquals("向服务端查询一次", 1, queries().size)
        api.succeed(queries().single(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
        runCurrent()
        assertEquals("未授权：二选一", PurchaseDialog.AuthDeclined("taobao", failed = false), c.state.value.dialog)
        assertEquals("查询之后也不自动拉起", listOf(KEY_1), port.appKeys)
    }

    @Test
    fun pw01_theSecondRoundLaunchesOnceWhenThePageResumesInTime() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toSecondRound(c, adapter)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS - 1)
            resume(adapter)
            assertEquals("窗口内回到前台：自动调起，不用再点", listOf(KEY_1, KEY_2), port.appKeys)
            adapter.onActivityPaused()
            adapter.onActivityResumed()
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            runCurrent()
            assertEquals("恰一次", listOf(KEY_1, KEY_2), port.appKeys)
            assertEquals(PurchaseDialog.AuthSheet("taobao", busy = true), c.state.value.dialog)
        }

    @Test
    fun pw02_noResumeInTimeIsAnAuthFailureAndTheSamePageStillUsesSdkToken() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toSecondRound(c, adapter)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            runCurrent()
            assertEquals("按授权失败", PurchaseDialog.AuthDeclined("taobao", failed = true), c.state.value.dialog)
            resume(adapter)
            assertEquals("没有第二次调起", listOf(KEY_1), port.appKeys)
            c.retryPurchase()
            runCurrent()
            api.fail(opens().last(), 30101, authContext("st_03", KEY_2))
            runCurrent()
            c.authorize()
            runCurrent()
            assertEquals("同页再点仍走 sdk_token（不排除）", listOf(KEY_1, KEY_2), port.appKeys)
            assertTrue("没有改走 web_code", web.urls.isEmpty())
        }

    @Test
    fun pw03_goingToTheBackgroundWhileWaitingRevokesThePermitAndNothingIsLaunched() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toSecondRound(c, adapter)
            c.onBackground()
            c.onForeground()
            resume(adapter)
            assertEquals("许可只认用户那一下：进过后台就不自动拉起", listOf(KEY_1), port.appKeys)
            assertInterruptedThenUnbound(c)
        }

    @Test
    fun pw08_aRevokedPermitWhileTheFirstRoundWaitsLeavesTheSheetClickable() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toSheet(c)
            front = null
            c.authorize()
            runCurrent()
            c.onBackground()
            c.onForeground()
            resume(adapter)
            assertEquals("第一轮：不拉起", emptyList<String>(), port.appKeys)
            assertEquals("第一轮：AuthSheet 回到可点，不显示授权失败（D10-3929）", PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
            assertEquals("第一轮：不查询", 0, queries().size)
            c.authorize()
            runCurrent()
            assertEquals("在前台再点照常走 sdk_token 调起（不排除）", listOf(KEY_1), port.appKeys)
            assertTrue("没有改走 web_code", web.urls.isEmpty())
        }

    @Test
    fun pw09_aPermitRevokedDuringTheSecondRoundsLogoutIsInterrupted() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toSecondRoundLogout(c, adapter)
            // logout 那几秒里进过后台又回来：show() 那道复核
            c.onBackground()
            c.onForeground()
            port.heldLogouts.last()(true)
            runCurrent()
            assertInterruptedThenUnbound(c)
        }

    @Test
    fun pw10_theSecondRoundWithARevokedPermitThatNeverComesBackIsStillAnAuthFailure() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toSecondRound(c, adapter)
            c.onBackground()
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS - 1)
            runCurrent()
            assertEquals(PurchaseDialog.AuthSheet("taobao", busy = true), c.state.value.dialog)
            advanceTimeBy(1)
            runCurrent()
            assertEquals("满 2000 ms 没回前台：两轮一样是授权失败", PurchaseDialog.AuthDeclined("taobao", failed = true), c.state.value.dialog)
            assertEquals(0, queries().size)
        }

    @Test
    fun pw11_interruptedAndAlreadyBoundOpensOnceAutomatically() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toSecondRound(c, adapter)
            c.onBackground()
            c.onForeground()
            resume(adapter)
            assertNull("收起弹层", c.state.value.dialog)
            val before = opens().size
            api.succeed(queries().single(), """{"items":[{"platform":"taobao","status":"active"}]}""")
            runCurrent()
            assertEquals("已授权：自动 open 恰一次", before + 1, opens().size)
            assertEquals("不再拉起授权", listOf(KEY_1), port.appKeys)
        }

    @Test
    fun pw12_interruptedWhileThePageIsCoveredQueriesOnlyAfterItComesBack() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toSecondRound(c, adapter)
            // Activity 回到 RESUMED，但发起页还被盖着（ON_STOP 之后没有 ON_START）
            c.onBackground()
            resume(adapter)
            assertNull("收起弹层", c.state.value.dialog)
            assertEquals("还没回前台：不查", 0, queries().size)
            c.onForeground()
            runCurrent()
            assertInterruptedThenUnbound(c)
        }

    @Test
    fun pw05_aBackgroundDuringTheLogoutLeavesTheSheetClickableAndTheNextTapLaunches() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toLogout(c)
            // logout 那几秒里进过后台，logout 回来之前又回到前台
            c.onBackground()
            c.onForeground()
            port.heldLogouts.single()(true)
            runCurrent()
            assertEquals("许可已撤销：不拉起", emptyList<String>(), port.appKeys)
            assertEquals("AuthSheet 回到可点，不显示授权失败", PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
            c.authorize()
            runCurrent()
            port.heldLogouts.last()(true)
            runCurrent()
            assertEquals("在前台再点照常调起", listOf(KEY_1), port.appKeys)
            assertTrue("没有改走 web_code", web.urls.isEmpty())
        }

    @Test
    fun pw06_aBackgroundDuringTheLogoutThatNeverComesBackInTimeIsStillAnAuthFailure() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toLogout(c)
            c.onBackground()
            front = null
            port.heldLogouts.single()(true)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS - 1)
            runCurrent()
            assertEquals(PurchaseDialog.AuthSheet("taobao", busy = true), c.state.value.dialog)
            advanceTimeBy(1)
            runCurrent()
            assertEquals("等满 2000 ms 没回前台：照 D10-3917 按授权失败", PurchaseDialog.AuthDeclined("taobao", failed = true), c.state.value.dialog)
            assertEquals(emptyList<String>(), port.appKeys)
        }

    @Test
    fun pw07_aBackgroundDuringTheLogoutThatComesBackAt1999MillisLeavesTheSheetClickable() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toLogout(c)
            c.onBackground()
            front = null
            port.heldLogouts.single()(true)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS - 1)
            c.onForeground()
            resume(adapter)
            assertEquals("等到前台、许可已撤销：回到可点", PurchaseDialog.AuthSheet("taobao"), c.state.value.dialog)
            assertEquals(emptyList<String>(), port.appKeys)
        }

    @Test
    fun pw04_leavingThePageWhileWaitingLaunchesNothing() =
        runTest {
            val adapter = adapter()
            val c = controller(adapter)
            toSecondRound(c, adapter)
            c.leave()
            resume(adapter)
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS * 2)
            adapter.onActivityResumed()
            runCurrent()
            assertEquals("页面已离开：不拉起", listOf(KEY_1), port.appKeys)
        }

    private companion object {
        const val KEY_1 = "fixture-sdk-app-key"
        const val KEY_2 = "fixture-sdk-app-key-2"
    }
}
