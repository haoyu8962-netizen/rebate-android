package com.couli.feature.trade

import com.couli.core.network.ApiResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 购买的去向与出口（BR-ATTR-27 淘宝行、BR-ATTR-21、BR-TEXT-14 表 C；BR-ID-10 / 17 / 18 / 22）：淘口令点了才复制、交给浏览器不等、授权没完成的
 * 三个出口、拼多多授权回来。真实的执行器与外跳，本地假服务与假时钟；断言只看请求、外跳、剪贴板、弹层与登记。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions", "LargeClass") // 一条规则一个用例
class BuyGuideTest {
    private inner class Page(
        private val test: TestScope,
        platform: String = "taobao",
        installed: String = "unknown",
        private val tipsRead: Boolean = true,
    ) {
        /** 墙上时钟（方案是否过期按它判）。 */
        var now = TradeFixtures.NOW
        val api = FakeTradeApi()
        val ports = FakePorts(installed = installed)
        val env =
            FakeEnv().also {
                it.card = TradeFixtures.card(platform = platform)
                it.member = MEMBER
            }
        val pending = MemoryPurchasePending { now }
        val events = mutableListOf<JsonObject>()
        private var keys = 0
        private val baichuan = FakeBaichuan()
        val c =
            OpenPurchaseController(
                api = api,
                executor = TradeJumpExecutor(ports, baichuan, { events += it }, { test.testScheduler.currentTime }, { now }),
                ports = ports,
                env = env,
                pending = pending,
                counter = AuthSheetCounter(),
                tips = JumpTipService(api) { "session" },
                webCode = FakeWebCode(),
                baichuan = baichuan,
                scope = test.backgroundScope,
                clock = { test.testScheduler.currentTime },
                keyGenerator = { "key-${++keys}" },
            )
        val state get() = c.state.value
        val opens get() = calls(TradeOperations.OPEN_LINK)
        val queries get() = calls(TradeOperations.LIST_UNION_BINDINGS)

        /** 页面上给出了【复制淘口令】。 */
        val offered get() = state.notInstalled && state.notInstalledTpwd

        fun calls(operation: String) = api.calls.filter { it.call.operationId == operation }

        fun click() {
            c.buy(checkNotNull(env.card), null)
            settle()
        }

        /** 点【复制淘口令】；[offered] 是点下的那个按钮给的那一份，缺省是页面上此刻的。 */
        fun copy(offered: Long? = state.tpwdOffer) {
            c.copyTpwd(offered)
            settle()
        }

        fun settle() {
            test.runCurrent()
            val tip = if (tipsRead) "\"2026-10-01T00:00:00+08:00\"" else "null"
            calls(TradeOperations.GET_TIPS).filter { !it.result.isCompleted }.forEach {
                api.succeed(it, """{"jump_tip":{"taobao":$tip,"jd":$tip,"pdd":$tip},"inviter_before_buy":null}""")
            }
            test.runCurrent()
        }

        fun answer(vararg steps: Pair<String, String>) = answer(TradeFixtures.plan(*steps))

        fun answer(
            plan: String,
            attempt: String = "attempt-1",
        ) {
            api.succeed(opens.last(), TradeFixtures.openResult(attempt = attempt, plan = plan))
            settle()
        }

        fun refuse(
            code: Int,
            data: String = "{}",
        ) {
            api.fail(opens.last(), code, data)
            settle()
        }

        fun leaveAndReturn() {
            c.onBackground()
            test.runCurrent()
            c.onForeground()
            settle()
        }

        /** 走到页面上给出【复制淘口令】、还没点。 */
        fun offerCode(plan: String = TradeFixtures.plan("copy_tpwd" to CODE)) {
            click()
            answer(plan)
            assertNothingCopied()
            assertTrue("前提：给出【复制淘口令】 $state", offered)
        }

        fun assertNothingCopied() {
            assertEquals("剪贴板不变", emptyList<String>(), ports.copied)
            assertEquals("不算外跳", emptyList<String>(), env.jumps)
            assertEquals("不上报已复制", 0, events.count { it.value("step") == "copy_tpwd" && it.value("result") == "copied" })
            assertFalse("不说已复制", state.toast?.key in COPIED)
        }

        fun assertCopiedOnce(code: String = CODE) {
            assertEquals("剪贴板写一次", listOf(code), ports.copied)
            assertEquals("登记一次外跳", listOf("taobao"), env.jumps)
            val report = events.single { it.value("step") == "copy_tpwd" }
            assertEquals("copied", report.value("result"))
            assertEquals("提示已复制", OpenPurchaseController.NOT_INSTALLED_TPWD_COPIED_KEY, state.toast?.key)
        }

        /** 拼多多：点【去授权】、去授权页、回到凑狸，授权结果还在查。 */
        fun returnFromPdd() {
            ports.browserOpens = true
            click()
            refuse(30111, """{"auth_jump":${TradeFixtures.plan("h5" to "https://auth.example.test/pdd")}}""")
            assertTrue("前提：授权说明", state.dialog is PurchaseDialog.AuthSheet)
            c.authorize()
            test.runCurrent()
            leaveAndReturn()
            assertEquals("前提：查一次授权结果", 1, queries.size)
        }

        fun authorised(
            call: FakeTradeApi.Pending = queries.last(),
            row: String = """{"platform":"pdd","status":"active"}""",
        ) {
            api.succeed(call, """{"items":[$row]}""")
            settle()
        }

        /** 查询成功，内容是 [body]。 */
        fun reply(body: String) {
            api.succeed(queries.last(), body)
            settle()
        }

        /** 说暂时查不到授权结果（有【重新查询】）。 */
        fun assertResultUnknown(
            platform: String,
            afterBind: Boolean,
            name: String,
        ) {
            val dialog = state.dialog as? PurchaseDialog.AuthCheckFailed
            assertEquals("$name：说查不到，不说没授权 ${state.dialog}", platform to afterBind, dialog?.let { it.platform to it.afterBind })
        }

        fun assertStayed(opens: Int = 1) {
            assertEquals("不再发 open", opens, this.opens.size)
            assertEquals("不登记外跳", emptyList<String>(), env.jumps)
            assertEquals("不上报 link_jump", 0, events.size)
        }
    }

