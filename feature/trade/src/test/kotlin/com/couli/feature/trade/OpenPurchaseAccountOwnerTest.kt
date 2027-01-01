package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import kotlinx.coroutines.CompletableDeferred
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

// 购买页上一次淘宝 / 拼多多授权的每一步都只算发起它的那个账号（BR-ID-10「退出登录、切换账号时清除」、03 §4.2「固定账号的核对」「身份未知」）。
// 「换了账号」= 会话确认是另一个会员，或确认是游客；「暂时不知道」= 会话身份此刻读不出，不算换了账号。
// - g：弹窗还开着时换了账号，弹窗里的任何一个动作（或离开后再回到前台）都只收起弹窗，不发请求、不外跳、不打开页面，也不动别的页面登记的待办；
//   超时条和它的【重试】同样只算发起那次购买的会员，游客发起的登录后照旧重试；
// - d：延迟执行（回到前台再做的、登录之后再做的）与等待之后的下一步，执行前核对账号，只处理本次尝试自己登记的待办；
// - u：身份暂时不知道时不发 open、不拉起授权、不提交 bindings，给出可以再试的提示；二选一留着，读得到之后直接再点；确认是游客照常去登录。
@Suppress("LargeClass") // 弹窗动作、延迟执行、身份未知三组逐条一个用例
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseAccountOwnerTest {
    /** 一个购买页：账号 A 已登录。 */
    private class Page(
        private val test: TestScope,
    ) {
        val api = FakeTradeApi()
        val ports = FakePorts()
        val env = FakeEnv().apply { member = MEMBER_A }
        val pending = MemoryPurchasePending()
        val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.Token(TOKEN, TOKEN_TTL))

        /** 不为空时 SDK 授权停在途中，等它给结果。 */
        var sdkResult: CompletableDeferred<BaichuanAuthResult>? = null
        private val sdk =
            object : BaichuanAdapter by baichuan {
                override suspend fun authorize(appKey: String): BaichuanAuthResult {
                    val instant = baichuan.authorize(appKey)
                    return sdkResult?.await() ?: instant
                }
            }
        private var keySeq = 0

        val c =
            OpenPurchaseController(
                api = api,
                executor = TradeJumpExecutor(ports, sdk, { }, { test.testScheduler.currentTime }, { TradeFixtures.NOW }),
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
                browserNoticeMillis = 0L,
            )

        val dialog: PurchaseDialog? get() = c.state.value.dialog
        val toast: String? get() =
            c.state.value.toast
                ?.key

        fun settle() = test.runCurrent()

        fun calls(op: String) = api.calls.filter { it.call.operationId == op }

        fun opens() = calls(TradeOperations.OPEN_LINK)

        fun binds() = calls(TradeOperations.BIND_UNION)

        fun queries() = calls(TradeOperations.LIST_UNION_BINDINGS)

        fun buy(platform: String = "taobao") {
            if (env.card == null) env.card = TradeFixtures.card(platform = platform)
            c.buy(env.card!!, null)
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

        fun succeed(
            call: FakeTradeApi.Pending,
            data: String,
        ) {
            api.succeed(call, data)
            settle()
        }

        /** 点购买 → 30101 → 授权说明半屏。 */
        fun authSheet() {
            buy()
            fail(opens().last(), 30101, AUTH_CONTEXT)
            assertEquals("前提：授权说明半屏", PurchaseDialog.AuthSheet("taobao"), dialog)
        }

        /** 点购买 → 30111 → 授权说明半屏（拼多多，授权走外跳）。 */
        fun pddAuthSheet() {
            buy("pdd")
            fail(opens().last(), 30111, """{"auth_jump":${TradeFixtures.plan("h5" to "https://auth.example.test/pdd")}}""")
            assertEquals("前提：授权说明半屏", PurchaseDialog.AuthSheet("pdd"), dialog)
        }

        fun authorize() {
            c.authorize()
            settle()
        }

        /** 授权取消的二选一。 */
        fun declined() {
            authSheet()
            c.dismissDialog()
            settle()
            assertEquals("前提：二选一", PurchaseDialog.AuthDeclined("taobao", failed = false), dialog)
        }

        /** 授权失败的二选一。 */
        fun authFailed() {
            authSheet()
            baichuan.auth = BaichuanAuthResult.Failed
            authorize()
            assertEquals("前提：授权失败的二选一", PurchaseDialog.AuthDeclined("taobao", failed = true), dialog)
        }

        /** 拿到凭证、bindings 在途。 */
        fun binding() {
            authSheet()
            authorize()
            assertEquals("前提：bindings 在途，固定账号 A", MEMBER_A, binds().single().call.expectedAccount)
        }

        /** 授权结果查不到，给【重试】。 */
        fun checkFailed() {
            binding()
            fail(binds().single(), 50001)
            assertTrue("前提：授权结果查不到", dialog is PurchaseDialog.AuthCheckFailed)
        }

        /** 账号绑不上：【仍去购买（无返利）】【联系客服】。 */
        fun conflict() {
            binding()
            fail(binds().single(), 30151)
            assertTrue("前提：账号绑不上的提示", (dialog as? PurchaseDialog.Notice)?.contact == true)
        }

        /** 50303：【重试】【仍去购买（无返利）】。 */
        fun retryNotice() {
            buy()
            fail(opens().last(), 50303)
            assertTrue("前提：50303 的提示", (dialog as? PurchaseDialog.Notice)?.retry == true)
        }

        fun opened(result: String) {
            buy()
            succeed(opens().last(), result)
        }

        /** 下单须知。 */
        fun jumpTip() {
            opened(TradeFixtures.openResult())
            succeed(calls(TradeOperations.GET_TIPS).last(), """{"jump_tip":{},"inviter_before_buy":null}""")
            assertEquals("前提：下单须知", PurchaseDialog.JumpTip("taobao"), dialog)
        }

        /** 最近一次 open 等到超时，出超时条。 */
        fun timedOut() {
            test.advanceTimeBy(OpenPurchaseController.TIMEOUT_MILLIS)
            settle()
            assertEquals("前提：超时条", PurchasePhase.TIMEOUT, c.state.value.phase)
        }

        /** 普通购买超时。 */
        fun purchaseTimedOut() {
            buy()
            timedOut()
        }

        /** 取消授权后选了【仍去购买（无返利）】，这次购买超时。 */
        fun noRebatePurchaseTimedOut() {
            declined()
            c.buyWithoutRebate()
            settle()
            assertEquals("前提：无返利购买在途", "true", obj(opens().last().call.body!!).raw("no_rebate"))
            timedOut()
        }

        /** 这一刻有没有给用户「可以再试」的提示：轻提示、超时条，或带【重试】的弹窗。 */
        fun retryOffered(): Boolean =
            toast != null || c.state.value.phase == PurchasePhase.TIMEOUT ||
                when (val d = dialog) {
                    is PurchaseDialog.AuthDeclined, is PurchaseDialog.AuthCheckFailed -> true
                    is PurchaseDialog.Notice -> d.retry
                    else -> false
                }

        /** 用户收起还开着的弹窗，再点一次购买。 */
        fun buyAgain() {
            repeat(2) { if (dialog != null) c.dismissDialog() }
            settle()
            buy()
        }
    }

    private class Case(
        val name: String,
        val arrange: Page.() -> Unit,
        val act: (OpenPurchaseController) -> Unit,
    )

    /** 弹窗开着时换了账号，再点弹窗里的动作：只收起弹窗。逐个弹窗、两种换法都跑完，不符合的一起列出来。 */
    private fun assertOnlyCloses(cases: List<Case>) =
        runTest {
            val wrong = mutableListOf<String>()
            for (case in cases) {
                for (next in listOf(MEMBER_B, null)) {
                    val page = Page(this)
                    case.arrange(page)
                    val sent = page.api.calls.size
                    val authorizations = page.baichuan.authorizations
                    page.env.member = next
                    page.pending.register(OTHER_PAGE_PENDING)
                    case.act(page.c)
                    page.settle()
                    val extra = page.api.ops().drop(sent)
                    val label = "${case.name}，换成${next ?: "游客"}"
                    if (extra.isNotEmpty()) wrong += "$label：发了请求 $extra"
                    if (page.baichuan.authorizations != authorizations) wrong += "$label：拉起了 SDK 授权"
                    if (page.ports.launched.isNotEmpty()) wrong += "$label：外跳了 ${page.ports.launched}"
                    if (page.env.opened.isNotEmpty()) wrong += "$label：打开了别的页面 ${page.env.opened.map { it.first }}"
                    if (page.dialog != null) wrong += "$label：弹窗没有收起 ${page.dialog}"
                    if (page.c.state.value.phase != PurchasePhase.IDLE) wrong += "$label：停在 ${page.c.state.value.phase}"
                    if (page.pending.peek() != OTHER_PAGE_PENDING) wrong += "$label：动了别的页面登记的待办"
                }
            }
            assertEquals("只收起弹窗，别的什么都不做", emptyList<String>(), wrong)
        }

    // ---------------------------------------------------------------- g：弹窗里的动作

    @Test
    fun g01_retryAfterTheAccountChangedOnlyClosesTheDialog() =
        assertOnlyCloses(
            listOf(
                Case("取消授权的二选一", Page::declined, OpenPurchaseController::retryPurchase),
                Case("授权失败的二选一", Page::authFailed, OpenPurchaseController::retryPurchase),
                Case("50303 的提示", Page::retryNotice, OpenPurchaseController::retryPurchase),
            ),
        )

    @Test
    fun g02_buyWithoutRebateAfterTheAccountChangedOnlyClosesTheDialog() =
        assertOnlyCloses(
            listOf(
                Case("取消授权的二选一", Page::declined, OpenPurchaseController::buyWithoutRebate),
                Case("授权失败的二选一", Page::authFailed, OpenPurchaseController::buyWithoutRebate),
                Case("账号绑不上的提示", Page::conflict, OpenPurchaseController::buyWithoutRebate),
                Case("50303 的提示", Page::retryNotice, OpenPurchaseController::buyWithoutRebate),
            ),
        )

    @Test
    fun g03_authorizeAfterTheAccountChangedOnlyClosesTheSheet() =
        assertOnlyCloses(
            listOf(
                Case("淘宝授权说明", Page::authSheet, OpenPurchaseController::authorize),
                Case("拼多多授权说明", Page::pddAuthSheet, OpenPurchaseController::authorize),
            ),
        )

    @Test
    fun g04_recheckAfterTheAccountChangedOnlyClosesTheDialog() =
        assertOnlyCloses(listOf(Case("授权结果查不到", Page::checkFailed, OpenPurchaseController::recheckAuth)))

    @Test
    fun g05_confirmAfterTheAccountChangedOnlyClosesTheDialog() =
        assertOnlyCloses(
            listOf(
                Case(
                    "价格变动确认",
                    {
                        opened(TradeFixtures.openResult(priceChanged = true, newFinal = 5990))
                        assertTrue("前提：价格变动确认", dialog is PurchaseDialog.ConfirmPrice)
                    },
                    OpenPurchaseController::confirm,
                ),
                Case(
                    "价格变动且返利为 0 的确认",
                    {
                        opened(TradeFixtures.openResult(priceChanged = true, newFinal = 5990, newMin = 0, newMax = 0))
                        assertTrue("前提：只问价格", dialog is PurchaseDialog.ConfirmPrice)
                    },
                    OpenPurchaseController::confirm,
                ),
                Case("下单须知", Page::jumpTip, OpenPurchaseController::confirm),
            ),
        )

    @Test
    fun g06_contactServiceAfterTheAccountChangedOnlyClosesTheDialog() =
        assertOnlyCloses(listOf(Case("账号绑不上的提示", Page::conflict, OpenPurchaseController::contactService)))

    @Test
    fun g07_dismissAfterTheAccountChangedLeavesNoDialogBehind() =
        assertOnlyCloses(
            listOf(
                Case("授权说明", Page::authSheet, OpenPurchaseController::dismissDialog),
                Case("取消授权的二选一", Page::declined, OpenPurchaseController::dismissDialog),
                Case("授权结果查不到", Page::checkFailed, OpenPurchaseController::dismissDialog),
                Case("账号绑不上的提示", Page::conflict, OpenPurchaseController::dismissDialog),
                Case("下单须知", Page::jumpTip, OpenPurchaseController::dismissDialog),
            ),
        )

    @Test
    fun g08_theSameAccountStillRetriesAndBuysWithoutRebate() =
        runTest {
            val retry = Page(this).apply { declined() }
            retry.c.retryPurchase()
            retry.settle()
            assertEquals("【重试】发一次新的 open", 2, retry.opens().size)
            assertEquals(
                MEMBER_A,
                retry
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
            val plain = Page(this).apply { authFailed() }
            plain.c.buyWithoutRebate()
            plain.settle()
            assertEquals("【仍去购买（无返利）】发一次新的 open", 2, plain.opens().size)
            val open = plain.opens().last().call
            assertEquals(MEMBER_A, open.expectedAccount)
            assertEquals("true", obj(open.body!!).raw("no_rebate"))
            assertEquals("auth_failed", obj(open.body!!).raw("no_rebate_reason"))
        }

    @Test
    fun g09_theNewAccountCanBuyAfterTheOldDialogClosed() =
        runTest {
            val page = Page(this).apply { declined() }
            page.env.member = MEMBER_B
            page.c.retryPurchase()
            page.settle()
            assertEquals("旧弹窗只收起", 1, page.opens().size)
            page.buy()
            assertEquals("新账号自己点购买：一次新的 open", 2, page.opens().size)
            assertEquals(
                MEMBER_B,
                page
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
        }

    /** 响应里带比价原因的改价确认。 */
    private fun Page.pricedWithACompareCause() {
        opened(TradeFixtures.openResult(priceChanged = true, newFinal = 5990, newMin = 0, newMax = 0, cause = "price_compare"))
        assertTrue("前提：改价确认", dialog is PurchaseDialog.ConfirmPrice)
    }

    @Test
    fun g10_priceDialogActionsAfterTheAccountChangedOnlyCloseTheDialog() =
        assertOnlyCloses(
            listOf(
                Case("继续购买", { pricedWithACompareCause() }, OpenPurchaseController::confirm),
                Case("取消", { pricedWithACompareCause() }, OpenPurchaseController::dismissDialog),
            ),
        )

    @Test
    fun g11_returningAsAnotherAccountFindsNoDialog() {
        val returnToPage: (OpenPurchaseController) -> Unit = {
            it.onBackground()
            it.onForeground()
        }
        assertOnlyCloses(
            listOf(
                Case("授权说明", Page::authSheet, returnToPage),
                Case("取消授权的二选一", Page::declined, returnToPage),
                Case("授权失败的二选一", Page::authFailed, returnToPage),
                Case("授权结果查不到", Page::checkFailed, returnToPage),
            ),
        )
    }

    @Test
    fun g12_retryAfterATimeoutAsAnotherAccountOnlyClosesTheBanner() {
        val retry: (OpenPurchaseController) -> Unit = {
            it.retryAfterTimeout()
            assertNull("不提示", it.state.value.toast)
        }
        assertOnlyCloses(
            listOf(
                Case("普通购买的超时条", Page::purchaseTimedOut, retry),
                Case("无返利购买的超时条", Page::noRebatePurchaseTimedOut, retry),
            ),
        )
    }

    @Test
    fun g13_returningAsAnotherAccountFindsNoTimeoutBanner() {
        val returnToPage: (OpenPurchaseController) -> Unit = {
            it.onBackground()
            it.onForeground()
            assertNull("不提示", it.state.value.toast)
        }
        assertOnlyCloses(
            listOf(
                Case("普通购买的超时条", Page::purchaseTimedOut, returnToPage),
                Case("无返利购买的超时条", Page::noRebatePurchaseTimedOut, returnToPage),
            ),
        )
    }

    @Test
    fun g14_theSameAccountStillRetriesATimedOutPurchaseWithTheOriginalKey() =
        runTest {
            val page = Page(this).apply { noRebatePurchaseTimedOut() }
            val first = page.opens().last().call
            val sent = page.opens().size
            page.c.onBackground()
            page.returnToForeground()
            assertEquals("回到前台超时条还在", PurchasePhase.TIMEOUT, page.c.state.value.phase)
            page.c.retryAfterTimeout()
            page.settle()
            assertEquals("【重试】重发一次", sent + 1, page.opens().size)
            val again = page.opens().last().call
            assertEquals("原键", first.idempotencyKey, again.idempotencyKey)
            assertEquals("原请求体", first.body, again.body)
            assertEquals(MEMBER_A, again.expectedAccount)
        }

    @Test
    fun g15_aGuestsTimedOutPurchaseCanBeRetriedAfterSigningIn() =
        runTest {
            val page = Page(this)
            page.env.member = null
            page.purchaseTimedOut()
            page.c.onBackground()
            page.env.member = MEMBER_A
            page.returnToForeground()
            assertEquals("超时条还在", PurchasePhase.TIMEOUT, page.c.state.value.phase)
            page.c.retryAfterTimeout()
            page.settle()
            val (first, again) = page.opens().map { it.call }
            assertNull("前提：游客发起", first.expectedAccount)
            assertEquals("原键", first.idempotencyKey, again.idempotencyKey)
            assertEquals("以登录的会员发出", MEMBER_A, again.expectedAccount)
        }

    // ---------------------------------------------------------------- d：延迟执行与等待之后的下一步

    /** 授权在后台完成：bindings 在途时进后台，之后返回 active。 */
    private fun Page.boundInBackground() {
        binding()
        c.onBackground()
        succeed(binds().single(), BOUND)
        assertEquals("前提：在后台不发 open", 1, opens().size)
    }

    private fun Page.returnToForeground() {
        c.onForeground()
        settle()
    }

    @Test
    fun d01_anAuthorizationFinishedInTheBackgroundDoesNotBuyForAnotherAccount() =
        runTest {
            for (next in listOf(MEMBER_B, null)) {
                val page = Page(this).apply { boundInBackground() }
                page.env.member = next
                page.returnToForeground()
                assertEquals("换了账号：回到前台不自动购买", 1, page.opens().size)
                assertNull("没有弹窗", page.dialog)
                assertNull("本次尝试登记的待办作废", page.pending.peek())
                page.c.onBackground()
                page.env.member = MEMBER_A
                page.returnToForeground()
                assertEquals("已作废，之后换回来也不补执行", 1, page.opens().size)
            }
        }

    @Test
    fun d02_theNewAccountsOwnPendingSurvivesTheOldAuthorizationsReturn() =
        runTest {
            val page = Page(this).apply { boundInBackground() }
            page.env.member = MEMBER_B
            page.pending.register(OTHER_PAGE_PENDING)
            page.returnToForeground()
            assertEquals("不自动购买", 1, page.opens().size)
            assertEquals("同一个 link、别人登记的待办不动", OTHER_PAGE_PENDING, page.pending.peek())
        }

    @Test
    fun d03_theSameAccountStillBuysOnceWhenItReturns() =
        runTest {
            val page = Page(this).apply { boundInBackground() }
            page.returnToForeground()
            assertEquals("回到前台自动执行一次", 2, page.opens().size)
            assertEquals(
                MEMBER_A,
                page
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
            assertNotEquals(
                "新的幂等键",
                page
                    .opens()
                    .first()
                    .call.idempotencyKey,
                page
                    .opens()
                    .last()
                    .call.idempotencyKey,
            )
            page.c.onBackground()
            page.returnToForeground()
            assertEquals("只执行一次", 2, page.opens().size)
        }

    @Test
    fun d04_returningFromTheAuthorizationPageAsAnotherAccountAsksNothing() =
        runTest {
            val page = Page(this).apply { pddAuthSheet() }
            page.authorize()
            assertEquals("前提：已拉起授权页", listOf("browser:https://auth.example.test/pdd"), page.ports.launched)
            page.c.onBackground()
            page.env.member = MEMBER_B
            page.returnToForeground()
            assertEquals("不查上一个人的授权状态", 0, page.queries().size)
            assertEquals("不发 open", 1, page.opens().size)
            assertNull("没有弹窗", page.dialog)
            assertNull("没有提示", page.toast)
            assertNull("本次尝试登记的待办作废", page.pending.peek())
        }

    /** 晚到的令牌接手后进后台，bindings 在后台返回 active。 */
    private fun Page.lateTokenBoundInBackground() {
        authSheet()
        baichuan.auth = BaichuanAuthResult.Cancelled
        authorize()
        assertTrue("前提：晚到的令牌接手", c.onLateSdkToken(BaichuanAuthResult.Token(TOKEN, TOKEN_TTL)))
        settle()
        c.onBackground()
        succeed(binds().single(), BOUND)
    }

    @Test
    fun d05_aLateBindingFinishedInTheBackgroundIsNotAnnouncedToAnotherAccount() =
        runTest {
            val page = Page(this).apply { lateTokenBoundInBackground() }
            page.env.member = MEMBER_B
            page.returnToForeground()
            assertNull("不对新账号说授权完成", page.toast)
            assertNull("没有弹窗", page.dialog)
            assertEquals("不发 open", 1, page.opens().size)
        }

    @Test
    fun d06_aLateBindingFinishedInTheBackgroundIsAnnouncedToTheSameAccount() =
        runTest {
            val page = Page(this).apply { lateTokenBoundInBackground() }
            page.returnToForeground()
            assertEquals("提示再点一次购买", WebCodeOrphanHandler.COMPLETED_TAP_AGAIN_KEY, page.toast)
            assertEquals("不自动发 open", 1, page.opens().size)
        }

    /** 会员 A 的 open 返回 10001：登记登录待办、进登录页（盖住本页）。 */
    private fun Page.sentToLogin() {
        buy()
        fail(opens().single(), 10001)
        assertEquals("前提：打开登录", listOf(OpenPurchaseController.LOGIN_ROUTE), env.opened.map { it.first })
        c.onBackground()
    }

    @Test
    fun d07_aPurchaseStartedByOneMemberIsNotReplayedAfterAnotherMemberSignsIn() =
        runTest {
            val page = Page(this).apply { sentToLogin() }
            page.env.member = MEMBER_B
            page.c.resumeAfterLogin()
            page.returnToForeground()
            assertEquals("A 的购买不替 B 重放", 1, page.opens().size)
            assertNull("没有弹窗", page.dialog)
        }

    @Test
    fun d08_aPurchaseIsReplayedOnceAfterTheSameMemberSignsInAgain() =
        runTest {
            val page = Page(this).apply { sentToLogin() }
            page.c.resumeAfterLogin()
            page.returnToForeground()
            assertEquals("同一个人登录回来：重放一次", 2, page.opens().size)
            assertEquals(
                "原键",
                page
                    .opens()
                    .first()
                    .call.idempotencyKey,
                page
                    .opens()
                    .last()
                    .call.idempotencyKey,
            )
            assertEquals(
                MEMBER_A,
                page
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
        }

    @Test
    fun d09_aCredentialThatArrivesAfterTheAccountChangedIsNotBound() =
        runTest {
            for (next in listOf(MEMBER_B, null)) {
                val page = Page(this).apply { authSheet() }
                val sdk = CompletableDeferred<BaichuanAuthResult>()
                page.sdkResult = sdk
                page.authorize()
                assertEquals("前提：SDK 授权在途", 1, page.baichuan.authorizations)
                page.env.member = next
                sdk.complete(BaichuanAuthResult.Token(TOKEN, TOKEN_TTL))
                page.settle()
                assertEquals("不提交 bindings", 0, page.binds().size)
                assertNull("弹窗收起", page.dialog)
                assertNull("没有提示", page.toast)
                assertEquals("不发 open", 1, page.opens().size)
            }
        }

    @Test
    fun d10_anExpiredCredentialIsNotRenewedAfterTheAccountChanged() =
        runTest {
            val page = Page(this).apply { binding() }
            page.env.member = MEMBER_B
            page.fail(page.binds().single(), 30104)
            assertEquals("不重新取授权地址", 0, page.calls(TradeOperations.GET_UNION_AUTH_URL).size)
            assertEquals("不再拉起授权", 1, page.baichuan.authorizations)
            assertNull("弹窗收起", page.dialog)
            assertNull("没有提示", page.toast)
        }

    @Test
    fun d11_anAuthorizationRequiredReplyForThePreviousAccountStartsNothing() =
        runTest {
            val page = Page(this)
            page.buy()
            page.env.member = MEMBER_B
            page.fail(page.opens().single(), 30101, AUTH_CONTEXT)
            page.authorize()
            assertEquals("不拉起授权", 0, page.baichuan.authorizations)
            assertEquals("没有别的请求", 1, page.api.calls.size)
            assertNull("没有弹窗", page.dialog)
        }

    @Test
    fun d12_aReplyForThePreviousMembersPurchaseNeitherJumpsNorTellsTheNextAccount() {
        val replies =
            listOf<Pair<String, Page.() -> Unit>>(
                "成功" to { succeed(opens().single(), TradeFixtures.openResult(newLink = "link-2")) },
                "失败" to { fail(opens().single(), 50001) },
            )
        for ((name, reply) in replies) {
            runTest {
                val page = Page(this)
                page.buy()
                page.env.member = MEMBER_B
                val card = page.env.card
                page.reply()
                assertTrue("$name：不外跳 ${page.ports.launched}", page.ports.launched.isEmpty())
                assertEquals("$name：卡片不动", card, page.env.card)
                assertEquals("$name：没有别的请求", 1, page.api.calls.size)
                assertNull("$name：没有弹窗", page.dialog)
                assertNull("$name：不提示", page.toast)
                assertEquals("$name：加载层收起", PurchasePhase.IDLE, page.c.state.value.phase)
            }
        }
    }

    @Test
    fun d13_aPurchaseThatSucceedsAfterSigningOutDoesNotGoOn() =
        runTest {
            val page = Page(this)
            page.buy()
            page.env.member = null
            val card = page.env.card
            page.succeed(page.opens().single(), TradeFixtures.openResult(newLink = "link-2"))
            assertTrue("不外跳 ${page.ports.launched}", page.ports.launched.isEmpty())
            assertEquals("卡片不动", card, page.env.card)
            assertEquals("没有别的请求", 1, page.api.calls.size)
            assertNull("没有弹窗", page.dialog)
        }

    @Test
    fun d14_anExpiredSessionStillGoesToLogin() =
        runTest {
            val page = Page(this)
            page.buy()
            page.env.member = null
            page.fail(page.opens().single(), 10001)
            assertEquals("登记了登录后继续的购买", "login", page.pending.peek()?.raw("kind"))
        }

    @Test
    fun d15_anyOtherFailureAfterSigningOutIsDropped() {
        for (code in listOf(30101, 30121, 30141, 30143, 30144, 30151, 42901, 50001, 50301, 50303)) {
            runTest {
                val page = Page(this)
                page.buy()
                page.env.member = null
                val card = page.env.card
                page.fail(page.opens().single(), code)
                assertEquals("$code：卡片不动", card, page.env.card)
                assertEquals("$code：没有别的请求", 1, page.api.calls.size)
                assertNull("$code：没有弹窗", page.dialog)
                assertNull("$code：不提示", page.toast)
                assertTrue("$code：不去登录、不打开别的页 ${page.env.opened}", page.env.opened.isEmpty())
                assertTrue("$code：不外跳 ${page.ports.launched}", page.ports.launched.isEmpty())
                assertEquals("$code：加载层收起", PurchasePhase.IDLE, page.c.state.value.phase)
            }
        }
    }

    // ---------------------------------------------------------------- u：身份暂时不知道

    @Test
    fun u01_buyingWhileTheIdentityIsUnknownWaitsAndThenWorksOnceItIsKnown() =
        runTest {
            val page = Page(this)
            page.env.identityKnown = false
            page.buy()
            assertEquals("不知道是谁：不发请求", 0, page.api.calls.size)
            assertTrue("给出可以再试的提示", page.retryOffered())
            assertNotEquals("不停在加载", PurchasePhase.LOADING, page.c.state.value.phase)
            assertTrue("不当成游客去登录", page.env.opened.isEmpty())
            page.env.identityKnown = true
            page.buyAgain()
            assertEquals(
                "读得到之后：以会员 A 发出",
                MEMBER_A,
                page
                    .opens()
                    .single()
                    .call.expectedAccount,
            )
            page.fail(page.opens().single(), 30101, AUTH_CONTEXT)
            page.authorize()
            assertEquals(
                "绑定固定账号 A",
                MEMBER_A,
                page
                    .binds()
                    .single()
                    .call.expectedAccount,
            )
            page.succeed(page.binds().single(), BOUND)
            assertEquals("授权完成自动执行一次", 2, page.opens().size)
            assertEquals(
                MEMBER_A,
                page
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
        }

    private class Choice(
        val name: String,
        val arrange: Page.() -> Unit,
        val act: (OpenPurchaseController) -> Unit,
        /** 再点之后请求体里的无返利原因；【重试】是普通购买，没有。 */
        val noRebate: Boolean = false,
        val reason: String? = null,
    )

    private val choices =
        listOf(
            Choice("取消授权【重试】", Page::declined, OpenPurchaseController::retryPurchase),
            Choice("取消授权【仍去购买】", Page::declined, OpenPurchaseController::buyWithoutRebate, noRebate = true, reason = "auth_declined"),
            Choice("授权失败【重试】", Page::authFailed, OpenPurchaseController::retryPurchase),
            Choice("授权失败【仍去购买】", Page::authFailed, OpenPurchaseController::buyWithoutRebate, noRebate = true, reason = "auth_failed"),
        )

    @Test
    fun u02_dialogActionsWhileTheIdentityIsUnknownKeepTheChoiceForTheNextTap() {
        for (choice in choices) {
            runTest {
                val page = Page(this).apply { choice.arrange(this) }
                val shown = page.dialog
                val sent = page.api.calls.size
                page.env.identityKnown = false
                choice.act(page.c)
                page.settle()
                assertEquals("${choice.name}：不发请求", sent, page.api.calls.size)
                assertNotNull("${choice.name}：给出轻提示", page.toast)
                assertEquals("${choice.name}：二选一还在", shown, page.dialog)
                page.env.identityKnown = true
                choice.act(page.c)
                page.settle()
                assertEquals("${choice.name}：读得到之后直接再点就发出", 2, page.opens().size)
                val (first, again) = page.opens().map { it.call }
                assertEquals(MEMBER_A, again.expectedAccount)
                assertNotEquals("${choice.name}：新的幂等键", first.idempotencyKey, again.idempotencyKey)
                assertEquals("${choice.name}：无返利", choice.noRebate, obj(again.body!!).raw("no_rebate") == "true")
                assertEquals("${choice.name}：无返利原因", choice.reason, obj(again.body!!).raw("no_rebate_reason"))
            }
        }
    }

    @Test
    fun u11_theKeptChoiceClosesOnceAnotherAccountIsConfirmed() {
        for (choice in choices) {
            for (next in listOf(MEMBER_B, null)) {
                runTest {
                    val label = "${choice.name}，换成${next ?: "游客"}"
                    val page = Page(this).apply { choice.arrange(this) }
                    val sent = page.api.calls.size
                    page.env.identityKnown = false
                    choice.act(page.c)
                    page.settle()
                    assertNotNull("$label：不知道是谁时二选一还在", page.dialog)
                    page.c.consumeToast()
                    page.env.member = next
                    page.env.identityKnown = true
                    choice.act(page.c)
                    page.settle()
                    assertNull("$label：弹窗收起", page.dialog)
                    assertNull("$label：不提示", page.toast)
                    assertEquals("$label：不发请求", sent, page.api.calls.size)
                }
            }
        }
    }

    @Test
    fun u03_authorizingWhileTheIdentityIsUnknownDoesNotStart() =
        runTest {
            val page = Page(this).apply { authSheet() }
            page.env.identityKnown = false
            page.authorize()
            assertEquals("不拉起授权", 0, page.baichuan.authorizations)
            assertEquals("不提交 bindings", 0, page.binds().size)
            assertTrue("给出可以再试的提示", page.retryOffered())
            page.env.identityKnown = true
            page.buyAgain()
            assertEquals("读得到之后同一个人可以继续", 2, page.opens().size)
            assertEquals(
                MEMBER_A,
                page
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
        }

    @Test
    fun u04_aCredentialThatArrivesWhileTheIdentityIsUnknownIsNotBound() =
        runTest {
            val page = Page(this).apply { authSheet() }
            val sdk = CompletableDeferred<BaichuanAuthResult>()
            page.sdkResult = sdk
            page.authorize()
            page.env.identityKnown = false
            sdk.complete(BaichuanAuthResult.Token(TOKEN, TOKEN_TTL))
            page.settle()
            assertEquals("不提交 bindings", 0, page.binds().size)
            assertTrue("给出可以再试的提示", page.retryOffered())
            page.env.identityKnown = true
            page.sdkResult = null
            page.buyAgain()
            assertEquals("读得到之后同一个人可以继续", 2, page.opens().size)
            page.fail(page.opens().last(), 30101, AUTH_CONTEXT)
            page.authorize()
            assertEquals(
                "重新授权后绑定固定账号 A",
                MEMBER_A,
                page
                    .binds()
                    .single()
                    .call.expectedAccount,
            )
        }

    @Test
    fun u05_aBindingResultThatArrivesWhileTheIdentityIsUnknownCanBeRetried() =
        runTest {
            val page = Page(this).apply { binding() }
            page.env.identityKnown = false
            page.succeed(page.binds().single(), BOUND)
            assertEquals("不知道是谁：不自动发 open", 1, page.opens().size)
            assertTrue("给出可以再试的提示", page.retryOffered())
            page.env.identityKnown = true
            page.buyAgain()
            assertEquals("读得到之后同一个人可以继续", 2, page.opens().size)
            assertEquals(
                MEMBER_A,
                page
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
        }

    @Test
    fun u06_aLateTokenWhileTheIdentityIsUnknownIsDroppedAndTheChoiceStays() =
        runTest {
            val page = Page(this).apply { authSheet() }
            page.baichuan.auth = BaichuanAuthResult.Cancelled
            page.authorize()
            page.env.identityKnown = false
            page.c.onLateSdkToken(BaichuanAuthResult.Token(TOKEN, TOKEN_TTL))
            page.settle()
            assertEquals("不提交 bindings", 0, page.binds().size)
            assertTrue("二选一还在：${page.dialog}", page.dialog is PurchaseDialog.AuthDeclined)
            page.env.identityKnown = true
            page.buyAgain()
            assertEquals("读得到之后同一个人可以继续", 2, page.opens().size)
        }

    @Test
    fun u07_returningWhileTheIdentityIsUnknownDoesNotBuyAndCanBeRetried() =
        runTest {
            val page = Page(this).apply { boundInBackground() }
            page.env.identityKnown = false
            page.returnToForeground()
            assertEquals("不知道是谁：不自动购买", 1, page.opens().size)
            assertTrue("给出可以再试的提示", page.retryOffered())
            page.env.identityKnown = true
            page.buyAgain()
            assertEquals("读得到之后同一个人可以继续", 2, page.opens().size)
            assertEquals(
                MEMBER_A,
                page
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
        }

    @Test
    fun u08_retryAfterATimeoutWhileTheIdentityIsUnknownSendsNothing() =
        runTest {
            val page = Page(this)
            page.buy()
            advanceTimeBy(OpenPurchaseController.TIMEOUT_MILLIS)
            page.settle()
            assertEquals("前提：超时条", PurchasePhase.TIMEOUT, page.c.state.value.phase)
            page.env.identityKnown = false
            page.c.retryAfterTimeout()
            page.settle()
            assertEquals("不知道是谁：不重发", 1, page.opens().size)
            assertTrue("给出可以再试的提示", page.retryOffered())
            page.env.identityKnown = true
            if (page.c.state.value.phase == PurchasePhase.TIMEOUT) page.c.retryAfterTimeout() else page.buyAgain()
            page.settle()
            assertEquals("读得到之后同一个人可以继续", 2, page.opens().size)
            assertEquals(
                MEMBER_A,
                page
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
        }

    @Test
    fun u09_aConfirmedGuestStillGoesToLoginAndResumesOnce() =
        runTest {
            val page = Page(this)
            page.env.member = null
            page.env.loggedIn = false
            page.buy()
            assertNull(
                "游客照常发出，不固定账号",
                page
                    .opens()
                    .single()
                    .call.expectedAccount,
            )
            page.fail(page.opens().single(), 10001)
            assertEquals("去登录", listOf(OpenPurchaseController.LOGIN_ROUTE), page.env.opened.map { it.first })
            assertNull("没有别的提示", page.toast)
            page.c.onBackground()
            page.env.member = MEMBER_A
            page.env.loggedIn = true
            page.c.resumeAfterLogin()
            page.returnToForeground()
            assertEquals("登录回来重放一次", 2, page.opens().size)
            assertEquals(
                "原键",
                page
                    .opens()
                    .first()
                    .call.idempotencyKey,
                page
                    .opens()
                    .last()
                    .call.idempotencyKey,
            )
            assertEquals(
                "以登录的会员发出",
                MEMBER_A,
                page
                    .opens()
                    .last()
                    .call.expectedAccount,
            )
        }

    @Test
    fun u10_basicModeStillAsksForConsentWhenTheIdentityCannotBeRead() =
        runTest {
            val page = Page(this)
            page.env.basic = true
            page.env.identityKnown = false
            page.buy()
            assertEquals("先补同意", 1, page.env.consentRequests)
            assertNotNull("登记待办", page.pending.peek())
            assertEquals("不发请求", 0, page.api.calls.size)
            page.env.basic = false
            page.env.identityKnown = true
            page.c.resumeAfterConsent()
            page.settle()
            assertEquals(
                "同意后执行一次",
                MEMBER_A,
                page
                    .opens()
                    .single()
                    .call.expectedAccount,
            )
        }

    private companion object {
        const val MEMBER_A = "fixture-member-a"
        const val MEMBER_B = "fixture-member-b"
        const val TOKEN = "fixture-sdk-token"
        const val TOKEN_TTL = 7200L
        const val BOUND = """{"platform":"taobao","status":"active"}"""
        const val AUTH_CONTEXT =
            """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["sdk_token","web_code"],""" +
                """"sdk_app_key":"fixture-sdk-app-key"}"""

        /** 另一个页面登记的授权待办（同一个 link）。 */
        val OTHER_PAGE_PENDING: JsonObject =
            obj("""{"kind":"auth","link_id":"link-1","platform":"taobao","client_owner":"page-other#1"}""")

        fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

        fun JsonObject.raw(key: String): String? = (get(key) as? JsonPrimitive)?.content
    }
}
