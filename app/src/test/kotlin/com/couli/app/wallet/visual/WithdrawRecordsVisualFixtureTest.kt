package com.couli.app.wallet.visual

import com.couli.core.wallet.WalletDraftTexts
import com.couli.core.wallet.WalletJson
import com.couli.core.wallet.WithdrawalText
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class WithdrawRecordsVisualFixtureTest {
    @Test fun everyVisualPageStrictlyParsesWithoutDroppingRows() {
        WithdrawRecordsVisualFixtures.pages.forEach { (name, raw) ->
            val page = checkNotNull(WalletJson.withdrawalList(raw)) { name }
            assertEquals(name, 0, page.dropped)
            assertEquals(
                name,
                raw.jsonObject
                    .getValue("items")
                    .jsonArray.size,
                page.items.size,
            )
            assertEquals(
                name,
                page.items.size,
                page.items
                    .map { it.withdrawalId }
                    .distinct()
                    .size,
            )
        }
    }

    @Test fun detailsAreValidButNeverContainUncontractedProgressFields() {
        // needs_manual、auto_decision 只在服务端，契约不下发；其余进度字段契约必填，样例必须带全
        val forbidden = setOf("needs_manual", "auto_decision")
        val required =
            setOf("review_deadline", "executed_at", "first_attempt_at", "paid_at") +
                setOf("channel_state", "confirm_deadline", "sub_text_branch", "hold_days")
        WithdrawRecordsVisualFixtures.details.forEach { (name, raw) ->
            assertNotNull(name, WalletJson.withdrawalDetail(raw))
            assertFalse(name, raw.jsonObject.keys.any { it in forbidden })
            assertEquals(name, emptySet<String>(), required - raw.jsonObject.keys)
        }
    }

    @Test fun gw09ExistingBranchesHaveExplicitIndependentExpectations() {
        val expected =
            mapOf(
                "auto_review" to "预计几分钟内到账",
                "auto_waiting" to "预计几分钟内到账",
                "paying" to "支付宝处理中，到账后会通知你",
                "paid" to "已转入支付宝 138****5678，到账 ¥5",
                "manual" to "已通过招商银行转入 尾号 1234，到账 ¥10",
                "failed_other" to "收款渠道未能完成这笔转账；¥10 已退回可提现余额",
            )
        expected.forEach { (name, line) ->
            val item = checkNotNull(WalletJson.withdrawalDetail(WithdrawRecordsVisualFixtures.detail(name)))
            assertEquals(name, line, WithdrawalText.render(WithdrawalText.of(item, null), WalletDraftTexts).first())
        }
    }
}
