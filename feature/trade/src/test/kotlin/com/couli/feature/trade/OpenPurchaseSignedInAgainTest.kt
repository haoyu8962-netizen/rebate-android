package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanAuthResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 同一个人退出又登录（BR-ID-10「切换账号时清除」、03 §4.5）：上一次登录留下的超时条、弹窗、授权与外跳都不替这次登录接着走，也不提示；用户自己再点一次
 * 照常购买。登录失效后去登录再回来的恢复不在此列，仍以原键重放一次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseSignedInAgainTest {
    private class Page(
        private val test: TestScope,
    ) {
        val api = FakeTradeApi()
        val ports = FakePorts(appLaunches = true)
        val env =
            FakeEnv().apply {
                member = MEMBER
                card = TradeFixtures.card()
            }
        private val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.Token("fixture-token", 7200L))
        private var keys = 0
        val c =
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
                keyGenerator = { "key-${++keys}" },
            )
        val opens get() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }

        fun settle() = test.runCurrent()

        fun buy() {
            c.buy(env.card!!, null)
            settle()
        }

        fun succeed(
            operation: String,
            data: String,
        ) {
            api.succeed(api.last(operation), data)
            settle()
        }

        fun fail(
            code: Int,
            data: String = "{}",
        ) {
            api.fail(opens.last(), code, data)
            settle()
        }

        fun elapse(millis: Long) {
            test.advanceTimeBy(millis)
            settle()
        }

        fun authSheet() {
            buy()
            fail(30101, AUTH_CONTEXT)
            assertEquals("前提：授权说明", true, c.state.value.dialog is PurchaseDialog.AuthSheet)
        }

        fun declined() {
            authSheet()
            c.dismissDialog()
            settle()
            assertEquals("前提：二选一", true, c.state.value.dialog is PurchaseDialog.AuthDeclined)
        }

        fun waitingForTips(plan: String = APP_PLAN) {
            buy()
            succeed(TradeOperations.OPEN_LINK, TradeFixtures.openResult(plan = plan))
        }

        /** 这一步有没有往下走：发了请求或外跳。 */
        fun progress(): Pair<Int, Int> = api.calls.size to ports.launched.size
    }

    private class Step(
        val name: String,
        val arrange: Page.() -> Unit,
        val act: Page.() -> Unit,
    )

    private val steps =
        listOf(
            Step("超时【重试】", {
                buy()
                elapse(OpenPurchaseController.TIMEOUT_MILLIS)
                assertEquals("前提：超时条", PurchasePhase.TIMEOUT, c.state.value.phase)
            }, { c.retryAfterTimeout() }),
            Step("改价【继续购买】", {
                buy()
                succeed(TradeOperations.OPEN_LINK, TradeFixtures.openResult(priceChanged = true, newFinal = 4990, newLink = "link-2"))
                assertEquals("前提：改价弹窗", true, c.state.value.dialog is PurchaseDialog.ConfirmPrice)
            }, { c.confirm() }),
            Step("下单须知【知道了】", {
                waitingForTips()
                succeed(TradeOperations.GET_TIPS, TIPS_UNREAD)
                assertEquals("前提：下单须知", true, c.state.value.dialog is PurchaseDialog.JumpTip)
            }, { c.confirm() }),
            Step("等下单须知的外跳", { waitingForTips() }, { succeed(TradeOperations.GET_TIPS, TIPS_READ) }),
            Step("浏览器提示之后的外跳", {
                waitingForTips(BROWSER_PLAN)
                succeed(TradeOperations.GET_TIPS, TIPS_READ)
                assertEquals("前提：浏览器提示", true, c.state.value.browserNotice)
            }, { elapse(OpenPurchaseController.BROWSER_NOTICE_MILLIS) }),
            Step("【去授权】", { authSheet() }, { c.authorize() }),
            Step("二选一【重试】", { declined() }, { c.retryPurchase() }),
            Step("二选一【仍去购买（无返利）】", { declined() }, { c.buyWithoutRebate() }),
            Step("授权完成后的自动购买", {
                authSheet()
                c.authorize()
                settle()
                c.onBackground()
                succeed(TradeOperations.BIND_UNION, """{"platform":"taobao","status":"active"}""")
            }, { c.onForeground() }),
        )

    @Test
    fun nothingLeftFromTheFormerLoginGoesOn() {
        for (step in steps) {
            runTest {
                val page = Page(this).apply(step.arrange)
                val before = page.progress()
                page.env.loginEpoch += 1
                step.act(page)
                page.settle()
                val state = page.c.state.value
                assertEquals("${step.name}：不发请求、不外跳", before, page.progress())
                assertNull("${step.name}：弹窗收起", state.dialog)
                assertNull("${step.name}：不提示", state.toast)
                assertEquals("${step.name}：不停在半路", PurchasePhase.IDLE, state.phase)

                val sent = page.opens.size
                page.buy()
                assertEquals("${step.name}：再点一次照常购买", sent + 1, page.opens.size)
                assertNotEquals(
                    "${step.name}：新的键",
                    page.opens
                        .first()
                        .call.idempotencyKey,
                    page.opens
                        .last()
                        .call.idempotencyKey,
                )
            }
        }
    }

    /** 对照：没有重新登录时，同样的每一步都会往下走。 */
    @Test
    fun theSameLoginGoesOn() {
        for (step in steps) {
            runTest {
                val page = Page(this).apply(step.arrange)
                val before = page.progress()
                step.act(page)
                page.settle()
                assertNotEquals("${step.name}：往下走", before, page.progress())
            }
        }
    }

    /** 登录失效（10001）去登录，回来的是同一个人、新的一次登录：以原键重放一次。 */
    @Test
    fun signingInAgainBecauseTheLoginExpiredResumesThePurchase() =
        runTest {
            val page = Page(this)
            page.buy()
            page.fail(10001)
            page.env.loginEpoch += 1
            page.c.resumeAfterLogin()
            page.settle()
            assertEquals("重放一次", 2, page.opens.size)
            val (first, again) = page.opens.map { it.call }
            assertEquals("原键", first.idempotencyKey, again.idempotencyKey)
            assertEquals(MEMBER, again.expectedAccount)
        }

    private companion object {
        const val MEMBER = "fixture-member-a"
        const val AUTH_CONTEXT =
            """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["sdk_token","web_code"],""" +
                """"sdk_app_key":"fixture-sdk-app-key"}"""
        const val TIPS_READ = """{"jump_tip":{"taobao":"2026-10-01T00:00:00+08:00"},"inviter_before_buy":null}"""
        const val TIPS_UNREAD = """{"jump_tip":{},"inviter_before_buy":null}"""
        val APP_PLAN = TradeFixtures.plan("scheme" to "demo-app://item")
        val BROWSER_PLAN = TradeFixtures.plan("h5" to "https://item.example.test/1")
    }
}
