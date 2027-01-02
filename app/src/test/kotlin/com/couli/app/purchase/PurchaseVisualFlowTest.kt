package com.couli.app.purchase

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.ProductVisualFixtures
import com.couli.feature.product.ProductTags
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.TradeTags
import java.time.Duration
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** B1/B3/B5/G-D07；所有入口从真实购买按钮驱动，取消后的迟到响应也不得外跳。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], shadows = [PurchaseVisualCallbacks::class], qualifiers = "w390dp-h956dp-xhdpi")
class PurchaseVisualFlowTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PurchaseVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun priceContinue() = confirmation("price", true)

    @Test fun priceCancel() = confirmation("price", false)

    @Test fun couponContinue() = confirmation("coupon", true)

    @Test fun couponCancel() = confirmation("coupon", false)

    @Test fun rebateGoneJumpsAtOnce() = straightOut("tb_coupon_range", "rebate")

    @Test fun aCompareCauseJumpsAtOnce() = straightOut("pdd_coupon", "compare")

    @Test fun priceRebateContinue() = confirmation("price_rebate", true)

    @Test fun priceRebateCancel() = confirmation("price_rebate", false)

    /** 返利变为 0、价格没变（BR-PRICE-13）：不弹框、不出提示，页面上的字一个不改。 */
    private fun straightOut(
        card: String,
        response: String,
    ) {
        host.launch(card)
        val before = rule.pageTexts()
        host.buy()
        host.answer(response)
        host.counts(open = 1, jumps = 1)
        assertEquals(1, host.reports.size)
        assertNull(host.controller.state.value.dialog)
        assertNull(host.controller.state.value.toast)
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        PurchaseVisualCallbacks.assertCalls(host.controller)
        assertEquals("页面不变", before, rule.pageTexts())
    }

    @Test fun priceQuestionNamesBothPrices() = question("price", "价格已变动：¥46.78 → ¥49.9，继续购买？")

    @Test fun priceQuestionWithZeroRebateNamesBothPrices() = question("price_rebate", "价格已变动：¥46.78 → ¥49.9，继续购买？")

    @Test fun couponQuestionNamesBothPrices() = question("coupon", "券已失效：¥46.78 → ¥56.78，继续购买？")

    /** 标题一句话说清两个价格（BR-PRICE-13）；取消后只说价格已更新。 */
    private fun question(
        response: String,
        title: String,
    ) {
        host.launch()
        host.buy()
        host.answer(response)
        rule.onNode(hasText(title) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        rule.button("取消").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("已取消购买，价格已更新为最新").assertIsDisplayed()
        host.counts(open = 1)
    }

    private fun confirmation(
        response: String,
        confirm: Boolean,
    ) {
        host.launch()
        host.buy()
        host.answer(response)
        host.counts(open = 1)
        rule.onAllNodes(hasText("返利", substring = true) and hasAnyAncestor(isDialog()), true).assertCountEquals(0)
        val updated = host.card
        rule.button(if (confirm) "继续购买" else "取消").performClick()
        rule.waitForIdle()
        host.counts(open = 1, jumps = if (confirm) 1 else 0)
        PurchaseVisualCallbacks.assertCalls(host.controller, if (confirm) "confirm" else "dismissDialog")
        assertEquals(if (confirm) 1 else 0, host.reports.size)
        assertEquals("取消/继续都保留已复核卡", updated, host.card)
        assertNull(host.controller.state.value.dialog)
        if (!confirm) {
            assertEquals(
                "buy.cancelled.price_updated",
                host.controller.state.value.toast
                    ?.key,
            )
        }
    }

    @Test fun loadingCancelRevokesLateJumpAndDoesNotAddDataToModal() {
        host.launch()
        host.buy()
        val loading = rule.onNodeWithTag(TradeTags.LOADING).fetchSemanticsNode()
        val texts =
            generateSequence(listOf(loading)) { nodes -> nodes.flatMap { it.children }.takeIf { it.isNotEmpty() } }
                .flatten()
                .flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }
                .joinToString { it.text }
        assertTrue(texts.contains("正在打开淘宝"))
        assertTrue("加载层不泄露商品/金额", !texts.contains("¥") && !texts.contains("纯牛奶"))
        rule.onNodeWithTag(TradeTags.LOADING_CANCEL).performClick()
        rule.waitForIdle()
        host.counts(open = 1)
        host.answer("unchanged")
        host.counts(open = 1)
        assertEquals(0, host.reports.size)
        rule.onNodeWithTag(TradeTags.LOADING).assertDoesNotExist()
    }

    @Test fun timeoutRetryPreservesExactRequestAndOnlySendsOnce() {
        host.launch()
        host.buy()
        val before = host.api.last().call
        rule.runOnIdle { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9)) }
        rule.waitForIdle()
        host.counts(open = 1)
        rule.onNodeWithTag(TradeTags.TIMEOUT_RETRY).performClick()
        rule.waitForIdle()
        host.counts(open = 2)
        val after = host.api.last().call
        assertEquals(before.idempotencyKey, after.idempotencyKey)
        assertEquals(before.pathParams, after.pathParams)
        assertEquals(before.body, after.body)
        host.answer("unchanged")
        host.counts(open = 2, jumps = 1)
    }

    @Test fun offShelfErrorDoesNotJumpAndReplacesBuyWithSimilar() = offShelf(false, false)

    @Test fun offShelfSuccessDoesNotJumpAndReplacesBuyWithSimilar() = offShelf(true, false)

    @Test fun offShelfErrorUsesPoliteStateAnnouncementInsteadOfToast() = offShelf(false, true)

    @Test fun offShelfSuccessUsesPoliteStateAnnouncementInsteadOfToast() = offShelf(true, true)

    /** BR-PRICE-14、BR-PRICE-08 细则「搜相似商品」第 3 种：不外跳；购买按钮换成【搜相似商品】，点了只开同平台同标题的搜索，不再 open。 */
    private fun offShelf(
        success: Boolean,
        announcement: Boolean,
    ) {
        host.launch()
        host.buy()
        if (success) host.answer("off_shelf") else host.fail(30141)
        host.counts(open = 1)
        assertEquals(0, host.reports.size)
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).assertIsEnabled().performClick()
        rule.waitForIdle()
        host.counts(open = 1, callbacks = 0 to 1)
        PurchaseVisualCallbacks.assertCalls(host.controller, "similar")
        val query = JsonObject(mapOf("q" to ProductVisualFixtures.card().getValue("title"), "platform" to JsonPrimitive("taobao")))
        assertEquals("Search" to query, host.routes.single())
        assertEquals(1, host.buyClicks)
        assertNull(host.controller.state.value.dialog)
        if (announcement) {
            assertNull("去掉30141轻提示", host.controller.state.value.toast)
            rule.onNodeWithTag(TradeTags.TOAST).assertDoesNotExist()
            val polite =
                rule
                    .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite), true)
                    .fetchSemanticsNodes()
            assertTrue("状态变化须保留 polite 播报", polite.any { it.config.toString().contains("商品已下架") })
        }
        assertEquals(0, host.count(TradeOperations.GET_UNION_AUTH_URL))
    }

    @Test fun browserCancelKeepsCountsAndDoesNotExecuteFallback() {
        host.launch("jd_no_coupon_single")
        host.buy()
        // 能取消的只有「正在打开」这一层；取消之后才到的方案不交给浏览器
        rule.onNodeWithTag(TradeTags.LOADING_CANCEL).performClick()
        rule.waitForIdle()
        host.answer(PurchaseVisualFixtures.jump("h5", "https://shop.example.test/item"))
        host.counts(open = 1)
        assertEquals(0, host.reports.size)
        // 没取消：点一次就走，没有自动继续的等待层
        host.buy()
        host.answer(PurchaseVisualFixtures.jump("h5", "https://shop.example.test/item"))
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        host.counts(open = 2, jumps = 1)
        assertEquals(1, host.reports.size)
    }

    @Test fun cachedRequoteStillJumpsExactlyOnce() {
        host.launch()
        host.buy()
        host.answer("cached")
        host.counts(open = 1, jumps = 1)
        assertEquals(1, host.reports.size)
        assertEquals(
            "trade.requote_notice",
            host.controller.state.value.toast
                ?.key,
        )
    }
}
