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

// TB-APP-AUTH-AND 评审 r3（D10-3946）在授权管理页上的用例（真实 SdkBaichuanAdapter，只换掉 SDK 端口）：
// - am11 / am12（R3-1）：离开页面之后令牌到 → 不提交 bindings；离开之后满 2000 ms → 已离开的控制器里没有提示；
// - am13 / am14（Z1，第一轮）：中转页还没弹浮层就进了后台（绑定层报 CODE_NOT_PERMITTED）→ 按钮复原、不提示、不刷新，再点照常走 sdk_token；
// - am15 / am16（Z1，第二轮）：Interrupted：不再自动拉起、按钮复原、不提示、刷新本页一次。
//   中转页的 onStop 与凑狸页面的 ON_STOP 谁先到不定，两种次序都有：am13 / am15 页面先进后台，am14 / am16 结果先到。
@OptIn(ExperimentalCoroutinesApi::class)
class AuthManageSdkFixR3Test {
    private val api = FakeTradeApi()
    private val web = FakeWebCode()
    private val port = Port()
    private var front: Any? = "front"
    private var keySeq = 0

    private class Port : BaichuanSdkPort {
        val inits = mutableListOf<() -> Unit>()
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
            successes += onSuccess
            errors += onError
        }

        override fun logout(onDone: (succeeded: Boolean) -> Unit) = onDone(true)
    }

    private lateinit var adapter: SdkBaichuanAdapter

    private fun TestScope.page(): AuthManageController {
        adapter =
            SdkBaichuanAdapter(port, activity = { front }, currentUserId = { "u-1001" }, main = StandardTestDispatcher(testScheduler))
        adapter.initialize()
        port.inits.single()()
        runCurrent()
        val executor = TradeJumpExecutor(FakePorts(), adapter, { }, { 0L }, { TradeFixtures.NOW })
        val c = AuthManageController(api, executor, FakePorts(), web, adapter, backgroundScope, { "bind-key-${++keySeq}" }, { 0L })
        c.load()
        runCurrent()
        api.succeed(api.calls.last(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
        runCurrent()
        return c
    }

    private fun TestScope.authContext(state: String) {
        api.succeed(
            api.last(TradeOperations.GET_UNION_AUTH_URL),
            """{"auth_url":"https://oauth.example.test/a","state":"$state","auth_methods":["sdk_token","web_code"],""" +
                """"sdk_app_key":"fixture-sdk-app-key"}""",
        )
        runCurrent()
    }

    private fun TestScope.tap(c: AuthManageController) {
        c.authorize("taobao")
        runCurrent()
        authContext("st_01")
    }

    /** 第一轮拿到令牌、bindings 30104、第二轮已拉起中转页。 */
    private fun TestScope.toSecondRound(c: AuthManageController) {
        tap(c)
        port.successes.single()("fixture-first-token", "3600")
        runCurrent()
        api.fail(api.last(TradeOperations.BIND_UNION), 30104)
        runCurrent()
        authContext("st_02")
        assertEquals("第二轮已拉起", 2, port.errors.size)
        assertEquals("taobao", c.state.value.busyPlatform)
    }

    /** 中转页还没弹浮层就进了后台，随后回来。[pageFirst]：凑狸页面的 ON_STOP 排在这次授权的结果前面。 */
    private fun TestScope.homeBeforeTheOverlay(
        c: AuthManageController,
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

    private fun binds() = api.calls.count { it.call.operationId == TradeOperations.BIND_UNION }

    private fun lists() = api.calls.count { it.call.operationId == TradeOperations.LIST_UNION_BINDINGS }

    @Test
    fun am11_aTokenAfterLeavingThePageIsNotSubmitted() =
        runTest {
            val c = page()
            tap(c)
            assertEquals("浮层在", 1, port.successes.size)
            c.leave()
            port.successes.single()("fixture-token", "3600")
            runCurrent()
            assertEquals("页面已离开：令牌到了也不调 bindings", 0, binds())
            assertNull("不提示", c.state.value.toast)
        }

    @Test
    fun am12_aTimeoutAfterLeavingThePageShowsNothing() =
        runTest {
            val c = page()
            front = null
            tap(c)
            c.leave()
            advanceTimeBy(SdkBaichuanAdapter.RESUME_WAIT_MILLIS)
            runCurrent()
            assertNull("页面已离开：满 2000 ms 也不提示授权失败", c.state.value.toast)
            assertEquals(0, port.successes.size)
        }

    @Test
    fun am13_homeBeforeTheOverlayOnTheFirstRoundRestoresTheButton() = runTest { assertFirstRoundRestored(pageFirst = true) }

    @Test
    fun am14_theSameWhenTheResultArrivesBeforeThePageStops() = runTest { assertFirstRoundRestored(pageFirst = false) }

    private fun TestScope.assertFirstRoundRestored(pageFirst: Boolean) {
        val c = page()
        tap(c)
        val before = lists()
        homeBeforeTheOverlay(c, pageFirst)
        assertNull("按钮复原", c.state.value.busyPlatform)
        assertNull("不提示授权失败", c.state.value.toast)
        assertEquals("第一轮不刷新", before, lists())
        assertEquals("不再自动拉起", 1, port.errors.size)
        tap(c)
        assertEquals("再点照常走 sdk_token 拉起（不排除）", 2, port.errors.size)
        assertTrue("没有改走 web_code", web.urls.isEmpty())
    }

    @Test
    fun am15_homeBeforeTheOverlayOnTheSecondRoundIsInterrupted() = runTest { assertSecondRoundInterrupted(pageFirst = true) }

    @Test
    fun am16_theSameOnTheSecondRoundWhenTheResultArrivesBeforeThePageStops() = runTest { assertSecondRoundInterrupted(pageFirst = false) }

    private fun TestScope.assertSecondRoundInterrupted(pageFirst: Boolean) {
        val c = page()
        toSecondRound(c)
        val before = lists()
        homeBeforeTheOverlay(c, pageFirst)
        assertNull("按钮复原", c.state.value.busyPlatform)
        assertNull("不提示授权失败", c.state.value.toast)
        assertEquals("第二轮：向服务端复查（刷新本页）恰一次", before + 1, lists())
        assertEquals("不再自动拉起", 2, port.errors.size)
        assertTrue("没有改走 web_code", web.urls.isEmpty())
    }
}
