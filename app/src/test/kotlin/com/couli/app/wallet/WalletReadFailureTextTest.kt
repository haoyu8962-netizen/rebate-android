package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.wallet.visual.PayoutIdentityPage
import com.couli.app.wallet.visual.PayoutIdentityVisualFixtures
import com.couli.app.wallet.visual.PayoutIdentityVisualHost
import com.couli.app.wallet.visual.WithdrawRecordsVisualTestHost
import com.couli.app.wallet.visual.WithdrawVisualTestHost
import com.couli.core.network.ApiResult
import com.couli.feature.wallet.WalletTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 页面已有内容时一次请求没有错误码地失败，该说哪一句（BR-TEXT-14 表 C state.timeout、state.load_failed.*、net.unavailable）：只有断网才说「网络不可用」；
 * 超时说「网络不稳定，请重试」；拿不到统一外壳、内容解不开说「内容没有加载出来，请重试」。钱包四页同一口径，已有的内容都留着。
 * 整页没有内容时的说法另见各页自己的用例。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 页面 × 失败种类逐条
class WalletReadFailureTextTest {
    @get:Rule val rule = createComposeRule()
    private var closing: AutoCloseable? = null

    @After fun close() {
        closing?.close()
    }

    private fun <T : AutoCloseable> T.opened(): T = also { closing = it }

    private fun transport(kind: String): ApiResult = ApiResult.TransportFailure(kind, null, null, pendingKeyUnknown = false)

    private fun assertSays(
        expected: String,
        vararg others: String,
    ) {
        assertEquals("说明：$expected", 1, rule.walletTextCount(expected))
        others.forEach { assertEquals("不说：$it", 0, rule.walletTextCount(it)) }
    }

    // ---------------------------------------------------------------- 钱包首页

    @Test fun walletWithoutAnEnvelopeIsNotCalledOffline() {
        val host = WalletVisualTestHost(rule).opened()
        host.launch()
        host.refresh(transport(NO_ENVELOPE))
        assertSays(UNREADABLE, OFFLINE, UNSTABLE)
        assertEquals("上次的余额还在", 1, rule.walletTextCount("可提现余额"))
    }

    /** 只有本机存的上次余额可显示：同样不说断网，这份余额不能拿去提现。 */
    @Test fun walletFromTheCacheWithoutAnEnvelopeIsNotCalledOffline() {
        val host = WalletVisualTestHost(rule).opened()
        host.seedCache()
        host.api.answer = transport(NO_ENVELOPE)
        host.launch()
        assertSays(UNREADABLE, OFFLINE, UNSTABLE)
        assertEquals("上次的余额还在", 1, rule.walletTextCount("可提现余额"))
        rule.onNodeWithTag(WalletTags.WALLET_WITHDRAW).assertIsNotEnabled()
    }

    // ---------------------------------------------------------------- 提现页：已有页头时重取规则

    @Test fun withdrawTimeout() = withdraw("timeout", UNSTABLE, OFFLINE, UNREADABLE)

    @Test fun withdrawWithoutAnEnvelope() = withdraw(NO_ENVELOPE, UNREADABLE, OFFLINE, UNSTABLE)

    @Test fun withdrawOffline() = withdraw("disconnect", OFFLINE, UNSTABLE, UNREADABLE)

    private fun withdraw(
        kind: String,
        expected: String,
        vararg others: String,
    ) {
        val host = WithdrawVisualTestHost(rule).opened()
        host.launch()
        host.api.rules = transport(kind)
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
        assertSays(expected, *others)
        assertTrue("页头还在", rule.walletTextCount("可提现余额") > 0)
        assertEquals(0, host.api.writes().size)
    }

    // ---------------------------------------------------------------- 提现记录：展开时取这一笔

    @Test fun recordDetailTimeout() = recordDetail("timeout", UNSTABLE, OFFLINE, UNREADABLE)

    @Test fun recordDetailWithoutAnEnvelope() = recordDetail(NO_ENVELOPE, UNREADABLE, OFFLINE, UNSTABLE)

    @Test fun recordDetailOffline() = recordDetail("disconnect", OFFLINE, UNSTABLE, UNREADABLE)