    // ---------------------------------------------------------------- 淘口令：点了才复制（BR-ATTR-27、BR-TEXT-14）

    @Test
    fun theCodeIsCopiedOnlyAfterTheTap() =
        runTest {
            for (installed in listOf("false", "unknown")) {
                val page = Page(this, installed = installed)
                page.offerCode()
                advanceTimeBy(A_WHILE)
                runCurrent()
                page.assertNothingCopied()
                assertEquals("没点之前不上报", 0, page.events.size)
                page.copy()
                page.assertCopiedOnce()
                assertEquals("不重新要方案", 1, page.opens.size)
            }
        }

    /** 前面的路都没走通才轮到口令：走过的照常上报，口令仍等用户点。 */
    @Test
    fun theCodeWaitsAfterTheOtherPathsFailed() =
        runTest {
            val page = Page(this)
            page.offerCode(TradeFixtures.plan("scheme" to "demo-app://item", "copy_tpwd" to CODE))
            assertEquals(listOf("scheme:demo-app://item"), page.ports.launched)
            assertEquals("只上报走过的那一步", listOf("scheme"), page.events.map { it.value("step") })
            page.copy()
            page.assertCopiedOnce()
            assertEquals("不重新拉起前面的路", 1, page.ports.launched.count { it.startsWith("scheme:") })
        }

    @Test
    fun noCodeIsOfferedWhenTheAppOpened() =
        runTest {
            val page = Page(this)
            page.ports.appLaunches = true
            page.click()
            page.answer("scheme" to "demo-app://item", "copy_tpwd" to CODE)
            assertFalse(page.offered)
            assertEquals(emptyList<String>(), page.ports.copied)
            page.leaveAndReturn()
            assertFalse("回来也不补给", page.offered)
        }

    /** 直接复制：不出下单须知，也不算看过（BR-ATTR-21 细则，D-20）。 */
    @Test
    fun copyingNeverShowsTheOrderNotice() =
        runTest {
            val page = Page(this, installed = "false", tipsRead = false)
            page.click()
            page.answer("copy_tpwd" to CODE)
            assertNull("不出下单须知", page.state.dialog)
            assertTrue(page.offered)
            page.assertNothingCopied()
            page.copy()
            assertNull("点了也不出", page.state.dialog)
            page.assertCopiedOnce()
            assertEquals("不算看过", 0, page.calls(TradeOperations.MARK_TIP_READ).size)
        }

    @Test
    fun tappingCopyTwiceKeepsTheSameCodeAndSendsNothing() =
        runTest {
            val page = Page(this)
            page.offerCode()
            page.c.copyTpwd(page.state.tpwdOffer)
            page.c.copyTpwd(page.state.tpwdOffer)
            page.settle()
            assertEquals("只有这一份口令", setOf(CODE), page.ports.copied.toSet())
            assertEquals("不重新要方案", 1, page.opens.size)
        }

    @Test
    fun aFailedCopyIsNotAJumpAndCanBeTriedAgain() =
        runTest {
            val page = Page(this)
            page.offerCode()
            page.ports.copySucceeds = false
            page.copy()
            assertEquals("没复制成功不算外跳", emptyList<String>(), page.env.jumps)
            assertFalse("不说已复制", page.state.toast?.key in COPIED)
            assertTrue("还能再点", page.offered)
            page.ports.copySucceeds = true
            page.copy()
            assertEquals("登记一次外跳", listOf("taobao"), page.env.jumps)
            assertEquals(OpenPurchaseController.NOT_INSTALLED_TPWD_COPIED_KEY, page.state.toast?.key)
        }

    /** 去别处看了一眼再回来：还是要用户自己点，点了照常复制。 */
    @Test
    fun theOfferSurvivesATripToTheBackground() =
        runTest {
            val page = Page(this)
            page.offerCode()
            page.leaveAndReturn()
            page.assertNothingCopied()
            page.copy()
            page.assertCopiedOnce()
        }

    /** 方案过了有效期：旧口令不再复制，点一下先重新要一次方案。 */
    @Test
    fun anExpiredCodeIsFetchedAgainBeforeCopying() =
        runTest {
            val page = Page(this)
            page.offerCode()
            page.now += EXPIRY_MILLIS
            page.copy()
            page.assertNothingCopied()
            assertEquals("重新要一次方案", 2, page.opens.size)
            val (first, again) = page.opens.map { it.call }
            assertEquals("同一件商品、同一个 link", first.pathParams, again.pathParams)
            assertNotEquals("新的键", first.idempotencyKey, again.idempotencyKey)
            page.answer(NEW_PLAN, attempt = "attempt-2")
            page.assertNothingCopied()
            assertEquals("新口令也等用户点：还没上报", 0, page.events.size)
            assertTrue("给出新的【复制淘口令】", page.offered)
            page.copy()
            page.assertCopiedOnce(NEW_CODE)
            assertEquals("算在新的这次尝试上", "attempt-2", page.events.single().value("attempt_id"))
        }

    /** 给过口令、口令过期、用户点【复制淘口令】重新要，请求还在途。 */
    private fun Page.askForANewCode() {
        offerCode()
        now += EXPIRY_MILLIS
        copy()
        assertEquals("前提：重新要一次方案", 2, opens.size)
    }

    /** 重新要口令时服务端说链接失效（30144）：旧口令连同按钮收起，商品重取一次；不替用户接着买。 */
    private fun Page.linkIsGone() {
        askForANewCode()
        refuse(30144)
        assertFalse("旧口令的按钮收起", offered)
        assertFalse("安装说明一起收起", state.notInstalled)
        assertNull(state.tpwdOffer)
        assertEquals("商品重取一次", 1, env.refetched)
        assertNothingCopied()
        assertEquals("要用户再点一次", 2, opens.size)
    }

