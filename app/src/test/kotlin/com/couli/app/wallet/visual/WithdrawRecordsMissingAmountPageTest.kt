package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.PriceTerms
import com.couli.core.wallet.WalletRoutes
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonArray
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
 * 提现记录里有金额取不到时，用户看到和听到什么（真实页面与控制器，只换网络）。没给、为 null、字符串、小数都算取不到；0 不算。
 * 依据：提现记录规格 §1「金额取不到」、§2 详情、§4 getWithdrawal，BR-TEXT-10 细则「金额缺失」、BR-TEXT-12。
 * 样例 independent 的四个金额互相对不上账，任何相减、相加得出的数都能认出来。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawRecordsMissingAmountPageTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawRecordsVisualTestHost(rule) }

    @After fun close() = host.close()

    // ------------------------------------------------------------------ 缺一个

    /** 收起行：缺申请金额，卡头写「—」；缺到账金额，「实际到账 …」整句不出；其余金额照写。 */
    @Test
    fun collapsedRowShowsADashOnlyForTheMissingAmount() {
        host.launch("empty")
        val wrong = mutableListOf<String>()
        eachMissing { field, how, item ->
            show(item)
            val case = "$field $how"
            wrong += guesses(case, field)
            if (APPLIED !in drawn() && field != "amount_fen") wrong += "$case：申请金额应照写，画出的是 ${drawn()}"
            if ("实际到账 $NET" !in drawn() && field != "net_fen") wrong += "$case：实际到账应照写，画出的是 ${drawn()}"
            if (field == "amount_fen") {
                if (DASH !in drawn()) wrong += "$case：卡头没有「$DASH」，画出的是 ${drawn()}"
                if (UNAVAILABLE !in spoken()) wrong += "$case：读屏没有「$UNAVAILABLE」，读的是 ${spoken()}"
            }
            if (field == "net_fen" &&
                listOf("实际到账", "已转入").any { it in drawn() + spoken() }
            ) {
                wrong += "$case：到账一句应整句不出，是 ${drawn()} ${spoken()}"
            }
            if (field == "tax_fen" && "已代扣个税" in spoken()) wrong += "$case：代扣个税一句应整句不出"
        }
        assertNone(wrong)
    }

    /** 展开的明细：缺哪一项，哪一项的值是「—」、读「暂时取不到」；另外几项照写，要用这个金额的句子不出。 */
    @Test
    fun expandedDetailShowsADashOnlyForTheMissingAmount() {
        host.launch("empty")
        val wrong = mutableListOf<String>()
        eachMissing { field, how, item ->
            show(item)
            host.toggle(ID)
            val case = "$field $how"
            wrong += guesses(case, field)
            ROWS.forEach { (rowField, label, fen) ->
                val missing = rowField == field
                val value = if (missing) UNAVAILABLE else CouliFormat.moneySpoken(fen)
                if (rowsReading(label, value) != 1) wrong += "$case：应有一行「$label，$value」，读的是 ${spoken()}"
                val shownValue = if (missing) DASH else CouliFormat.money(fen)
                if ("$label；$shownValue" !in drawn()) wrong += "$case：应画「$label $shownValue」，画出的是 ${drawn()}"
            }
            if ((APPLIED in drawn()) == (field == "amount_fen")) wrong += "$case：卡头申请金额不对，画出的是 ${drawn()}"
            if (("已转入" in drawn()) == (field == "net_fen")) wrong += "$case：「已转入…」只在有到账金额时写，画出的是 ${drawn()}"
            if (("已代扣个税" in drawn()) == (field == "tax_fen")) wrong += "$case：「已代扣个税…」只在有这个金额时写，画出的是 ${drawn()}"
            host.toggle(ID)
        }
        assertNone(wrong)
    }

    /** 还没到账的单缺到账金额：「预计到账」一行写「—」。 */
    @Test
    fun expectedArrivalReadsAsUnavailableWhilePaying() {
        host.launch("empty")
        show(JsonObject(WithdrawRecordsVisualFixtures.detail("paying") - "net_fen"))
        host.toggle("PAYING")
        assertEquals(spoken(), 1, rowsReading("预计到账", UNAVAILABLE, "PAYING"))
        assertTrue(drawn(), "预计到账；$DASH" in drawn())
        assertTrue("说明句不用到账金额，照写：${drawn()}", "支付宝处理中，到账后会通知你" in drawn())
    }

    /** 不知道金额就不说「已退回」「已冻结」；状态、不带金额的句子和【修改收款账号】照旧。 */
    @Test
    fun sentencesNeedingTheAppliedAmountDisappearAsAWhole() {
        host.launch("empty")
        val expected =
            linkedMapOf(
                "rejected" to ("未通过" to null),
                "failed_other" to ("打款未成功" to null),
                "pending" to ("审核中" to "预计 10-15 10:00 前完成审核"),
                "reject_negative_balance" to ("未通过" to "抵扣后的余额以钱包显示为准"),
                "failed" to ("打款未成功" to null),
            )
        expected.forEach { (name, texts) ->
            show(JsonObject(WithdrawRecordsVisualFixtures.detail(name) + ("amount_fen" to JsonNull)))
            listOf("收起", "展开").forEach { step ->
                val all = drawn() + spoken()
                listOf("已退回", "已冻结", "重新提现", "null", "{").forEach { assertFalse("$name $step 不应有「$it」：$all", it in all) }
                assertTrue("$name $step 有状态：$all", texts.first in drawn())
                texts.second?.let { assertTrue("$name $step 照写「$it」：$all", it in drawn()) }
                if (step == "收起") host.toggle(WithdrawRecordsVisualFixtures.id(name))
            }
            if (name != "failed") host.toggle(WithdrawRecordsVisualFixtures.id(name))
        }
        rule.onNodeWithTag(WalletTags.RECORD_CHANGE_ACCOUNT).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf(WalletRoutes.PAYOUT_ACCOUNT), host.env.opened.map { it.first })
    }

    // ------------------------------------------------------------------ 四个都缺

    /** 收起行：这一笔的金额换成「加载失败」和【重试】，别的记录不受影响；重试只重取这一笔。 */
    @Test
    fun collapsedRowWithNoAmountsOffersRetryForThatRecordOnly() {
        val others = WithdrawRecordsVisualFixtures.detail("paying")
        host.api.answer = ok(JsonObject(mapOf("items" to JsonArray(listOf(noAmounts(), others)), "next_cursor" to JsonNull)))
        host.launch()
        rule.onNodeWithTag(WalletTags.RECORDS_EMPTY).assertDoesNotExist()
        rule.record(ID).assertIsDisplayed()
        rule.recordText(LOAD_FAILED, ID).assertIsDisplayed()
        rule.recordText(LOAD_FAILED, "PAYING").assertDoesNotExist()
        assertFalse(drawn(), ZERO.containsMatchIn(drawn()))
        assertTrue("另一笔照写：${drawn()}", "提现 ¥10" in drawn())

        host.api.detailAnswers[ID] = ok(good())
        retry().performClick()
        rule.waitForIdle()
        host.assertCalls("listWithdrawals", "getWithdrawal")
        assertEquals(
            ID,
            host.api.calls
                .last()
                .pathParams["withdrawal_id"],
        )
        rule.recordText(LOAD_FAILED, ID).assertDoesNotExist()
        assertTrue(drawn(), "提现 $APPLIED" in drawn())
        assertTrue("另一笔照写：${drawn()}", "提现 ¥10" in drawn())
    }

    /** 展开：明细里的四个金额换成「加载失败」和【重试】，状态、账号、申请时间还在；重取成功后金额回来。 */
    @Test
    fun expandedRecordWithNoAmountsOffersRetryAndRecovers() {
        openByLink(noAmounts())
        rule.recordText(LOAD_FAILED, ID).assertIsDisplayed()
        listOf("手续费", "代扣个税", "实际到账").forEach { rule.recordText(it, ID).assertDoesNotExist() }
        assertFalse(drawn(), "¥" in drawn())
        listOf("已到账", "支付宝 138****5678", "申请时间").forEach { assertTrue("$it 还在：${drawn()}", it in drawn()) }

        host.api.detailAnswers[ID] = ok(good())
        retry().performScrollTo().performClick()
        rule.waitForIdle()
        host.assertCalls("listWithdrawals", "getWithdrawal", "getWithdrawal")
        assertEquals(
            ID,
            host.api.calls
                .last()
                .pathParams["withdrawal_id"],
        )
        rule.recordText(LOAD_FAILED, ID).assertDoesNotExist()
        assertTrue(drawn(), "提现 $APPLIED" in drawn())
        ROWS.forEach { (_, label, fen) -> assertEquals(label, 1, rowsReading(label, CouliFormat.moneySpoken(fen))) }
    }

    /** 重试又失败、或回来的仍没有金额：记录和【重试】都还在，可以再试。 */
    @Test
    fun retryThatDoesNotHelpKeepsTheRecordAndTheButton() {
        openByLink(noAmounts())
        listOf(WithdrawRecordsVisualFixtures.failure(), ok(noAmounts())).forEachIndexed { index, answer ->
            host.api.detailAnswers[ID] = answer
            retry().performScrollTo().performClick()
            rule.waitForIdle()
            assertEquals("每点一次只取一次", index + 3, host.api.calls.size)
            rule.recordText(LOAD_FAILED, ID).assertIsDisplayed()
            rule.onNodeWithTag(WalletTags.RECORDS_EMPTY).assertDoesNotExist()
        }
        host.api.detailAnswers[ID] = ok(good())
        retry().performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(drawn(), "提现 $APPLIED" in drawn())
    }

    /** 上一次还没回来时连点，只有一个请求；回来后金额显示。 */
    @Test
    fun repeatedTapsWhileLoadingSendOneRequest() {
        openByLink(noAmounts())
        val calls = host.api.calls.size
        val hold = CompletableDeferred<Unit>()
        host.api.detailHold = hold
        host.api.detailAnswers[ID] = ok(good())
        repeat(3) { retry().performScrollTo().performClick() }
        rule.waitForIdle()
        assertEquals(calls + 1, host.api.calls.size)
        rule.recordText(LOAD_FAILED, ID).assertIsDisplayed()
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        assertTrue(drawn(), "提现 $APPLIED" in drawn())
    }

    /** 登录身份已经换了，旧画面上的【重试】不再发请求。 */
    @Test
    fun retryOnAScreenOfThePreviousSessionSendsNothing() {
        openByLink(noAmounts())
        val calls = host.api.calls.size
        rule.runOnIdle { host.env.epoch++ }
        retry().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(calls, host.api.calls.size)
    }

    /** 只剩一个金额时不算整块失败：有的照写，缺的写「—」。 */
    @Test
    fun oneRemainingAmountIsStillShownWithoutLoadFailed() {
        host.launch("empty")
        FIELDS.forEach { kept ->
            show(JsonObject(good() - (FIELDS - kept).toSet()))
            host.toggle(ID)
            assertFalse("只剩 $kept：${drawn()}", LOAD_FAILED in drawn())
            val money =
                CouliFormat.money(
                    good()
                        .getValue(kept)
                        .jsonPrimitive.content
                        .toLong(),
                )
            assertTrue("只剩 $kept，$money 照写：${drawn()}", money in drawn())
            assertTrue("只剩 $kept，缺的写「$DASH」：${drawn()}", DASH in drawn())
            host.toggle(ID)
        }
    }

    /** 0 是确实为 0：照写 ¥0，不写「—」，也不算加载失败。 */
    @Test
    fun zeroIsAnAmountNotAMissingOne() {
        host.launch("empty")
        show(JsonObject(good() + FIELDS.associateWith { JsonPrimitive(0) }))
        host.toggle(ID)
        assertTrue(drawn(), "提现 ¥0" in drawn())
        assertTrue(drawn(), "实际到账；¥0" in drawn())
        listOf(DASH, LOAD_FAILED).forEach { assertFalse(drawn(), it in drawn()) }
    }

    // ------------------------------------------------------------------ 工具

    private fun eachMissing(check: (field: String, how: String, item: JsonObject) -> Unit) =
        FIELDS.forEach { field ->
            check(field, "没给", JsonObject(good() - field))
            BAD.forEach { (how, value) -> check(field, how, JsonObject(good() + (field to value))) }
        }

    /** 四个金额各用一种取不到的样子。 */
    private fun noAmounts(): JsonObject =
        JsonObject(good() - "amount_fen" + FIELDS.drop(1).zip(BAD.values).associate { (field, value) -> field to value })

    /** 不该出现的数：缺失当 0、由另外几项推出来的数、把「—」念出来。 */
    private fun guesses(
        case: String,
        field: String,
    ): List<String> {
        val all = drawn() + spoken()
        return listOfNotNull(
            "$case：不补 0，是 $all".takeIf { ZERO.containsMatchIn(all) },
            "$case：不推算出 ${DERIVED[field]}，是 $all".takeIf { DERIVED.getValue(field) in all },
            "$case：「$DASH」不带「¥」，是 $all".takeIf { "¥$DASH" in all },
            "$case：读屏不念「$DASH」，是 ${spoken()}".takeIf { DASH in spoken() || silentDash() },
            "$case：只缺一个不算加载失败".takeIf { LOAD_FAILED in all },
        )
    }

    /** 有「—」却没有另给读屏说法的元素。 */
    private fun silentDash(): Boolean =
        rule.onAllNodes(hasText(DASH, substring = true)).fetchSemanticsNodes().any {
            it.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .none { said -> UNAVAILABLE in said }
        }

    private fun retry(): SemanticsNodeInteraction =
        rule.onNode(hasText("重试") and hasClickAction() and hasAnyAncestor(hasTestTag(WalletTags.RECORD_PREFIX + ID)))

    /** 明细里读作「[label]，[value]」的行数。 */
    private fun rowsReading(
        label: String,
        value: String,
        id: String = ID,
    ): Int {
        val inside = hasAnyAncestor(hasTestTag(WalletTags.RECORD_DETAIL_PREFIX + id))
        return rule.onAllNodes(hasContentDescription(label + PriceTerms.SPOKEN_PAUSE + value) and inside, true).fetchSemanticsNodes().size
    }

    /** 按 withdrawal_id 打开这一张单（自动展开）；列表与详情同一份。 */
    private fun openByLink(item: JsonObject) {
        host.api.answer = ok(WithdrawRecordsVisualFixtures.list(item))
        host.api.detailAnswers[ID] = ok(item)
        host.launch(focus = ID)
        rule.onNodeWithTag(WalletTags.RECORDS_EMPTY).assertDoesNotExist()
        rule.record(ID).assertIsDisplayed()
    }

    /** 刷新成只有这一张单（列表与详情同一份），收起状态；记录必须在，页面不能落到「还没有提现记录」。 */
    private fun show(item: JsonObject) {
        val id = item.getValue("withdrawal_id").jsonPrimitive.content
        host.api.detailAnswers[id] = ok(item)
        host.refresh(ok(WithdrawRecordsVisualFixtures.list(item)))
        listOf("还没有提现记录", "去提现").forEach { assertFalse("有一笔记录时不出「$it」：${drawn()}", it in drawn()) }
        rule.record(id).assertIsDisplayed()
    }

    private fun good() = WithdrawRecordsVisualFixtures.detail("independent")

    private fun ok(data: JsonObject) = WithdrawRecordsVisualFixtures.ok(data)

    private fun assertNone(wrong: List<String>) = assertTrue(wrong.joinToString("\n", prefix = "${wrong.size} 处不对：\n"), wrong.isEmpty())

    private fun drawn(): String = rule.drawnTexts().joinToString("；")

    private fun spoken(): String =
        rule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            .joinToString("；")

    private companion object {
        const val ID = "INDEPENDENT"
        const val DASH = "—"
        const val UNAVAILABLE = "暂时取不到"
        const val LOAD_FAILED = "加载失败"
        const val APPLIED = "¥123.45"
        const val NET = "¥98.76"
        val ZERO = Regex("¥0(?![.0-9])|(?<![.0-9])0 元")
        val FIELDS = listOf("amount_fen", "fee_fen", "tax_fen", "net_fen")
        val ROWS = listOf(Triple("fee_fen", "手续费", 123L), Triple("tax_fen", "代扣个税", 456L), Triple("net_fen", "实际到账", 9876L))
        val BAD: Map<String, JsonElement> =
            linkedMapOf("为 null" to JsonNull, "是字符串" to JsonPrimitive("123"), "是小数" to JsonPrimitive(12.5))

        /** 由另外三项算出来的数。 */
        val DERIVED = mapOf("amount_fen" to "104.55", "fee_fen" to "20.13", "tax_fen" to "23.46", "net_fen" to "117.66")
    }
}
