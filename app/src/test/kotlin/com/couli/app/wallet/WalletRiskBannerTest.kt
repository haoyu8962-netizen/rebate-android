package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.wallet.AccountRisk
import com.couli.core.wallet.WalletDraftTexts
import com.couli.core.wallet.WalletTexts
import com.couli.feature.wallet.FormOwner
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 钱包页「提现已暂停」提示条（BR-TEXT-01、BR-TEXT-14 表 C wallet.risk_paused.sub、BR-TEXT-23 细则；规格 app-wallet §2、§4）：
 * 摘要的 risk_paused_reason 只决定有没有这一条；原因、到期时间与能不能点按 getMe 的账号风控状态。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletRiskBannerTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WalletVisualTestHost(rule) }

    @After fun close() = host.close()

    private val sub get() = WalletDraftTexts.text("wallet.risk_paused.sub")

    private fun banner() = rule.walletTag(WalletTags.WALLET_RISK)

    private fun assertOpensNotice() {
        assertEquals("第二行", 1, rule.walletTextCount(sub))
        banner().performClick()
        rule.waitForIdle()
        assertEquals(listOf("RiskNotice" to JsonObject(emptyMap())), host.env.opened)
    }

    private fun assertPlainAndNotTappable() {
        rule.walletText(PAUSED).assertExists()
        assertEquals("不显示第二行", 0, rule.walletTextCount(sub))
        assertTrue("不可点", SemanticsActions.OnClick !in banner().fetchSemanticsNode().config)
        banner().performClick()
        rule.waitForIdle()
        assertTrue(host.env.opened.isEmpty())
    }

    @Test fun frozenAccountShowsReasonAndExpiryAndOpensTheNotice() {
        host.env.risk = { AccountRisk("frozen", "abnormal_trade", "2026-11-15T00:00:00+08:00") }
        host.launch("risk")
        rule.walletText("提现已暂停：异常交易，预计 11-15 00:00 恢复").assertExists()
        assertOpensNotice()
        rule.walletTag(WalletTags.WALLET_WITHDRAW).assertIsEnabled()
    }

    @Test fun frozenAccountWithoutExpiryShowsOnlyTheReason() {
        host.env.risk = { AccountRisk("frozen", "account_security") }
        host.launch("risk")
        rule.walletText("提现已暂停：账户安全核验").assertExists()
        assertEquals(0, rule.walletTextCount("恢复"))
        assertOpensNotice()
    }

    @Test fun unknownCategoryShowsNoCodeButTheFrozenNoticeStillOpens() {
        host.env.risk = { AccountRisk("frozen", "fixture_unlisted_category") }
        host.launch("risk")
        rule.walletText(PAUSED).assertExists()
        assertEquals("不显示编码", 0, rule.walletTextCount("fixture_"))
        assertOpensNotice()
    }

    @Test fun pauseFromAWithdrawHoldIsPlainAndNotTappable() {
        host.env.risk = { AccountRisk("normal") }
        host.launch("risk")
        assertPlainAndNotTappable()
    }

    @Test fun unreadAccountRiskFallsBackToThePlainSentence() {
        host.env.risk = { null }
        host.launch("risk")
        assertPlainAndNotTappable()
        assertEquals("不显示摘要里的编码", 0, rule.walletTextCount("fixture_"))
    }

    @Test fun noPauseMeansNoBannerAndNoAccountRead() {
        host.env.risk = { AccountRisk("frozen", "abnormal_trade") }
        host.launch()
        banner().assertDoesNotExist()
        assertTrue("没有暂停时不读账号风控状态", host.env.riskReads.isEmpty())
        host.assertSummaryReads(1)
    }

    @Test fun plainSentenceShowsWhileTheReasonIsStillLoading() {
        val held = CompletableDeferred<AccountRisk?>()
        host.env.risk = { held.await() }
        host.launch("risk")
        rule.walletText(PAUSED).assertExists()
        assertEquals("只读这个账号自己的状态", listOf(FormOwner("wallet-visual-user", 1L)), host.env.riskReads.toList())
        rule.runOnIdle { held.complete(AccountRisk("frozen", "fraud_invite")) }
        rule.waitForIdle()
        rule.walletText("提现已暂停：异常邀请行为").assertExists()
    }

    /** 刷新后账号已经不是冻结、暂停还在（提现冻结记录）：原因和点击都跟着新的状态走。 */
    @Test fun refreshFollowsTheNewAccountRisk() {
        host.env.risk = { AccountRisk("frozen", "abnormal_trade") }
        host.launch("risk")
        rule.walletText("提现已暂停：异常交易").assertExists()
        host.env.risk = { AccountRisk("normal") }
        host.refresh(WalletVisualFixtures.ok(WalletVisualFixtures.summary("risk")))
        assertPlainAndNotTappable()
    }

    @Test fun nextAccountNeverSeesThePreviousReason() {
        host.env.risk = { if (it.account == "wallet-visual-user") AccountRisk("frozen", "abnormal_trade") else null }
        host.launch("risk")
        rule.walletText("提现已暂停：异常交易").assertExists()
        host.switchAccount("wallet-visual-other")
        assertEquals(0, rule.walletTextCount("异常交易"))
        assertPlainAndNotTappable()
    }

    @Test fun lateRiskOfThePreviousAccountIsDropped() {
        val first = CompletableDeferred<AccountRisk?>()
        host.env.risk = { if (it.epoch == 1L) first.await() else AccountRisk("normal") }
        host.launch("risk")
        host.switchAccount("wallet-visual-other")
        assertEquals("两个账号各读自己的", listOf(1L, 2L), host.env.riskReads.map { it.epoch })
        rule.runOnIdle { first.complete(AccountRisk("frozen", "abnormal_trade")) }
        rule.waitForIdle()
        assertEquals(0, rule.walletTextCount("异常交易"))
        assertPlainAndNotTappable()
    }

    /** 同一账号连着刷新两次：只认最后一次问到的状态，先发的后到也不盖掉它。 */
    @Test fun lateRiskOfAnEarlierRefreshIsDropped() {
        val held = mutableListOf<CompletableDeferred<AccountRisk?>>()
        host.env.risk = { AccountRisk("normal") }
        host.launch("risk")
        host.env.risk = { CompletableDeferred<AccountRisk?>().also { held += it }.await() }
        val paused = WalletVisualFixtures.ok(WalletVisualFixtures.summary("risk"))
        host.refresh(paused)
        host.refresh(paused)
        assertEquals("两次刷新各问一次", 2, held.size)
        rule.runOnIdle { held[1].complete(AccountRisk("frozen", "account_security")) }
        rule.waitForIdle()
        rule.walletText("提现已暂停：账户安全核验").assertExists()
        rule.runOnIdle { held[0].complete(AccountRisk("frozen", "abnormal_trade")) }
        rule.waitForIdle()
        rule.walletText("提现已暂停：账户安全核验").assertExists()
        assertEquals(0, rule.walletTextCount("异常交易"))
    }

    /** 第二行用契约键，字典改字后跟着变。 */
    @Test fun secondLineComesFromTheContractKey() {
        val texts =
            object : WalletTexts by WalletDraftTexts {
                override fun text(key: String) = if (key == "wallet.risk_paused.sub") "契约第二行" else WalletDraftTexts.text(key)
            }
        host.env.risk = { AccountRisk("frozen", "other") }
        host.launch("risk", texts = texts)
        rule.walletText("契约第二行").assertExists()
    }

    private companion object {
        const val PAUSED = "提现已暂停"
    }
}
