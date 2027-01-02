package com.couli.feature.trade

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 等淘宝网页授权时，这次购买不再算数了（离开页面、换了登录、另起一次购买）：本页不再占着那次回跳，之后到的留给「没有页面在等」的处理
 * （[WebCodeOrphanHandler]；BR-ID-10、BR-ID-17），本页不绑定、不提示、不接着买。真实的执行器与回跳收件箱，本地假服务与假时钟。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseAuthWaitTest {
    /** 打开网页授权之后在收件箱里等回跳，与正式的授权器相同；没有浏览器、没有超时。 */
    private class WaitingWebCode(
        private val inbox: WebCodeInbox,
    ) : WebCodeAuthorizer {
        val states = mutableListOf<String>()
        override val available: Boolean = true

        override suspend fun authorize(
            authUrl: String,
            state: String,
        ): AuthStepResult {
            states += state
            return when (val callback = inbox.await(webCodeStateSha256(state))) {
                is WebCodeCallback.Code -> AuthStepResult.Credential(AuthCredential.WebCode(callback.code))
                is WebCodeCallback.Incomplete -> AuthStepResult.Failed
            }
        }
    }

    private class Page(
        private val test: TestScope,
    ) {
        val api = FakeTradeApi()
        val ports = FakePorts(browserOpens = true)
        val env =
            FakeEnv().also {
                it.card = TradeFixtures.card()
                it.member = "fixture-member-a"
            }
        val inbox = WebCodeInbox { TradeFixtures.NOW }
        val web = WaitingWebCode(inbox)
        val pending = MemoryPurchasePending { TradeFixtures.NOW }
        private val baichuan = FakeBaichuan()
        private var keys = 0
        val c =
            OpenPurchaseController(
                api = api,
                executor = TradeJumpExecutor(ports, baichuan, {}, { test.testScheduler.currentTime }, { TradeFixtures.NOW }),
                ports = ports,
                env = env,
                pending = pending,
                counter = AuthSheetCounter(),
                // 不出下单须知
                tips = JumpTipService(api) { null },
                webCode = web,
                baichuan = baichuan,
                scope = test.backgroundScope,
                clock = { test.testScheduler.currentTime },
                keyGenerator = { "key-${++keys}" },
            )
        val state get() = c.state.value
        val opens get() = calls(TradeOperations.OPEN_LINK)
        val binds get() = calls(TradeOperations.BIND_UNION)

        fun calls(operation: String) = api.calls.filter { it.call.operationId == operation }

        fun click() {
            c.buy(checkNotNull(env.card), null)
            test.runCurrent()
        }

        /** 点购买、要先授权、点【去授权】：停在等 [state] 的回跳。 */
        fun waitFor(state: String) {
            click()
            api.fail(opens.last(), 30101, """{"auth_url":"https://oauth.example.test/a","state":"$state","auth_methods":["web_code"]}""")
            test.runCurrent()
            c.authorize()
            test.runCurrent()
            assertEquals("前提：在等这一次的回跳", state, web.states.last())
            assertEquals("前提：说明还开着", PurchaseDialog.AuthSheet("taobao", busy = true), this.state.dialog)
        }

        fun returned(state: String) {
            inbox.deliver(WebCodeCallback.Code("code-$state", state))
            test.runCurrent()
        }

        fun leaveAndReturn() {
            c.onBackground()
            test.runCurrent()
            c.onForeground()
            test.runCurrent()
        }

        /** [state] 的回跳没有被本页拿走；取走它，与收到回跳的那一侧相同。 */
        fun assertLeftForOthers(
            name: String,
            state: String,
        ) {
            val callback = inbox.takeUnclaimed(webCodeStateSha256(state)) as? WebCodeCallback.Code
            assertEquals("$name：回跳没有被本页拿走", "code-$state", callback?.code)
        }

        fun assertSilent(
            name: String,
            opens: Int = 1,
        ) {
            assertNull("$name：不留弹层", state.dialog)
            assertNull("$name：不提示", state.toast)
            assertEquals("$name：不接着买", opens, this.opens.size)
            assertEquals("$name：不外跳", emptyList<String>(), ports.launched)
        }
    }

    @Test
    fun leavingThePageStopsTheWait() =
        runTest {
            val page = Page(this)
            page.waitFor(FIRST)
            page.c.leave()
            runCurrent()
            page.returned(FIRST)
            page.assertLeftForOthers("离开页面", FIRST)
            assertEquals("本页不绑定", 0, page.binds.size)
            assertEquals("不接着买", 1, page.opens.size)
            assertEquals(emptyList<String>(), page.ports.launched)
            assertNull("不提示", page.state.toast)
            assertNull("待办删除", page.pending.peek())
        }

    /** 换了账号、退出、同一个人退出又登录，再回到这一页：上一次登录的授权不再等。 */
    @Test
    fun anotherLoginStopsTheWait() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this)
                page.waitFor(FIRST)
                page.env.change()
                page.leaveAndReturn()
                page.returned(FIRST)
                page.assertLeftForOthers(name, FIRST)
                assertEquals("$name：本页不绑定", 0, page.binds.size)
                page.assertSilent(name)
            }
        }

    /** 换了登录之后又为自己买、自己授权：只等新的那一次；上一次的回跳晚到也不影响它。 */
    @Test
    fun onlyTheLatestAuthorisationIsWaitedFor() =
        runTest {
            val page = Page(this)
            page.waitFor(FIRST)
            page.env.loginEpoch += 1
            page.leaveAndReturn()
            page.waitFor(SECOND)
            page.returned(FIRST)
            page.assertLeftForOthers("上一次的", FIRST)
            assertEquals("上一次的不绑定", 0, page.binds.size)
            page.returned(SECOND)
            val bind = page.binds.single().call
            assertTrue("绑定的是这一次的：${bind.body}", bind.body.orEmpty().contains("code-$SECOND"))
            page.api.succeed(page.binds.single(), ACTIVE)
            runCurrent()
            assertEquals("接着买一次", 3, page.opens.size)
        }

    /** 授权成功、接着买的那一次也会作废旧授权：不能把自己也停掉，照常买到底，只外跳一次。 */
    @Test
    fun aFinishedAuthorisationStillBuysOnce() =
        runTest {
            val page = Page(this)
            page.waitFor(FIRST)
            page.returned(FIRST)
            page.api.succeed(page.binds.single(), ACTIVE)
            runCurrent()
            assertEquals("接着买一次", 2, page.opens.size)
            page.api.succeed(page.opens.last(), TradeFixtures.openResult(plan = TradeFixtures.plan("h5" to WEB)))
            runCurrent()
            assertEquals("外跳一次", listOf("browser:$WEB"), page.ports.launched)
            assertNull(page.state.dialog)
            assertNull("待办用掉", page.pending.peek())
            page.leaveAndReturn()
            assertEquals("不重复买", 2, page.opens.size)
            assertEquals("只绑定一次", 1, page.binds.size)
        }

    /** 绑定已经发出去才离开或换登录：不再提交第二次，迟到的结果不提示、不接着买；同一个回跳也不交给别处再提交。 */
    @Test
    fun aBindAlreadySentIsNotSentAgain() =
        runTest {
            val changes: List<Pair<String, (Page) -> Unit>> =
                listOf<Pair<String, (Page) -> Unit>>("离开页面" to { it.c.leave() }) +
                    otherLogins.map { (name, change) ->
                        name to { page: Page ->
                            page.env.change()
                            page.leaveAndReturn()
                        }
                    }
            for ((name, change) in changes) {
                val page = Page(this)
                page.waitFor(FIRST)
                page.returned(FIRST)
                assertEquals("$name：前提，绑定已发出", 1, page.binds.size)
                change(page)
                runCurrent()
                page.api.succeed(page.binds.single(), ACTIVE)
                runCurrent()
                assertEquals("$name：不再提交", 1, page.binds.size)
                assertNull("$name：同一个回跳不交给别处", page.inbox.takeUnclaimed(webCodeStateSha256(FIRST)))
                assertEquals("$name：不接着买", 1, page.opens.size)
                assertEquals("$name：不外跳", emptyList<String>(), page.ports.launched)
                assertNull("$name：不提示", page.state.toast)
                assertNull("$name：待办删除", page.pending.peek())
            }
        }

    /** 换了登录时绑定正在确认：确认中的说明收起，绑定失败的结果也不给现在的人看。 */
    @Test
    fun aFailedBindOfTheFormerLoginIsNotShown() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this)
                page.waitFor(FIRST)
                page.returned(FIRST)
                assertNotNull("$name：前提，正在确认", page.state.dialog)
                page.env.change()
                page.leaveAndReturn()
                page.api.fail(page.binds.single(), 50001)
                runCurrent()
                page.assertSilent(name)
                assertEquals("$name：不再提交", 1, page.binds.size)
            }
        }

    private val otherLogins =
        listOf<Pair<String, FakeEnv.() -> Unit>>(
            "换了账号" to {
                member = "fixture-member-b"
                loginEpoch += 1
            },
            "退出登录" to {
                member = null
                loggedIn = false
                loginEpoch += 1
            },
            "同一个人退出又登录" to { loginEpoch += 1 },
        )

    private companion object {
        const val FIRST = "st_01"
        const val SECOND = "st_02"
        const val ACTIVE = """{"platform":"taobao","status":"active"}"""
        const val WEB = "https://item.example.test/1"
    }
}
