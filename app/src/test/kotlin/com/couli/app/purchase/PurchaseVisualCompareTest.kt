package com.couli.app.purchase

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 响应里的比价原因不读（BR-PRICE-07）：按普通的返利为 0 处理，直接外跳。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], shadows = [PurchaseVisualCallbacks::class], qualifiers = "w390dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PurchaseVisualCompareTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PurchaseVisualTestHost(rule) }

    @After fun close() = host.close()

    private val compare = PurchaseVisualFixtures.response("compare")

    private fun open(response: JsonObject = compare) {
        host.launch("pdd_coupon")
        host.buy()
        host.answer(response)
    }

    private fun assertNothingAboutComparing() {
        for (text in listOf("比价", "看看相似商品", "仍去购买", "查看说明")) {
            assertTrue(text, rule.pageTexts().none { text in it })
        }
    }

    @Test fun jumpsOnceWithoutADialogOrAnotherOpen() {
        open()
        host.counts(open = 1, jumps = 1)
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        PurchaseVisualCallbacks.assertCalls(host.controller)
        assertEquals(1, host.reports.size)
        assertNull(host.controller.state.value.dialog)
    }

    @Test fun saysNothingAboutComparing() {
        open()
        assertNothingAboutComparing()
        assertNull(host.controller.state.value.toast)
        assertEquals("不打开别的页", 0, host.routes.size)
    }

    @Test fun keepsTheRebateOnThePage() {
        host.launch("pdd_coupon")
        val before = rule.pageTexts()
        host.buy()
        host.answer(compare)
        assertEquals(before, rule.pageTexts())
        host.counts(open = 1, jumps = 1)
    }

    @Test fun withAPriceChangeAsksOnlyAboutThePrice() {
        val changed =
            mapOf(
                "price_changed" to JsonPrimitive(true),
                "new_final_price_fen" to JsonPrimitive(1299),
                "new_link_id" to JsonPrimitive("compare-link-new"),
            )
        open(JsonObject(compare + changed))
        host.counts(open = 1)
        rule.onNodeWithText("价格已变动：¥12.34 → ¥12.99，继续购买？").assertIsDisplayed()
        assertNothingAboutComparing()
        rule.button("继续购买").performClick()
        rule.waitForIdle()
        host.counts(open = 1, jumps = 1)
    }

    @Test fun anUnknownCauseJumpsToo() {
        open(JsonObject(compare + ("no_rebate_cause" to JsonPrimitive("later_added"))))
        host.counts(open = 1, jumps = 1)
        assertNothingAboutComparing()
        assertNull(host.controller.state.value.dialog)
    }
}