    /** 链接失效、商品已经换成新的：再点就是一次普通的购买，用新链接、新键；新口令照常等用户点。 */
    @Test
    fun aCodeWhoseLinkIsGoneGivesWayToTheRefreshedProduct() =
        runTest {
            val page = Page(this)
            page.linkIsGone()
            page.env.answerRefetch(TradeFixtures.card(linkId = NEW_LINK))
            page.settle()
            assertEquals("商品换好了也不自动买", 2, page.opens.size)
            page.click()
            assertEquals("点一次发一次", 3, page.opens.size)
            val (first, again, bought) = page.opens.map { it.call }
            assertEquals("重新要口令时还是原来的链接", first.pathParams, again.pathParams)
            assertEquals("购买用新链接", listOf(NEW_LINK), bought.pathParams.values.toList())
            assertEquals("每次一个新键", 3, listOf(first, again, bought).distinctBy { it.idempotencyKey }.size)
            assertNull("有返利的购买", page.opens.last().body("no_rebate"))
            page.answer(NEW_PLAN, attempt = "attempt-3")
            page.assertNothingCopied()
            page.copy()
            page.assertCopiedOnce(NEW_CODE)
            assertEquals("attempt-3", page.events.single().value("attempt_id"))
        }

    /** 链接失效、商品还没换好或者没取到：旧口令同样收起，点购买仍是一次普通的购买。 */
    @Test
    fun aCodeWhoseLinkIsGoneIsDroppedEvenWithoutTheRefreshedProduct() =
        runTest {
            val page = Page(this)
            page.linkIsGone()
            page.leaveAndReturn()
            assertFalse("回来也不再出现", page.offered)
            page.click()
            assertEquals("点一次发一次", 3, page.opens.size)
            page.answer(NEW_PLAN)
            page.copy()
            page.assertCopiedOnce(NEW_CODE)
        }

    /** 旧按钮的点击在收起之后才送到：不复制，也不再要一次。 */
    @Test
    fun aTapOnACodeWhoseLinkIsGoneDoesNothing() =
        runTest {
            val page = Page(this)
            page.offerCode()
            val older = page.state.tpwdOffer
            page.now += EXPIRY_MILLIS
            page.copy(older)
            page.refuse(30144)
            page.copy(older)
            page.assertNothingCopied()
            assertEquals("不再发请求", 2, page.opens.size)
            assertEquals("也不再重取", 1, page.env.refetched)
        }

    /** 重新要口令没有结果（断网、等不到、限流、服务端故障）：按钮留着，再点一次重新要。 */
    @Test
    fun aCodeThatCouldNotBeFetchedCanBeAskedForAgain() =
        runTest {
            val timeout: (Page) -> Unit = { advanceTimeBy(ANSWER_TIMEOUT_MILLIS) }
            val answers =
                unknownResults
                    .filter { (name, _) -> name != "维护" }
                    .map { (name, reply) -> name to { page: Page -> reply(page.api, page.opens.last()) } }
            for ((name, happens) in listOf("等不到结果" to timeout) + answers) {
                val page = Page(this)
                page.askForANewCode()
                happens(page)
                page.settle()
                assertTrue("$name：按钮留着 ${page.state}", page.offered)
                assertEquals("$name：商品不重取", 0, page.env.refetched)
                assertEquals("$name：不自动再要", 2, page.opens.size)
                // 限流到期之后
                advanceTimeBy(LIMIT_MILLIS + 1)
                page.settle()
                page.copy()
                page.assertNothingCopied()
                assertEquals("$name：再点一次重新要", 3, page.opens.size)
                page.answer(NEW_PLAN)
                page.copy()
                page.assertCopiedOnce(NEW_CODE)
            }
        }

    /** 复制只认【复制淘口令】那个按钮：按钮换字之前发出的购买点击这时才送到，不写剪贴板、不算外跳。 */
    @Test
    fun aPurchaseTapArrivingAfterTheCodeDoesNotCopy() =
        runTest {
            val page = Page(this)
            page.offerCode()
            page.click()
            page.assertNothingCopied()
            // 这一下当作重新购买也可以，口令仍要等用户点
            if (page.opens.size > 1) page.answer("copy_tpwd" to CODE)
            page.assertNothingCopied()
            page.copy()
            page.assertCopiedOnce()
        }

    /** 进了后台才送到的点击：不复制、也不替用户重新要方案；回来自己点照常。 */
    @Test
    fun aTapDeliveredInTheBackgroundDoesNotCopy() =
        runTest {
            val page = Page(this)
            page.offerCode()
            page.c.onBackground()
            page.copy()
            page.assertNothingCopied()
            page.c.onForeground()
            page.settle()
            page.assertNothingCopied()
            page.copy()
            page.assertCopiedOnce()
        }

    @Test
    fun aTapDeliveredInTheBackgroundDoesNotAskForANewCode() =
        runTest {
            val page = Page(this)
            page.offerCode()
            page.now += EXPIRY_MILLIS
            page.c.onBackground()
            page.copy()
            page.assertNothingCopied()
            assertEquals("后台不发请求", 1, page.opens.size)
        }

    /** 点的是旧那份口令的按钮：新口令不替它复制。 */
    @Test
    fun aTapForAnOlderCodeDoesNotCopyTheNewOne() =
        runTest {
            val page = Page(this)
            page.offerCode()
            val older = page.state.tpwdOffer
            page.now += EXPIRY_MILLIS
            page.copy(older)
            page.copy(older)
            page.assertNothingCopied()
            page.answer(NEW_PLAN)
            page.copy(older)
            page.assertNothingCopied()
            assertEquals("也不再要一次", 2, page.opens.size)
            assertTrue("新的那份还在等用户点", page.offered)
            page.copy()
            page.assertCopiedOnce(NEW_CODE)
        }

    /** 说不清点的是哪一份：不复制。 */
    @Test
    fun aTapWithoutACodeDoesNotCopy() =
        runTest {
            val page = Page(this)
            page.offerCode()
            page.copy(offered = null)
            page.assertNothingCopied()
            assertEquals("不发请求", 1, page.opens.size)
        }

    /** 页面关掉之后才送到的点击：不复制。 */
    @Test
    fun aTapDeliveredAfterThePageClosedDoesNotCopy() =
        runTest {
            val page = Page(this)
            page.offerCode()
            val offered = page.state.tpwdOffer
            page.c.leave()
            page.copy(offered)
            page.assertNothingCopied()
            assertEquals("不发请求", 1, page.opens.size)
        }

