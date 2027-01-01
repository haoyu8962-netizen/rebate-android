package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.wallet.WalletTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 收款账号页保存银行卡得到 5xxxx 时用户看到的句子（BR-TEXT-14 表 B 50301.bank_vendor、表 A）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PayoutVendorErrorTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PayoutIdentityVisualHost(rule) }

    @After fun close() = host.close()

    @Test fun bankVendorUnavailableNamesTheVendorAndTheNextSaveIsANewRequest() {
        saveBankCard(BANK_VENDOR)
        assertEquals("银行卡核验服务不可用的那一句", 1, inPage("银行卡核验服务暂时不可用，请稍后再试"))
        assertEquals("附 trace_id 后 6 位", 1, inPage("abc123"))
        assertEquals("不说「维护中」", 0, inPage("维护中"))
        rule.onNodeWithTag(WalletTags.PAYOUT_SAVE).performClick()
        rule.waitForIdle()
        val saves = host.api.calls.filter { it.operationId == "savePayoutAccount" }
        assertEquals("用户再点才发第 2 次", 2, saves.size)
        assertEquals("已填内容保留", saves[0].body, saves[1].body)
        assertNotEquals("50301 是终态：下次用新键", saves[0].idempotencyKey, saves[1].idempotencyKey)
        assertEquals("不出栈", 0, host.backs)
    }

    @Test fun timeoutKeepsTheGenericSentence() {
        saveBankCard(TIMEOUT)
        assertEquals("50401 按表 A", 1, inPage("出了点问题，请稍后再试（abc123）"))
        assertEquals("不说银行卡核验服务", 0, inPage("银行卡核验服务"))
    }

    private fun saveBankCard(code: Int) {
        host.api.payout = PayoutIdentityVisualFixtures.ok()
        host.api.write = WithdrawVisualFixtures.failure(code)
        host.launch(PayoutIdentityPage.PAYOUT)
        rule.onNodeWithTag(WalletTags.PAYOUT_METHOD_BANK).performScrollTo().performClick()
        host.type(WalletTags.PAYOUT_CARD, "6222 0000 0000 0009")
        host.type(WalletTags.PAYOUT_BANK_NAME, "示例银行")
        host.type(WalletTags.PAYOUT_PAYEE, "测试三")
        rule.onNodeWithTag(WalletTags.PAYOUT_SAVE).performClick()
        rule.waitForIdle()
        assertTrue("前提：保存已发出", host.api.calls.any { it.operationId == "savePayoutAccount" })
    }

    private fun inPage(text: String): Int =
        rule
            .onAllNodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag(WalletTags.PAYOUT_PAGE)), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .size

    private companion object {
        const val BANK_VENDOR = 50301
        const val TIMEOUT = 50401
    }
}
