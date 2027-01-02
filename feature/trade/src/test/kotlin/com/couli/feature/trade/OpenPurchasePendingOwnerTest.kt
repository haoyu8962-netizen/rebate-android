package com.couli.feature.trade

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 等着补同意、等着登录的购买归登记它的那一次登录（BR-ID-10「退出登录、切换账号时清除」）：换了人或重新登录就丢弃；暂时读不出是谁时不执行也不丢，
 * 读得出、还是那次登录才接着买一次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchasePendingOwnerTest {
    private inner class Page(
        private val test: TestScope,
    ) {
        val api = FakeTradeApi()
        private val ports = FakePorts()
        private val baichuan = FakeBaichuan()
        val env =
            FakeEnv().also {
                it.card = TradeFixtures.card()
                it.member = MEMBER_A
                it.loginEpoch = LOGIN
            }
        val pending = MemoryPurchasePending { test.testScheduler.currentTime }
        private var keys = 0
        val c =
            OpenPurchaseController(
                api = api,
                executor = TradeJumpExecutor(ports, baichuan, {}, { test.testScheduler.currentTime }, { TradeFixtures.NOW }),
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
        val opens get() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }

        /** 基本模式下点购买：登记待办、去补同意。 */
        fun askForConsent() {
            env.basic = true
            c.buy(checkNotNull(env.card), null)
            test.runCurrent()
            assertEquals("前提：去补同意", 1, env.consentRequests)
            assertNotNull("前提：登记了待办", pending.peek())
        }

        fun consented() {
            env.basic = false
            c.resumeAfterConsent()
            test.runCurrent()
        }

        /** 会员的购买得到 10001：登记待办、去登录。 */
        fun sentToLogin() {
            c.buy(checkNotNull(env.card), null)
            test.runCurrent()
            api.fail(opens.single(), 10001)
            test.runCurrent()
            assertEquals("前提：去登录", listOf(OpenPurchaseController.LOGIN_ROUTE), env.opened.map { it.first })
            assertNotNull("前提：登记了待办", pending.peek())
        }

        fun signedIn() {
            c.resumeAfterLogin()
            test.runCurrent()
        }

        val toast get() =
            c.state.value.toast
                ?.key

        fun buy() {
            c.buy(checkNotNull(env.card), null)
            test.runCurrent()
        }

        fun leaveAndReturn() {
            c.onBackground()
            c.onForeground()
            test.runCurrent()
        }
    }

    /** 补同意之前换成别的登录。 */
    private val otherLogins =
        listOf<Pair<String, FakeEnv.() -> Unit>>(
            "换成另一个会员" to {
                member = MEMBER_B
                loginEpoch += 1
            },
            "同一个会员重新登录" to { loginEpoch += 1 },
            "退出登录" to {
                member = null
                loginEpoch += 1
            },
        )

    @Test
    fun aPurchaseWaitingForConsentIsDroppedForAnotherLogin() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this)
                page.askForConsent()
                page.env.change()
                page.consented()
                assertEquals("$name：不替现在的人买", 0, page.opens.size)
                assertNull("$name：待办丢弃", page.pending.peek())
                page.consented()
                assertEquals("$name：之后也不买", 0, page.opens.size)
            }
        }

    /** 点购买那一刻读不出是谁，补同意时读得出了、登录却已经换过：不替现在的人买；他自己再点照常买。 */
    @Test
    fun aPurchaseRegisteredWithoutAnIdentityIsDroppedForAnotherLogin() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this)
                page.env.identityKnown = false
                page.askForConsent()
                page.env.identityKnown = true
                page.env.change()
                page.consented()
                page.leaveAndReturn()
                assertEquals("$name：不替现在的人买", 0, page.opens.size)
                assertNull("$name：待办丢弃", page.pending.peek())
                page.buy()
                assertEquals("$name：自己点了才买", listOf(page.env.member), page.opens.map { it.call.expectedAccount })
            }
        }

    /** 点购买那一刻读不出是谁，补同意时还是那一次登录：接着买一次。 */
    @Test
    fun aPurchaseRegisteredWithoutAnIdentityResumesOnceForTheSameLogin() =
        runTest {
            val page = Page(this)
            page.env.identityKnown = false
            page.askForConsent()
            val waiting = page.pending.peek()
            page.consented()
            assertEquals("还是读不出：不买", 0, page.opens.size)
            assertEquals("待办不丢", waiting, page.pending.peek())
            page.env.identityKnown = true
            page.leaveAndReturn()
            page.leaveAndReturn()
            assertEquals("买一次", listOf(MEMBER_A), page.opens.map { it.call.expectedAccount })
            assertNull("待办用掉", page.pending.peek())
        }

    /** 一直读不出，之后读到的是别的登录：丢弃。 */
    @Test
    fun aPurchaseNeverTiedToAnIdentityIsDroppedOnceSomeoneElseIsConfirmed() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this)
                page.env.identityKnown = false
                page.askForConsent()
                page.consented()
                page.env.identityKnown = true
                page.env.change()
                page.leaveAndReturn()
                assertEquals("$name：不买", 0, page.opens.size)
                assertNull("$name：待办丢弃", page.pending.peek())
            }
        }

    /** 确认是游客点的：补同意之前登录了，由登录的人接着买一次（BR-ID-10）。 */
    @Test
    fun aGuestsPurchaseIsContinuedByWhoeverSignsIn() =
        runTest {
            val page = Page(this)
            page.env.member = null
            page.askForConsent()
            page.env.member = MEMBER_B
            page.env.loginEpoch += 1
            page.consented()
            page.consented()
            assertEquals("买一次", listOf(MEMBER_B), page.opens.map { it.call.expectedAccount })
            assertNull("待办用掉", page.pending.peek())
        }

    @Test
    fun aPurchaseWaitingForConsentResumesOnceForTheSameLogin() =
        runTest {
            val page = Page(this)
            page.askForConsent()
            page.consented()
            page.consented()
            assertEquals("以登记时的会员买一次", listOf(MEMBER_A), page.opens.map { it.call.expectedAccount })
            assertNull("待办用掉", page.pending.peek())
        }

    @Test
    fun aPurchaseWaitingForConsentWaitsWhileTheIdentityIsUnknown() =
        runTest {
            val page = Page(this)
            page.askForConsent()
            val waiting = page.pending.peek()
            page.env.identityKnown = false
            page.consented()
            assertEquals("读不出是谁：不买", 0, page.opens.size)
            assertEquals("待办不丢", waiting, page.pending.peek())
            page.env.identityKnown = true
            page.consented()
            page.consented()
            assertEquals("还是那次登录：买一次", listOf(MEMBER_A), page.opens.map { it.call.expectedAccount })
            assertNull("待办用掉", page.pending.peek())
        }

    /** 读不出之后再读到的是别人：丢弃。 */
    @Test
    fun anUnknownIdentityThatTurnsOutToBeSomeoneElseDropsThePurchase() =
        runTest {
            for ((name, change) in otherLogins) {
                val page = Page(this)
                page.askForConsent()
                page.env.identityKnown = false
                page.consented()
                page.env.identityKnown = true
                page.env.change()
                page.consented()
                assertEquals("$name：不买", 0, page.opens.size)
                assertNull("$name：待办丢弃", page.pending.peek())
            }
        }

    /** 登录回来时读不出是谁：不重放也不丢；读得出是同一个会员才用原键重放一次。 */
    @Test
    fun aPurchaseWaitingForLoginWaitsWhileTheIdentityIsUnknown() =
        runTest {
            val page = Page(this)
            page.sentToLogin()
            val waiting = page.pending.peek()
            page.env.loginEpoch += 1
            page.env.identityKnown = false
            page.signedIn()
            assertEquals("读不出是谁：不重放", 1, page.opens.size)
            assertEquals("待办不丢", waiting, page.pending.peek())
            page.env.identityKnown = true
            page.signedIn()
            page.signedIn()
            assertEquals("重放一次", 2, page.opens.size)
            val (first, again) = page.opens.map { it.call }
            assertEquals("原键", first.idempotencyKey, again.idempotencyKey)
            assertEquals("以同一个会员发", MEMBER_A, again.expectedAccount)
            assertNull("待办用掉", page.pending.peek())
        }

    /** 读不出是谁时留下的待办，下次回到前台再核对：还是那次登录就买一次，不用谁再通知。 */
    @Test
    fun theKeptPurchaseIsCheckedAgainOnTheNextReturnToTheForeground() =
        runTest {
            val page = Page(this)
            page.askForConsent()
            page.env.identityKnown = false
            page.consented()
            assertEquals("提示稍后再试", OpenPurchaseController.GENERIC_KEY, page.toast)
            page.leaveAndReturn()
            assertEquals("还是读不出：不买", 0, page.opens.size)
            assertNotNull("待办不丢", page.pending.peek())
            page.env.identityKnown = true
            page.leaveAndReturn()
            page.leaveAndReturn()
            assertEquals("读得出：买一次", listOf(MEMBER_A), page.opens.map { it.call.expectedAccount })
            assertNull("待办用掉", page.pending.peek())
        }

    /** 待办还留着时用户自己又点了购买：由这次点击接手，回到前台不再买第二次。 */
    @Test
    fun aNewClickTakesOverTheKeptPurchase() =
        runTest {
            val consent = Page(this)
            consent.askForConsent()
            consent.env.identityKnown = false
            consent.consented()
            consent.takenOverByANewClick(opens = 1)

            val login = Page(this)
            login.sentToLogin()
            login.env.loginEpoch += 1
            login.env.identityKnown = false
            login.signedIn()
            login.takenOverByANewClick(opens = 2)
        }

    private fun Page.takenOverByANewClick(opens: Int) {
        env.identityKnown = true
        buy()
        api.succeed(this.opens.last(), TradeFixtures.openResult())
        leaveAndReturn()
        assertEquals("只有用户这一次点击", opens, this.opens.size)
        assertNull("之前的待办删掉", pending.peek())
    }

    /** 读不出是谁时离开页面：本页登记的待办照样删掉，以后不会自动购买。 */
    @Test
    fun leavingThePageWhileTheIdentityIsUnknownStillDropsItsPurchase() =
        runTest {
            val page = Page(this)
            page.askForConsent()
            page.env.identityKnown = false
            page.c.leave()
            assertNull(page.pending.peek())
        }

    private companion object {
        const val MEMBER_A = "fixture-member-a"
        const val MEMBER_B = "fixture-member-b"
        const val LOGIN = 3L
    }
}
