package com.couli.feature.trade

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 详情替列表说明购买停在哪里（[OpenPurchaseController.explain]）与改价弹窗的标题。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PurchaseExplainTest {
    private val api = FakeTradeApi()
    private val card = TradeFixtures.card()

    private fun TestScope.controller(): OpenPurchaseController {
        val ports = FakePorts(installed = "true", appLaunches = true)
        val baichuan = FakeBaichuan()
        return OpenPurchaseController(
            api = api,
            executor = TradeJumpExecutor(ports, baichuan, {}, { testScheduler.currentTime }, { TradeFixtures.NOW }),
            ports = ports,
            env = FakeEnv().also { it.card = card },
            pending = MemoryPurchasePending(),
            counter = AuthSheetCounter(),
            tips = JumpTipService(api) { "session" },
            webCode = FakeWebCode(),
            baichuan = baichuan,
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
        )
    }

    @Test fun explainingSendsNothing() =
        runTest {
            val controller = controller()
            controller.explain(card, PurchaseStop(PurchaseStop.NOT_INSTALLED))
            runCurrent()
            assertTrue(controller.state.value.notInstalled)
            assertEquals(0, api.calls.size)
        }

    @Test fun aPurchaseInProgressIsNotInterrupted() =
        runTest {
            val controller = controller()
            controller.buy(card, null)
            runCurrent()
            assertEquals("前提：open 在途", PurchasePhase.LOADING, controller.state.value.phase)
            controller.explain(card, PurchaseStop(PurchaseStop.NOT_INSTALLED))
            controller.explain(card, PurchaseStop(PurchaseStop.MAINTENANCE))
            assertEquals(PurchasePhase.LOADING, controller.state.value.phase)
            assertFalse(controller.state.value.notInstalled)
            assertNull(controller.state.value.toast)
        }

    private val texts =
        object : TradeTexts {
            override fun text(key: String): String = key

            override fun format(
                key: String,
                vars: Map<String, String>,
            ): String = "$key $vars"
        }

    /** 价格变了、两个都知道才写进标题；少一个或者没变就用不带价格的标题。 */
    @Test fun theTitleShowsPricesOnlyWhenBothAreKnown() {
        fun title(
            old: Long?,
            new: Long?,
            coupon: Boolean,
        ) = priceTitle(PurchaseDialog.ConfirmPrice(old, new, coupon), texts)
        assertEquals("trade.price_changed.title {old_price=¥46.78, new_price=¥49}", title(4678, 4900, false))
        assertEquals("trade.coupon_gone.title {old_price=¥46.78, new_price=¥56.78}", title(4678, 5678, true))
        assertEquals("trade.price_changed.title_plain", title(null, 4900, false))
        assertEquals("trade.coupon_gone.title_plain", title(4678, null, true))
        assertEquals("券没了、价格没变", "trade.coupon_gone.title_plain", title(4678, 4678, true))
    }
}
