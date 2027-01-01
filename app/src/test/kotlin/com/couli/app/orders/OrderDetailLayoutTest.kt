package com.couli.app.orders

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.textLayout
import com.couli.core.orders.OrderAppealLookup
import com.couli.core.orders.OrderAppealRecord
import com.couli.core.orders.OrderAppealResult
import com.couli.core.orders.OrderDraftTexts
import com.couli.feature.orders.OrderTags
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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

/**
 * 订单详情的金额缺失、比价标识与摘要、联系客服、申诉结论、分享单与订单进度（app-order-detail.md §2、§6；BR-TEXT-02、03、05、10，BR-ID-36）。
 * 真实页面与执行器，只替换服务、导航与查申诉的出口。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions", "LargeClass") // 逐条验收
class OrderDetailLayoutTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { OrderDetailVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun launch(
        fixture: String,
        vararg changes: Pair<String, JsonElement>,
        fontScale: Float = 1f,
    ) = host.launch(OrderDetailVisualFixtures.change(OrderDetailVisualFixtures.detail(fixture), *changes), fontScale = fontScale)

    private fun has(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun count(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun text(key: String) = OrderDraftTexts.text(key)

    // ---------------------------------------------------------------- 金额缺失（BR-TEXT-10）

    @Test fun oneMissingAmountIsADashReadAsUnavailable() {
        launch("detail_estimated", "est_rebate_fen" to JsonNull)
        assertEquals(
            host.secondary,
            rule
                .detailAmount("—")
                .result.layoutInput.style.color,
        )
        rule.detailAmount("¥39.9")
        rule.onNodeWithContentDescription("暂时取不到", substring = true).assertExists()
        assertFalse(has(OrderTags.DETAIL_AMOUNT_ERROR))
    }

    @Test fun allMissingAmountsOfferARetryThatKeepsTheRest() {
        launch("detail_estimated", "est_rebate_fen" to JsonNull, "pay_amount_fen" to JsonNull)
        assertTrue(has(OrderTags.DETAIL_AMOUNT_ERROR) && has(OrderTags.DETAIL_TIMELINE) && has(OrderTags.DETAIL_VIEW_PRODUCT))
        host.api.success(OrderDetailVisualFixtures.detail())
        rule.clickDetail(OrderTags.DETAIL_AMOUNT_RETRY)
        assertEquals(2, host.api.calls.size)
        rule.detailAmount("¥4.5")
        assertFalse(has(OrderTags.DETAIL_AMOUNT_ERROR))
        assertEquals("列表那一行也跟着换", 2, host.loadedCount)
    }

    @Test fun amountRetryIsDisabledDuringTheRateLimit() {
        launch("detail_null_money")
        rule.onNodeWithTag(OrderTags.DETAIL_AMOUNT_RETRY).assertIsEnabled()
        rule.runOnIdle { host.gate.start(5000) }
        rule.onNodeWithTag(OrderTags.DETAIL_AMOUNT_RETRY).assertIsNotEnabled()
    }

    @Test fun missingAmountIsStillMaskedWhenHidden() {
        host.mask.toggle()
        launch("detail_estimated", "est_rebate_fen" to JsonNull, "pay_amount_fen" to JsonNull)
        rule.detailAmount("****")
        assertFalse(has(OrderTags.DETAIL_AMOUNT_ERROR))
    }

    /** 本单无返利只有「实付金额」一格，隐藏开关管不着它：取不到就是整块出错，能重取。 */
    @Test fun missingPaidAmountAloneOffersARetryEvenWhenHidden() {
        host.mask.toggle()
        launch(NO_REBATE, "pay_amount_fen" to JsonNull)
        rule.detailText("加载失败", OrderTags.DETAIL_AMOUNT_ERROR).assertExists()
        rule.onNode(hasText("—") and hasAnyAncestor(hasTestTag(OrderTags.DETAIL_STATUS)), useUnmergedTree = true).assertDoesNotExist()
        host.api.success(
            OrderDetailVisualFixtures.change(OrderDetailVisualFixtures.detail(NO_REBATE), "pay_amount_fen" to JsonPrimitive(3990)),
        )
        rule.clickDetail(OrderTags.DETAIL_AMOUNT_RETRY)
        assertEquals(2, host.api.calls.size)
        rule.detailAmount("¥39.9")
        assertFalse(has(OrderTags.DETAIL_AMOUNT_ERROR))
    }

    @Test fun hidingAmountsDoesNotReplaceTheErrorOfAnOrderWithoutRebate() {
        launch(NO_REBATE, "pay_amount_fen" to JsonNull)
        assertTrue(has(OrderTags.DETAIL_AMOUNT_ERROR))
        rule.runOnIdle { host.mask.toggle() }
        rule.waitForIdle()
        assertTrue("打开隐藏后仍是出错块和【重试】", has(OrderTags.DETAIL_AMOUNT_ERROR) && has(OrderTags.DETAIL_AMOUNT_RETRY))
        assertFalse(has(OrderTags.DETAIL_AMOUNTS))
    }

    @Test fun paidAmountOfAnOrderWithoutRebateStaysVisibleWhenHidden() {
        host.mask.toggle()
        launch(NO_REBATE, "pay_amount_fen" to JsonPrimitive(3990))
        rule.detailAmount("¥39.9")
        assertTrue(rule.detailDrawn(OrderTags.DETAIL_AMOUNTS).none { it.result.layoutInput.text.text == "****" })
    }

    @Test fun missingSettledAmountsAreMaskedWhenHidden() = maskedNotError("detail_null_money")

    @Test fun missingClawbackIsMaskedWhenHidden() {
        maskedNotError("detail_clawed_back", "clawback_fen" to JsonNull, "pay_amount_fen" to JsonNull)
    }

    private fun maskedNotError(
        fixture: String,
        vararg changes: Pair<String, JsonElement>,
    ) {
        host.mask.toggle()
        launch(fixture, *changes)
        rule.detailAmount("****")
        assertFalse(has(OrderTags.DETAIL_AMOUNT_ERROR))
    }

    @Test fun missingPaidAmountBesideAMaskedRebateIsADash() {
        host.mask.toggle()
        launch("detail_estimated", "pay_amount_fen" to JsonNull)
        rule.detailAmount("****")
        rule.detailAmount("—")
        assertFalse(has(OrderTags.DETAIL_AMOUNT_ERROR))
    }

    @Test fun presaleWithoutDepositHasNoErrorWhenHidden() {
        host.mask.toggle()
        launch("detail_presale", "pay_amount_fen" to JsonNull)
        assertFalse(has(OrderTags.DETAIL_AMOUNTS) || has(OrderTags.DETAIL_AMOUNT_ERROR))
    }

    @Test fun presaleWithoutDepositHasNoAmountAreaAndNoError() {
        launch("detail_presale", "pay_amount_fen" to JsonNull)
        assertFalse(has(OrderTags.DETAIL_AMOUNTS))
        assertFalse(has(OrderTags.DETAIL_AMOUNT_ERROR))
        rule.onNode(hasText("—") and hasAnyAncestor(hasTestTag(OrderTags.DETAIL_STATUS)), useUnmergedTree = true).assertDoesNotExist()
    }

    /** ¥0 不用醒目色；隐藏时不让颜色透露是不是 0。 */
    @Test fun zeroRebateIsPlainUntilHidden() {
        launch("detail_estimated", "est_rebate_fen" to JsonPrimitive(0))
        assertEquals(
            host.secondary,
            rule
                .detailAmount("¥0")
                .result.layoutInput.style.color,
        )
        rule.onNodeWithTag(OrderTags.MASK).performClick()
        assertEquals(
            host.rebate,
            rule
                .detailAmount("****")
                .result.layoutInput.style.color,
        )
    }

    @Test fun settledAmountIsInSuccessColor() {
        launch("detail_settled")
        assertEquals(
            host.success,
            rule
                .detailAmount("¥3.2")
                .result.layoutInput.style.color,
        )
    }

    // ---------------------------------------------------------------- 比价订单（BR-TEXT-03）

    @Test fun flaggedOrderWithoutAReasonLineHangsHelpOnTheTag() {
        launch("detail_estimated", "is_price_compare" to JsonPrimitive(true))
        val tag = rule.onNodeWithTag(OrderTags.DETAIL_PRICE_COMPARE).fetchSemanticsNode()
        val help = rule.onNodeWithTag(OrderTags.DETAIL_HELP).fetchSemanticsNode()
        assertEquals("与标识同一行", tag.boundsInRoot.center.y, help.boundsInRoot.center.y, 2f)
        help.assertTouch48()
        assertEquals(1, count(OrderTags.DETAIL_HELP))
    }

    @Test fun reasonLineCarriesTheOnlyHelp() {
        launch("detail_settled")
        assertTrue(has(OrderTags.DETAIL_PRICE_COMPARE))
        assertEquals(1, count(OrderTags.DETAIL_HELP))
        rule.onNode(hasTestTag(OrderTags.DETAIL_HELP) and hasAnyAncestor(hasTestTag(OrderTags.DETAIL_REASON))).assertExists()
    }

    @Test fun invalidPriceCompareAlsoHasTheHelpInItsReasonBlock() {
        launch("detail_no_rebate", "reason" to JsonPrimitive("PRICE_COMPARE"), "is_price_compare" to JsonPrimitive(true))
        assertEquals(1, count(OrderTags.DETAIL_HELP))
        rule.onNode(hasTestTag(OrderTags.DETAIL_HELP) and hasAnyAncestor(hasTestTag(OrderTags.DETAIL_REASON))).assertExists()
    }

    @Test fun tagStaysWithoutTheHelpLinkConfig() {
        host.help = null
        launch("detail_estimated", "is_price_compare" to JsonPrimitive(true))
        assertTrue(has(OrderTags.DETAIL_PRICE_COMPARE))
        assertFalse(has(OrderTags.DETAIL_HELP))
    }

    @Test fun ordinaryOrderHasNoTag() {
        launch("detail_estimated")
        assertFalse(has(OrderTags.DETAIL_PRICE_COMPARE) || has(OrderTags.DETAIL_HELP))
    }

    @Test fun summarySheetExplainsAndClosingReturnsFocusToTheLink() {
        launch("detail_estimated", "is_price_compare" to JsonPrimitive(true))
        rule.clickDetail(OrderTags.DETAIL_HELP)
        rule.onNodeWithTag(OrderTags.DETAIL_PRICE_COMPARE_SHEET).assertExists()
        rule.onNodeWithText(text("order_detail.price_compare.summary_title")).assertExists()
        rule.onNodeWithText(text("order_detail.price_compare.summary_body")).assertExists()
        rule.onNodeWithContentDescription(text("order_list.filter.close")).performClick()
        rule.waitForIdle()
        assertFalse(has(OrderTags.DETAIL_PRICE_COMPARE_SHEET))
        org.robolectric.Shadows
            .shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(400))
        rule.waitForIdle()
        rule.onNodeWithTag(OrderTags.DETAIL_HELP).assertIsFocused()
        assertTrue(host.opened.isEmpty())
    }

    // ---------------------------------------------------------------- 入账核对中（BR-TEXT-02）

    @Test fun reviewingHasOneContactLinkAfterTheHint() = contact("detail_reviewing")

    @Test fun creditingHasOneContactLinkAfterTheHint() = contact("detail_crediting")

    private fun contact(fixture: String) {
        launch(fixture)
        rule.onAllNodesWithText(text("order_action.contact_cs")).assertCountEquals(1)
        rule.clickDetail(OrderTags.DETAIL_CONTACT_CS)
        assertEquals(listOf("OrderDetail"), host.contactFrom)
        assertEquals(1, host.api.calls.size)
        assertFalse("不占按钮名额", has(OrderTags.DETAIL_ACTION_PREFIX + "contact_cs"))
    }

    @Test fun contactAndHelpLinksDoNotShareATouchTarget() {
        launch("detail_reviewing", "reason" to JsonPrimitive("PRICE_COMPARE"), "is_price_compare" to JsonPrimitive(true))
        apart(OrderTags.DETAIL_CONTACT_CS, OrderTags.DETAIL_HELP)
    }

    @Test fun contactAndTagHelpDoNotShareATouchTarget() {
        launch("detail_reviewing", "is_price_compare" to JsonPrimitive(true))
        apart(OrderTags.DETAIL_CONTACT_CS, OrderTags.DETAIL_HELP)
    }

    @Test fun amountRetryDoesNotShareATouchTargetWithTheEye() {
        launch(NO_REBATE, "pay_amount_fen" to JsonNull)
        apart(OrderTags.DETAIL_AMOUNT_RETRY, OrderTags.MASK)
    }

    private fun apart(
        first: String,
        second: String,
    ) {
        val a = rule.onNodeWithTag(first).fetchSemanticsNode()
        val b = rule.onNodeWithTag(second).fetchSemanticsNode()
        a.assertTouch48()
        b.assertTouch48()
        assertFalse("${a.touchBoundsInRoot} / ${b.touchBoundsInRoot}", a.touchBoundsInRoot.overlaps(b.touchBoundsInRoot))
    }

    // ---------------------------------------------------------------- 申诉（BR-TEXT-05、BR-ID-36）

    private fun loaded(
        result: OrderAppealResult,
        again: Boolean = false,
        closedAt: String? = "2026-10-08T10:00:00+08:00",
    ) = OrderAppealLookup.Loaded(OrderAppealRecord(result, again, closedAt))

    private val appealButton = OrderTags.DETAIL_ACTION_PREFIX + "appeal"
    private val appealHint get() = text("order_reason.BLACKLIST.desc")

    private fun shows(value: String) = rule.onAllNodesWithText(value, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun neverAppealedKeepsTheAppealButton() {
        host.appeal = OrderAppealLookup.Loaded(null)
        launch("detail_blacklist")
        assertEquals(1, host.appealLookups)
        assertTrue(has(appealButton) && shows(text("order_action.appeal")) && shows(appealHint))
        assertFalse(has(OrderTags.DETAIL_APPEAL_RESULT))
    }

    @Test fun unknownAppealIsNotTreatedAsClosed() {
        launch("detail_blacklist")
        assertTrue(has(appealButton) && shows(appealHint))
    }

    @Test fun processingAppealFoundByTheLookupHidesTheButton() {
        host.appeal = loaded(OrderAppealResult.PROCESSING, closedAt = null)
        launch("detail_blacklist")
        assertTrue(has(OrderTags.DETAIL_APPEAL))
        assertFalse(has(appealButton) || shows(appealHint))
        rule.onNodeWithText(text("order_detail.appeal_progress")).performScrollTo().performClick()
        assertEquals(listOf("Appeal" to host.appealParams()), host.opened)
    }

    @Test fun upheldWithAnotherChanceShowsResultAndAppealAgain() {
        host.appeal = loaded(OrderAppealResult.UPHELD, again = true)
        launch("detail_blacklist")
        rule.detailText(text("appeal.result.upheld"), OrderTags.DETAIL_APPEAL_RESULT).assertExists()
        rule.detailText("2026-10-08 10:00", OrderTags.DETAIL_APPEAL_RESULT).assertExists()
        assertTrue(shows(text("appeal.resubmit")) && shows(appealHint))
        rule.clickDetail(appealButton)
        assertEquals(listOf("Appeal" to host.appealParams()), host.opened)
    }

    @Test
    @Config(qualifiers = "w320dp-h1800dp-xhdpi")
    fun appealTimeIsNotBrokenAtLargeText() {
        host.appeal = loaded(OrderAppealResult.UPHELD, again = true)
        launch("detail_blacklist", fontScale = 2f)
        assertEquals(1, rule.detailText("2026-10-08 10:00", OrderTags.DETAIL_APPEAL_RESULT).textLayout().lineCount)
    }

    @Test fun finalUpheldHasNeitherButtonNorHint() {
        host.appeal = loaded(OrderAppealResult.UPHELD)
        launch("detail_blacklist")
        rule.detailText(text("appeal.result.upheld"), OrderTags.DETAIL_APPEAL_RESULT).assertExists()
        assertFalse(has(appealButton) || shows(appealHint))
    }

    @Test fun passedAppealShowsItsResultAndSkipsAnUnreadableTime() {
        host.appeal = loaded(OrderAppealResult.REVOKED, closedAt = "昨天")
        launch("detail_blacklist")
        rule.detailText(text("appeal.result.passed"), OrderTags.DETAIL_APPEAL_RESULT).assertExists()
        rule.detailText(text("appeal.result.handled_at"), OrderTags.DETAIL_APPEAL_RESULT).assertDoesNotExist()
        assertFalse(has(appealButton))
    }

    @Test fun otherReasonsDoNotLookUpAppeals() {
        launch("detail_no_rebate")
        assertEquals(0, host.appealLookups)
    }

    @Test fun cachedOrderDoesNotLookUpAppeals() {
        val detail = OrderDetailVisualFixtures.detail("detail_blacklist")
        host.stale(detail)
        host.launch(detail)
        assertEquals(0, host.appealLookups)
        assertTrue(has(appealButton))
    }

    // ---------------------------------------------------------------- 断网条、查看商品

    @Test fun retryIsInsideTheStaleBanner() {
        host.stale()
        host.launch()
        rule.onNode(hasTestTag(OrderTags.DETAIL_STALE_RETRY) and hasAnyAncestor(hasTestTag(OrderTags.DETAIL_STALE))).assertExists()
        rule.onAllNodesWithText(text("state.retry")).assertCountEquals(1)
    }

    @Test fun viewProductIsAFullWidthRowAtTheCardBottom() {
        launch("detail_estimated")
        val row = rule.onNodeWithTag(OrderTags.DETAIL_VIEW_PRODUCT).fetchSemanticsNode()
        val copy = rule.onNodeWithTag(OrderTags.DETAIL_COPY).fetchSemanticsNode()
        val d = row.layoutInfo.density.density
        assertEquals(358f, row.boundsInRoot.width / d, 1f)
        row.assertTouch48()
        assertFalse(row.touchBoundsInRoot.overlaps(copy.touchBoundsInRoot))
    }

    @Test fun ownOrderWithoutAProductHasNoViewProductRow() {
        launch("detail_estimated", "product_key" to JsonNull)
        assertFalse(has(OrderTags.DETAIL_VIEW_PRODUCT))
        assertTrue(has(OrderTags.DETAIL_COPY))
    }

    // ---------------------------------------------------------------- 分享单

    @Test fun shareOrderHasItsOwnTitleLabelAndContactRow() {
        launch("detail_share")
        rule.onNodeWithText("分享订单详情").assertExists()
        rule.detailText("分享订单").assertExists()
        assertFalse("看板没放行时整行不画", has(OrderTags.DETAIL_EARNINGS))
        val help = rule.onNodeWithTag(OrderTags.ORDER_HELP).fetchSemanticsNode()
        val contact = rule.onNodeWithTag(OrderTags.DETAIL_SHARE_CONTACT).fetchSemanticsNode()
        assertTrue("【联系客服】在最末", contact.boundsInRoot.top >= help.boundsInRoot.bottom)
        rule.clickDetail(OrderTags.DETAIL_SHARE_CONTACT)
        assertEquals(listOf("OrderDetail"), host.contactFrom)
    }

    private val unknownStatus = "display_status" to JsonPrimitive("SETTLING_V2")
    private val contactAction = "reason_action" to JsonArray(listOf(JsonPrimitive("CONTACT_CS")))

    /** 本端不认识的状态：整页没有【联系客服】，订单帮助与【刷新】照常（BR-TEXT-05）。 */
    @Test fun unknownShareOrderHasNoContactEntryAndKeepsHelp() {
        launch("detail_share", unknownStatus, contactAction)
        rule.onNodeWithText("状态更新中").assertExists()
        assertFalse("状态认不出时页尾没有【联系客服】", has(OrderTags.DETAIL_SHARE_CONTACT))
        rule.onAllNodesWithText(text("order_action.contact_cs"), useUnmergedTree = true).assertCountEquals(0)
        assertTrue(has(DETAIL_REFRESH))
        rule.clickDetail(OrderTags.ORDER_HELP)
        assertEquals(listOf("Help" to JsonObject(emptyMap())), host.opened)
        assertEquals(0, host.contactCount)
    }

    @Test fun shareContactEntryReturnsWhenTheStatusBecomesKnown() {
        launch("detail_share", unknownStatus)
        assertFalse("状态认不出时页尾没有【联系客服】", has(OrderTags.DETAIL_SHARE_CONTACT))
        host.api.success(OrderDetailVisualFixtures.detail("detail_share"))
        rule.clickDetail(DETAIL_REFRESH)
        rule.clickDetail(OrderTags.DETAIL_SHARE_CONTACT)
        assertEquals(listOf("OrderDetail"), host.contactFrom)
    }

    @Test fun shareOrderOpensEarningsOnceItIsAvailable() {
        host.routes = setOf("Earnings")
        launch("detail_share")
        rule.onNodeWithText("按付款月查看", useUnmergedTree = true).assertExists()
        rule.clickDetail(OrderTags.DETAIL_EARNINGS)
        assertEquals(listOf("Earnings" to JsonObject(emptyMap())), host.opened)
    }

    /** 换了会话、数据还没重取：旧页面上的按钮不再打开客服和看板。 */
    @Test fun oldShareEntriesDoNothingAfterTheSessionChanges() {
        host.routes = setOf("Earnings")
        launch("detail_share")
        val clicks =
            listOf(OrderTags.DETAIL_SHARE_CONTACT, OrderTags.DETAIL_EARNINGS).map {
                rule
                    .onNodeWithTag(it)
                    .fetchSemanticsNode()
                    .config[SemanticsActions.OnClick]
                    .action!!
            }
        host.epoch = 2L
        rule.runOnUiThread { clicks.forEach { it() } }
        rule.waitForIdle()
        assertTrue("${host.opened} ${host.contactFrom}", host.opened.isEmpty() && host.contactFrom.isEmpty())
    }

    @Test fun ownOrderHasNoShareEntriesEvenWhenEarningsIsAvailable() {
        host.routes = setOf("Earnings")
        launch("detail_estimated")
        rule.onNodeWithText("订单详情").assertExists()
        assertFalse(has(OrderTags.DETAIL_EARNINGS) || has(OrderTags.DETAIL_SHARE_CONTACT))
    }

    // ---------------------------------------------------------------- 订单进度

    @Test fun progressHasAVisibleHeadingAndOneLinePerNode() {
        launch("detail_settled")
        val heading = rule.detailText("订单进度", OrderTags.DETAIL_TIMELINE).fetchSemanticsNode()
        assertTrue(heading.config.contains(SemanticsProperties.Heading))
        val name = rule.detailText("付款", OrderTags.DETAIL_TIMELINE).fetchSemanticsNode()
        val time = rule.detailText("2026-08-03 20:15", OrderTags.DETAIL_TIMELINE).fetchSemanticsNode()
        assertTrue("名称在左、时间在右", name.boundsInRoot.right < time.boundsInRoot.left)
        assertEquals(name.boundsInRoot.center.y, time.boundsInRoot.center.y, 2f)
    }

    @Test
    @Config(qualifiers = "w320dp-h1800dp-xhdpi")
    fun progressTimeMovesBelowTheNameWhenItDoesNotFit() {
        launch("detail_settled", fontScale = 2f)
        val name = rule.detailText("付款", OrderTags.DETAIL_TIMELINE)
        val time = rule.detailText("2026-08-03 20:15", OrderTags.DETAIL_TIMELINE)
        assertTrue(time.fetchSemanticsNode().boundsInRoot.top >= name.fetchSemanticsNode().boundsInRoot.bottom)
        assertEquals("时间不从中间断开", 1, time.textLayout().lineCount)
    }

    @Test fun progressNodesAreEvenlySpacedWhetherOrNotTheyHaveATime() {
        launch("detail_settled")
        val tops =
            listOf(
                "付款",
                "收货",
                "联盟结算",
                "已结算",
            ).map {
                rule
                    .detailText(it, OrderTags.DETAIL_TIMELINE)
                    .fetchSemanticsNode()
                    .boundsInRoot.top
            }
        val gaps = tops.zipWithNext { a, b -> b - a }
        gaps.forEach { assertEquals("间距 $gaps", gaps.first(), it, 2f) }
    }

    @Test fun paidNodeIsTheCurrentOneInOrange() = node("detail_price_compare_risk", "付款", "当前") { host.rebate }

    /** 已收货等结算：橙色的那一行读「当前」，不能读成「未发生」。 */
    @Test fun waitingMonthIsReadAsTheCurrentStep() {
        val november =
            JsonArray(
                OrderDetailVisualFixtures.detail("detail_estimated").getValue("timeline").jsonArray.map {
                    val node = it.jsonObject
                    val settles = node["node"] == JsonPrimitive("credit_expected")
                    if (settles) JsonObject(node + ("period" to JsonPrimitive("2026-11"))) else node
                },
            )
        launch("detail_estimated", "expected_credit_period" to JsonPrimitive("2026-11"), "timeline" to november)
        val current =
            rule
                .onAllNodes(hasAnyAncestor(hasTestTag(OrderTags.DETAIL_TIMELINE)))
                .fetchSemanticsNodes()
                .filter { it.config.getOrNull(SemanticsProperties.StateDescription) == "当前" }
        assertEquals(1, current.size)
        val name =
            current
                .single()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        assertTrue("读「当前」的是预计结算那一行：$name", name.contains("11 月"))
    }

    @Test fun settledNodeIsGreen() = node("detail_settled", "已结算", null) { host.success }

    @Test fun invalidNodeIsRed() = node("detail_no_rebate", "失效", null) { host.error }

    @Test fun clawedNodeIsRed() = node("detail_clawed_back", "扣回", null) { host.error }

    @Test fun partClawedNodeIsRed() = node("detail_part_clawed", "部分扣回", null) { host.error }

    /** 已失效却没给「失效」节点：不把付款标成正在进行。 */
    @Test fun invalidOrderWithoutItsLastNodeHasNoCurrentNode() {
        launch("detail_reason_01")
        assertEquals(
            host.primary,
            rule
                .detailText("付款", OrderTags.DETAIL_TIMELINE)
                .textLayout()
                .layoutInput.style.color,
        )
        assertFalse(states().contains("当前"))
    }

    private fun node(
        fixture: String,
        name: String,
        state: String?,
        color: () -> androidx.compose.ui.graphics.Color,
    ) {
        launch(fixture)
        val style =
            rule
                .detailText(name, OrderTags.DETAIL_TIMELINE)
                .textLayout()
                .layoutInput.style
        assertEquals(color(), style.color)
        assertEquals(600, style.fontWeight?.weight)
        assertEquals(listOfNotNull(state), states().filter { it != "未发生" })
    }

    private fun states() =
        rule
            .onAllNodes(hasAnyAncestor(hasTestTag(OrderTags.DETAIL_TIMELINE)), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.StateDescription) }

    private companion object {
        const val NO_REBATE = "detail_price_compare_no_rebate"
    }
}
