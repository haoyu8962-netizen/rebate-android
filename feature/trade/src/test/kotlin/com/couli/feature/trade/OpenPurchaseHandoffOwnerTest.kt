package com.couli.feature.trade

import com.couli.core.network.SessionIdentity
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanOpenResult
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// 会员发起的购买在重发、外跳前等待、响应晚到这三处都只算他自己的（BR-ID-10「退出登录、切换账号时清除」，03 §4.2「固定账号的核对」「身份未知」，
// 03 §4.5「授权与离页的恢复」②：切换账号或退出登录后，尚未交给系统的启动一律取消）。
// - s：核对「还是不是他」与发送用同一次读到的身份；不知道是谁时不发、给提示、超时条留着；
// - h：每一次交给系统之前（等下单须知、「将通过浏览器打开」停留、上一步失败之后）会话仍是他；换了人或退出就作废，不提示、不外跳、不上报；
//   不知道是谁时不外跳、提示可以再试；同一个人照常外跳一次，游客发起的由登录的人继续；
// - l：晚到的响应（超时、取消、进过后台之后）只更新他自己看着的卡片，换了人或退出就不写卡、不补查；游客发起的照常更新。
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseHandoffOwnerTest {
    /** 页面环境：在 [base] 之上记下「外跳已执行」，并能按读取次序给出会话身份。 */
    private class OwnerEnv(
        val base: FakeEnv,
    ) : PurchaseEnv by base {
        val jumped = mutableListOf<String>()
        private var script: ((Int) -> SessionIdentity)? = null
        private var reads = 0

        /** 从现在起前 [count] 次读到 [first]，之后都是 [then]。 */
        fun identityChangesAfter(
            count: Int,
            first: SessionIdentity,
            then: SessionIdentity,
        ) {
            reads = 0
            script = { n -> if (n <= count) first else then }
        }

        override fun identity(): SessionIdentity {
            val next = script ?: return base.identity()
            reads += 1
            return next(reads)
        }

        override fun account(): String? = identity().account

        override fun jumped(platform: String) {
            jumped += platform
        }
    }

    /** 外跳端口：拉起 App 之后执行 [afterLaunch]（拉起期间会话发生的变化）。 */
    private class Ports(
        val base: FakePorts,
    ) : JumpPorts by base {
        var afterLaunch: () -> Unit = {}

        override fun launchApp(
            type: String,
            value: String,
        ): Boolean = base.launchApp(type, value).also { afterLaunch() }
    }

    /** 一个购买页：账号 A 已登录。 */
    private class Page(
        private val test: TestScope,
    ) {
        val api = FakeTradeApi()
        val session = FakeEnv().apply { member = MEMBER_A }
        val env = OwnerEnv(session)
        val ports = Ports(FakePorts(appLaunches = true))
        val pending = MemoryPurchasePending()
        val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.Token(TOKEN, TOKEN_TTL))
        val reported = mutableListOf<JsonObject>()

        /** 交给系统、浏览器、剪贴板与百川 SDK 的全部启动。 */
        val launched get() = ports.base.launched
        private val sdk =
            object : BaichuanAdapter by baichuan {
                override fun open(value: String): BaichuanOpenResult {
                    launched += "sdk:$value"
                    return baichuan.open(value)
                }
            }
        private var keySeq = 0

        val c =
            OpenPurchaseController(
                api = api,
                executor =
                    TradeJumpExecutor(ports, sdk, { reported += it }, { test.testScheduler.currentTime }, { TradeFixtures.NOW }),
                ports = ports,
                env = env,
                pending = pending,
                counter = AuthSheetCounter(),
                tips = JumpTipService(api) { "session" },
                webCode = FakeWebCode(),
                baichuan = sdk,
                scope = test.backgroundScope,
                clock = { test.testScheduler.currentTime },
                keyGenerator = {
                    keySeq += 1
                    "key-$keySeq"
                },
            )

        val dialog: PurchaseDialog? get() = c.state.value.dialog
        val phase: String get() = c.state.value.phase
        val toast: String? get() =
            c.state.value.toast
                ?.key

        fun settle() = test.runCurrent()

        fun calls(op: String) = api.calls.filter { it.call.operationId == op }

        fun opens() = calls(TradeOperations.OPEN_LINK)

        fun tips() = calls(TradeOperations.GET_TIPS)

        fun signOut() {
            session.member = null
            session.loggedIn = false
        }

        fun signIn(member: String) {
            session.member = member
            session.loggedIn = true
        }

        fun become(member: String?) = if (member == null) signOut() else signIn(member)

        fun buy() {
            if (session.card == null) session.card = TradeFixtures.card()
            c.buy(session.card!!, null)
            settle()
        }

        fun succeed(
            call: FakeTradeApi.Pending,
            data: String,
        ) {
            api.succeed(call, data)
            settle()
        }

        fun fail(
            call: FakeTradeApi.Pending,
            code: Int,
            data: String = "{}",
        ) {
            api.fail(call, code, data)
            settle()
        }

        fun timedOut() {
            test.advanceTimeBy(OpenPurchaseController.TIMEOUT_MILLIS)
            settle()
            assertEquals("前提：超时条", PurchasePhase.TIMEOUT, phase)
        }

        /** 取消授权后的二选一。 */
        fun declined() {
            buy()
            fail(opens().last(), 30101, AUTH_CONTEXT)
            c.dismissDialog()
            settle()
            assertEquals("前提：二选一", PurchaseDialog.AuthDeclined("taobao", failed = false), dialog)
        }

        /** open 已成功、下单须知在途。 */
        fun waitingForTips(plan: String) {
            buy()
            succeed(opens().last(), TradeFixtures.openResult(plan = plan))
            assertEquals("前提：下单须知在途", 1, tips().size)
            assertTrue("前提：还没有外跳", launched.isEmpty())
        }

        /** 「将通过浏览器打开」的停留开始。 */
        fun browserNoticeShown() {
            waitingForTips(BROWSER_PLAN)
            succeed(tips().last(), TIPS_READ)
            assertBrowserNotice()
        }

        fun assertBrowserNotice() {
            assertTrue("前提：浏览器提示", c.state.value.browserNotice)
            assertTrue("前提：还没有外跳", launched.isEmpty())
        }

        fun browserNoticeElapses() {
            test.advanceTimeBy(OpenPurchaseController.BROWSER_NOTICE_MILLIS)
            settle()
        }

        fun returnToForeground() {
            c.onForeground()
            settle()
        }

        /** 这次购买作废之后不该留下的东西（[before]：作废之前已经交给系统的启动）。 */
        fun leftovers(before: List<String> = emptyList()): List<String> =
            listOfNotNull(
                "外跳了 $launched".takeIf { launched != before },
                "上报了已外跳".takeIf { env.jumped.isNotEmpty() },
                "上报了 link_jump".takeIf { before.isEmpty() && reported.isNotEmpty() },
                "弹窗 $dialog".takeIf { dialog != null },
                "提示 $toast".takeIf { toast != null },
                "停在 $phase".takeIf { phase != PurchasePhase.IDLE },
                "浏览器提示条还在".takeIf { c.state.value.browserNotice },
                "仍算外跳进行中".takeIf { c.jumping.value },
                "打开了 ${session.opened.map { it.first }}".takeIf { session.opened.isNotEmpty() },
                "多发了 open".takeIf { opens().size != 1 },
            )

        /** 不知道是谁时停下来：没有外跳、给了提示、不停在加载或浏览器提示；读得到之后不自动外跳，用户再点一次照常发出。 */
        fun assertStoppedAndCanBuyAgain(before: List<String> = emptyList()) {
            assertEquals("不外跳", before, launched)
            assertTrue("不上报已外跳", env.jumped.isEmpty())
            assertNotNull("提示可以再试", toast)
            assertEquals("不停在加载", PurchasePhase.IDLE, phase)
            assertEquals("浏览器提示条收起", false, c.state.value.browserNotice)
            assertEquals("不再算外跳进行中", false, c.jumping.value)
            session.identityKnown = true
            settle()
            assertEquals("读得到之后不自动外跳", before, launched)
            if (dialog != null) c.dismissDialog()
            buy()
            assertEquals("再点一次：新的 open", 2, opens().size)
            val (first, again) = opens().map { it.call }
            assertEquals(MEMBER_A, again.expectedAccount)
            assertNotEquals("新的幂等键", first.idempotencyKey, again.idempotencyKey)
        }

        /** 照常外跳一次。 */
        fun assertJumpedOnce(target: String) {
            assertEquals("外跳一次", listOf(target), launched)
            assertEquals("上报一次已外跳", listOf("taobao"), env.jumped)
            assertEquals("上报一次 link_jump", 1, reported.size)
            assertNull("没有弹窗", dialog)
        }
    }

    private class Resend(
        val name: String,
        val arrange: Page.() -> Unit,
        val act: Page.() -> Unit,
    )

    // ---------------------------------------------------------------- s：核对归属与发送是同一份身份

    private val timeoutRetries =
        listOf(
            Resend(
                "普通购买的超时【重试】",
                {
                    buy()
                    timedOut()
                },
                { c.retryAfterTimeout() },
            ),
            Resend(
                "无返利购买的超时【重试】",
                {
                    declined()
                    c.buyWithoutRebate()
                    settle()
                    assertEquals(
                        "前提：无返利购买在途",
                        "true",
                        opens()
                            .last()
                            .call.body!!
                            .field("no_rebate"),
                    )
                    timedOut()
                },
                { c.retryAfterTimeout() },
            ),
        )

    private val otherResends =
        listOf(
            Resend("二选一的【重试】", { declined() }, { c.retryPurchase() }),
            Resend("二选一的【仍去购买（无返利）】", { declined() }, { c.buyWithoutRebate() }),
            Resend(
                "登录之后的重放",
                {
                    buy()
                    fail(opens().single(), 10001)
                    c.onBackground()
                    c.onForeground()
                },
                { c.resumeAfterLogin() },
            ),
            Resend(
                "授权完成后的自动购买",
                {
                    buy()
                    fail(opens().single(), 30101, AUTH_CONTEXT)
                    c.authorize()
                    settle()
                    c.onBackground()
                    succeed(calls(TradeOperations.BIND_UNION).single(), BOUND)
                },
                { c.onForeground() },
            ),
        )

    /** 读取身份的前后换了人（换在第几次读取之后都一样）：发出去的只能固定发起的会员，不能算到后来的人或游客名下。 */
    private fun assertNeverSentAsSomeoneElse(
        resends: List<Resend>,
        first: SessionIdentity,
    ) = runTest {
        val wrong = mutableListOf<String>()
        for (resend in resends) {
            for (next in listOf(MEMBER_B, null)) {
                for (reads in 1..MAX_READS) {
                    val page = Page(this)
                    resend.arrange(page)
                    val sent = page.opens().size
                    page.env.identityChangesAfter(reads, first, known(next))
                    resend.act(page)
                    page.settle()
                    page.opens().drop(sent).map { it.call }.filter { it.expectedAccount != MEMBER_A }.forEach {
                        wrong += "${resend.name}，第 $reads 次读取后换成${next ?: "游客"}：以 ${it.expectedAccount ?: "游客"} 发了 ${it.idempotencyKey}"
                    }
                }
            }
        }
        assertEquals("只固定发起的会员", emptyList<String>(), wrong)
    }

    @Test
    fun s01_aTimedOutPurchaseIsNeverResentAsSomeoneElse() = assertNeverSentAsSomeoneElse(timeoutRetries, known(MEMBER_A))

    @Test
    fun s02_aTimedOutPurchaseIsNotResentWhenTheIdentityTurnsOutToBeSomeoneElse() = assertNeverSentAsSomeoneElse(timeoutRetries, UNKNOWN)

    @Test
    fun s03_everyOtherResendIsNeverSentAsSomeoneElse() = assertNeverSentAsSomeoneElse(otherResends, known(MEMBER_A))

    @Test
    fun s04_retryWithAnUnknownIdentityKeepsTheBannerUntilTheAccountIsConfirmed() {
        for (resend in timeoutRetries) {
            for (next in listOf(MEMBER_B, null)) {
                runTest {
                    val page = Page(this).apply { resend.arrange(this) }
                    val sent = page.opens().size
                    page.env.identityChangesAfter(1, UNKNOWN, known(next))
                    page.c.retryAfterTimeout()
                    page.settle()
                    assertEquals("${resend.name}：不知道是谁不发", sent, page.opens().size)
                    assertNotNull("${resend.name}：提示可以再试", page.toast)
                    assertEquals("${resend.name}：超时条留着", PurchasePhase.TIMEOUT, page.phase)
                    page.c.consumeToast()
                    page.c.retryAfterTimeout()
                    page.settle()
                    assertEquals("${resend.name}：确认换了人，不发", sent, page.opens().size)
                    assertNull("${resend.name}：不提示", page.toast)
                    assertEquals("${resend.name}：超时条收起", PurchasePhase.IDLE, page.phase)
                }
            }
        }
    }

    @Test
    fun s05_retryWorksWithTheOriginalRequestOnceTheSameMemberIsConfirmed() {
        for (resend in timeoutRetries) {
            runTest {
                val page = Page(this).apply { resend.arrange(this) }
                val sent = page.opens().size
                page.session.identityKnown = false
                page.c.retryAfterTimeout()
                page.settle()
                assertEquals("${resend.name}：超时条留着", PurchasePhase.TIMEOUT, page.phase)
                page.session.identityKnown = true
                page.c.retryAfterTimeout()
                page.settle()
                assertEquals("${resend.name}：重发一次", sent + 1, page.opens().size)
                val (first, again) = page.opens().takeLast(2).map { it.call }
                assertEquals("${resend.name}：原键", first.idempotencyKey, again.idempotencyKey)
                assertEquals("${resend.name}：原请求体", first.body, again.body)
                assertEquals(MEMBER_A, again.expectedAccount)
            }
        }
    }

    // ---------------------------------------------------------------- h：交给系统之前

    @Test
    fun h01_aPurchaseWaitingForTheOrderNoticeIsDroppedWhenTheSessionChanges() =
        runTest {
            val replies =
                listOf<Pair<String, Page.() -> Unit>>(
                    "须知已读" to { succeed(tips().last(), TIPS_READ) },
                    "须知未读" to { succeed(tips().last(), TIPS_UNREAD) },
                    "须知请求被拒" to { fail(tips().last(), 10001) },
                )
            val wrong = mutableListOf<String>()
            for ((planName, plan) in listOf("App" to APP_PLAN, "百川" to SDK_PLAN, "浏览器" to BROWSER_PLAN)) {
                for ((replyName, reply) in replies) {
                    for (next in listOf(MEMBER_B, null)) {
                        val page = Page(this).apply { waitingForTips(plan) }
                        page.become(next)
                        page.reply()
                        page.browserNoticeElapses()
                        wrong += page.leftovers().map { "$planName、$replyName，换成${next ?: "游客"}：$it" }
                    }
                }
            }
            assertEquals("这次购买作废，什么都不留下", emptyList<String>(), wrong)
        }

    @Test
    fun h02_aPurchaseAboutToOpenTheBrowserIsDroppedWhenTheSessionChanges() =
        runTest {
            val wrong = mutableListOf<String>()
            for (next in listOf(MEMBER_B, null)) {
                val page = Page(this).apply { browserNoticeShown() }
                page.become(next)
                page.browserNoticeElapses()
                wrong += page.leftovers().map { "换成${next ?: "游客"}：$it" }
            }
            assertEquals("这次购买作废，什么都不留下", emptyList<String>(), wrong)
        }

    @Test
    fun h03_theNextStepIsNotTakenWhenTheSessionChangesDuringTheFailedOne() =
        runTest {
            val wrong = mutableListOf<String>()
            for ((name, next) in listOf("浏览器" to ("h5" to WEB_URL), "复制口令" to ("copy_tpwd" to "fixture-tpwd"))) {
                for (member in listOf(MEMBER_B, null)) {
                    val page = Page(this)
                    page.ports.base.appLaunches = false
                    page.ports.afterLaunch = { page.become(member) }
                    page.waitingForTips(TradeFixtures.plan("scheme" to APP_URL, next))
                    page.succeed(page.tips().last(), TIPS_READ)
                    page.browserNoticeElapses()
                    wrong += page.leftovers(before = listOf("scheme:$APP_URL")).map { "$name，换成${member ?: "游客"}：$it" }
                }
            }
            assertEquals("后面的步骤不执行，什么都不留下", emptyList<String>(), wrong)
        }

    @Test
    fun h04_theNextMemberCanBuyAfterThePreviousPurchaseWasDropped() =
        runTest {
            val page = Page(this).apply { browserNoticeShown() }
            page.become(MEMBER_B)
            page.browserNoticeElapses()
            page.buy()
            assertEquals("新账号自己点购买：一次新的 open", 2, page.opens().size)
            val (first, again) = page.opens().map { it.call }
            assertEquals(MEMBER_B, again.expectedAccount)
            assertNotEquals("新的幂等键", first.idempotencyKey, again.idempotencyKey)
            assertTrue("上一个人的推广链接没有打开", page.launched.isEmpty())
        }

    @Test
    fun h05_anUnknownIdentityAfterTheOrderNoticeStopsAndCanBeRetried() =
        runTest {
            for (plan in listOf(APP_PLAN, SDK_PLAN, BROWSER_PLAN)) {
                val page = Page(this).apply { waitingForTips(plan) }
                page.session.identityKnown = false
                page.succeed(page.tips().last(), TIPS_READ)
                page.browserNoticeElapses()
                page.assertStoppedAndCanBuyAgain()
            }
        }

    @Test
    fun h06_anUnknownIdentityAfterTheBrowserNoticeStopsAndCanBeRetried() =
        runTest {
            val page = Page(this).apply { browserNoticeShown() }
            page.session.identityKnown = false
            page.browserNoticeElapses()
            page.assertStoppedAndCanBuyAgain()
        }

    @Test
    fun h07_anUnknownIdentityAfterAFailedStepStopsAndCanBeRetried() =
        runTest {
            val page = Page(this)
            page.ports.base.appLaunches = false
            page.ports.afterLaunch = { page.session.identityKnown = false }
            page.waitingForTips(TradeFixtures.plan("scheme" to APP_URL, "h5" to WEB_URL))
            page.succeed(page.tips().last(), TIPS_READ)
            page.browserNoticeElapses()
            page.assertStoppedAndCanBuyAgain(before = listOf("scheme:$APP_URL"))
        }

    @Test
    fun h08_theSameMemberJumpsOnceAfterTheOrderNotice() =
        runTest {
            for ((plan, target) in listOf(APP_PLAN to "scheme:$APP_URL", SDK_PLAN to "sdk:$SDK_VALUE")) {
                val read = Page(this).apply { waitingForTips(plan) }
                read.succeed(read.tips().last(), TIPS_READ)
                read.assertJumpedOnce(target)
                val unread = Page(this).apply { waitingForTips(plan) }
                unread.succeed(unread.tips().last(), TIPS_UNREAD)
                assertEquals("先看下单须知", PurchaseDialog.JumpTip("taobao"), unread.dialog)
                unread.c.confirm()
                unread.settle()
                unread.assertJumpedOnce(target)
            }
        }

    @Test
    fun h09_theSameMemberOpensTheBrowserOnceAfterTheNotice() =
        runTest {
            val page = Page(this).apply { browserNoticeShown() }
            page.browserNoticeElapses()
            page.assertJumpedOnce("browser:$WEB_URL")
            assertEquals("浏览器提示条收起", false, page.c.state.value.browserNotice)
        }

    @Test
    fun h10_aGuestsPurchaseGoesOnWhenTheGuestSignsIn() =
        runTest {
            for (signsIn in listOf(false, true)) {
                val page = Page(this)
                page.signOut()
                page.buy()
                assertNull(
                    "前提：游客发起",
                    page
                        .opens()
                        .single()
                        .call.expectedAccount,
                )
                page.succeed(page.opens().single(), TradeFixtures.openResult(plan = BROWSER_PLAN))
                page.assertBrowserNotice()
                if (signsIn) page.signIn(MEMBER_A)
                page.browserNoticeElapses()
                page.assertJumpedOnce("browser:$WEB_URL")
            }
        }

    // ---------------------------------------------------------------- l：晚到的响应

    /** 在途的 open 不再外跳的三种情形。 */
    private val interruptions =
        listOf<Pair<String, Page.() -> Unit>>(
            "超时" to { timedOut() },
            "取消" to { c.cancelLoading() },
            "进过后台" to { c.onBackground() },
        )

    @Test
    fun l01_aLateReplyDoesNotTouchTheCardAfterTheSessionChanged() =
        runTest {
            val wrong = mutableListOf<String>()
            for ((name, interrupt) in interruptions) {
                for (next in listOf(MEMBER_B, null)) {
                    for ((change, result) in listOf("改价" to LATE_RESULT, "只换返利" to LATE_REBATE, "只换 link" to LATE_LINK)) {
                        val page = Page(this)
                        page.buy()
                        val before = page.session.card
                        page.interrupt()
                        page.become(next)
                        page.returnToForeground()
                        page.succeed(page.opens().single(), result)
                        val label = "$name、$change，换成${next ?: "游客"}"
                        if (page.session.card != before) wrong += "$label：写了卡片"
                        if (page.session.refetched != 0) wrong += "$label：重取了商品"
                        if (page.api.calls.size != 1) wrong += "$label：发了别的请求"
                        if (page.launched.isNotEmpty()) wrong += "$label：外跳了"
                        if (page.dialog != null || page.toast != null) wrong += "$label：弹窗 ${page.dialog}、提示 ${page.toast}"
                        if (page.phase == PurchasePhase.LOADING) wrong += "$label：停在加载"
                    }
                }
            }
            assertEquals("别人的结果不写进卡片", emptyList<String>(), wrong)
        }

    @Test
    fun l02_aLateReplyStillUpdatesTheCardForTheSameMember() =
        runTest {
            for ((name, interrupt) in interruptions) {
                val page = Page(this)
                page.buy()
                page.interrupt()
                page.returnToForeground()
                page.succeed(page.opens().single(), LATE_RESULT)
                page.assertCardUpdated(name)
            }
        }

    @Test
    fun l03_aLateReplyToAGuestsPurchaseStillUpdatesTheCardAfterSigningIn() =
        runTest {
            for (signsIn in listOf(false, true)) {
                for ((name, interrupt) in interruptions) {
                    val page = Page(this)
                    page.signOut()
                    page.buy()
                    page.interrupt()
                    if (signsIn) page.signIn(MEMBER_A)
                    page.returnToForeground()
                    page.succeed(page.opens().single(), LATE_RESULT)
                    page.assertCardUpdated("$name，登录 $signsIn")
                }
            }
        }

    private fun Page.assertCardUpdated(label: String) {
        val card = session.card!!
        assertEquals("$label：换成新 link", "link-2", card.raw("link_id"))
        assertEquals("$label：换成新价格", "5990", card.raw("final_price_fen"))
        assertEquals("$label：补齐一次", 1, session.refetched)
        assertTrue("$label：不外跳", launched.isEmpty())
        assertNull("$label：不弹确认", dialog)
    }

    private companion object {
        const val MEMBER_A = "fixture-member-a"
        const val MEMBER_B = "fixture-member-b"
        const val TOKEN = "fixture-sdk-token"
        const val TOKEN_TTL = 7200L
        const val MAX_READS = 4
        const val APP_URL = "demo-app://item"
        const val WEB_URL = "https://item.example.test/1"
        const val SDK_VALUE = "https://promo.example.test/1"
        const val BOUND = """{"platform":"taobao","status":"active"}"""
        const val AUTH_CONTEXT =
            """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["sdk_token","web_code"],""" +
                """"sdk_app_key":"fixture-sdk-app-key"}"""
        const val TIPS_READ = """{"jump_tip":{"taobao":"2026-10-01T00:00:00+08:00"},"inviter_before_buy":null}"""
        const val TIPS_UNREAD = """{"jump_tip":{},"inviter_before_buy":null}"""
        val APP_PLAN = TradeFixtures.plan("scheme" to APP_URL)
        val SDK_PLAN = TradeFixtures.plan("sdk" to SDK_VALUE)
        val BROWSER_PLAN = TradeFixtures.plan("h5" to WEB_URL)
        val LATE_RESULT = TradeFixtures.openResult(priceChanged = true, newFinal = 5990, newLink = "link-2", newMin = 200, newMax = 300)
        val LATE_REBATE = TradeFixtures.openResult(newMin = 200, newMax = 300)
        val LATE_LINK = TradeFixtures.openResult(newLink = "link-2")
        val UNKNOWN = SessionIdentity(known = false, account = null, loginEpoch = 0, partition = null)

        fun known(account: String?) = SessionIdentity(known = true, account = account, loginEpoch = 0, partition = null)

        fun JsonObject.raw(key: String): String? = (get(key) as? JsonPrimitive)?.content

        fun String.field(key: String): String? = Json.parseToJsonElement(this).jsonObject.raw(key)
    }
}
