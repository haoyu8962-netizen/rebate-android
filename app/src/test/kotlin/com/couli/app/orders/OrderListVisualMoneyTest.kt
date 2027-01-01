package com.couli.app.orders

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.readableText
import com.couli.feature.orders.OrderTags
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** O12/G-O02：样例行不带实返/扣回（列表可缺）与区间字段；非零 est 是反推算哨兵，null 不是0。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderListVisualMoneyTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { OrderListVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun rebateLeadsAt22SemiboldAndPaidIsSecondary() {
        host.launch(OrderListVisualFixtures.one())
        val paid = rule.orderAmount("¥45.6")
        val rebate = rule.orderAmount("¥1.23")
        assertTrue("返利在前", rebate.bounds.right <= paid.bounds.left)
        assertEquals(22f, rebate.amountStyle().fontSize.value, .01f)
        assertEquals(600, rebate.amountStyle().fontWeight?.weight)
        assertEquals(12f, paid.amountStyle().fontSize.value, .01f)
        assertEquals("预估类用返利色", host.rebate, rebate.result.layoutInput.style.color)
        assertEquals("实付用次要色", host.secondary, paid.result.layoutInput.style.color)
        assertFalse(cardReading("A").contains("–"))
        rule.onNodeWithText("预计 10 月结算", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun maskingHidesRebateVisuallyAndInBothSemanticTreesButKeepsPayment() {
        host.launch(OrderListVisualFixtures.one())
        rule.orderAmount("¥1.23")
        assertTrue(cardReading("A").contains("1.23") || cardReading("A").contains("1元2角3分"))
        rule.onNodeWithTag(OrderTags.MASK).performClick()
        rule.orderAmount("****")
        rule.orderAmount("¥45.6")
        val drawn = rule.orderDrawnTexts("A").map { it.result.layoutInput.text.text }
        assertTrue("显示遮罩后不能仍在清语义节点画原金额", drawn.none { it.contains("1.23") || it.contains("¥****") })
        listOf(false, true).forEach { unmerged ->
            val text = cardReading("A", unmerged)
            assertFalse(text.contains("1.23"))
            assertFalse(text.contains("1元2角3分"))
            assertTrue(text.contains("金额已隐藏"))
            assertFalse(text.contains("¥****"))
        }
        assertEquals(1, host.api.calls.size)
    }

    /** 只缺返利：写「—」，读屏「暂时取不到」，不是 0；隐藏打开时照写遮罩。 */
    @Test fun oneMissingAmountIsADashReadAsUnavailable() {
        host.launch(OrderListVisualFixtures.changed("A", "est_rebate_fen" to JsonNull))
        val dash = rule.orderAmount("—")
        assertEquals("缺失不用醒目色", host.secondary, dash.result.layoutInput.style.color)
        rule.orderAmount("¥45.6")
        assertTrue(cardReading("A").contains("预估返，暂时取不到"))
        rule.onNodeWithTag(OrderTags.AMOUNT_ERROR_PREFIX + "A", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag(OrderTags.MASK).performClick()
        rule.orderAmount("****")
        assertFalse("隐藏时不透露缺没缺", cardReading("A", true).contains("预估返，暂时取不到"))
    }

    /** 应显示的金额全缺：只把金额区换成「加载失败」+【重试】，其余照常；只重取这一笔并换掉那一行。 */
    @Test fun allMissingAmountsBecomeAnErrorBlockWhoseRetryReloadsOnlyThatOrder() {
        val page = OrderListVisualFixtures.page("null_amounts")
        host.launch(page)
        val block = OrderTags.AMOUNT_ERROR_PREFIX + "NULL"
        val retry = OrderTags.AMOUNT_RETRY_PREFIX + "NULL"
        rule.onNodeWithTag(block, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.AMOUNTS_PREFIX + "NULL", useUnmergedTree = true).assertDoesNotExist()
        rule.cardText("已付款，返利待确认", "NULL").assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.ORDER_NO_PREFIX + "NULL", useUnmergedTree = true).assertIsDisplayed()
        val content = rule.orderDrawnTexts("NULL").joinToString(" ") { it.result.layoutInput.text.text }
        assertFalse(content.contains("¥"))
        assertFalse(content.contains("0元"))
        // 仍取不到：错误块还在，给一次轻提示
        host.api.fail()
        rule.onNodeWithTag(retry).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(OrderTags.TOAST).assertExists()
        rule.onNodeWithTag(block, useUnmergedTree = true).assertExists()
        // 取到了：只换这一行
        val row =
            page
                .getValue("items")
                .jsonArray
                .single()
                .jsonObject
        host.api.success(
            JsonObject(
                row +
                    mapOf(
                        "pay_amount_fen" to JsonPrimitive(4560),
                        "est_rebate_fen" to JsonPrimitive(123),
                        "timeline" to JsonArray(emptyList()),
                        "reason_action" to JsonArray(emptyList()),
                    ),
            ),
        )
        rule.onNodeWithTag(retry).performClick()
        rule.waitForIdle()
        rule.orderAmount("¥1.23", "NULL")
        rule.onNodeWithTag(block, useUnmergedTree = true).assertDoesNotExist()
        assertEquals(listOf("listOrders", "getOrder", "getOrder"), host.api.calls.map { it.operationId })
        assertEquals(
            "NULL",
            host.api.calls
                .last()
                .pathParams["order_id"],
        )
        assertTrue("【重试】不打开详情", host.opened.isEmpty())
    }

    /** 隐藏打开时全缺也写遮罩，不出错误块（不透露有没有取到）。 */
    @Test fun allMissingAmountsStayMaskedWhileHidden() {
        host.launch(OrderListVisualFixtures.page("null_amounts"))
        rule.onNodeWithTag(OrderTags.MASK).performClick()
        rule.onNodeWithTag(OrderTags.AMOUNT_ERROR_PREFIX + "NULL", useUnmergedTree = true).assertDoesNotExist()
        rule.orderAmount("****", "NULL")
        rule.orderAmount("—", "NULL")
    }

    /** 本单无返利只有「实付金额」一格，不归金额隐藏管：没取到时，隐藏开、关都是「加载失败」+【重试】，重取成功后显示实付。 */
    @Test fun missingPaidAmountAloneOffersARetryEvenWhileHidden() {
        val page = OrderListVisualFixtures.statusPage("NO_REBATE")
        val row =
            page
                .getValue("items")
                .jsonArray
                .single()
                .jsonObject
        val id = "STATUS_NO_REBATE"
        val block = OrderTags.AMOUNT_ERROR_PREFIX + id
        val retry = OrderTags.AMOUNT_RETRY_PREFIX + id
        host.launch(JsonObject(page + ("items" to JsonArray(listOf(JsonObject(row + ("pay_amount_fen" to JsonNull)))))))
        rule.onNodeWithTag(block, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.MASK).performClick()
        rule.onNodeWithTag(block, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.AMOUNTS_PREFIX + id, useUnmergedTree = true).assertDoesNotExist()
        host.api.success(JsonObject(row + mapOf("timeline" to JsonArray(emptyList()), "reason_action" to JsonArray(emptyList()))))
        rule.onNodeWithTag(retry).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(block, useUnmergedTree = true).assertDoesNotExist()
        rule.cardAmount("实付金额", id).assertIsDisplayed()
        rule.orderAmount("¥45.6", id)
        assertEquals(listOf("listOrders", "getOrder"), host.api.calls.map { it.operationId })
        assertTrue("【重试】不打开详情", host.opened.isEmpty())
    }

    /** 平台没给定金：整格不显示，不写「—」，也不算加载失败。 */
    @Test fun missingDepositHidesTheWholeAmountRow() {
        host.launch(OrderListVisualFixtures.changed("B", "pay_amount_fen" to JsonNull))
        rule.onNodeWithTag(OrderTags.AMOUNTS_PREFIX + "B", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag(OrderTags.AMOUNT_ERROR_PREFIX + "B", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(
            rule.orderDrawnTexts("B").none {
                it.result.layoutInput.text.text
                    .contains("—")
            },
        )
    }

    /** 尾款未付而失效的预售单：平台没给定金时「实付金额」整格不出，读屏也不提；「返利 ¥0」保留，给了就照常显示。 */
    @Test fun presaleUnpaidHidesMissingPaidAmountButKeepsZeroRebate() {
        val reason = "reason" to JsonPrimitive("PRESALE_UNPAID")
        host.launch(OrderListVisualFixtures.changed("J", reason, "pay_amount_fen" to JsonNull))
        rule.orderAmount("¥0", "J")
        rule.cardAmount("实付金额", "J").assertDoesNotExist()
        assertTrue(
            rule.orderDrawnTexts("J").none {
                it.result.layoutInput.text.text
                    .contains("—")
            },
        )
        listOf(false, true).forEach { unmerged ->
            val reading = cardReading("J", unmerged)
            assertFalse(reading.contains("暂时取不到"))
            assertFalse(reading.contains("实付金额"))
        }
        host.refresh(OrderListVisualFixtures.changed("J", reason, "pay_amount_fen" to JsonPrimitive(3000)))
        rule.cardAmount("实付金额", "J").assertExists()
        rule.orderAmount("¥30", "J")
        // 别的原因失效：没取到就是缺失，照写「—」
        host.refresh(OrderListVisualFixtures.changed("J", "pay_amount_fen" to JsonNull))
        rule.orderAmount("—", "J")
    }

    @Test fun depositRemainsVisibleWhenMaskedAndHasNoRebateCell() {
        host.launch(OrderListVisualFixtures.one("B"))
        rule.orderAmount("¥30", "B")
        rule.onNodeWithTag(OrderTags.MASK).performClick()
        rule.orderAmount("¥30", "B")
        rule.cardAmount("预估返", "B").assertDoesNotExist()
        assertTrue(
            rule.orderDrawnTexts("B").none {
                it.result.layoutInput.text.text
                    .contains("****")
            },
        )
    }

    @Test fun creditedAndClawbackNeverUseEstimateAsActualOrDeduction() {
        host.launch(OrderListVisualFixtures.statusPage("CREDITED"))
        listOf("CREDITED" to "实返", "CREDITED_PART_CLAWED" to "实返", "CLAWED_BACK" to "扣回").forEach { (status, label) ->
            host.refresh(OrderListVisualFixtures.statusPage(status))
            val id = "STATUS_$status"
            rule.cardAmount(label, id).assertIsDisplayed()
            rule.orderAmount("¥45.6", id)
            assertTrue(
                rule.orderDrawnTexts(id).none {
                    it.result.layoutInput.text.text
                        .contains("1.23")
                },
            )
            assertFalse(cardReading(id, true).contains("预计"))
        }
    }

    /** 状态认不出：任何金额都不显示（BR-TEXT-02「未知编码」）；失效的「返利 ¥0」是固定值，不用服务端的预估。 */
    @Test fun unknownShowsNoAmountAndInvalidUsesFixedNeutralZero() {
        host.launch(OrderListVisualFixtures.one("M"))
        rule.cardText("状态更新中", "M").assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.AMOUNTS_PREFIX + "M", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(
            rule.orderDrawnTexts("M").none {
                it.result.layoutInput.text.text
                    .contains("¥")
            },
        )
        host.refresh(OrderListVisualFixtures.one("J"))
        rule.cardAmount("返利", "J").assertIsDisplayed()
        val zero = rule.orderAmount("¥0", "J")
        assertTrue(
            rule.orderDrawnTexts("J").none {
                it.result.layoutInput.text.text
                    .contains("7654.32")
            },
        )
        assertEquals("失效返利不使用强调色", host.secondary, zero.result.layoutInput.style.color)
    }

    @Test fun sharePromotionalLabelsRemainAndMaskedNumberHasNoCopyOrSelection() {
        host.launch(OrderListVisualFixtures.one("E"), scope = "share")
        rule.cardAmount("预估推广收益", "E").assertIsDisplayed()
        rule.orderAmount("¥1.8", "E")
        rule.onNodeWithTag(OrderTags.COPY_PREFIX + "E").assertDoesNotExist()
        val number = rule.onNodeWithTag(OrderTags.ORDER_NO_PREFIX + "E", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(number.config[SemanticsProperties.ContentDescription].single().contains("星号星号星号星号"))
        host.refresh(OrderListVisualFixtures.one("F"))
        rule.cardAmount("推广收益", "F").assertIsDisplayed()
        assertTrue(
            rule.orderDrawnTexts("F").none {
                it.result.layoutInput.text.text
                    .contains("987.65")
            },
        )
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.CopyText)).assertCountEquals(0)
    }

    private fun cardReading(
        id: String,
        unmerged: Boolean = false,
    ): String =
        rule
            .onAllNodes(
                hasTestTag(OrderTags.CARD_PREFIX + id) or hasAnyAncestor(hasTestTag(OrderTags.CARD_PREFIX + id)),
                useUnmergedTree = unmerged,
            ).fetchSemanticsNodes()
            .joinToString(" ") { it.readableText() }
}
