package com.couli.feature.trade

import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.PageApi
import com.couli.core.network.SessionIdentity
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import java.lang.reflect.Modifier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权管理页的一次【去授权】（08 BR-ID-17 细则；页面规格 app-auth-manage §2「授权回来的结果」）：
 * - a：只算点的那一下的那次登录、那个环境；之后才回来的凭证不提交；
 * - b：几个页面同时只有一次在进行；取消、失败、离开、退出登录都让出来；
 * - c：页面不在眼前时，授权请求的失败不留提示，限流与停用照样生效；
 * - d：页面离开，网络线程立刻看得到。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthManageAttemptTest {
    private val api = FakeTradeApi()
    private var identity = login(1)
    private var epochs = CallEpochs(privacy = 0, environment = 0)
    private val pageApi =
        object : PageApi by api {
            override fun epochs(): CallEpochs = this@AuthManageAttemptTest.epochs
        }

    private fun login(epoch: Long) = SessionIdentity(known = true, account = MEMBER, loginEpoch = epoch, partition = null)

    private fun TestScope.shared() = AuthConfirmations(backgroundScope, { identity }, { testScheduler.currentTime })

    /** 打开一个授权管理页，淘宝、拼多多都未授权；[sdk] 是这一页的 SDK 授权，每次都停在途中等测试给结果。 */
    private inner class Page(
        private val test: TestScope,
        shared: AuthConfirmations,
    ) {
        val sdk = mutableListOf<CompletableDeferred<BaichuanAuthResult>>()
        private val baichuan = FakeBaichuan(available = true, sdkToken = true)
        private val adapter =
            object : BaichuanAdapter by baichuan {
                override suspend fun authorize(appKey: String): BaichuanAuthResult =
                    CompletableDeferred<BaichuanAuthResult>().also { sdk += it }.await()
            }
        private val ports = FakePorts()
        val c =
            AuthManageController(
                pageApi,
                TradeJumpExecutor(ports, adapter, { }, { 0L }, { TradeFixtures.NOW }),
                ports,
                FakeWebCode(available = false),
                adapter,
                test.backgroundScope,
                clock = { test.testScheduler.currentTime },
                identity = { identity },
                confirmations = shared,
            )
        val state get() = c.state.value

        init {
            c.load()
            test.runCurrent()
            api.succeed(api.last(TradeOperations.LIST_UNION_BINDINGS), UNBOUND)
            test.runCurrent()
        }

        fun tap() {
            c.authorize("taobao")
            test.runCurrent()
        }

        /** 点【去授权】并拿到授权地址：SDK 授权在途。换了登录之后列表可能正在重新查，先让它回来。 */
        fun launchSdk() {
            api.calls
                .filter { it.call.operationId == TradeOperations.LIST_UNION_BINDINGS && !it.result.isCompleted }
                .forEach { api.succeed(it, UNBOUND) }
            test.runCurrent()
            val before = sdk.size
            tap()
            api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), AUTH_CONTEXT)
            test.runCurrent()
            assertEquals("前提：SDK 授权在途", before + 1, sdk.size)
        }

        fun answer(
            result: BaichuanAuthResult = BaichuanAuthResult.Token("fixture-sdk-token", TOKEN_TTL),
            index: Int = sdk.lastIndex,
        ) {
            sdk[index].complete(result)
            test.runCurrent()
        }

        fun assertIdleAndSilent(what: String) {
            assertNull("$what：【去授权】复原", state.busyPlatform)
            assertNull("$what：不提示", state.toast)
        }
    }

    private fun urls() = api.calls.filter { it.call.operationId == TradeOperations.GET_UNION_AUTH_URL }

    private fun binds() = api.calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    private fun TestScope.fail(
        op: String,
        code: Int,
        disableMillis: Long? = null,
    ) {
        api.fail(api.last(op), code, disableMillis = disableMillis)
        runCurrent()
    }

    // ---------------------------------------------------------------- a：点的那一下的登录与环境

    @Test
    fun a01_aCredentialFromBeforeSigningInAgainIsNotSubmitted() =
        runTest {
            val page = Page(this, shared())
            page.launchSdk()
            identity = login(2)
            page.answer()
            assertEquals("同一个账号重新登录之后：绑定请求为零", 0, binds().size)
            page.assertIdleAndSilent("旧凭证")
            page.launchSdk()
            page.answer()
            assertEquals("重新点一次照常提交", 1, binds().size)
        }

    @Test
    fun a02_aCredentialFromBeforeTheEnvironmentSwitchIsNotSubmitted() =
        runTest {
            val page = Page(this, shared())
            page.launchSdk()
            epochs = CallEpochs(privacy = 0, environment = 1)
            page.answer()
            assertEquals("绑定请求为零", 0, binds().size)
            page.assertIdleAndSilent("旧凭证")
        }

    @Test
    fun a03_anAuthorizationAddressFromBeforeSigningInAgainOpensNothing() =
        runTest {
            val page = Page(this, shared())
            page.tap()
            identity = login(2)
            api.succeed(urls().single(), AUTH_CONTEXT)
            runCurrent()
            assertEquals("不拉起授权", 0, page.sdk.size)
            page.assertIdleAndSilent("旧授权地址")
        }

    @Test
    fun a04_anExpiredCredentialFromBeforeSigningInAgainIsNotRenewed() =
        runTest {
            val page = Page(this, shared())
            page.launchSdk()
            page.answer()
            identity = login(2)
            fail(TradeOperations.BIND_UNION, 30104)
            assertEquals("不重新取授权地址", 1, urls().size)
            assertEquals("不再拉起授权", 1, page.sdk.size)
            page.assertIdleAndSilent("旧凭证过期")
        }

    /** 主线程核对之后、网络层写出之前才重新登录：归属已经不在，网络层不写出。 */
    @Test
    fun a05_theBindingRequestBelongsToTheSignInThatTapped() =
        runTest {
            val page = Page(this, shared())
            page.launchSdk()
            page.answer()
            val owner = checkNotNull(binds().single().call.ownership)
            page.c.leave()
            assertTrue("离开页面：已提交的照常等结果", owner.stillOwned())
            identity = SessionIdentity(known = false, account = null, loginEpoch = 1, partition = null)
            assertTrue("暂时不知道是谁：不算换人", owner.stillOwned())
            identity = login(2)
            assertFalse("重新登录：不再归它", owner.stillOwned())
            assertEquals("环境与隐私世代取点的那一下", CallEpochs(privacy = 0, environment = 0), owner.epochs)
        }

    // ---------------------------------------------------------------- b：同时只有一次

    @Test
    fun b01_aSecondPageCannotStartWhileTheFirstIsStillInTheAuthorizationPage() =
        runTest {
            val shared = shared()
            val below = Page(this, shared)
            below.launchSdk()
            below.c.onBackground()
            val front = Page(this, shared)
            front.tap()
            assertEquals("不再取授权地址", 1, urls().size)
            front.assertIdleAndSilent("第二页")
            assertEquals("凭证还没交：不说在确认", emptySet<String>(), front.state.confirming)
            below.answer()
            assertEquals("只提交一次绑定", 1, binds().size)
            assertEquals("交上去之后两页都在确认", setOf("taobao"), front.state.confirming)
            front.tap()
            assertEquals("确认中也发不出第二次", 1, urls().size)
        }

    @Test
    fun b02_everyEndingLetsTheOtherPageStart() =
        runTest {
            val endings =
                listOf<Pair<String, Page.() -> Unit>>(
                    "用户取消" to { answer(BaichuanAuthResult.Cancelled) },
                    "SDK 失败" to { answer(BaichuanAuthResult.Failed) },
                    "没拉起来" to { answer(BaichuanAuthResult.NotLaunched) },
                    "页面离开、SDK 没有回音" to { c.leave() },
                )
            for ((what, end) in endings) {
                val shared = shared()
                val below = Page(this, shared)
                below.launchSdk()
                below.c.onBackground()
                val front = Page(this, shared)
                val sent = urls().size
                front.tap()
                assertEquals("$what 之前：发不出", sent, urls().size)
                below.end()
                runCurrent()
                front.launchSdk()
                val bound = binds().size
                below.answer(index = 0)
                assertEquals("$what 之后：旧凭证不提交", bound, binds().size)
                front.answer()
                assertEquals("$what 之后：第二页照常提交", bound + 1, binds().size)
            }
        }

    /** 取授权地址时页面就被盖住：地址回来不拉起，也不占着。 */
    @Test
    fun b03_anAddressThatArrivesWhileCoveredLetsTheOtherPageStart() =
        runTest {
            val shared = shared()
            val below = Page(this, shared)
            below.tap()
            val address = urls().single()
            below.c.onBackground()
            val front = Page(this, shared)
            api.succeed(address, AUTH_CONTEXT)
            runCurrent()
            assertEquals("不从后台拉起", 0, below.sdk.size)
            front.launchSdk()
        }

    /** 退出登录后页面还在、SDK 一直没有回音：按钮要能再点；旧回调不动新的这一次。 */
    @Test
    fun b04_signingOutGivesTheButtonBackWithoutWaitingForTheSdk() =
        runTest {
            val shared = shared()
            val page = Page(this, shared)
            page.launchSdk()
            identity = login(2)
            shared.clear()
            runCurrent()
            page.assertIdleAndSilent("退出登录")
            page.launchSdk()
            page.answer(index = 0)
            assertEquals("旧凭证不提交", 0, binds().size)
            assertEquals("新的这一次仍在进行", "taobao", page.state.busyPlatform)
            page.answer(index = 1)
            assertEquals("新凭证照常提交", 1, binds().size)
        }

    // ---------------------------------------------------------------- c：页面不在眼前

    @Test
    fun c01_aFailedAddressRequestWhileHiddenLeavesNoHint() =
        runTest {
            val failures =
                listOf<Pair<String, FakeTradeApi.Pending.() -> Unit>>(
                    "50001" to { api.fail(this, 50001) },
                    "没有网络" to { result.complete(ApiResult.TransportFailure("disconnect", null, null, false)) },
                )
            for ((what, fail) in failures) {
                val page = Page(this, shared())
                page.tap()
                page.c.onBackground()
                urls().last().fail()
                runCurrent()
                page.assertIdleAndSilent(what)
                page.c.onForeground()
                runCurrent()
                page.assertIdleAndSilent("$what，回到前台")
                assertNull("$what：不挪焦点、不补读", page.state.returned)
            }
        }

    @Test
    fun c02_aFailedRenewalWhileHiddenLeavesNoHint() =
        runTest {
            val page = Page(this, shared())
            page.launchSdk()
            page.answer()
            fail(TradeOperations.BIND_UNION, 30104)
            assertEquals("前提：在重新取授权地址", 2, urls().size)
            page.c.onBackground()
            fail(TradeOperations.GET_UNION_AUTH_URL, 50001)
            page.c.onForeground()
            runCurrent()
            page.assertIdleAndSilent("恢复请求失败")
        }

    @Test
    fun c03_aRateLimitWhileHiddenStillHoldsTheButtons() =
        runTest {
            val page = Page(this, shared())
            page.tap()
            page.c.onBackground()
            fail(TradeOperations.GET_UNION_AUTH_URL, 42901, disableMillis = RETRY_AFTER)
            page.c.onForeground()
            runCurrent()
            page.assertIdleAndSilent("限流")
            assertTrue("照样置灰", page.state.rateLimited)
            page.tap()
            assertEquals("没到期不发", 1, urls().size)
            advanceTimeBy(RETRY_AFTER + 1)
            runCurrent()
            assertFalse("到期恢复", page.state.rateLimited)
        }

    @Test
    fun c04_aBlockedPlatformWhileHiddenIsShownButNotReadLater() =
        runTest {
            val page = Page(this, shared())
            page.tap()
            page.c.onBackground()
            fail(TradeOperations.GET_UNION_AUTH_URL, 30153)
            page.c.onForeground()
            runCurrent()
            page.assertIdleAndSilent("停用")
            val row = page.state.rows.first { it.platform == "taobao" }
            assertTrue("这一行变成停用", row.blocked)
            assertNull("不补读", page.state.returned)
        }

    /** 授权页 / SDK 的失败往往早于页面回到前台：用户正要回来看结果，照常提示。 */
    @Test
    fun c05_aFailedAuthorizationStepIsStillToldWhenTheUserComesBack() =
        runTest {
            val page = Page(this, shared())
            page.launchSdk()
            page.c.onBackground()
            page.answer(BaichuanAuthResult.Failed)
            page.c.onForeground()
            runCurrent()
            assertNotNull("提示授权失败", page.state.toast)
        }

    // ---------------------------------------------------------------- d：离开标记

    @Test
    fun d01_leavingIsVisibleToTheNetworkThread() =
        runTest {
            val page = Page(this, shared())
            page.tap()
            val owner = checkNotNull(urls().single().call.ownership)
            page.c.leave()
            assertTrue("离开时取消在途请求", owner in api.cancelled)
            assertFalse("之后不再归本页", owner.stillOwned())
            val field = AuthManageController::class.java.getDeclaredField("left")
            assertTrue("主线程写、网络线程读：要有可见性保证", Modifier.isVolatile(field.modifiers))
        }

    private companion object {
        const val MEMBER = "fixture-member-a"
        const val TOKEN_TTL = 7200L
        const val RETRY_AFTER = 60_000L
        const val UNBOUND = """{"items":[{"platform":"taobao","status":"unbound"},{"platform":"pdd","status":"unbound"}]}"""
        const val AUTH_CONTEXT = """{"state":"st_01","auth_methods":["sdk_token"],"sdk_app_key":"fixture-sdk-app-key"}"""
    }
}
