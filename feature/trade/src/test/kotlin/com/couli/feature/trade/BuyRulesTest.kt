package com.couli.feature.trade

import com.couli.core.designsystem.BuyButtonOverride
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 购买规则（BR-PRICE-13 返利变为 0、BR-PRICE-14 与 BR-PRICE-08 买不了的商品、BR-ATTR-21 / 27 外跳登记）：真实的执行器与外跳，本地假服务
 * [FakeTradeApi]、假时钟。断言只看外跳、请求、弹层、轻提示、卡片内容与交给发起页的结论。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions") // 一条规则一个用例
class BuyRulesTest {
    /** 一个发起页。 */
    private inner class Page(
        private val test: TestScope,
        val card: JsonObject = TradeFixtures.card(),
        list: Boolean = false,
    ) {
        val api = FakeTradeApi()
        val ports = FakePorts(installed = "true", appLaunches = true)
        val env =
            FakeEnv().also {
                it.card = card
                it.listPage = list
                it.member = "member-a"
            }
        val events = mutableListOf<JsonObject>()
        private var keys = 0
        private val baichuan = FakeBaichuan()
        val controller =
            OpenPurchaseController(
                api = api,
                executor = TradeJumpExecutor(ports, baichuan, { events += it }, { test.testScheduler.currentTime }, { TradeFixtures.NOW }),
                ports = ports,
                env = env,
                pending = MemoryPurchasePending(),
                counter = AuthSheetCounter(),
                tips = JumpTipService(api) { "session" },
                webCode = FakeWebCode(),
                baichuan = baichuan,
                scope = test.backgroundScope,
                clock = { test.testScheduler.currentTime },
                keyGenerator = { "key-${++keys}" },
            )
        val state get() = controller.state.value
        val opens get() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }
        val shown get() = checkNotNull(env.card)

        fun click() {
            controller.buy(shown, null)
            test.runCurrent()
        }

        fun answer(response: String) {
            api.succeed(opens.last(), response)
            settle()
        }

        fun refuse(
            code: Int,
            data: String = "{}",
        ) {
            api.fail(opens.last(), code, data)
            settle()
        }

        /** 下单须知查询按三个平台都已读回答。 */
        fun settle() {
            test.runCurrent()
            api.calls.filter { it.call.operationId == TradeOperations.GET_TIPS && !it.result.isCompleted }.forEach {
                api.succeed(it, """{"jump_tip":{"taobao":"$READ","jd":"$READ","pdd":"$READ"},"inviter_before_buy":null}""")
            }
            test.runCurrent()
        }

        fun button(): BuyButtonOverride? = searchPurchaseButton(state, KeyTexts, shown, controller.currentCard) { controller.copyTpwd(it) }

        fun assertWentOutOnce(target: String = "scheme:demo-app://item") {
            assertEquals("外跳一次", listOf(target), ports.launched)
            assertEquals("登记一次外跳", listOf(shown.value("platform")), env.jumps)
            assertEquals("上报一次 link_jump", 1, events.size)
            assertEquals("只发一次 open", 1, opens.size)
        }

