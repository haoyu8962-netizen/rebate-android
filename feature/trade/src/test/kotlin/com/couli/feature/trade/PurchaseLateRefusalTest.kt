package com.couli.feature.trade

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 买不了的结论晚到（BR-PRICE-14、BR-PRICE-08、03 §4.5）：什么时候到都交给发起页记下；用户还在等的给原因，已经取消或离开的不提示。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PurchaseLateRefusalTest {
    private class Page(
        private val test: TestScope,
        list: Boolean = false,
    ) {
        val api = FakeTradeApi()
        val card = TradeFixtures.card(platform = "jd")
        val env =
            FakeEnv().also {
                it.card = card
                it.member = "member-a"
                it.listPage = list
            }
        private val ports = FakePorts(installed = "true", appLaunches = true)
        private val baichuan = FakeBaichuan()
        val controller =
            OpenPurchaseController(
                api = api,
                executor = TradeJumpExecutor(ports, baichuan, {}, { test.testScheduler.currentTime }, { TradeFixtures.NOW }),
                ports = ports,
                env = env,
                pending = MemoryPurchasePending(),
                counter = AuthSheetCounter(),
                tips = JumpTipService(api) { "session" },
                webCode = FakeWebCode(),
                baichuan = baichuan,
                scope = test.backgroundScope,
                clock = { test.testScheduler.currentTime },
            )
        val state get() = controller.state.value
        private val opens get() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }
        val sent get() = opens.size

        fun click() {
            controller.buy(card, null)
            test.runCurrent()
            assertEquals("前提：open 在途", PurchasePhase.LOADING, state.phase)
        }

        fun timeOut() {
            test.advanceTimeBy(OpenPurchaseController.TIMEOUT_MILLIS)
            test.runCurrent()
            assertEquals("前提：超时条在", PurchasePhase.TIMEOUT, state.phase)
        }

        fun answer(data: String) {
            api.succeed(opens.last(), data)
            test.runCurrent()
        }

        fun fail(
            code: Int,
            data: String = "{}",
        ) {
            api.fail(opens.last(), code, data)
            test.runCurrent()
        }

        fun saysNothing() {
            assertNull("不弹框", state.dialog)
            assertNull("不出轻提示", state.toast)
            assertEquals("不跳页", 0, env.opened.size)
        }
    }

    /** 三种「买不了」与各自的错误码；响应里带的新价不重要。 */
    private val refusals: List<Pair<Int, Page.() -> Unit>> =
        listOf(
            30141 to { fail(30141) },
            30121 to { fail(30121) },
            30141 to
                { answer(TradeFixtures.openResult(priceChanged = true, newFinal = 4990, newLink = "link-2", availability = "off_shelf")) },
        )

    private fun eachRefusal(
        before: Page.() -> Unit,
        check: Page.(Int) -> Unit,
    ) = runTest {
        refusals.forEach { (code, reply) ->
            val page = Page(this)
            page.click()
            page.before()
            page.reply()
            page.check(code)
        }
    }

    @Test fun afterATimeoutTheReasonReplacesTheTimeoutBar() =
        eachRefusal({ timeOut() }) { code ->
            assertEquals("$code 超时条收起", PurchasePhase.IDLE, state.phase)
            assertEquals("$code 交给发起页", listOf(code), env.cannotBuy.map { it.second })
            assertEquals("$code 用户还在等，要说原因", listOf(false), env.silences)
            assertEquals("$code 不去补查买不了的商品", 0, env.refetched)
            saysNothing()
            controller.retryAfterTimeout()
            assertEquals("$code 没有可重试的了", 1, sent)
        }

    @Test fun afterCancellingItIsOnlyRemembered() =
        eachRefusal({ controller.cancelLoading() }) { code ->
            assertEquals("$code 照样记下", listOf(code), env.cannotBuy.map { it.second })
            assertEquals("$code 不提示", listOf(true), env.silences)
            assertEquals(0, env.refetched)
            assertEquals("$code 卡片由发起页自己处理", card, env.card)
            saysNothing()
        }

    @Test fun inTheBackgroundItIsOnlyRemembered() =
        eachRefusal({
            timeOut()
            controller.onBackground()
        }) { code ->
            assertEquals("$code 照样记下", listOf(code), env.cannotBuy.map { it.second })
            assertEquals("$code 不提示", listOf(true), env.silences)
            assertEquals("$code 回来时没有超时条", PurchasePhase.IDLE, state.phase)
            saysNothing()
        }

    /** 超时后离开过前台，回来之后才到：一样只记下。 */
    @Test fun comingBackFromTheBackgroundItIsOnlyRemembered() =
        eachRefusal({
            timeOut()
            controller.onBackground()
            controller.onForeground()
            assertEquals("前提：回来时超时条还在", PurchasePhase.TIMEOUT, state.phase)
        }) { code ->
            assertEquals("$code 照样记下", listOf(code), env.cannotBuy.map { it.second })
            assertEquals("$code 不提示", listOf(true), env.silences)
            assertEquals("$code 超时条收起", PurchasePhase.IDLE, state.phase)
            saysNothing()
        }

    @Test fun anotherAccountIsNotToldAndNothingIsRemembered() =
        eachRefusal({
            timeOut()
            env.member = "member-b"
            env.loginEpoch = 1
        }) { code ->
            assertEquals("$code", 0, env.cannotBuy.size)
            assertEquals("$code 卡片不动", card, env.card)
            saysNothing()
        }

    @Test fun afterLeavingThePageNothingHappens() =
        eachRefusal({ controller.leave() }) { code ->
            assertEquals("$code", 0, env.cannotBuy.size)
            saysNothing()
        }

    /** 别的晚到结果照旧：更新卡片，超时条留着，重试还是同一次。 */
    @Test
    fun anOrdinaryLateAnswerKeepsTheTimeoutBar() =
        runTest {
            val page = Page(this)
            page.click()
            page.timeOut()
            page.answer(TradeFixtures.openResult(newFinal = 4700, newLink = "link-2"))
            assertEquals(PurchasePhase.TIMEOUT, page.state.phase)
            assertEquals(0, page.env.cannotBuy.size)
            assertEquals(JsonPrimitive("link-2"), page.env.card?.get("link_id"))
        }

    /** 列表转到详情去说的，是服务端那一句，连同追踪号（BR-TEXT-14）；本机自己知道在维护的没有这两样。 */
    @Test
    fun theDetailGetsTheSameSentenceAndTrace() =
        runTest {
            val answered = Page(this, list = true)
            answered.click()
            answered.fail(50301)
            val stop = PurchaseStop(PurchaseStop.MAINTENANCE, textKey = "error.50301", traceId = FakeTradeApi.TRACE)
            assertEquals(listOf(stop), answered.env.stops.map { it.second })

            val detail = Page(this)
            detail.controller.explain(detail.card, stop)
            assertEquals("error.50301" to FakeTradeApi.TRACE, detail.state.toast?.let { it.key to it.traceId })

            val known = Page(this, list = true)
            known.env.status = "maintenance"
            known.controller.buy(known.card, null)
            runCurrent()
            assertEquals(listOf(PurchaseStop(PurchaseStop.MAINTENANCE)), known.env.stops.map { it.second })
        }

    /** 没有自己排法的发起页（对话）：原因留在弹框里直到用户关掉，唯一的去处是【搜相似商品】，没有【仍去购买（无返利）】。 */
    @Test
    fun aPageWithoutItsOwnLayoutKeepsTheReasonUntilDismissed() =
        runTest {
            val page = Page(this)
            page.click()
            page.fail(30121)
            page.controller.sayCannotBuy(30121)
            advanceTimeBy(60_000)
            val dialog = page.state.dialog as? PurchaseDialog.Notice
            assertEquals("${page.state}", "error.30121", dialog?.textKey)
            val actions = listOfNotNull(dialog?.let(::noticePrimary), dialog?.let(::noticeSecondary))
            assertEquals(listOf("btn.search_similar", TradeKeys.OK), actions.map { it.first })
            actions.first().second(page.controller)
            assertNull(page.state.dialog)
            val (route, params) = page.env.opened.single()
            assertEquals("Search", route)
            assertEquals(JsonObject(mapOf("q" to JsonPrimitive("milk"), "platform" to JsonPrimitive("jd"))), params)
            assertTrue("没有再发 open", page.sent == 1)
        }
}
