package com.couli.app.orders

import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.textLayout
import com.couli.feature.orders.OrderTags
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 订单进度的两行金额与当前步骤（BR-TEXT-02 细则「时间线」、BR-TEXT-10 细则「金额缺失」「金额隐藏」；app-order-detail.md §2）。
 * 入账、扣回金额只认订单详情接口单独返回的字段；字段没有时写「—」，样例里的 actual_fen、clawback_fen、est_rebate_fen 都不能顶替。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h2000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderDetailTimelineTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { OrderDetailVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun launch(
        fixture: String,
        vararg changes: Pair<String, JsonElement>,
        fontScale: Float = 1f,
    ) = host.launch(OrderDetailVisualFixtures.change(OrderDetailVisualFixtures.detail(fixture), *changes), fontScale = fontScale)

    private fun timelineOf(fixture: String): JsonElement = OrderDetailVisualFixtures.detail(fixture).getValue("timeline")

    private fun toggleMask() {
        rule.runOnIdle { host.mask.toggle() }
        rule.waitForIdle()
    }

    // ---------------------------------------------------------------- 看得见的文字

    private fun drawn(): List<OrderDrawnText> = rule.detailDrawn(OrderTags.DETAIL_TIMELINE)

    private fun OrderDrawnText.plain(): String =
        result.layoutInput.text.text
            .replace('\u00A0', ' ')
            .replace("\u2060", "")

    /** 节点名：同样的字也可能出现在它下面那一行，取最上面的一处。 */
    private fun List<OrderDrawnText>.nodeName(name: String): OrderDrawnText = filter { it.plain() == name }.minBy { it.bounds.top }

    /** [name] 这个节点下面、[next] 节点上面写了什么；[next] 为 null 是最后一个节点。 */
    private fun under(
        name: String,
        next: String?,
    ): String {
        val all = drawn()
        val from = all.nodeName(name).bounds.bottom
        val to = next?.let { all.nodeName(it).bounds.top } ?: Float.MAX_VALUE
        return all
            .filter { it.bounds.center.y > from && it.bounds.center.y < to }
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
            .joinToString(" ") { it.plain() }
    }

    private fun assertNoAmounts() {
        val texts = drawn().map { it.plain() }
        listOf("入账", "—", "¥", "****").forEach { mark ->
            assertTrue("时间线不写金额：$texts", texts.none { it.contains(mark) })
        }
    }

    private fun noAmountsShownOrHidden(
        fixture: String,
        vararg changes: Pair<String, JsonElement>,
    ) {
        launch(fixture, *changes)
        assertNoAmounts()
        toggleMask()
        assertNoAmounts()
    }

    // ---------------------------------------------------------------- 读屏

    private fun items(): List<SemanticsNode> =
        rule
            .onAllNodes(
                hasAnyAncestor(hasTestTag(OrderTags.DETAIL_TIMELINE)) and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionItemInfo),
            ).fetchSemanticsNodes()

    private fun SemanticsNode.texts(): List<String> =
        config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .map { it.text }

    private fun spoken(): String =
        rule
            .onAllNodes(hasAnyAncestor(hasTestTag(OrderTags.DETAIL_TIMELINE)))
            .fetchSemanticsNodes()
            .joinToString("\n") { (it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + it.texts()).joinToString("\n") }

    private fun state(name: String): String? = items().single { name in it.texts() }.config.getOrNull(SemanticsProperties.StateDescription)

    private fun currentNodes(): List<String> =
        items().filter { it.config.getOrNull(SemanticsProperties.StateDescription) == "当前" }.map { it.texts().first() }

    private fun color(name: String) =
        rule
            .detailText(name, OrderTags.DETAIL_TIMELINE)
            .textLayout()
            .layoutInput.style.color

    // ---------------------------------------------------------------- 入账与扣回金额

    @Test fun partClawedOrderWritesBothAmountLinesAsMissing() {
        launch("detail_part_clawed")
        assertEquals("入账 —", under("已结算", "部分扣回"))
        assertEquals("扣回 —", under("部分扣回", null))
        assertTrue("其他节点下不写", under("付款", "收货").isEmpty() && under("收货", "联盟结算").isEmpty())
    }

    @Test fun clawedBackOrderWritesBothAmountLinesAsMissing() {
        launch("detail_clawed_back")
        assertEquals("入账 —", under("已结算", "扣回"))
        assertEquals("扣回 —", under("扣回", null))
    }

    /** 样例里实返、扣回、预估都有值：时间线上一个「¥」都不能有，状态卡照常用它自己的字段。 */
    @Test fun otherAmountFieldsAreNotUsedForTheTimeline() {
        launch("detail_part_clawed")
        rule.detailAmount("¥1.4")
        rule.detailText("已结算（部分扣回 ¥4）").assertExists()
        assertEquals(listOf("入账 —", "扣回 —"), listOf(under("已结算", "部分扣回"), under("部分扣回", null)))
        assertTrue(drawn().none { it.plain().contains("¥") })
    }

    @Test fun shareOrderFollowsTheSameTwoLines() {
        launch(
            "detail_share",
            "display_status" to JsonPrimitive("CREDITED_PART_CLAWED"),
            "expected_credit_period" to JsonNull,
            "actual_fen" to JsonPrimitive(50),
            "clawback_fen" to JsonPrimitive(10),
            "timeline" to timelineOf("detail_part_clawed"),
        )
        assertEquals("入账 —", under("已结算", "部分扣回"))
        assertEquals("扣回 —", under("部分扣回", null))
    }

    @Test fun missingAmountLinesAreReadAsUnavailable() {
        launch("detail_part_clawed")
        val reading = spoken()
        assertTrue(reading, reading.contains("入账，暂时取不到"))
        assertTrue(reading, reading.contains("扣回，暂时取不到"))
        assertFalse("不读符号：$reading", reading.contains("—"))
    }

    @Test fun hiddenAmountsMaskBothLinesAndShowingBringsThemBack() {
        launch("detail_part_clawed")
        rule.onNodeWithTag(OrderTags.MASK).performClick()
        rule.waitForIdle()
        assertEquals("入账 ****", under("已结算", "部分扣回"))
        assertEquals("扣回 ****", under("部分扣回", null))
        rule.onNodeWithTag(OrderTags.MASK).performClick()
        rule.waitForIdle()
        assertEquals("入账 —", under("已结算", "部分扣回"))
        assertEquals("扣回 —", under("部分扣回", null))
    }

    @Test fun hiddenAmountLinesAreReadAsHidden() {
        host.mask.toggle()
        launch("detail_clawed_back")
        val reading = spoken()
        assertTrue(reading, reading.contains("入账，金额已隐藏"))
        assertTrue(reading, reading.contains("扣回，金额已隐藏"))
        assertFalse("隐藏时不透露有没有取到：$reading", reading.contains("暂时取不到"))
        assertFalse("不读星号：$reading", reading.contains("*"))
    }

    /** 金额区整块出错时，时间线照常（app-order-detail.md §2「金额缺失」）。 */
    @Test fun timelineStaysWhenTheAmountAreaFails() {
        launch("detail_clawed_back", "clawback_fen" to JsonNull, "pay_amount_fen" to JsonNull)
        rule.onNodeWithTag(OrderTags.DETAIL_AMOUNT_ERROR).assertExists()
        assertEquals("入账 —", under("已结算", "扣回"))
        assertEquals("扣回 —", under("扣回", null))
        assertTrue(drawn().none { it.plain().contains("加载失败") })
    }

    @Test
    @Config(qualifiers = "w320dp-h2600dp-xhdpi")
    fun amountLinesAreNotCutAtLargeText() {
        launch("detail_part_clawed", fontScale = 2f)
        val lines = drawn().filter { it.plain().contains("入账") || it.plain().contains("—") || it.plain().startsWith("扣回") }
        assertTrue("两行都在", lines.any { it.plain().contains("入账") } && lines.any { it.plain().startsWith("扣回") })
        lines.forEach { it.assertNoOverflow() }
    }

    @Test fun settledOrderWritesNoTimelineAmount() = noAmountsShownOrHidden("detail_settled")

    @Test fun waitingOrderWritesNoTimelineAmount() = noAmountsShownOrHidden("detail_estimated")

    @Test fun invalidOrderWritesNoTimelineAmount() = noAmountsShownOrHidden("detail_no_rebate")

    /** 只看状态：状态认不出时，就算节点里有「已结算」「扣回」也不写金额。 */
    @Test fun unknownStatusWritesNoTimelineAmountEvenWithClawedNodes() =
        noAmountsShownOrHidden("detail_unknown", "timeline" to timelineOf("detail_clawed_back"))

    // ---------------------------------------------------------------- 当前步骤

    private fun withoutMonth(vararg nodes: Pair<String, String?>): JsonElement =
        JsonArray(
            nodes.map { (node, at) ->
                Json.parseToJsonElement("""{"node":"$node","at":${at?.let { "\"$it\"" }},"period":null}""")
            },
        )

    /** 已收货、月份还没给：停在「联盟结算」，收货是走过的一步。 */
    @Test fun waitingWithoutAMonthStopsAtTheSettlementStep() {
        launch(
            "detail_estimated",
            "expected_credit_period" to JsonNull,
            "timeline" to
                withoutMonth(
                    "paid" to "2026-09-20T14:03:00+08:00",
                    "received" to "2026-09-28T10:12:00+08:00",
                    "credit_expected" to null,
                    "credited" to null,
                ),
        )
        assertEquals(listOf("联盟结算"), currentNodes())
        assertNull("收货已经发生，也不是当前", state("收货"))
        assertEquals("未发生", state("已结算"))
        assertEquals(host.rebate, color("联盟结算"))
        assertEquals(host.primary, color("收货"))
    }

    @Test fun waitingPresaleWithoutAMonthAlsoStopsAtTheSettlementStep() {
        launch(
            "detail_estimated",
            "expected_credit_period" to JsonNull,
            "timeline" to
                withoutMonth(
                    "deposit_paid" to null,
                    "final_paid" to "2026-09-20T14:03:00+08:00",
                    "received" to "2026-09-28T10:12:00+08:00",
                    "credit_expected" to null,
                    "credited" to null,
                ),
        )
        assertEquals(listOf("联盟结算"), currentNodes())
        assertEquals(host.rebate, color("联盟结算"))
    }

    @Test fun waitingWithAMonthStopsAtThatMonth() {
        launch("detail_estimated")
        assertEquals(listOf("预计 10 月结算"), currentNodes())
        assertEquals(host.rebate, color("预计 10 月结算"))
        assertNull(state("收货"))
    }

    @Test fun paidOrderStopsAtThePayment() {
        launch("detail_price_compare_risk")
        assertEquals(listOf("付款"), currentNodes())
        assertEquals("未发生", state("联盟结算"))
    }

    @Test fun depositPaidOrderStopsAtTheDeposit() {
        launch("detail_presale")
        assertEquals(listOf("付定金"), currentNodes())
        assertEquals(host.rebate, color("付定金"))
        assertEquals("未发生", state("联盟结算"))
    }
}
