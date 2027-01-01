package com.couli.feature.trade

import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.Assert.assertTrue
import org.junit.Test

// 游客发起的购买得到 10001（需要登录）时，会话此刻是谁决定下一步（BR-ID-02「游客点购买 → 登录 → 自动恢复」，BR-ID-10 与它的细则「1xxxx 沿用原键」）：
// - 已经确认是会员：登录这一步已满足，以他重发一次原请求，不打开登录页、不留待办；重发前照登录后的恢复核对可购状态，只重发一次；
// - 仍是游客，或暂时读不出：照常登记待办、去登录；
// - 已登录但待办暂缓（第三方新号、phone_bound 还没查清）：只登记，不打开登录页；释放后恢复一次；
// - 已取消、超时、进过后台的不自动往下走。
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseGuestLoginReplayTest {
    /** 可以暂缓的待办。 */
    private class HoldablePending(
        private val inner: PurchasePending = MemoryPurchasePending(),
    ) : PurchasePending by inner {
        override var held = false
    }

    /** 一个购买页：还没登录。 */
    private class Page(
        private val test: TestScope,
    ) {
        val api = FakeTradeApi()
        val ports = FakePorts(appLaunches = true)
        val env =
            FakeEnv(loggedIn = false).apply {
                member = null
                card = TradeFixtures.card()
            }
        val pending = HoldablePending()
        private var keySeq = 0

        val c =
            OpenPurchaseController(
                api = api,
                executor =
                    TradeJumpExecutor(ports, FakeBaichuan(), { }, { test.testScheduler.currentTime }, { TradeFixtures.NOW }),
                ports = ports,
                env = env,
                pending = pending,
                counter = AuthSheetCounter(),
                tips = JumpTipService(api) { null },
                webCode = FakeWebCode(),
                baichuan = FakeBaichuan(),
                scope = test.backgroundScope,
                clock = { test.testScheduler.currentTime },
                keyGenerator = {
                    keySeq += 1
                    "key-$keySeq"
                },
                browserNoticeMillis = 0L,
            )

        val dialog: PurchaseDialog? get() = c.state.value.dialog
        val phase: String get() = c.state.value.phase
        val toast: String? get() =
            c.state.value.toast
                ?.key

        /** 打开过的页面。 */
        val routes: List<String> get() = env.opened.map { it.first }

        fun settle() = test.runCurrent()

        fun opens() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }

        fun buy() {
            c.buy(env.card!!, SPM)
            settle()
        }

        /** 登录完成：会话变成会员 A，App 随即通知本页恢复。 */
        fun signIn() {
            env.member = MEMBER_A
            env.loggedIn = true
            c.resumeAfterLogin()
            settle()
        }

        /** 待办释放，App 通知本页恢复。 */
        fun release() {
            pending.held = false
            c.resumeAfterLogin()
            settle()
        }

        /** 回答最近一次 open。 */
        fun fail(
            code: Int,
            data: String = "{}",
        ) {
            api.fail(opens().last(), code, data)
            settle()
        }

        fun succeed(data: String) {
            api.succeed(opens().last(), data)
            settle()
        }

        fun timeOut() {
            test.advanceTimeBy(OpenPurchaseController.TIMEOUT_MILLIS + 1)
            settle()
            assertEquals("前提：超时条", PurchasePhase.TIMEOUT, phase)
        }

        /** 最近一次 open 是以会员 A 重发的第一次那个请求。 */
        fun assertResentAsTheMember() {
            assertEquals("重发一次", 2, opens().size)
            val (first, second) = opens().map { it.call }
            assertEquals("同一个 link", first.pathParams, second.pathParams)
            assertEquals("原请求体", first.body, second.body)
            assertEquals("原键", first.idempotencyKey, second.idempotencyKey)
            assertEquals("固定登录的会员", MEMBER_A, second.expectedAccount)
            assertEquals("按有会话发", false, second.withoutSession)
        }
    }

    // ---------------------------------------------------------------- 请求带的身份

    @Test
    fun eachOpenIsSentAsWhoeverStartedIt() =
        runTest {
            val page = Page(this)
            page.buy()
            page.timeOut()
            page.c.retryAfterTimeout()
            page.settle()
            page.timeOut()
            page.signIn()
            page.c.retryAfterTimeout()
            page.settle()
            assertEquals(
                "游客点击、游客重试按没有会话发；登录之后的重试固定会员",
                listOf(null to true, null to true, MEMBER_A to false),
                page.opens().map { it.call.expectedAccount to it.call.withoutSession },
            )
        }

    // ---------------------------------------------------------------- 登录抢先完成

    @Test
    fun thePurchaseIsResentOnceAsTheMemberAndGoesOnForThem() =
        runTest {
            val page = Page(this)
            page.buy()
            page.signIn()
            // 之后才装上平台 App：重发的仍是原请求
            page.ports.installed = "true"
            page.fail(LOGIN_REQUIRED)
            assertEquals("不打开登录页", emptyList<String>(), page.routes)
            assertNull("不留待办", page.pending.peek())
            page.assertResentAsTheMember()
            assertEquals("加载中，可取消", PurchasePhase.LOADING, page.phase)

            page.succeed(TradeFixtures.openResult(priceChanged = true, newFinal = 5990))
            assertTrue("价格变了先确认：${page.dialog}", page.dialog is PurchaseDialog.ConfirmPrice)
            page.c.confirm()
            page.settle()
            assertEquals("确认之后外跳", listOf("scheme:demo-app://item"), page.ports.launched)

            page.c.resumeAfterLogin()
            page.settle()
            assertEquals("不再重发", 2, page.opens().size)
        }

    @Test
    fun aNoRebatePurchaseIsResentAsTheSameRequest() =
        runTest {
            val page = Page(this)
            page.buy()
            page.fail(QUOTE_FAILED)
            page.c.buyWithoutRebate()
            page.settle()
            val asked = page.opens().last().call
            page.signIn()
            page.fail(LOGIN_REQUIRED)
            assertEquals("重发一次", 3, page.opens().size)
            val resent = page.opens().last().call
            assertEquals("前提：无返利购买", JsonPrimitive(true), obj(asked.body!!)["no_rebate"])
            assertEquals("原请求体", asked.body, resent.body)
            assertEquals("原键", asked.idempotencyKey, resent.idempotencyKey)
            assertEquals("固定登录的会员", MEMBER_A, resent.expectedAccount)
            assertEquals("不打开登录页", emptyList<String>(), page.routes)
        }

    @Test
    fun theMembersOwnLoginRequiredReplyGoesToLogin() =
        runTest {
            val page = Page(this)
            page.buy()
            page.signIn()
            page.fail(LOGIN_REQUIRED)
            page.assertResentAsTheMember()
            page.fail(LOGIN_REQUIRED)
            assertEquals("会员的 10001 照常去登录", listOf(OpenPurchaseController.LOGIN_ROUTE), page.routes)
            assertEquals("不再自动重发", 2, page.opens().size)
            assertEquals(
                "待办留着原键",
                JsonPrimitive(
                    page
                        .opens()
                        .first()
                        .call.idempotencyKey,
                ),
                page.pending.peek()?.get("idempotency_key"),
            )
            assertEquals("不停在加载", PurchasePhase.IDLE, page.phase)
        }

    @Test
    fun nothingIsResentWhenThePlatformCanNoLongerBeBought() =
        runTest {
            for ((status, notice) in listOf("maintenance" to OpenPurchaseController.MAINTENANCE_KEY, "not_launched" to null)) {
                val page = Page(this)
                page.buy()
                page.signIn()
                page.env.status = status
                page.fail(LOGIN_REQUIRED)
                assertEquals("$status：不打开登录页", emptyList<String>(), page.routes)
                assertNull("$status：不留待办", page.pending.peek())
                assertEquals("$status：不重发", 1, page.opens().size)
                assertEquals("$status：提示", notice, page.toast)
                assertEquals("$status：不停在加载", PurchasePhase.IDLE, page.phase)
            }
        }

    @Test
    fun anotherPagesPendingPurchaseIsLeftAlone() =
        runTest {
            val page = Page(this)
            page.buy()
            page.signIn()
            page.pending.register(OTHER_PAGE_PENDING)
            page.fail(LOGIN_REQUIRED)
            page.assertResentAsTheMember()
            assertEquals("别的页面登记的待办不动", OTHER_PAGE_PENDING, page.pending.peek())
        }

    @Test
    fun aHeldPurchaseWaitsForTheReleaseWithoutAnotherLogin() =
        runTest {
            val page = Page(this)
            page.buy()
            page.pending.held = true
            page.signIn()
            page.fail(LOGIN_REQUIRED)
            assertEquals("已登录，不打开登录页", emptyList<String>(), page.routes)
            assertEquals("暂缓期间不重发", 1, page.opens().size)

            page.pending.held = false
            page.c.resumeAfterLogin()
            page.c.resumeAfterLogin()
            page.settle()
            page.assertResentAsTheMember()
            assertNull("待办已消费", page.pending.peek())
        }

    /** 暂缓时已经确认是谁登录的：释放时换成别人、退成游客、或这个人重新登录过，都不替此刻的人购买，也什么都不说。 */
    @Test
    fun aHeldPurchaseIsOnlyForTheLoginThatWasConfirmed() =
        runTest {
            val changes =
                listOf<Pair<String, Page.() -> Unit>>(
                    "换成别的会员" to {
                        env.member = MEMBER_B
                        env.loginEpoch += 1
                    },
                    "退成游客" to {
                        env.member = null
                        env.loggedIn = false
                    },
                    "同一个人重新登录" to { env.loginEpoch += 1 },
                )
            for ((name, change) in changes) {
                val page = heldPage(this)
                page.change()
                page.release()
                assertEquals("$name：不重发", 1, page.opens().size)
                assertEquals("$name：不打开登录页", emptyList<String>(), page.routes)
                assertNull("$name：本页待办作废", page.pending.peek())
                assertNull("$name：不提示", page.toast)
                assertEquals("$name：不停在加载", PurchasePhase.IDLE, page.phase)
            }
        }

    @Test
    fun aHeldPurchaseIsNotSentWhileTheIdentityIsUnknown() =
        runTest {
            val page = heldPage(this)
            page.env.identityKnown = false
            page.release()
            assertEquals("不重发", 1, page.opens().size)
            assertEquals("提示稍后再试", OpenPurchaseController.GENERIC_KEY, page.toast)
        }

    /** 暂缓期间又点了一次购买：上一次登记的登录待办由这次接手，不留在那里；别的页面登记的不动。 */
    @Test
    fun aNewClickTakesOverTheHeldPurchase() =
        runTest {
            val page = heldPage(this)
            page.buy()
            assertNull("上一次的待办删除", page.pending.peek())
            page.release()
            assertEquals("只有用户这一次点击发出", 2, page.opens().size)

            val other = heldPage(this)
            other.pending.register(OTHER_PAGE_PENDING)
            other.buy()
            assertEquals("别的页面登记的待办不动", OTHER_PAGE_PENDING, other.pending.peek())
        }

    /** 游客点购买后会员 A 登录、待办暂缓，匿名的 open 得到 10001：只登记，等释放。 */
    private fun heldPage(test: TestScope): Page {
        val page = Page(test)
        page.buy()
        page.pending.held = true
        page.signIn()
        page.fail(LOGIN_REQUIRED)
        assertEquals("前提：登记了本页的登录待办", JsonPrimitive("login"), page.pending.peek()?.get("kind"))
        return page
    }

    // ---------------------------------------------------------------- 不自动往下走、照常去登录

    @Test
    fun anInterruptedPurchaseIsNotResent() =
        runTest {
            val interruptions =
                listOf<Pair<String, Page.() -> Unit>>(
                    "取消" to { c.cancelLoading() },
                    "超时" to { timeOut() },
                    "进过后台" to {
                        c.onBackground()
                        c.onForeground()
                    },
                    "还在后台" to { c.onBackground() },
                )
            for ((name, interrupt) in interruptions) {
                val page = Page(this)
                page.buy()
                page.interrupt()
                page.signIn()
                page.fail(LOGIN_REQUIRED)
                page.c.onForeground()
                page.settle()
                assertEquals("$name：不重发", 1, page.opens().size)
                assertEquals("$name：不打开登录页", emptyList<String>(), page.routes)
                assertNull("$name：不留待办", page.pending.peek())
            }
        }

    @Test
    fun aGuestOrAnUnknownIdentityStillGoesToLogin() =
        runTest {
            val sessions =
                listOf<Pair<String, Page.() -> Unit>>(
                    "仍是游客" to { },
                    "读不出" to {
                        env.member = MEMBER_A
                        env.identityKnown = false
                    },
                )
            for ((name, session) in sessions) {
                val page = Page(this)
                page.buy()
                page.session()
                page.fail(LOGIN_REQUIRED)
                assertEquals("$name：去登录", listOf(OpenPurchaseController.LOGIN_ROUTE), page.routes)
                assertEquals("$name：登录之前不重发", 1, page.opens().size)
                page.c.onBackground()
                page.env.identityKnown = true
                page.signIn()
                page.c.onForeground()
                page.settle()
                page.assertResentAsTheMember()
                assertNull("$name：待办已消费", page.pending.peek())
            }
        }

    private companion object {
        const val MEMBER_A = "fixture-member-a"
        const val MEMBER_B = "fixture-member-b"
        const val SPM = "search.result_list.2"
        const val LOGIN_REQUIRED = 10001
        const val QUOTE_FAILED = 50303

        /** 另一个页面登记的登录待办（同一个 link）。 */
        val OTHER_PAGE_PENDING: JsonObject =
            obj("""{"kind":"login","link_id":"link-1","platform":"taobao","idempotency_key":"key-other","client_owner":"page-other#1"}""")

        fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    }
}