    /** 重新要方案时带上被点按钮的坑位（03 §4.7）；没给就沿用本页上一次购买的。 */
    @Test
    fun askingForANewCodeKeepsTheSlotOfTheButton() =
        runTest {
            for (slot in listOf("product_detail.buy_bar.1", null)) {
                val page = Page(this)
                page.offerCode()
                val before = page.opens.last().body("spm")
                page.now += EXPIRY_MILLIS
                page.c.copyTpwd(page.state.tpwdOffer, slot)
                page.settle()
                assertEquals(2, page.opens.size)
                assertEquals(slot ?: before, page.opens.last().body("spm"))
            }
        }

    /** 有效期缺失或读不懂，按过期：口令不进剪贴板。 */
    @Test
    fun aCodeWithoutAReadableExpiryIsNeverCopied() =
        runTest {
            val plan = Json.parseToJsonElement(TradeFixtures.plan("copy_tpwd" to CODE)).jsonObject
            for (bad in listOf(JsonObject(plan - "expire_at"), JsonObject(plan + ("expire_at" to JsonPrimitive("soon"))))) {
                val page = Page(this)
                page.click()
                page.answer(bad.toString())
                page.assertNothingCopied()
                if (page.offered) page.copy()
                page.assertNothingCopied()
            }
        }

    @Test
    fun anEmptyCodeIsNotOffered() =
        runTest {
            val page = Page(this, installed = "false")
            page.click()
            page.answer("copy_tpwd" to "")
            page.assertNothingCopied()
            assertFalse("没有口令就没有按钮", page.offered)
            assertTrue("说明还在", page.state.notInstalled)
        }

    /** 口令只有淘宝有：别的平台下发了也不替用户写剪贴板。 */
    @Test
    fun onlyTaobaoOffersACode() =
        runTest {
            for (platform in listOf("jd", "pdd")) {
                val page = Page(this, platform = platform, installed = "false")
                page.click()
                page.answer("copy_tpwd" to CODE)
                page.assertNothingCopied()
                assertFalse(platform, page.offered)
            }
        }

    @Test
    fun aGuestGetsNoCode() =
        runTest {
            val page = Page(this, installed = "false")
            page.env.member = null
            page.env.loggedIn = false
            page.click()
            page.answer("copy_tpwd" to CODE)
            page.assertNothingCopied()
            assertFalse(page.offered)
        }

    /** 没授权、选了无返利购买的人不给口令。 */
    @Test
    fun someoneWithoutAuthorisationGetsNoCode() =
        runTest {
            val page = Page(this, installed = "false")
            page.click()
            page.refuse(30101, AUTH)
            page.c.dismissDialog()
            page.c.buyWithoutRebate()
            page.settle()
            assertEquals("前提：无返利购买", "true", page.opens.last().body("no_rebate"))
            page.answer("copy_tpwd" to CODE)
            page.assertNothingCopied()
            assertFalse(page.offered)
        }