    private fun recordDetail(
        kind: String,
        expected: String,
        vararg others: String,
    ) {
        val host = WithdrawRecordsVisualTestHost(rule).opened()
        host.api.detailAnswers["PAID"] = transport(kind)
        host.launch("paid")
        host.toggle("PAID")
        host.assertCalls("listWithdrawals", "getWithdrawal")
        assertSays(expected, *others)
        assertEquals(
            "这一笔还在",
            listOf("PAID"),
            host.controller.state.value.items
                .map { it.withdrawalId },
        )
    }

    // ---------------------------------------------------------------- 收款账号：已显示账号时重读

    @Test fun payoutTimeout() = payout("timeout", UNSTABLE, OFFLINE, UNREADABLE)

    @Test fun payoutWithoutAnEnvelope() = payout(NO_ENVELOPE, UNREADABLE, OFFLINE, UNSTABLE)

    @Test fun payoutOffline() = payout("disconnect", OFFLINE, UNSTABLE, UNREADABLE)

    private fun payout(
        kind: String,
        expected: String,
        vararg others: String,
    ) {
        val host = PayoutIdentityVisualHost(rule).opened()
        host.api.payout = PayoutIdentityVisualFixtures.ok(PayoutIdentityVisualFixtures.payout("boundAlipay"))
        host.launch(PayoutIdentityPage.PAYOUT)
        host.api.payout = transport(kind)
        rule.runOnIdle { host.payoutModel.controller.onResume() }
        rule.waitForIdle()
        assertSays(expected, *others)
        assertEquals(
            "已显示的账号还在",
            true,
            host.payoutModel.controller.state.value.account
                ?.bound,
        )
        assertEquals(0, host.api.writes().size)
    }

    // ---------------------------------------------------------------- 签署协议：已显示全文时提交没有响应

    @Test fun laborSignTimeout() = laborSign("timeout", UNSTABLE, OFFLINE, UNREADABLE)

    /** 提交之后没有拿到统一外壳：结果未知，与超时同一句。 */
    @Test fun laborSignWithoutAnEnvelope() = laborSign(NO_ENVELOPE, UNSTABLE, OFFLINE, UNREADABLE)

    @Test fun laborSignOffline() = laborSign("disconnect", OFFLINE, UNSTABLE, UNREADABLE)

    private fun laborSign(
        kind: String,
        expected: String,
        vararg others: String,
    ) {
        val host = PayoutIdentityVisualHost(rule).opened()
        host.launch(PayoutIdentityPage.LABOR)
        host.backends.signAnswer = transport(kind)
        listOf(WalletTags.LABOR_CHECK, WalletTags.LABOR_SIGN).forEach {
            rule.onNodeWithTag(it).performClick()
            rule.waitForIdle()
        }
        assertSays(expected, *others)
        assertEquals("停在本页", 0, host.backs)
        rule.onNodeWithTag(WalletTags.LABOR_TEXT).assertExists()
    }

    // ---------------------------------------------------------------- 实名：已填好时提交没有响应

    @Test fun realNameTimeout() = realName("timeout", UNSTABLE, OFFLINE, UNREADABLE)

    @Test fun realNameOffline() = realName("disconnect", OFFLINE, UNSTABLE, UNREADABLE)

    private fun realName(
        kind: String,
        expected: String,
        vararg others: String,
    ) {
        val host = PayoutIdentityVisualHost(rule).opened()
        host.launch(PayoutIdentityPage.REALNAME)
        host.fillRealName()
        host.backends.submitAnswer = transport(kind)
        rule.runOnIdle {
            host.realnameModel.controller.run {
                submit()
                toggleConsent()
                agreeAndSubmit()
            }
        }
        rule.waitForIdle()
        assertEquals("前提：提交过一次", 1, host.backends.submits.size)
        assertSays(expected, *others)
        assertEquals("停在本页", 0, host.backs)
    }

    private companion object {
        const val NO_ENVELOPE = "no_envelope"
        const val OFFLINE = "网络不可用"
        const val UNSTABLE = "网络不稳定，请重试"
        const val UNREADABLE = "内容没有加载出来，请重试"
    }
}
