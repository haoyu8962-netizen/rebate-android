package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliFormat
import com.couli.core.wallet.WalletDraftTexts
import com.couli.core.wallet.WithdrawalText
import com.couli.feature.wallet.WalletTags
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawRecordsVisualMoneyTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawRecordsVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun fundsServerAmountsRemainIndependentEvenWhenArithmeticDoesNotBalance() {
        host.hidden = true
        host.launch("independent", focus = "INDEPENDENT")
        // 申请金额只在卡头，画面和读屏各一次；明细不重复（提现记录规格 §2）
        assertEquals(1, rule.drawnTexts().count { it.contains(CouliFormat.money(12345)) })
        assertEquals(1, rule.onAllNodes(hasContentDescription("提现 ¥123.45", substring = true)).fetchSemanticsNodes().size)
        val amounts = listOf("手续费" to 123L, "代扣个税" to 456L, "实际到账" to 9876L)
        amounts.forEach { (label, value) ->
            listOf(false, true).forEach { unmerged ->
                val description = label + com.couli.core.designsystem.PriceTerms.SPOKEN_PAUSE + CouliFormat.moneySpoken(value)
                assertEquals(
                    "每项金额独立读法：$description",
                    1,
                    rule.onAllNodes(hasContentDescription(description), unmerged).fetchSemanticsNodes().size,
                )
            }
            assertTrue(rule.drawnTexts().contains(CouliFormat.money(value)))
        }
        assertFalse("记录页不跟钱包金额遮罩", rule.drawnTexts().contains("****"))
        assertFalse("不可用申请额减费税推算", rule.drawnTexts().contains(CouliFormat.money(12345 - 123 - 456)))
        host.assertCalls("listWithdrawals", "getWithdrawal")
    }

    @Test fun fundsNullMissingAndStringMoneyKeepTheRecordWithoutZeroFilling() {
        host.launch("empty")
        listOf("amount_fen", "fee_fen", "tax_fen", "net_fen").forEach { field ->
            val good = WithdrawRecordsVisualFixtures.detail("independent")
            listOf(
                JsonObject(good - field),
                JsonObject(good + (field to JsonNull)),
                JsonObject(good + (field to JsonPrimitive("123"))),
            ).forEach { bad ->
                host.refresh(WithdrawRecordsVisualFixtures.ok(WithdrawRecordsVisualFixtures.list(bad)))
                assertEquals(
                    "$field 取不到，记录仍在",
                    listOf("INDEPENDENT"),
                    host.controller.state.value.items
                        .map { it.withdrawalId },
                )
                rule.record("INDEPENDENT").assertIsDisplayed()
                rule.onNodeWithTag(WalletTags.RECORDS_EMPTY).assertDoesNotExist()
                assertTrue("$field 不补 0，也不把字符串当金额", rule.drawnTexts().none { it.contains("¥0") || it.contains("¥1.23") })
            }
        }
        assertEquals(13, host.api.calls.size)
    }

    /** 详情比列表新：详情里取不到的到账金额写「—」，不拿列表里的数补；交易流水号照详情给的显示。 */
    @Test fun fundsDetailMissingMoneyIsNotFilledFromTheList() {
        val bad = JsonObject(WithdrawRecordsVisualFixtures.detail("independent") + ("net_fen" to JsonNull))
        host.api.detailAnswers["INDEPENDENT"] = WithdrawRecordsVisualFixtures.ok(bad)
        host.launch("independent")
        assertTrue("前置：列表给了到账金额", rule.drawnTexts().contains("实际到账 ¥98.76"))
        host.toggle("INDEPENDENT")
        val description = "实际到账" + com.couli.core.designsystem.PriceTerms.SPOKEN_PAUSE + "暂时取不到"
        assertEquals(1, rule.onAllNodes(hasContentDescription(description), true).fetchSemanticsNodes().size)
        assertTrue(rule.drawnTexts().contains("—"))
        assertTrue(rule.drawnTexts().none { it.contains("¥98.76") || it == "¥0" })
        rule.onNodeWithTag(WalletTags.RECORD_COPY).assertExists()
        host.assertCalls("listWithdrawals", "getWithdrawal")
    }

    /** 详情读不懂（没有交易流水号这一必填项）：保留列表的内容，不编流水号。 */
    @Test fun fundsMalformedDetailRetainsSummaryAndDoesNotInventTradeNumber() {
        val bad = JsonObject(WithdrawRecordsVisualFixtures.detail("paid") - "channel_order_id")
        host.api.detailAnswers["PAID"] = WithdrawRecordsVisualFixtures.ok(bad)
        host.launch("paid")
        host.toggle("PAID")
        assertTrue(rule.drawnTexts().contains("提现 ¥5"))
        assertTrue(
            host.controller.state.value.details
                .isEmpty(),
        )
        rule.onNodeWithTag(WalletTags.RECORD_COPY).assertDoesNotExist()
        assertTrue(rule.drawnTexts().none { it == "¥0.00" })
        host.assertCalls("listWithdrawals", "getWithdrawal")
    }

    @Test fun w32TaxHiddenWhenZeroAndPreservedInCompleteSpokenCollapsedNameWhenPositive() {
        host.launch("tax")
        val line = "已代扣个税 ¥0.8"
        assertFalse("收起只绘制首句", rule.drawnTexts().contains(line))
        assertEquals(1, rule.onAllNodes(hasContentDescription(line, substring = true)).fetchSemanticsNodes().size)
        host.toggle("TAX")
        rule.recordText(line, "TAX").assertIsDisplayed()
        host.refresh(WithdrawRecordsVisualFixtures.ok(WithdrawRecordsVisualFixtures.page("paid")))
        host.toggle("PAID")
        rule.onNodeWithText("代扣个税", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun w32AndW34ExistingDictionaryBranchesSurviveVisualChange() {
        host.launch("empty")
        val cases = listOf("auto_deciding", "auto_waiting", "approved", "paying", "failed_other", "manual", "paid", "reject_user_request")
        cases.forEach { name ->
            host.refresh(WithdrawRecordsVisualFixtures.ok(WithdrawRecordsVisualFixtures.page(name)))
            val item =
                host.controller.state.value.items
                    .single()
            val lines =
                WithdrawalText.render(
                    WithdrawalText.of(item, null, WalletDraftTexts, WithdrawRecordsVisualFixtures.now),
                    WalletDraftTexts,
                )
            // 已到账的收起行只写实际到账，「已转入…」留到展开后（提现记录规格 §2）
            val expected =
                if (WithdrawalText.isPaid(item.status)) {
                    listOf("实际到账 " + CouliFormat.money(WithdrawRecordsVisualFixtures.fen(name, "net_fen"))) + lines.drop(1)
                } else {
                    lines
                }
            expected.forEach { line ->
                assertEquals(
                    "全文仍在行的读屏名：$name",
                    1,
                    rule.onAllNodes(hasContentDescription(line, substring = true)).fetchSemanticsNodes().size,
                )
            }
            rule.recordText(expected.first(), item.withdrawalId).assertIsDisplayed()
        }
    }

    @Test fun w33UnknownStatusAndWechatNeverExposeActionsOrInventProgress() {
        host.launch("empty")
        listOf("unknown", "wechat").forEach { name ->
            host.refresh(WithdrawRecordsVisualFixtures.ok(WithdrawRecordsVisualFixtures.page(name)))
            host.toggle(WithdrawRecordsVisualFixtures.id(name))
            listOf(WalletTags.RECORD_COPY, WalletTags.RECORD_CHANGE_ACCOUNT, WalletTags.RECORD_CS).forEach {
                rule.onNodeWithTag(it).assertDoesNotExist()
            }
            val all = rule.drawnTexts().joinToString(" ")
            listOf("到账时间", "7 天", "审核时间较长", "到账有延迟", "去微信确认收款").forEach { assertFalse(all.contains(it)) }
        }
        assertTrue(host.env.opened.isEmpty())
        assertTrue(host.env.contacts.isEmpty())
        assertTrue(host.env.copies.isEmpty())
    }

    @Test fun w33PendingAndPaidDoNotInventDeadlineOrPaidAt() {
        // 服务端没给时间点就不写，不用申请时间或审核时效推算
        val pending = JsonObject(WithdrawRecordsVisualFixtures.detail("pending") + ("review_deadline" to JsonNull))
        val paid = JsonObject(WithdrawRecordsVisualFixtures.detail("paid") + ("paid_at" to JsonNull))
        host.api.answer = WithdrawRecordsVisualFixtures.ok(WithdrawRecordsVisualFixtures.list(pending))
        host.api.detailAnswers["PENDING"] = WithdrawRecordsVisualFixtures.ok(pending)
        host.api.detailAnswers["PAID"] = WithdrawRecordsVisualFixtures.ok(paid)
        host.launch(focus = "PENDING")
        assertTrue(rule.drawnTexts().none { it.contains("前完成审核") })
        host.refresh(WithdrawRecordsVisualFixtures.ok(WithdrawRecordsVisualFixtures.list(paid)))
        host.toggle("PAID")
        rule.onNodeWithText("到账时间", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(rule.drawnTexts().none { it.contains("09-28 09:12") })
    }
}
