package com.couli.core.wallet

import com.couli.core.wallet.WithdrawBlockGuide.Exit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「现在不能提」的去处（BR-TEXT-14 表 B 30303 两行、表 C withdraw.go_* 一行）：哪个原因去哪、按钮取哪个键。 */
class WithdrawBlockGuideExitTest {
    @Test fun prerequisitesOpenTheirOwnPages() {
        listOf(
            Triple(30304, WalletRoutes.REAL_NAME, "withdraw.go_real_name"),
            Triple(30305, WalletRoutes.PAYOUT_ACCOUNT, "withdraw.go_payout_account"),
            Triple(30307, WalletRoutes.PAYOUT_ACCOUNT, "withdraw_detail.change_account"),
            Triple(30308, WalletRoutes.PAYOUT_ACCOUNT, "withdraw.go_payout_account"),
            Triple(10004, WalletRoutes.LABOR_AGREEMENT, "withdraw.go_labor_agreement"),
        ).forEach { (code, route, key) ->
            val view = WithdrawBlockGuide.view(code, null)
            assertEquals("$code", listOf(Exit.ROUTE, route, key), listOf(view.exit, view.route, view.buttonKey))
            assertTrue("$key 有文字", WalletDraftTexts.text(key).isNotBlank())
        }
    }

    @Test fun onlyTwoConditionReasonsHaveAnExit() {
        val frozen = WithdrawBlockGuide.view(30303, "account_frozen")
        assertEquals(Exit.CUSTOMER_SERVICE to "联系客服", frozen.exit to WalletDraftTexts.text(frozen.buttonKey.orEmpty()))
        val purchase = WithdrawBlockGuide.view(30303, "self_purchase_required")
        assertEquals(Exit.HOME to "去首页逛逛", purchase.exit to WalletDraftTexts.text(purchase.buttonKey.orEmpty()))
        listOf(null, "", "below_min", "daily_count", "ACCOUNT_FROZEN", "not_in_contract").forEach {
            val view = WithdrawBlockGuide.view(30303, it)
            assertEquals("$it", Exit.NONE, view.exit)
            assertNull("$it", view.buttonKey)
        }
    }

    @Test fun plainNoticesAndUnknownCodesHaveNoExit() {
        listOf(null, 30301, 30302, 30306, 30309, 10006, 44001, 39999).forEach {
            val view = WithdrawBlockGuide.view(it, "account_frozen")
            assertEquals("$it", Exit.NONE, view.exit)
            assertNull("$it", view.buttonKey)
        }
    }

    @Test fun theManualEntryAfterSubmitNamesTheMismatch() {
        assertEquals("withdraw_detail.change_account", WithdrawBlockGuide.entryLabelKey(WalletRoutes.PAYOUT_ACCOUNT, "error.30307"))
        assertEquals("withdraw.go_payout_account", WithdrawBlockGuide.entryLabelKey(WalletRoutes.PAYOUT_ACCOUNT, "error.30305"))
        assertEquals("withdraw.go_payout_account", WithdrawBlockGuide.entryLabelKey(WalletRoutes.PAYOUT_ACCOUNT, null))
        assertNull(WithdrawBlockGuide.entryLabelKey(WalletRoutes.LOGIN, null))
    }
}
