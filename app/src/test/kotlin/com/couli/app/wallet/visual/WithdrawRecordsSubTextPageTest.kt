package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.PriceTerms
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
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
 * 提现记录页：用户实际看到、听到的说明句与到账时间（真实页面与控制器，只换网络）。逐个分支值的句子在 core/wallet 的
 * WithdrawalSubTextVectorTest；这里看句子有没有真的到页面上，列表、展开、刷新、换号之后是不是同一句。
 * 依据：BR-WDR-25 细则分支表与 ②、BR-TEXT-06 / 07 / 11、BR-TEXT-18 细则「提现对账」、提现记录规格 §2。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawRecordsSubTextPageTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawRecordsVisualTestHost(rule) }

    @After fun close() = host.close()

    // ------------------------------------------------------------------ 说明句（WAL-33）

    /** 收起行和展开卡说的都是服务端分支对应的那一句。 */
    @Test
    fun collapsedAndExpandedShowTheSentenceOfTheServerBranch() {
        val expected =
            linkedMapOf(
                "pending" to "预计 10-15 10:00 前完成审核",
                "auto_deciding" to "处理中，结果会通知你",
                "auto_review" to "预计几分钟内到账",
                "approved" to "处理中，结果会通知你",
                "paying" to "支付宝处理中，到账后会通知你",
                "auto_waiting" to "预计几分钟内到账",
                "rejected" to "收款信息有误，请核对后重新申请；¥6 已退回可提现余额",
                "reject_user_request" to "已按你的要求取消本次提现；¥10 已退回可提现余额",
                "reject_negative_balance" to "有订单被扣回，冻结金额已用于抵扣；抵扣后的余额以钱包显示为准",
                "failed" to "收款支付宝账号状态异常；¥8 已退回可提现余额，可修改收款账号后重新提现",
                "failed_other" to "收款渠道未能完成这笔转账；¥10 已退回可提现余额",
            )
        host.launch("empty")
        val wrong = mutableListOf<String>()
        expected.forEach { (name, sentence) ->
            show(WithdrawRecordsVisualFixtures.detail(name))
            val id = WithdrawRecordsVisualFixtures.id(name)
            if (sentence !in drawn()) wrong += "$name 收起：没有「$sentence」，画出的是 ${drawn()}"
            host.toggle(id)
            if (sentence !in drawn()) wrong += "$name 展开：没有「$sentence」"
            host.toggle(id)
        }
        assertTrue(wrong.joinToString("\n", prefix = "${wrong.size} 处不对：\n"), wrong.isEmpty())
    }

    /** 待抵扣驳回：冻结的钱已经拿去抵扣，画面和读屏都不能说退回了可提现余额。 */
    @Test
    fun negativeBalanceRejectionNeverClaimsMoneyWasReturned() {
        val id = open(WithdrawRecordsVisualFixtures.detail("reject_negative_balance"))
        assertFalse("展开：${drawn()}", drawn().contains("已退回"))
        host.toggle(id)
        assertFalse("收起：${drawn()}", drawn().contains("已退回"))
        assertFalse("读屏：${spoken()}", spoken().contains("已退回"))
    }

    /** 审核超过期限：只说超时那句，不同时说「24 小时内处理」；冻结金额照写。 */
    @Test
    fun overdueReviewDoesNotAlsoPromiseTheNormalReviewTime() {
        open(pending("sub_text_branch" to "manual_review_overdue", "review_deadline" to "2026-10-12T09:00:00+08:00"))
        assertTrue(drawn(), drawn().contains("审核时间较长，我们正在处理，结果会通知你"))
        assertTrue(drawn(), drawn().contains("¥10 已冻结"))
        assertFalse(drawn(), drawn().contains("24 小时内处理"))
        assertFalse(drawn(), drawn().contains("前完成审核"))
    }

    /** 人工审核中：展开后审核时效和冻结金额都还在（BR-TEXT-06 / 07）。 */
    @Test
    fun manualReviewKeepsReviewTimeAndFrozenAmountWhenExpanded() {
        open(WithdrawRecordsVisualFixtures.detail("pending"))
        assertTrue(drawn(), drawn().contains("预计 10-15 10:00 前完成审核"))
        assertTrue(drawn(), drawn().contains("人工审核，工作日 24 小时内处理，节假日顺延"))
        assertTrue(drawn(), drawn().contains("¥10 已冻结"))
    }

    /** 列表说「预计几分钟内到账」、详情已改成「处理中」：展开后和再收起都用较新的详情，不留旧承诺。 */
    @Test
    fun newerDetailReplacesTheListSentenceEverywhere() {
        val list = pending("review_mode" to "auto", "sub_text_branch" to "auto_expected_soon")
        val detail = JsonObject(list + ("sub_text_branch" to JsonPrimitive("processing")))
        host.api.answer = ok(WithdrawRecordsVisualFixtures.list(list))
        host.api.detailAnswers[PENDING] = ok(detail)
        host.launch()
        assertTrue("前置：${drawn()}", drawn().contains("预计几分钟内到账"))
        host.toggle(PENDING)
        listOf("展开", "再收起").forEach { step ->
            assertTrue("$step：${drawn()}", drawn().contains("处理中，结果会通知你"))
            assertFalse("$step：${drawn()} ${spoken()}", (drawn() + spoken()).contains("预计几分钟内到账"))
            if (step == "展开") host.toggle(PENDING)
        }
    }

    /** 下拉刷新后分支变成到账延迟：收起行换成新的一句。 */
    @Test
    fun refreshShowsTheNewBranch() {
        host.launch("paying")
        assertTrue(drawn(), drawn().contains("支付宝处理中，到账后会通知你"))
        show(with("paying", "sub_text_branch" to "paying_delayed"))
        assertTrue(drawn(), drawn().contains("到账有延迟，我们正在核实，结果会通知你"))
        assertFalse(drawn(), drawn().contains("支付宝处理中"))
    }

    /** 详情读取失败：保留列表那一句；收起再展开重取成功后换成新的一句。 */
    @Test
    fun failedDetailKeepsTheListSentenceUntilRetrySucceeds() {
        host.api.detailAnswers["PAYING"] = WithdrawRecordsVisualFixtures.failure()
        host.launch("paying")
        host.toggle("PAYING")
        assertTrue(drawn(), drawn().contains("支付宝处理中，到账后会通知你"))
        host.api.detailAnswers["PAYING"] = ok(with("paying", "sub_text_branch" to "paying_delayed"))
        host.toggle("PAYING")
        host.toggle("PAYING")
        assertTrue(drawn(), drawn().contains("到账有延迟，我们正在核实，结果会通知你"))
        host.assertCalls("listWithdrawals", "getWithdrawal", "getWithdrawal")
    }

    /** 换号之后，上一个账号迟到的详情不改当前账号的画面。 */
    @Test
    fun lateDetailOfThePreviousAccountIsNotShown() {
        val hold = CompletableDeferred<Unit>()
        host.api.detailHold = hold
        host.api.detailAnswers["PAYING"] = ok(with("paying", "sub_text_branch" to "paying_delayed"))
        host.launch("paying")
        host.toggle("PAYING")
        host.api.answer = ok(WithdrawRecordsVisualFixtures.page("empty"))
        rule.runOnIdle {
            host.env.epoch++
            host.controller.onSessionChanged()
            hold.complete(Unit)
        }
        rule.waitForIdle()
        rule.onNodeWithTag(WalletTags.RECORDS_EMPTY).assertExists()
        assertFalse(drawn(), drawn().contains("到账有延迟"))
        assertFalse(drawn(), drawn().contains("支付宝处理中"))
        assertTrue(
            host.controller.state.value.details
                .isEmpty(),
        )
    }

    /** 说明句带「可修改收款账号」但服务端没给 fail_action：不出按钮（按钮只看 fail_action）。 */
    @Test
    fun changeAccountButtonFollowsFailActionNotTheSentence() {
        open(with("failed", "fail_action" to null))
        assertTrue(drawn(), drawn().contains("可修改收款账号后重新提现"))
        rule.onNodeWithTag(WalletTags.RECORD_CHANGE_ACCOUNT).assertDoesNotExist()
    }

    /** 打款未成功而不知道有没有冻结：不说退回，也不说几天内不能提；金额、状态和【联系客服】照旧。明确没有冻结的照说退回。 */
    @Test
    fun unknownHoldDaysSaysNothingAboutReturnOrHold() {
        host.launch("empty")
        val base = JsonObject(with("failed_other", "sub_text_branch" to "failed_manual", "reason_code" to null))
        val id = WithdrawRecordsVisualFixtures.id("failed_other")
        val unknown =
            mapOf(
                "没给" to JsonObject(base - "hold_days"),
                "是字符串" to JsonObject(base + ("hold_days" to JsonPrimitive("7"))),
                "为 0" to JsonObject(base + ("hold_days" to JsonPrimitive(0))),
                "为负数" to JsonObject(base + ("hold_days" to JsonPrimitive(-1))),
            )
        val wrong = mutableListOf<String>()
        unknown.forEach { (how, item) ->
            show(item)
            listOf("收起", "展开").forEach { step ->
                val all = drawn() + spoken()
                listOf("未完成转账", "已退回", "核实期间", "暂不可提现").filter { it in all }.forEach { wrong += "$how $step：不应有「$it」" }
                listOf("提现 ¥10", "打款未成功").filter { it !in drawn() }.forEach { wrong += "$how $step：应有「$it」" }
                host.toggle(id)
            }
        }
        assertTrue(wrong.joinToString("\n", prefix = "${wrong.size} 处不对：\n"), wrong.isEmpty())
        show(JsonObject(base + ("hold_days" to JsonNull)))
        assertTrue(drawn(), "支付宝未完成转账；¥10 已退回可提现余额" in drawn())
        show(JsonObject(base + ("hold_days" to JsonPrimitive(7))))
        assertTrue(drawn(), "支付宝未完成转账；¥10 已退回可提现余额，核实期间 7 天内暂不可提现" in drawn())
    }

    /** 微信零钱等用户确认：说清截止时间；本页不出【修改收款账号】和【复制】。 */
    @Test
    fun wechatWaitingForConfirmationShowsTheDeadlineSentence() {
        open(
            with(
                "wechat",
                "status" to "PAYING",
                "fail_action" to null,
                "channel_state" to "wait_user_confirm",
                "confirm_deadline" to "2026-10-13T15:00:05+08:00",
                "sub_text_branch" to "wechat_wait_confirm",
            ),
        )
        assertTrue(drawn(), drawn().contains("请在 10-13 15:00 前到微信确认收款，逾期未确认会退回可提现余额"))
        listOf(WalletTags.RECORD_CHANGE_ACCOUNT, WalletTags.RECORD_COPY).forEach { rule.onNodeWithTag(it).assertDoesNotExist() }
    }

    // ------------------------------------------------------------------ 到账时间（WAL-34）

    @Test
    fun paidByApiShowsPaidAtToTheMinute() {
        val id = open(WithdrawRecordsVisualFixtures.detail("paid"))
        assertPaidAt(id, "2026-09-28 09:12")
    }

    @Test
    fun paidManuallyShowsPaidAtToTheMinute() {
        val id = open(WithdrawRecordsVisualFixtures.detail("manual"))
        assertPaidAt(id, "2026-10-12 10:20")
    }

    @Test
    fun paidAtOfLastYearKeepsTheFullYearInShanghaiTime() {
        host.launch("empty")
        show(with("paid", "paid_at" to "2025-12-31T16:30:00Z"))
        host.toggle(PAID)
        assertPaidAt(PAID, "2026-01-01 00:30")
        host.toggle(PAID)
        val old = JsonObject(with("paid", "paid_at" to "2025-12-31T15:59:00Z") + ("withdrawal_id" to JsonPrimitive("OLD")))
        show(old)
        host.toggle("OLD")
        assertPaidAt("OLD", "2025-12-31 23:59")
    }

    /** paid_at 为空、缺字段或读不懂：不出这一行，记录和说明句照常显示，不拿别的时间顶替。 */
    @Test
    fun paidWithoutUsablePaidAtHasNoRowButKeepsTheRecord() {
        host.launch("empty")
        val paid = WithdrawRecordsVisualFixtures.detail("paid")
        listOf(
            JsonObject(paid + ("paid_at" to JsonNull)),
            JsonObject(paid - "paid_at"),
            JsonObject(paid + ("paid_at" to JsonPrimitive("not-a-time"))),
            JsonObject(paid + ("paid_at" to JsonPrimitive(1_790_557_920))),
        ).forEach { item ->
            show(item)
            host.toggle(PAID)
            assertTrue(drawn(), drawn().contains("已转入支付宝 138****5678，到账 ¥5"))
            assertFalse(drawn(), drawn().contains(PAID_AT))
            host.toggle(PAID)
        }
    }

    /** 没到账的单即使带了 paid_at 也不写「到账时间」。 */
    @Test
    fun onlyPaidRecordsShowPaidAt() {
        host.launch("empty")
        listOf("pending", "approved", "paying", "rejected", "failed", "unknown").forEach { name ->
            show(with(name, "paid_at" to "2026-10-12T10:05:00+08:00"))
            host.toggle(WithdrawRecordsVisualFixtures.id(name))
            assertFalse("$name：${drawn()}", drawn().contains(PAID_AT))
            host.toggle(WithdrawRecordsVisualFixtures.id(name))
        }
    }

    // ------------------------------------------------------------------ 已到账的收起行（WAL-39）

    /** 收起只说「实际到账 …」，读屏同一句；「已转入… / 已通过…转入…」展开后才出。 */
    @Test
    fun collapsedPaidRowSaysOnlyTheArrivedAmount() {
        val expected =
            linkedMapOf(
                "paid" to ("实际到账 ¥5" to "已转入支付宝 138****5678，到账 ¥5"),
                "tax" to ("实际到账 ¥9.2" to "已转入支付宝 138****5678，到账 ¥9.2"),
                "manual" to ("实际到账 ¥10" to "已通过招商银行转入 尾号 1234，到账 ¥10"),
                "independent" to ("实际到账 ¥98.76" to "已转入支付宝 138****5678，到账 ¥98.76"),
            )
        host.launch("empty")
        val wrong = mutableListOf<String>()
        expected.forEach { (name, sentences) ->
            val (short, full) = sentences
            val id = WithdrawRecordsVisualFixtures.id(name)
            show(WithdrawRecordsVisualFixtures.detail(name))
            if (short !in drawn()) wrong += "$name 收起：没有「$short」，画出的是 ${drawn()}"
            if (short !in spoken()) wrong += "$name 收起读屏：没有「$short」"
            if (full in drawn() || full in spoken()) wrong += "$name 收起：不应出现「$full」"
            host.toggle(id)
            if (full !in drawn()) wrong += "$name 展开：没有「$full」"
            host.toggle(id)
        }
        assertTrue(wrong.joinToString("\n", prefix = "${wrong.size} 处不对：\n"), wrong.isEmpty())
    }

    /** 到账 0 元照写 ¥0，不当成缺失。 */
    @Test
    fun collapsedPaidRowWritesZeroArrival() {
        host.launch("empty")
        show(with("paid", "amount_fen" to 100L, "tax_fen" to 100L, "net_fen" to 0L))
        assertTrue(drawn(), drawn().contains("实际到账 ¥0"))
    }

    // ------------------------------------------------------------------ 已到账的客服说明（WAL-40）

    /** 两种已到账都写「对结果有疑问可以联系客服」；点一次只走一次客服出口，不多发请求。 */
    @Test
    fun paidRecordsOfferCustomerService() {
        host.launch("empty")
        listOf("paid", "manual").forEachIndexed { index, name ->
            val id = WithdrawRecordsVisualFixtures.id(name)
            show(WithdrawRecordsVisualFixtures.detail(name))
            host.toggle(id)
            assertTrue("$name：${drawn()}", drawn().contains("对结果有疑问可以联系客服"))
            val calls = host.api.calls.size
            rule.onNodeWithTag(WalletTags.RECORD_CS).performScrollTo().performClick()
            rule.waitForIdle()
            assertEquals(List(index + 1) { "WithdrawRecords" }, host.env.contacts)
            assertEquals("不多发请求", calls, host.api.calls.size)
            host.toggle(id)
        }
        assertTrue("不打开其他页", host.env.opened.isEmpty())
    }

    // ------------------------------------------------------------------ 工具

    /** 一张单：列表与详情同一份 JSON，按定位单打开并展开。 */
    private fun open(item: JsonObject): String {
        val id = item.getValue("withdrawal_id").jsonPrimitive.content
        host.api.answer = ok(WithdrawRecordsVisualFixtures.list(item))
        host.api.detailAnswers[id] = ok(item)
        host.launch(focus = id)
        assertTrue("前置：$id 已展开", id in host.controller.state.value.expanded)
        return id
    }

    /** 刷新成只有这一张单（列表与详情同一份 JSON），收起状态。 */
    private fun show(item: JsonObject) {
        host.api.detailAnswers[item.getValue("withdrawal_id").jsonPrimitive.content] = ok(item)
        host.refresh(ok(WithdrawRecordsVisualFixtures.list(item)))
        assertEquals("前置：记录没有被丢弃", 1, host.controller.state.value.items.size)
        assertTrue(
            "前置：收起",
            host.controller.state.value.expanded
                .isEmpty(),
        )
    }

    private fun ok(data: JsonObject) = WithdrawRecordsVisualFixtures.ok(data)

    private fun pending(vararg changes: Pair<String, Any?>) = with("pending", *changes)

    private fun with(
        name: String,
        vararg changes: Pair<String, Any?>,
    ): JsonObject = JsonObject(WithdrawRecordsVisualFixtures.detail(name) + changes.toMap().mapValues { json(it.value) })

    private fun json(value: Any?): JsonElement =
        when (value) {
            null -> JsonNull
            is Long -> JsonPrimitive(value)
            else -> JsonPrimitive(value.toString())
        }

    /** 画面上的全部文字，按出现顺序用「；」连起来：句子在分号处拆成两行画也认得出。 */
    private fun drawn(): String = rule.drawnTexts().joinToString("；")

    /** 收起行（整行一个按钮）的读屏描述。 */
    private fun spoken(): String =
        rule
            .onAllNodes(
                hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription),
            ).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            .joinToString("；")

    /** 明细里恰有一行「到账时间」，看到的和读到的是同一个时间，排在申请时间之后。 */
    private fun assertPaidAt(
        id: String,
        time: String,
    ) {
        val inside = hasAnyAncestor(hasTestTag(WalletTags.RECORD_DETAIL_PREFIX + id))
        val rows = rule.onAllNodes(hasContentDescription(PAID_AT + PriceTerms.SPOKEN_PAUSE + time) and inside, true).fetchSemanticsNodes()
        assertEquals("$id 恰有一行「$PAID_AT $time」，画出的是 ${drawn()}", 1, rows.size)
        assertTrue(drawn(), drawn().contains("$PAID_AT；$time"))
        assertTrue("排在申请时间之后：${drawn()}", drawn().indexOf(PAID_AT) > drawn().indexOf("申请时间"))
    }

    private companion object {
        const val PENDING = "PENDING"
        const val PAID = "PAID"
        const val PAID_AT = "到账时间"
    }
}
