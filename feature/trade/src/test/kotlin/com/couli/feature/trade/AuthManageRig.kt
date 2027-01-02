package com.couli.feature.trade

import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.PageApi
import com.couli.core.network.SessionIdentity
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull

/** 授权管理页的量具：一份请求记录、一份全局占用，可以开几页；会话身份、环境世代由用例随时改，只看请求与每页的状态。 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class AuthManageRig(
    private val test: TestScope,
) {
    val api = FakeTradeApi()
    var identity = login(1)
    var epochs = CallEpochs(privacy = 0, environment = 0)
    val changes = BindingChanges()
    private val pageApi =
        object : PageApi by api {
            override fun epochs(): CallEpochs = this@AuthManageRig.epochs
        }
    private val shared = AuthConfirmations(test.backgroundScope, { identity }, { test.testScheduler.currentTime })

    fun login(epoch: Long) = SessionIdentity(known = true, account = "fixture-member-a", loginEpoch = epoch, partition = null)

    fun unknown() = SessionIdentity.unknown(loginEpoch = 1)

    fun lists() = of(TradeOperations.LIST_UNION_BINDINGS)

    fun urls() = of(TradeOperations.GET_UNION_AUTH_URL)

    fun binds() = of(TradeOperations.BIND_UNION)

    private fun of(op: String) = api.calls.filter { it.call.operationId == op }

    fun succeed(
        call: FakeTradeApi.Pending,
        data: String,
    ) {
        api.succeed(call, data)
        test.runCurrent()
    }

    fun fail(
        call: FakeTradeApi.Pending,
        code: Int,
    ) {
        api.fail(call, code, disableMillis = RETRY_AFTER.takeIf { code == RATE_LIMITED })
        test.runCurrent()
    }

    fun timeOut(call: FakeTradeApi.Pending) {
        call.result.complete(ApiResult.TransportFailure("timeout", null, null, false))
        test.runCurrent()
    }

    fun advance(millis: Long) {
        test.advanceTimeBy(millis)
        test.runCurrent()
    }

    /** 绑定变化的信号（冷启动、晚到的回跳绑定成功）。 */
    fun bindingChanged() {
        changes.notifyChanged()
        test.runCurrent()
    }

    /** 退出登录、切换环境时 App 做的清理；身份、环境由用例先改好。 */
    fun clear() {
        shared.clear()
        test.runCurrent()
    }

    /** 打开一页，第一次列表查询没有结果。 */
    fun open() = Page().also { it.load() }

    /** 打开一页，淘宝、拼多多都未授权。 */
    fun page() =
        open().also {
            succeed(lists().last(), UNBOUND)
            assertEquals("前提：列表已显示", AuthManageState.PHASE_CONTENT, it.state.phase)
        }

    inner class Page {
        /** 每次 SDK 授权停在途中，等用例给结果。 */
        val sdk = mutableListOf<CompletableDeferred<BaichuanAuthResult>>()
        private val baichuan = FakeBaichuan(available = true, sdkToken = true)
        private val adapter =
            object : BaichuanAdapter by baichuan {
                override suspend fun authorize(appKey: String): BaichuanAuthResult =
                    CompletableDeferred<BaichuanAuthResult>().also { sdk += it }.await()
            }
        private val ports = FakePorts()

        /** 系统浏览器打不打得开；打开的那一刻可以顺带做别的。 */
        var browser: () -> Boolean = { true }
        private val jump =
            object : JumpPorts by ports {
                override fun openBrowser(url: String): Boolean = ports.openBrowser(url) && browser()
            }
        val c =
            AuthManageController(
                pageApi,
                TradeJumpExecutor(jump, adapter, { }, { 0L }, { TradeFixtures.NOW }),
                jump,
                FakeWebCode(available = false),
                adapter,
                test.backgroundScope,
                clock = { test.testScheduler.currentTime },
                bindingChanges = changes,
                identity = { identity },
                confirmations = shared,
            )
        val state get() = c.state.value
        val taobao get() = state.rows.first { it.platform == "taobao" }
        val pdd get() = state.rows.first { it.platform == "pdd" }

        fun load() = act { c.load() }

        fun hide() = act { c.onBackground() }

        fun show() = act { c.onForeground() }

        fun leave() = act { c.leave() }

        fun tap(platform: String = "taobao") = act { c.authorize(platform) }

        private fun act(block: () -> Unit) {
            block()
            test.runCurrent()
        }

        /** 点淘宝【去授权】，SDK 授权在途。 */
        fun launchSdk() {
            val before = sdk.size
            tap()
            succeed(urls().last(), SDK_CONTEXT)
            assertEquals("前提：SDK 授权在途", before + 1, sdk.size)
        }

        /** SDK 授权有了结局。 */
        fun answerSdk(result: BaichuanAuthResult) = act { sdk.last().complete(result) }

        /** 授权页把凭证交回来：绑定已提交，返回这个请求。 */
        fun giveCredential(): FakeTradeApi.Pending {
            val before = binds().size
            answerSdk(TOKEN)
            assertEquals("前提：绑定已提交", before + 1, binds().size)
            return binds().last()
        }

        /** 在眼前提交绑定，没有结果。 */
        fun submit(): FakeTradeApi.Pending {
            launchSdk()
            return giveCredential()
        }

        /** 绑定返回 30104：凭证作废，正在重新取授权地址，返回这个请求。 */
        fun renewCredential(): FakeTradeApi.Pending {
            val request = submit()
            val before = urls().size
            fail(request, 30104)
            assertEquals("前提：重新取授权地址", before + 1, urls().size)
            return urls().last()
        }

        /** 点拼多多【去授权】，外跳一次（[browser] 定打不打得开）。 */
        fun startPdd() {
            tap("pdd")
            succeed(urls().last(), """{"auth_jump":${TradeFixtures.plan("h5" to "https://auth.example.test/p")}}""")
        }

        /** 点拼多多【去授权】，外跳，凑狸进后台。 */
        fun jumpToPdd() {
            startPdd()
            assertEquals("前提：外跳一次", 1, ports.launched.size)
            hide()
        }

        /** 点得出一次新的授权。 */
        fun assertCanStart(what: String) {
            val before = urls().size
            tap()
            assertEquals("$what：点【去授权】发得出", before + 1, urls().size)
        }

        fun assertCannotStart(what: String) {
            val before = urls().size
            tap()
            assertEquals("$what：点【去授权】发不出", before, urls().size)
        }

        fun assertSilent(what: String) {
            assertNull("$what：不提示", state.toast)
            assertNotEquals("$what：不播报", true, state.returned?.announce)
        }

        /** 不提示、不播报，也不挪焦点。 */
        fun assertNothingTold(what: String) {
            assertSilent(what)
            assertNull("$what：不挪焦点", state.returned)
        }
    }

    companion object {
        const val RATE_LIMITED = 42901
        const val RETRY_AFTER = 60_000L
        private const val TOKEN_TTL = 7200L
        const val ACTIVE = """{"items":[{"platform":"taobao","status":"active"},{"platform":"pdd","status":"active"}]}"""
        const val UNBOUND = """{"items":[{"platform":"taobao","status":"unbound"},{"platform":"pdd","status":"unbound"}]}"""
        const val BOUND = """{"platform":"taobao","status":"active"}"""
        val TOKEN = BaichuanAuthResult.Token("fixture-sdk-token", TOKEN_TTL)
        const val SDK_CONTEXT = """{"state":"st_01","auth_methods":["sdk_token"],"sdk_app_key":"fixture-sdk-app-key"}"""
    }
}