    /** 换了账号、退出、同一个人退出又登录：上一次登录留下的口令点了也不复制，也不替现在的人要方案。 */
    @Test
    fun aCodeFromTheFormerLoginIsNotCopied() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this)
                page.offerCode()
                page.env.change()
                page.copy()
                page.assertNothingCopied()
                assertEquals("$name：不发请求", 1, page.opens.size)
                assertFalse("$name：收起", page.offered)
            }
        }

    @Test
    fun aCodeIsNotCopiedOnceTheProductCannotBeBought() =
        runTest {
            val changes = listOf<FakeEnv.() -> Unit>({ status = "maintenance" }, { unbuyable = true })
            for (change in changes) {
                val page = Page(this)
                page.offerCode()
                page.env.change()
                page.copy()
                page.assertNothingCopied()
                assertEquals(1, page.opens.size)
            }
        }

    // ---------------------------------------------------------------- 点了才知道没装、又没有口令（BR-ATTR-27）

    /** 点下去那一刻查到没装 App、方案里又没有口令：页面说没装，没有【复制淘口令】。 */
    private fun TestScope.foundMissingAtTheTap(platform: String = "taobao"): Page {
        val page = Page(this, platform = platform)
        page.ports.installed = "false"
        page.click()
        page.answer("scheme" to "demo-app://item")
        assertTrue("前提：说没装", page.state.notInstalled)
        assertFalse("前提：没有口令", page.offered)
        return page
    }

    /** 装好了回来，或者回来之后查不出来：不再说没装，购买照常（查不出来不当成没装）。 */
    @Test
    fun theMissingAppIsForgottenOnceItMayBeThere() =
        runTest {
            for (platform in listOf("taobao", "jd", "pdd")) {
                for (now in listOf("true", "unknown")) {
                    val page = foundMissingAtTheTap(platform)
                    page.ports.installed = now
                    page.leaveAndReturn()
                    assertFalse("$platform $now：不再说没装", page.state.notInstalled)
                    page.click()
                    assertEquals("$platform $now：能再买", 2, page.opens.size)
                }
            }
        }

    /** 回来还是没装：说明留着。 */
    @Test
    fun theMissingAppIsStillSaidWhileItIsMissing() =
        runTest {
            val page = foundMissingAtTheTap()
            page.leaveAndReturn()
            assertTrue(page.state.notInstalled)
            assertFalse(page.offered)
            assertEquals("不自动再买", 1, page.opens.size)
        }

    // ---------------------------------------------------------------- 浏览器：点一次就走（BR-ATTR-27）

    private fun Page.assertInBrowserOnce() {
        assertEquals("交给浏览器一次", 1, ports.launched.count { it == "browser:$WEB" })
        assertEquals("没有等待层", PurchasePhase.IDLE, state.phase)
        assertEquals("登记一次", 1, env.jumps.size)
        assertNull(state.dialog)
    }

    @Test
    fun oneTapGoesStraightToTheBrowser() =
        runTest {
            for (platform in listOf("jd", "pdd", "taobao")) {
                val page = Page(this, platform = platform, installed = "false")
                page.click()
                page.answer("h5" to WEB)
                page.assertInBrowserOnce()
                advanceTimeBy(A_WHILE)
                runCurrent()
                page.assertInBrowserOnce()
            }
        }

    @Test
    fun theBrowserOpensAsSoonAsTheAppCannotBeOpened() =
        runTest {
            val page = Page(this, platform = "jd")
            page.click()
            page.answer("scheme" to "demo-app://item", "h5" to WEB)
            assertEquals(listOf("scheme:demo-app://item", "browser:$WEB"), page.ports.launched)
            page.assertInBrowserOnce()
        }

    // ---------------------------------------------------------------- 【先不买了】（BR-TEXT-14 buy.not_now）

    /** 三个出口里的【先不买了】就是关框：不外跳、不发请求、不改授权状态；再点购买照样先过授权。 */
    @Test
    fun notNowOnlyClosesTheAuthorisationDialog() =
        runTest {
            val page = Page(this)
            page.click()
            page.refuse(30101, AUTH)
            page.c.dismissDialog()
            assertEquals(PurchaseDialog.AuthDeclined("taobao", failed = false), page.state.dialog)
            val sent = page.api.calls.size
            page.c.dismissDialog()
            page.settle()
            page.leaveAndReturn()
            assertNull(page.state.dialog)
            assertNull("不提示", page.state.toast)
            assertEquals("不发请求", sent, page.api.calls.size)
            page.assertStayed()
            assertNull("没有待办", page.pending.peek())
            page.click()
            assertNull("照常购买，不是无返利", page.opens.last().body("no_rebate"))
            page.refuse(30101, AUTH)
            assertEquals("仍先授权", PurchaseDialog.AuthSheet("taobao"), page.state.dialog)
        }

    @Test
    fun notNowOnlyClosesTheRebateStoppedDialog() =
        runTest {
            for (code in listOf(30103, 30151, 30153)) {
                val page = Page(this)
                page.click()
                page.refuse(code)
                assertTrue("$code", page.state.dialog is PurchaseDialog.Notice)
                val sent = page.api.calls.size
                page.c.dismissDialog()
                page.settle()
                assertNull("$code", page.state.dialog)
                assertEquals("$code：不发请求", sent, page.api.calls.size)
                page.assertStayed()
            }
        }

    // ---------------------------------------------------------------- 拼多多授权回来（BR-ID-17、BR-ID-18、BR-ID-22）

    /** 正在确认时点不到购买；查到已授权只接着买一次：同一个 link、新键。 */
    @Test
    fun nothingCanBeBoughtWhileTheResultIsBeingChecked() =
        runTest {
            val page = Page(this, platform = "pdd")
            page.returnFromPdd()
            assertEquals("说正在确认", CHECKING, page.state.dialog)
            page.click()
            page.click()
            assertEquals("确认期间不发 open", 1, page.opens.size)
            page.authorised()
            assertEquals("接着买一次", 2, page.opens.size)
            val (first, again) = page.opens.map { it.call }
            assertEquals("同一个 link", first.pathParams, again.pathParams)
            assertNotEquals("新键", first.idempotencyKey, again.idempotencyKey)
            assertNull("待办用掉", page.pending.peek())
            page.answer("h5" to WEB)
            page.leaveAndReturn()
            assertEquals("再回来不重复买", 2, page.opens.size)
            assertEquals("也不再查", 1, page.queries.size)
        }

    /** 正在确认没有取消：关不掉，结果照样算。 */
    @Test
    fun theCheckCannotBeDismissed() =
        runTest {
            val page = Page(this, platform = "pdd")
            page.returnFromPdd()
            page.c.dismissDialog()
            page.settle()
            assertEquals("还在确认", CHECKING, page.state.dialog)
            page.authorised()
            assertEquals(2, page.opens.size)
        }

    /** 来回切换 App：只查一次，不重复买。 */
    @Test
    fun goingAwayAgainWhileCheckingDoesNotAskTwice() =
        runTest {
            val page = Page(this, platform = "pdd")
            page.returnFromPdd()
            page.leaveAndReturn()
            page.leaveAndReturn()
            assertEquals(1, page.queries.size)
            page.authorised()
            assertEquals(2, page.opens.size)
        }

    /** 服务端说没授权（含没有这一行、只有别的平台授权了）：三个出口，不接着买。 */
    @Test
    fun withoutAuthorisationThePurchaseStopsAtTheExits() =
        runTest {
            val rows =
                listOf(
                    """{"platform":"pdd","status":"unbound"}""",
                    """{"platform":"pdd","status":"pending_auth"}""",
                    """{"platform":"pdd","status":"invalid"}""",
                    """{"platform":"pdd","status":"released"}""",
                    """{"platform":"taobao","status":"active"}""",
                    "",
                )
            for (row in rows) {
                val page = Page(this, platform = "pdd")
                page.returnFromPdd()
                page.authorised(row = row)
                assertEquals(row, PurchaseDialog.AuthDeclined("pdd", failed = false), page.state.dialog)
                page.assertStayed()
                assertNull("$row：待办删除", page.pending.peek())
                page.leaveAndReturn()
                assertEquals("$row：不再查", 1, page.queries.size)
            }
        }

    /** 查不到结果的几种；都不当成已授权。 */
    private val unknownResults =
        listOf<Pair<String, (FakeTradeApi, FakeTradeApi.Pending) -> Unit>>(
            "服务端故障" to { api, call -> api.fail(call, 50001) },
            "维护" to { api, call -> api.fail(call, 50301) },
            "限流" to { api, call -> api.fail(call, 42901, disableMillis = LIMIT_MILLIS) },
            "断网" to
                {
                    _,
                    call,
                    ->
                    call.result.complete(
                        ApiResult.TransportFailure("disconnect", null, call.call.idempotencyKey, pendingKeyUnknown = false),
                    )
                },
        )

    /** 查询成功，但读不出这个平台授权了没有。 */
    private val unreadableLists =
        listOf("{}", "null", "[]", """{"items":null}""", """{"items":"active"}""", """{"items":{}}""") +
            listOf(
                "null",
                "\"active\"",
                "{}",
                """{"platform":"pdd"}""",
                """{"platform":"pdd","status":null}""",
                """{"platform":"pdd","status":1}""",
                """{"platform":"pdd","status":"later_added"}""",
                """{"status":"unbound"}""",
            ).map { """{"items":[$it]}""" }

    @Test
    fun anUnknownResultIsNeverTreatedAsAuthorised() =
        runTest {
            for ((name, reply) in unknownResults) {
                val page = Page(this, platform = "pdd")
                page.returnFromPdd()
                reply(page.api, page.queries.last())
                page.settle()
                assertTrue("$name：说查不到 ${page.state.dialog}", page.state.dialog is PurchaseDialog.AuthCheckFailed)
                page.assertStayed()
                advanceTimeBy(LIMIT_MILLIS + 1)
                runCurrent()
                // 【重新查询】连点：只再查一次；这次查到已授权才接着买
                page.c.recheckAuth()
                page.c.recheckAuth()
                page.settle()
                assertEquals("$name：再查一次", 2, page.queries.size)
                page.click()
                assertEquals("$name：再查期间也不能买", 1, page.opens.size)
                page.authorised()
                assertEquals("$name：查到已授权接着买一次", 2, page.opens.size)
            }
        }

    /** 授权列表读不懂（契约 UnionBindingsData：items 是数组，每行有 platform 与 status，本平台的 status 要认识）：不知道授权了没有，不说成未授权，能重新查询。 */
    @Test
    fun aReplyWithoutTheListIsNotAuthorised() =
        runTest {
            for (body in unreadableLists) {
                val page = Page(this, platform = "pdd")
                page.returnFromPdd()
                val waiting = page.pending.peek()
                page.reply(body)
                page.assertResultUnknown("pdd", afterBind = false, body)
                page.assertStayed()
                assertEquals("$body：授权待办还在", waiting, page.pending.peek())
                assertNotNull("前提：有授权待办", waiting)
                page.c.recheckAuth()
                page.c.recheckAuth()
                page.settle()
                assertEquals("$body：再查一次", 2, page.queries.size)
                page.authorised()
                assertEquals("$body：查到已授权接着买一次", 2, page.opens.size)
                assertNull("$body：有返利的购买", page.opens.last().body("no_rebate"))
                assertNull(page.state.dialog)
                page.leaveAndReturn()
                assertEquals("$body：只接着买这一次", 2, page.opens.size)
            }
        }

    /** 再查还是读不懂：仍能再查；查到明确没授权才进未完成授权。 */
    @Test
    fun anUnreadableListCanBeCheckedAgainUntilItIsClear() =
        runTest {
            val page = Page(this, platform = "pdd")
            page.returnFromPdd()
            for (body in listOf("""{"items":null}""", "{}")) {
                page.reply(body)
                page.assertResultUnknown("pdd", afterBind = false, body)
                page.c.recheckAuth()
                page.settle()
            }
            assertEquals(3, page.queries.size)
            page.authorised(row = """{"platform":"pdd","status":"unbound"}""")
            assertEquals(PurchaseDialog.AuthDeclined("pdd", failed = false), page.state.dialog)
            assertNull("待办删除", page.pending.peek())
            page.assertStayed()
        }

    /** 淘宝绑定之后重新查询，列表读不懂：不说成授权失败，还能再查。 */
    @Test
    fun anUnreadableListAfterBindingIsNotAFailedAuthorisation() =
        runTest {
            val page = Page(this)
            page.click()
            page.refuse(30101, AUTH)
            page.c.authorize()
            page.settle()
            page.api.fail(page.calls(TradeOperations.BIND_UNION).single(), 50001)
            page.settle()
            page.assertResultUnknown("taobao", afterBind = true, "前提")
            page.c.recheckAuth()
            page.settle()
            page.reply("{}")
            page.assertResultUnknown("taobao", afterBind = true, "{}")
            page.assertStayed()
            page.c.recheckAuth()
            page.settle()
            page.authorised(row = """{"platform":"taobao","status":"active"}""")
            assertEquals("接着买一次", 2, page.opens.size)
        }

    /** 不在契约枚举 PlatformCode 里的平台名：空字符串、没见过的、大小写不同。 */
    private val strangePlatforms = listOf("", " ", "pinduoduo", "PDD", "__unknown__")

    /** 格式没错、但平台不认识的那一行（04 §5「兼容」）跳过：只看本平台那一行，已授权就接着买一次。 */
    @Test
    fun aRowOfAnUnknownPlatformIsSkipped() =
        runTest {
            for (name in strangePlatforms) {
                for (status in listOf("active", "unbound", "later_added")) {
                    val strange = """{"platform":"$name","status":"$status"}"""
                    for (rows in listOf("$strange,$PDD_ACTIVE", "$PDD_ACTIVE,$strange")) {
                        val page = Page(this, platform = "pdd")
                        page.returnFromPdd()
                        page.authorised(row = rows)
                        assertEquals("$rows：接着买一次", 2, page.opens.size)
                        assertEquals("同一个 link", 1, page.opens.distinctBy { it.call.pathParams }.size)
                        assertNull("$rows：有返利的购买", page.opens.last().body("no_rebate"))
                        assertNull("$rows：不留弹层", page.state.dialog)
                        assertNull("$rows：待办用掉", page.pending.peek())
                        page.leaveAndReturn()
                        assertEquals("$rows：只接着买这一次", 2, page.opens.size)
                    }
                }
            }
        }

    /** 跳过不认识的平台之后没有本平台那一行：还没授权。别人的「已授权」不算本平台的。 */
    @Test
    fun aRowOfAnUnknownPlatformIsNeverThisPlatform() =
        runTest {
            for (name in strangePlatforms) {
                val row = """{"platform":"$name","status":"active"}"""
                val page = Page(this, platform = "pdd")
                page.returnFromPdd()
                page.authorised(row = row)
                assertEquals(row, PurchaseDialog.AuthDeclined("pdd", failed = false), page.state.dialog)
                page.assertStayed()
                assertNull("$row：待办删除", page.pending.peek())
            }
        }

    /** 别的平台给了不认识的状态：不影响本平台的结论。 */
    @Test
    fun anUnknownStatusOfAnotherPlatformIsSkipped() =
        runTest {
            val other = """{"platform":"taobao","status":"later_added"}"""
            val bought = Page(this, platform = "pdd")
            bought.returnFromPdd()
            bought.authorised(row = "$other,$PDD_ACTIVE")
            assertEquals("本平台已授权：接着买一次", 2, bought.opens.size)
            for (rows in listOf(other, """$other,{"platform":"pdd","status":"unbound"}""")) {
                val page = Page(this, platform = "pdd")
                page.returnFromPdd()
                page.authorised(row = rows)
                assertEquals(rows, PurchaseDialog.AuthDeclined("pdd", failed = false), page.state.dialog)
                page.assertStayed()
            }
        }

    /** 本平台自己的状态不认识：不知道授权了没有，别的行读得懂也不算；不接着买，能重新查询。 */
    @Test
    fun anUnknownStatusOfThisPlatformIsNotAnAnswer() =
        runTest {
            val own = """{"platform":"pdd","status":"later_added"}"""
            val known = """{"platform":"taobao","status":"active"}"""
            val strange = """{"platform":"later_added","status":"active"}"""
            for (rows in listOf(own, "$known,$own", "$own,$strange")) assertUnreadable("""{"items":[$rows]}""")
        }

    /** 本平台有两行而说法不一：不知道授权了没有，哪一行在前都一样。 */
    @Test
    fun conflictingRowsOfThisPlatformAreNotAnAnswer() =
        runTest {
            val ended = """{"platform":"pdd","status":"released"}"""
            for (rows in listOf("$PDD_ACTIVE,$ended", "$ended,$PDD_ACTIVE")) assertUnreadable("""{"items":[$rows]}""")
        }

    /** 有一行不成样子（不是对象，平台或状态缺失、不是字符串）：整份不算数，哪怕同一份里写着本平台已授权。 */
    @Test
    fun aBrokenRowMakesTheWholeListUnreadable() =
        runTest {
            val broken =
                listOf(
                    "null",
                    "\"active\"",
                    "1",
                    "[]",
                    "{}",
                    """{"platform":"taobao"}""",
                    """{"platform":"taobao","status":null}""",
                    """{"platform":"taobao","status":1}""",
                    """{"platform":"later_added"}""",
                    """{"status":"active"}""",
                    """{"platform":null,"status":"active"}""",
                    """{"platform":1,"status":"active"}""",
                )
            for (row in broken) {
                assertUnreadable("""{"items":[$row,$PDD_ACTIVE]}""")
                assertUnreadable("""{"items":[$PDD_ACTIVE,$row]}""")
            }
        }

    /** 拼多多授权回来查到 [body]：说暂时查不到，不接着买、不说成未授权，待办还在；重新查询到已授权才接着买一次。 */
    private fun TestScope.assertUnreadable(body: String) {
        val page = Page(this, platform = "pdd")
        page.returnFromPdd()
        val waiting = page.pending.peek()
        assertNotNull("前提：有授权待办", waiting)
        page.reply(body)
        page.assertResultUnknown("pdd", afterBind = false, body)
        page.assertStayed()
        assertEquals("$body：授权待办还在", waiting, page.pending.peek())
        page.c.recheckAuth()
        page.c.recheckAuth()
        page.settle()
        assertEquals("$body：再查一次", 2, page.queries.size)
        page.authorised()
        assertEquals("$body：查到已授权接着买一次", 2, page.opens.size)
        assertNull("$body：待办用掉", page.pending.peek())
    }

    /** 淘宝绑定之后重新查询，多出不认识的平台：淘宝那一行写着已授权，接着买一次。 */
    @Test
    fun anUnknownPlatformAfterBindingIsSkipped() =
        runTest {
            val page = Page(this)
            page.click()
            page.refuse(30101, AUTH)
            page.c.authorize()
            page.settle()
            page.api.fail(page.calls(TradeOperations.BIND_UNION).single(), 50001)
            page.settle()
            page.c.recheckAuth()
            page.settle()
            page.reply("""{"items":[{"platform":"taobao","status":"active"},{"platform":"later_added","status":"active"}]}""")
            assertEquals("接着买一次", 2, page.opens.size)
            assertNull("不留弹层", page.state.dialog)
            assertNull("待办用掉", page.pending.peek())
        }

    /** 契约里的九个平台都认识：列表读得懂，只看本平台那一行；没有那一行就是还没授权。 */
    @Test
    fun everyPlatformOfTheContractIsReadable() =
        runTest {
            val others = CONTRACT_PLATFORMS.filter { it != "pdd" }.joinToString(",") { """{"platform":"$it","status":"active"}""" }
            val bought = Page(this, platform = "pdd")
            bought.returnFromPdd()
            bought.reply("""{"items":[$others,$PDD_ACTIVE]}""")
            assertEquals("本平台已授权：接着买一次", 2, bought.opens.size)

            val stopped = Page(this, platform = "pdd")
            stopped.returnFromPdd()
            stopped.reply("""{"items":[$others]}""")
            assertEquals("缺本平台：未授权", PurchaseDialog.AuthDeclined("pdd", failed = false), stopped.state.dialog)
            stopped.assertStayed()
            assertNull("待办删除", stopped.pending.peek())
        }

    /** 读不懂的结果到的时候已经不是发起授权的那次登录：什么都不给现在的人看。 */
    @Test
    fun anUnreadableListForTheFormerLoginGoesNowhere() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this, platform = "pdd")
                page.returnFromPdd()
                page.env.change()
                page.reply("{}")
                assertNull("$name：不留弹层", page.state.dialog)
                assertNull("$name：不提示", page.state.toast)
                page.c.recheckAuth()
                page.settle()
                assertEquals("$name：不再查", 1, page.queries.size)
                page.assertStayed()
            }
        }

    /** 查不到结果时【先不买了】：放弃这一次，之后授权了也不自动买。 */
    @Test
    fun notNowAfterAnUnknownResultGivesUpThisPurchase() =
        runTest {
            val page = Page(this, platform = "pdd")
            page.returnFromPdd()
            page.api.fail(page.queries.last(), 50001)
            page.settle()
            page.c.dismissDialog()
            page.settle()
            assertNull(page.state.dialog)
            assertNull("待办删除", page.pending.peek())
            page.leaveAndReturn()
            assertEquals("不再查", 1, page.queries.size)
            page.assertStayed()
        }

    /** 查不到结果时【仍去购买（无返利）】：明说无返利的一次新请求。 */
    @Test
    fun buyingWithoutRebateAfterAnUnknownResultSaysSo() =
        runTest {
            val page = Page(this, platform = "pdd")
            page.returnFromPdd()
            page.api.fail(page.queries.last(), 50001)
            page.settle()
            page.c.buyWithoutRebate()
            page.c.buyWithoutRebate()
            page.settle()
            assertEquals("一次", 2, page.opens.size)
            assertEquals("true", page.opens.last().body("no_rebate"))
            assertNotEquals(
                page.opens
                    .first()
                    .call.idempotencyKey,
                page.opens
                    .last()
                    .call.idempotencyKey,
            )
            assertNull("授权待办删除", page.pending.peek())
        }

    /** 查授权结果时被限流：到期之前【仍去购买（无返利）】什么都不动，授权待办还在；到期后点了发一次。 */
    @Test
    fun buyingWithoutRebateWaitsForTheRateLimit() =
        runTest {
            val page = Page(this, platform = "pdd")
            page.returnFromPdd()
            page.api.fail(page.queries.last(), 42901, disableMillis = LIMIT_MILLIS)
            page.settle()
            val dialog = page.state.dialog
            val waiting = page.pending.peek()
            assertTrue("前提：说查不到 $dialog", dialog is PurchaseDialog.AuthCheckFailed)
            assertNotNull("前提：授权待办还在", waiting)
            advanceTimeBy(LIMIT_MILLIS - 1)
            page.c.buyWithoutRebate()
            page.settle()
            assertEquals("框留着", dialog, page.state.dialog)
            assertEquals("待办留着", waiting, page.pending.peek())
            page.assertStayed()
            advanceTimeBy(2)
            page.settle()
            page.c.buyWithoutRebate()
            page.settle()
            assertNull(page.state.dialog)
            assertEquals("发一次", 2, page.opens.size)
            assertEquals("true", page.opens.last().body("no_rebate"))
            assertNull("授权待办删除", page.pending.peek())
        }

    /** 限流期间试着点过【仍去购买（无返利）】：到期后【重新查询】仍接得上这次购买。 */
    @Test
    fun theCheckCanStillGoOnAfterTheRateLimit() =
        runTest {
            val page = Page(this, platform = "pdd")
            page.returnFromPdd()
            page.api.fail(page.queries.last(), 42901, disableMillis = LIMIT_MILLIS)
            page.settle()
            page.c.buyWithoutRebate()
            page.settle()
            advanceTimeBy(LIMIT_MILLIS + 1)
            runCurrent()
            page.c.recheckAuth()
            page.settle()
            assertEquals("再查一次", 2, page.queries.size)
            page.authorised()
            assertEquals("查到已授权接着买一次", 2, page.opens.size)
            assertNull("有返利的购买", page.opens.last().body("no_rebate"))
        }

    /** 结果回来时已经不是发起授权的那次登录：不接着买，页面不留东西；现在的人自己点照常买。 */
    @Test
    fun aResultForTheFormerLoginGoesNowhere() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this, platform = "pdd")
                page.returnFromPdd()
                page.click()
                page.env.change()
                page.authorised()
                assertEquals("$name：不接着买", 1, page.opens.size)
                assertNull("$name：不留弹层", page.state.dialog)
                assertNull("$name：不提示", page.state.toast)
                page.click()
                assertEquals("$name：自己点照常买", 2, page.opens.size)
            }
        }

    /** 还没回到凑狸就换了登录：连查都不查。 */
    @Test
    fun theFormerLoginsAuthorisationIsNotChecked() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this, platform = "pdd")
                page.click()
                page.refuse(30111, """{"auth_jump":${TradeFixtures.plan("h5" to "https://auth.example.test/pdd")}}""")
                page.c.authorize()
                runCurrent()
                page.c.onBackground()
                page.env.change()
                page.c.onForeground()
                page.settle()
                assertEquals("$name：不查", 0, page.queries.size)
                assertNull("$name：不留弹层", page.state.dialog)
                assertEquals(1, page.opens.size)
            }
        }

    /** 页面已经关掉，重新查询的结果才到：不接着买。 */
    @Test
    fun aCheckFinishingAfterThePageClosedGoesNowhere() =
        runTest {
            val page = Page(this, platform = "pdd")
            page.returnFromPdd()
            page.api.fail(page.queries.last(), 50001)
            page.settle()
            page.c.recheckAuth()
            runCurrent()
            val old = page.queries.last()
            page.c.leave()
            page.authorised(old)
            assertEquals("离开之后不买", 1, page.opens.size)
            assertEquals(emptyList<String>(), page.env.jumps)
        }

    private fun FakeTradeApi.Pending.body(key: String): String? =
        (
            Json
                .parseToJsonElement(checkNotNull(call.body))
                .jsonObject[key] as? JsonPrimitive
        )?.contentOrNull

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
        const val MEMBER = "fixture-member-a"
        const val PDD_ACTIVE = """{"platform":"pdd","status":"active"}"""

        /** 契约 PlatformCode 的全部取值。 */
        val CONTRACT_PLATFORMS = listOf("taobao", "jd", "pdd", "meituan", "vip", "douyin", "eleme", "kuaishou", "suning")

        /** 「正在确认授权结果」：淘宝、拼多多同一种样子（auth.confirming）。 */
        val CHECKING = PurchaseDialog.AuthSheet("pdd", busy = true, confirming = true)
        const val CODE = "FIXTURE-TPWD"
        const val NEW_CODE = "NEW-CODE"
        const val NEW_LINK = "link-2"
        val NEW_PLAN = TradeFixtures.plan("copy_tpwd" to NEW_CODE, expireAt = "2026-10-02T10:30:00+08:00")
        const val WEB = "https://item.example.test/1"
        const val A_WHILE = 5_000L
        const val LIMIT_MILLIS = 5_000L

        /** 等 open 结果的 8 秒过了（03 §4.5）。 */
        const val ANSWER_TIMEOUT_MILLIS = 8_001L

        /** 方案 09:45 到期，时钟从 09:30 走到 09:46。 */
        const val EXPIRY_MILLIS = 16 * 60_000L
        const val AUTH = """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["web_code"]}"""
        val COPIED =
            setOf(
                OpenPurchaseController.COPIED_KEY,
                OpenPurchaseController.NOT_INSTALLED_COPIED_KEY,
                OpenPurchaseController.NOT_INSTALLED_TPWD_COPIED_KEY,
            )

        fun JsonObject.value(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
