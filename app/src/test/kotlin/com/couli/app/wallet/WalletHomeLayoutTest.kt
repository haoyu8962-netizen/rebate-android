package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.core.wallet.WalletDraftTexts
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 钱包首页的版面与读取失败（规格 app-wallet §1、§4、§6，BR-TEXT-14 表 C）：预估卡、新用户、警告条先后、列表卡、断网条、整页失败。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每种画面条件一条
class WalletHomeLayoutTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WalletVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun launch(vararg changes: Pair<String, kotlinx.serialization.json.JsonElement>) {
        host.api.answer = WalletVisualFixtures.ok(JsonObject(WalletVisualFixtures.summary() + changes))
        host.launch()
    }

    private fun assertProgress(
        month: Boolean,
        overdue: Boolean,
    ) {
        assertEquals("月份", if (month) 1 else 0, rule.walletTextCount("最早预计 10 月结算"))
        assertEquals("核对中", if (overdue) 1 else 0, rule.walletTextCount("入账核对中"))
    }

    // ---------------------------------------------------------------- 预估卡：月份与核对中各自判断

    @Test fun monthAndOverdueAreBothWritten() {
        launch("credit_overdue" to JsonPrimitive(true))
        assertProgress(month = true, overdue = true)
        val month = rule.walletText("最早预计 10 月结算").walletBounds()
        assertTrue("核对中另起一行", rule.walletText("入账核对中").walletBounds().top >= month.bottom)
    }

    @Test fun onlyMonth() {
        launch()
        assertProgress(month = true, overdue = false)
    }

    @Test fun onlyOverdue() {
        launch("credit_overdue" to JsonPrimitive(true), "next_credit_period" to JsonNull)
        assertProgress(month = false, overdue = true)
    }

    @Test fun neitherMonthNorOverdue() {
        launch("next_credit_period" to JsonNull)
        assertProgress(month = false, overdue = false)
    }

    // ---------------------------------------------------------------- 新用户

    private val emptyHint get() = WalletDraftTexts.text("wallet.estimate.empty_hint")

    @Test fun allZeroShowsTheHintAndGoesHome() {
        host.api.answer = WalletVisualFixtures.ok(WalletVisualFixtures.zero())
        host.launch()
        rule.walletText(emptyHint).assertExists()
        assertEquals("不再画预估金额", 0, rule.walletTextCount("预估收益 "))
        assertEquals(0, rule.walletTextCount("其中已收货"))
        rule.walletTag(WalletTags.WALLET_WITHDRAW).assertIsEnabled()
        rule.walletTag(WalletTags.WALLET_GO_HOME).performClick()
        assertEquals(listOf("Home" to JsonObject(emptyMap())), host.env.opened)
    }

    @Test fun anyNonZeroAmountKeepsTheNormalCard() {
        host.launch()
        WalletVisualFixtures.zero().keys.filter { it.endsWith("_fen") }.forEach { key ->
            host.refresh(WalletVisualFixtures.ok(JsonObject(WalletVisualFixtures.zero() + (key to JsonPrimitive(1)))))
            assertEquals("$key 不为 0", 0, rule.walletTextCount(emptyHint))
            assertEquals("$key 不为 0", 1, rule.walletTextCount("其中已收货"))
        }
    }

    @Test fun hiddenAmountsDoNotRevealThatEverythingIsZero() {
        host.api.answer = WalletVisualFixtures.ok(WalletVisualFixtures.zero())
        host.launch(hidden = true)
        assertEquals(0, rule.walletTextCount(emptyHint))
        assertEquals(1, rule.walletTextCount("其中已收货"))
        assertEquals("不露出 0", 0, rule.walletTextCount("¥0"))
        assertEquals(
            "不靠颜色透露",
            host.rebate,
            rule
                .walletText("预估收益")
                .walletTextLayout()
                .layoutInput.style.color,
        )
    }

    // ---------------------------------------------------------------- 待抵扣与提现关闭

    private fun assertBars(
        negative: Boolean,
        disabled: Boolean,
    ) {
        assertEquals("待抵扣条", if (negative) 1 else 0, count(WalletTags.WALLET_NEGATIVE))
        assertEquals("提现关闭条", if (disabled) 1 else 0, count(WalletTags.WALLET_DISABLED_REASON))
        rule.walletTag(WalletTags.WALLET_WITHDRAW).assertIsNotEnabled()
    }

    private fun count(tag: String): Int =
        rule
            .onAllNodes(
                androidx.compose.ui.test
                    .hasTestTag(tag),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            .size

    private val debt = arrayOf("negative_fen" to JsonPrimitive(567), "withdrawable_fen" to JsonPrimitive(0))

    @Test fun onlyDebt() {
        launch(*debt)
        assertBars(negative = true, disabled = false)
    }

    @Test fun onlyWithdrawClosed() {
        launch("withdraw_enabled" to JsonPrimitive(false))
        assertBars(negative = false, disabled = true)
    }

    @Test fun debtComesFirstWhenWithdrawIsAlsoClosed() {
        launch(*debt, "withdraw_enabled" to JsonPrimitive(false))
        assertBars(negative = true, disabled = false)
        host.refresh(WalletVisualFixtures.ok(WalletVisualFixtures.summary("disabled")))
        assertBars(negative = false, disabled = true)
    }

    // ---------------------------------------------------------------- 列表卡

    @Test fun payoutAndRulesRowsOpenTheirPages() {
        host.env.rulesArticle = "withdraw-rules"
        host.launch()
        rule.walletTag(WalletTags.ENTRY_PAYOUT).performScrollTo().performClick()
        rule.walletTag(WalletTags.ENTRY_HELP).performScrollTo().performClick()
        assertEquals(
            listOf(
                "PayoutAccount" to JsonObject(emptyMap()),
                "Help" to JsonObject(mapOf("article_id" to JsonPrimitive("withdraw-rules"))),
            ),
            host.env.opened,
        )
        host.assertSummaryReads(1)
    }

    @Test fun rulesRowIsHiddenWithoutAnArticle() {
        host.launch()
        rule.walletTag(WalletTags.ENTRY_PAYOUT).assertExists()
        rule.walletTag(WalletTags.ENTRY_HELP).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 断网条

    private fun staleRetry() = rule.walletTag(WalletTags.WALLET_STALE + "_retry")

    @Test fun offlineBarStaysWhileRetryingAndGoesAwayOnlyWithFreshData() {
        host.seedCache()
        host.api.answer = WalletVisualFixtures.offline()
        host.launch()
        rule.walletTag(WalletTags.WALLET_STALE).assertExists()
        // 仍断网：条还在
        var held = CompletableDeferred<Unit>().also { host.api.hold = it }
        staleRetry().assertIsEnabled().performClick()
        rule.waitForIdle()
        rule.walletTag(WalletTags.WALLET_STALE).assertExists()
        staleRetry().assertIsNotEnabled()
        assertEquals("等待时写加载中", 1, rule.walletTextCount("加载中"))
        staleRetry().performClick()
        rule.runOnIdle { host.controller.retry() }
        rule.waitForIdle()
        host.assertSummaryReads(2)
        held.complete(Unit)
        rule.waitForIdle()
        rule.walletTag(WalletTags.WALLET_STALE).assertExists()
        staleRetry().assertIsEnabled()
        // 恢复：条消失
        held = CompletableDeferred<Unit>().also { host.api.hold = it }
        staleRetry().performClick()
        rule.waitForIdle()
        host.api.answer = WalletVisualFixtures.ok()
        rule.walletTag(WalletTags.WALLET_STALE).assertExists()
        held.complete(Unit)
        rule.waitForIdle()
        rule.walletTag(WalletTags.WALLET_STALE).assertDoesNotExist()
        host.assertSummaryReads(3)
    }

    @Test fun offlineRetryWaitsForTheSharedPause() {
        host.seedCache()
        host.api.answer = WalletVisualFixtures.offline()
        host.launch()
        rule.runOnIdle { host.gates.read.start(60_000) }
        rule.waitForIdle()
        staleRetry().assertIsNotEnabled()
    }

    // ---------------------------------------------------------------- 整页失败：断网与加载失败分开说

    private fun assertFailed(
        answer: ApiResult,
        title: String,
        message: String?,
    ) {
        host.api.answer = answer
        host.launch()
        rule.walletTag(WalletTags.WALLET_ERROR).assertExists()
        rule.walletText(WalletDraftTexts.text(title)).assertExists()
        message?.let { rule.walletText(it).assertExists() }
        rule.walletTag(WalletTags.WALLET_HERO).assertDoesNotExist()
    }

    @Test fun offlineSaysNetworkUnavailable() =
        assertFailed(WalletVisualFixtures.offline(), "net.unavailable", WalletDraftTexts.text("net.unavailable.desc"))

    @Test fun serverErrorSaysLoadFailedWithTheTraceTail() {
        assertFailed(WalletVisualFixtures.failure(), FAILED, null)
        assertEquals(1, rule.walletTextCount("000123"))
    }

    @Test fun malformedDataSaysLoadFailedWithoutATrace() {
        assertFailed(WalletVisualFixtures.ok(JsonObject(emptyMap())), FAILED, WalletDraftTexts.text(FAILED_DESC))
        assertEquals(0, rule.walletTextCount("000123"))
    }

    @Test fun rateLimitUsesItsOwnSentenceAndDisablesRetry() {
        assertFailed(WalletVisualFixtures.failure(42901), FAILED, WalletDraftTexts.text("error.42901"))
        val sent = host.api.calls.size
        rule.runOnIdle { host.controller.retry() }
        rule.waitForIdle()
        assertEquals(sent, host.api.calls.size)
    }

    @Test fun timeoutIsNotCalledOffline() =
        assertFailed(
            ApiResult.TransportFailure("timeout", null, null, pendingKeyUnknown = false),
            FAILED,
            WalletDraftTexts.text("state.timeout"),
        )

    @Test fun answerWithoutAnEnvelopeIsNotCalledOffline() =
        assertFailed(
            ApiResult.TransportFailure("no_envelope", null, null, pendingKeyUnknown = false),
            FAILED,
            WalletDraftTexts.text(FAILED_DESC),
        )

    private companion object {
        const val FAILED = "state.load_failed.title"
        const val FAILED_DESC = "state.load_failed.desc"
    }
}