        fun assertStayed() {
            assertEquals("不外跳", emptyList<String>(), ports.launched)
            assertEquals("不登记外跳", emptyList<String>(), env.jumps)
            assertEquals("不上报 link_jump", 0, events.size)
        }
    }

    private object KeyTexts : TradeTexts {
        override fun text(key: String): String = key

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String = key
    }

    private fun JsonObject.value(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    /** 卡上决定返利那一格的字段。 */
    private fun JsonObject.rebate() = REBATE_FIELDS.associateWith { this[it].takeIf { value -> value !is JsonNull } }

    /** 除链接与报价时间之外，页面上看得到的全部内容。 */
    private fun JsonObject.visible() = filterKeys { it !in BOOKKEEPING }

    private fun gone(
        cause: String? = null,
        priceChanged: Boolean = false,
        newFinal: Long = 4678,
        newLink: String? = null,
        availability: String = "ok",
    ) = TradeFixtures.openResult(
        priceChanged = priceChanged,
        newFinal = newFinal,
        newLink = newLink,
        newMin = 0,
        newMax = 0,
        cause = cause,
        availability = availability,
    )

    private fun TestScope.rebateGoneGoesStraightOut(cause: String?) {
        listOf("taobao", "jd", "pdd").forEach { platform ->
            val page = Page(this, TradeFixtures.card(platform = platform))
            page.click()
            page.answer(gone(cause))
            assertNull("$platform 不弹框", page.state.dialog)
            assertNull("$platform 不出提示", page.state.toast)
            page.assertWentOutOnce()
            assertEquals("$platform 卡片不变", page.card.visible(), page.shown.visible())
        }
    }

    // ---------------------------------------------------------------- 返利从正数变 0（BR-PRICE-13）

    @Test fun rebateDroppingToZeroAtTheSamePriceJumpsWithoutAWord() = runTest { rebateGoneGoesStraightOut(null) }

    @Test fun aCompareCauseIsAnOrdinaryZeroRebate() = runTest { rebateGoneGoesStraightOut("price_compare") }

    @Test fun anUnknownCauseIsAnOrdinaryZeroRebate() = runTest { rebateGoneGoesStraightOut("later_added") }

    @Test
    fun buyingAgainAfterAZeroRebateIsAnOrdinaryPurchase() =
        runTest {
            val page = Page(this)
            page.click()
            page.answer(gone())
            page.click()
            assertEquals(2, page.opens.size)
            val (first, second) = page.opens.map { it.call }
            assertEquals("请求内容不变", first.body, second.body)
            assertEquals("链接不变", first.pathParams, second.pathParams)
            assertNotEquals("新的一次点击用新键", first.idempotencyKey, second.idempotencyKey)
            page.answer(TradeFixtures.openResult())
            assertEquals(2, page.ports.launched.size)
            assertEquals("返利还在", page.card.rebate(), page.shown.rebate())
        }

    /** 响应没给返利、给了 null：不知道，不当成 0。 */
    @Test
    fun aMissingRebateIsNotZero() =
        runTest {
            val full = Json.parseToJsonElement(TradeFixtures.openResult()).jsonObject
            val rebate = setOf("new_rebate_min_fen", "new_rebate_max_fen")
            listOf(JsonObject(full - rebate), JsonObject(full + rebate.associateWith { JsonNull })).forEach { response ->
                val page = Page(this)
                page.click()
                page.answer(response.toString())
                assertNull(page.state.dialog)
                page.assertWentOutOnce()
                assertNotEquals("0", page.shown.value("rebate_max_fen"))
                assertNotEquals("no_rebate", page.shown.value("rebate_basis"))
            }
        }

    /** 价格变了一点但没到要问的程度：直接走，价格和链接悄悄换新。 */
    @Test
    fun aSmallPriceMoveWithZeroRebateJumpsAndRefreshesThePrice() =
        runTest {
            val page = Page(this)
            page.click()
            page.answer(gone(newFinal = 4700, newLink = "link-2"))
            assertNull(page.state.dialog)
            assertNull(page.state.toast)
            page.assertWentOutOnce()
            assertEquals("4700", page.shown.value("final_price_fen"))
            assertEquals("link-2", page.shown.value("link_id"))
            assertEquals("返利一格不改", page.card.rebate(), page.shown.rebate())
        }

    /** 取消之后才到的响应：只换价格和链接。 */
    @Test
    fun aLateZeroRebateLeavesTheRebateAlone() =
        runTest {
            val page = Page(this)
            page.click()
            page.controller.cancelLoading()
            page.answer(gone(newFinal = 4990, priceChanged = true, newLink = "link-2"))
            page.assertStayed()
            assertNull(page.state.dialog)
            assertEquals("link-2", page.shown.value("link_id"))
            assertEquals("返利一格不改", page.card.rebate(), page.shown.rebate())
        }

    /** 用户自己选的无返利购买：返回 0 是这一次的结果，不写进卡片。 */
    @Test
    fun choosingToBuyWithoutRebateDoesNotMarkTheProduct() =
        runTest {
            val page = Page(this)
            page.click()
            page.refuse(30101, """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["web_code"]}""")
            page.controller.dismissDialog()
            page.controller.buyWithoutRebate()
            runCurrent()
            assertEquals(2, page.opens.size)
            page.answer(gone())
            assertEquals(1, page.ports.launched.size)
            assertEquals("返利一格不改", page.card.rebate(), page.shown.rebate())
        }

    // ---------------------------------------------------------------- 改价、券失效同时返利为 0

    private fun TestScope.asksAboutThePrice(
        response: String,
        newPrice: String,
    ): Page {
        val page = Page(this)
        page.click()
        page.answer(response)
        assertTrue("只问价格：${page.state.dialog}", page.state.dialog is PurchaseDialog.ConfirmPrice)
        assertNull(page.state.toast)
        page.assertStayed()
        assertEquals(newPrice, page.shown.value("final_price_fen"))
        assertEquals("link-2", page.shown.value("link_id"))
        assertEquals("返利一格不改", page.card.rebate(), page.shown.rebate())
        return page
    }

    @Test
    fun aPriceChangeWithZeroRebateAsksOnlyAboutThePriceThenJumps() =
        runTest {
            val page = asksAboutThePrice(gone(priceChanged = true, newFinal = 4990, newLink = "link-2"), "4990")
            page.controller.confirm()
            page.controller.confirm()
            page.settle()
            assertNull(page.state.toast)
            page.assertWentOutOnce()
            assertEquals("确认后返利一格仍不改", page.card.rebate(), page.shown.rebate())
        }

    @Test
    fun aLostCouponWithZeroRebateAsksOnlyAboutThePriceThenJumps() =
        runTest {
            val page = asksAboutThePrice(gone(newFinal = 5678, newLink = "link-2", availability = "coupon_gone"), "5678")
            page.controller.confirm()
            page.settle()
            page.assertWentOutOnce()
        }

    @Test
    fun aCompareCauseDoesNotReplaceThePriceQuestion() =
        runTest {
            asksAboutThePrice(gone("price_compare", priceChanged = true, newFinal = 4990, newLink = "link-2"), "4990")
            asksAboutThePrice(gone("price_compare", newFinal = 5678, newLink = "link-2", availability = "coupon_gone"), "5678")
        }

    @Test
    fun cancellingAPriceQuestionAlwaysSaysTheSameThing() =
        runTest {
            listOf(
                TradeFixtures.openResult(priceChanged = true, newFinal = 4990, newLink = "link-2"),
                TradeFixtures.openResult(newFinal = 5678, newLink = "link-2", availability = "coupon_gone"),
                gone(priceChanged = true, newFinal = 4990, newLink = "link-2"),
                gone(newFinal = 5678, newLink = "link-2", availability = "coupon_gone"),
            ).forEach { response ->
                val page = Page(this)
                page.click()
                page.answer(response)
                page.controller.dismissDialog()
                page.settle()
                assertEquals("buy.cancelled.price_updated", page.state.toast?.key)
                page.assertStayed()
                assertEquals(1, page.opens.size)
                assertEquals("link-2", page.shown.value("link_id"))
                assertEquals("返利一格不改", page.card.rebate(), page.shown.rebate())
            }
        }

    /** 改价后重取到的商品卡返利是 0：券前价、券额补上，返利一格还是原来的。 */
    @Test
    fun refillingThePriceDoesNotZeroTheRebate() =
        runTest {
            val page = asksAboutThePrice(gone(priceChanged = true, newFinal = 4990, newLink = "link-2"), "4990")
            assertEquals(1, page.env.refetched)
            page.env.answerRefetch(
                JsonObject(
                    page.card +
                        mapOf(
                            "price_fen" to JsonPrimitive(5990),
                            "coupon_fen" to JsonPrimitive(1000),
                            "final_price_fen" to JsonPrimitive(4990),
                            "rebate_min_fen" to JsonPrimitive(0),
                            "rebate_max_fen" to JsonPrimitive(0),
                            "rebate_basis" to JsonPrimitive("no_rebate"),
                        ),
                ),
            )
            assertEquals("5990", page.shown.value("price_fen"))
            assertEquals("返利一格不改", page.card.rebate(), page.shown.rebate())
        }

    // ---------------------------------------------------------------- 买不了的商品（BR-PRICE-14、BR-PRICE-08）

    private fun TestScope.cannotBuy(
        code: Int,
        reply: Page.() -> Unit,
    ) {
        listOf(true, false).forEach { list ->
            val page = Page(this, TradeFixtures.card(platform = "jd"), list)
            page.click()
            page.reply()
            page.assertStayed()
            assertNull("不弹框，也就没有【仍去购买（无返利）】", page.state.dialog)
            assertNull("结论由发起页显示", page.state.toast)
            assertEquals("只交一次，带错误码", listOf("tb:c1" to code), page.env.cannotBuy.map { (card, got) -> card.value("product_key") to got })
            assertEquals("不再发请求", 1, page.opens.size)
            assertEquals("不是平台一侧的原因", 0, page.env.stops.size)
        }
    }

    @Test fun anOffShelfErrorIsHandedToThePage() = runTest { cannotBuy(30141) { refuse(30141, """{"availability":"off_shelf"}""") } }

    @Test fun anOffShelfErrorWithoutDetailsIsHandedToThePage() = runTest { cannotBuy(30141) { refuse(30141) } }

    @Test fun anUnsupportedProductIsHandedToThePage() = runTest { cannotBuy(30121) { refuse(30121) } }

    @Test fun anOffShelfAnswerIsHandedToThePage() =
        runTest {
            cannotBuy(
                30141,
            ) { answer(TradeFixtures.openResult(availability = "off_shelf")) }
        }

    /** 下架先于券失效、改价与返利为 0。 */
    @Test fun offShelfComesBeforeEverythingElse() =
        runTest {
            cannotBuy(
                30141,
            ) { answer(gone("price_compare", priceChanged = true, newFinal = 4990, newLink = "link-2", availability = "off_shelf")) }
        }

    @Test
    fun clickingTwiceReportsTheUnbuyableProductOnce() =
        runTest {
            val page = Page(this)
            page.click()
            page.click()
            page.opens.toList().forEach { if (!it.result.isCompleted) page.api.fail(it, 30141) }
            page.settle()
            assertEquals(1, page.env.cannotBuy.size)
            page.assertStayed()
        }

    /** 换账号之后才到的结论属于上一个账号：不交给页面，卡片不动。 */
    @Test
    fun anAnswerForTheFormerAccountIsDropped() =
        runTest {
            val replies: List<Page.() -> Unit> =
                listOf(
                    { refuse(30141) },
                    { refuse(30121) },
                    { answer(TradeFixtures.openResult(availability = "off_shelf")) },
                )
            replies.forEach { reply ->
                val same = Page(this)
                same.click()
                same.reply()
                assertEquals("账号没变：交给页面", 1, same.env.cannotBuy.size)

                val switched = Page(this)
                switched.click()
                switched.env.member = "member-b"
                switched.env.loginEpoch = 1
                switched.reply()
                assertEquals("换了账号：丢弃", 0, switched.env.cannotBuy.size)
                assertEquals(switched.card, switched.shown)
                switched.assertStayed()
                assertNull(switched.state.dialog)
                assertNull(switched.state.toast)
            }
        }

    /** 同一个人退出又登录之后才到：同样不算这次登录的，不写卡、不外跳。 */
    @Test
    fun anAnswerFromBeforeSigningInAgainIsDropped() =
        runTest {
            val replies: List<Page.() -> Unit> = listOf({ refuse(30141) }, { answer(gone(newFinal = 4700, newLink = "link-2")) })
            replies.forEach { reply ->
                val page = Page(this)
                page.click()
                page.env.loginEpoch = 1
                page.reply()
                assertEquals(0, page.env.cannotBuy.size)
                assertEquals(page.card, page.shown)
                page.assertStayed()
                assertNull(page.state.toast)
            }
        }

    /** 别的页面先知道了买不了：这张卡还没改，点购买不发 open；已经问到价格变动的，点继续也不外跳。 */
    @Test
    fun aProductKnownToBeUnbuyableElsewhereIsNotBought() =
        runTest {
            val page = Page(this)
            page.env.unbuyable = true
            page.click()
            assertEquals(0, page.opens.size)

            val asked = asksAboutThePrice(gone(priceChanged = true, newFinal = 4990, newLink = "link-2"), "4990")
            asked.env.unbuyable = true
            asked.controller.confirm()
            asked.settle()
            asked.assertStayed()
        }

    /** 换账号之后才到的返利为 0：不替新账号外跳。 */
    @Test
    fun aZeroRebateForTheFormerAccountIsDropped() =
        runTest {
            val page = Page(this)
            page.click()
            page.env.member = "member-b"
            page.env.loginEpoch = 1
            page.answer(gone(newFinal = 4700, newLink = "link-2"))
            page.assertStayed()
            assertEquals(page.card, page.shown)
            page.click()
            page.answer(gone())
            assertEquals("新账号自己点的照常外跳", 1, page.ports.launched.size)
            assertNull(page.state.dialog)
        }

    // ---------------------------------------------------------------- 没装平台 App、平台维护（列表先进详情）

    @Test
    fun aListWithoutTheAppOpensTheDetailAndKeepsItsButton() =
        runTest {
            listOf("taobao", "jd", "pdd").forEach { platform ->
                val page = Page(this, TradeFixtures.card(platform = platform), list = true)
                page.ports.installed = "false"
                page.ports.appLaunches = false
                page.ports.browserOpens = false
                page.click()
                page.answer(TradeFixtures.openResult())
                assertEquals(platform, listOf(PurchaseStop(PurchaseStop.NOT_INSTALLED)), page.env.stops.map { it.second })
                assertEquals(
                    "打开的是这件商品",
                    "tb:c1",
                    page.env.stops
                        .single()
                        .first
                        .value("product_key"),
                )
                assertNull("列表上的按钮不换字", page.button())
                assertNull("原因在详情里说", page.state.toast)
                assertNull(page.state.dialog)
                assertEquals("什么都没打开：不登记外跳", emptyList<String>(), page.env.jumps)
            }
        }

    /** 走到复制口令这一步：不替用户写剪贴板，列表先进详情；只有淘宝给【复制淘口令】，点了才复制、这时才算外跳（BR-ATTR-27、BR-ATTR-21）。 */
    @Test
    fun aCopiedCodeStillCountsAsAJump() =
        runTest {
            listOf("taobao", "jd", "pdd").forEach { platform ->
                val page = Page(this, TradeFixtures.card(platform = platform), list = true)
                page.ports.installed = "false"
                page.ports.appLaunches = false
                page.click()
                page.answer(TradeFixtures.openResult(plan = TradeFixtures.plan("copy_tpwd" to "FIXTURE-TPWD")))
                page.assertStayed()
                assertEquals(listOf(PurchaseStop.NOT_INSTALLED), page.env.stops.map { it.second.reason })
                assertNull("列表上的按钮不换字", page.button())
            }
            val detail = Page(this)
            detail.ports.installed = "false"
            detail.click()
            detail.answer(TradeFixtures.openResult(plan = TradeFixtures.plan("copy_tpwd" to "FIXTURE-TPWD")))
            detail.assertStayed()
            detail.controller.copyTpwd(detail.state.tpwdOffer)
            detail.settle()
            detail.assertWentOutOnce("copy:FIXTURE-TPWD")
        }

    /** 详情页自己显示说明与【复制淘口令】；没点之前没有复制、没有登记。 */
    @Test
    fun theDetailPageExplainsInPlace() =
        runTest {
            val page = Page(this)
            page.ports.installed = "false"
            page.ports.appLaunches = false
            page.click()
            page.answer(TradeFixtures.openResult(plan = TradeFixtures.plan("copy_tpwd" to "FIXTURE-TPWD")))
            assertTrue(page.state.notInstalled)
            assertTrue(page.state.notInstalledTpwd)
            page.assertStayed()
            assertNull("还没复制，不说已复制", page.state.toast)
            page.controller.copyTpwd(page.state.tpwdOffer)
            page.settle()
            assertEquals(listOf("taobao"), page.env.jumps)
            assertEquals(OpenPurchaseController.NOT_INSTALLED_TPWD_COPIED_KEY, page.state.toast?.key)
        }

    @Test
    fun aListOnAPlatformUnderMaintenanceOpensTheDetail() =
        runTest {
            val known = Page(this, TradeFixtures.card(platform = "jd"), list = true)
            known.env.status = "maintenance"
            known.click()
            assertEquals("已知维护中：不发请求", 0, known.opens.size)
            assertEquals(listOf(PurchaseStop.MAINTENANCE), known.env.stops.map { it.second.reason })
            assertNull(known.state.toast)

            val answered = Page(this, TradeFixtures.card(platform = "jd"), list = true)
            answered.click()
            answered.refuse(50301, """{"reason":"maintenance"}""")
            assertEquals(listOf(PurchaseStop.MAINTENANCE), answered.env.stops.map { it.second.reason })
            assertNull("原因在详情里说", answered.state.toast)
            assertEquals("maintenance", answered.env.marked["jd"])
            answered.assertStayed()
            assertEquals(1, answered.opens.size)
        }

    @Test
    fun theDetailPageStillSaysThePlatformIsUnderMaintenance() =
        runTest {
            val page = Page(this)
            page.env.status = "maintenance"
            page.click()
            assertEquals(OpenPurchaseController.MAINTENANCE_KEY, page.state.toast?.key)
            assertEquals(0, page.opens.size)
        }

    /** 超时不是上面任何一种：留在原地，可以重试。 */
    @Test
    fun aTimeoutStaysOnTheListAndCanBeRetried() =
        runTest {
            val page = Page(this, list = true)
            page.click()
            advanceTimeBy(OpenPurchaseController.TIMEOUT_MILLIS)
            runCurrent()
            assertEquals(PurchasePhase.TIMEOUT, page.state.phase)
            assertEquals(0, page.env.stops.size)
            page.controller.retryAfterTimeout()
            runCurrent()
            assertEquals(
                "同一次购买沿用原键",
                1,
                page.opens
                    .map { it.call.idempotencyKey }
                    .toSet()
                    .size,
            )
            page.answer(gone())
            assertNull(page.state.dialog)
            assertEquals(1, page.ports.launched.size)
            assertNotNull(page.env.card)
            assertEquals("返利一格不改", page.card.rebate(), page.shown.rebate())
        }

    private companion object {
        const val READ = "2026-10-01T00:00:00+08:00"
        val REBATE_FIELDS = listOf("rebate_min_fen", "rebate_max_fen", "rebate_basis", "no_rebate_cause")
        val BOOKKEEPING = setOf("link_id", "quoted_at", CardPatch.REVISION, CardPatch.FILL_GENERATION)
    }
}
