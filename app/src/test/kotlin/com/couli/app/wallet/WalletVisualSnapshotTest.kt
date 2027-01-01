package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.wallet.AccountRisk
import com.couli.core.wallet.WalletDraftTexts
import com.couli.feature.wallet.WalletTags
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 只声明截图入口；作者不执行 record / verify，不生成基准。设计说明列不截图。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WalletVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun wallet() = capture("Wallet-light")

    @Test fun frozen() = capture("WalletFrozen-light", "frozen")

    @Test fun negative() = capture("WalletNegative-v2-light", "negative")

    @Test fun risk() = capture("WalletRiskFrozen-v2-light", "risk")

    // 只拍点击前入口；点了之后的轻提示见 frozenNotice，去向在 WalletWithdrawTapTest 验证。
    @Test fun riskTapEntry() = capture("WalletRiskFrozenTap-entry-GW02-light", "risk")

    @Test fun statesDisabled() = capture("WalletStates-01-disabled-light", "disabled")

    @Test fun statesRiskNoExpiry() = capture("WalletStates-02-risk-no-expiry-light", "risk")

    @Test fun statesNoMonth() = capture("WalletStates-03-no-month-light", "no_month")

    @Test fun statesOverdue() = capture("WalletStates-04-overdue-light", "overdue")

    @Test fun statesReceivedZero() = capture("WalletStates-05-received-zero-GW04-light", "received_zero")

    @Test fun hidden() = capture("WalletHidden-light", hidden = true)

    @Test fun hiddenNegative() = capture("state-negative-hidden-light", "negative", hidden = true)

    @Test fun dark() = capture("WalletDark-dark", dark = true)

    @Test fun negativeDark() = capture("state-negative-dark", "negative", dark = true)

    @Test fun riskDark() = capture("state-risk-dark", "risk", dark = true)

    @Test fun riskWithReason() = frozenAccount("WalletRiskFrozen-reason-light", dark = false)

    @Test fun riskWithReasonDark() = frozenAccount("WalletRiskFrozen-reason-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun riskWithReasonFont200At320() = frozenAccount("WalletRiskFrozen-reason-font200-w320-light", dark = false, fontScale = 2f)

    @Test fun frozenNotice() = frozenNotice(false)

    @Test fun frozenNoticeDark() = frozenNotice(true)

    @Test fun withdrawWaiting() {
        host.api.heldRules = mutableListOf()
        host.launch(statusBar = true)
        rule.walletTag(WalletTags.WALLET_WITHDRAW).performClick()
        shoot("WalletWithdrawWaiting-light")
    }

    @Test fun monthAndOverdue() = mixed("WalletStates-06-month-and-overdue-light", dark = false)

    @Test fun monthAndOverdueDark() = mixed("WalletStates-06-month-and-overdue-dark", dark = true)

    @Test fun newUser() = zero("WalletNewUser-light")

    @Test fun newUserDark() = zero("WalletNewUser-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun newUserFont200At320() = zero("WalletNewUser-font200-w320-light", fontScale = 2f)

    @Test fun missingBalance() = missing("WalletMissingBalance-light", balance)

    @Test fun missingEverythingDark() = missing("WalletMissingAll-dark", balance + estimates, dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun missingEverythingFont200At320() = missing("WalletMissingAll-font200-w320-light", balance + estimates, fontScale = 2f)

    @Test fun missingEstimates() = missing("WalletMissingEstimate-light", estimates)

    @Test fun missingSingleAmounts() = missing("WalletMissingOne-light", setOf("frozen_fen", "pending_credit_fen"))

    @Test fun withRulesArticle() {
        host.env.rulesArticle = "withdraw-rules"
        capture("WalletRulesLink-light")
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun staleFont200At320() = stale("WalletStale-font200-w320-light", fontScale = 2f)

    @Test fun offlineWithoutData() = offline("state-offline-light", dark = false)

    @Test fun offlineWithoutDataDark() = offline("state-offline-dark", dark = true)

    @Test fun earnings() {
        host.env.earnings = true
        host.env.since = "1.0.0"
        capture("WalletEarningsEntry-light")
    }

    @Test fun stale() = stale(false)

    @Test fun staleDark() = stale(true)

    @Test fun loading() = loading(false)

    @Test fun loadingDark() = loading(true)

    @Test fun error() = error(false)

    @Test fun errorDark() = error(true)

    @Test fun noteEstimate() = help("WalletNoteEstimate-light", "estimated")

    @Test fun noteFrozen() = help("WalletNoteFrozen-light", "frozen", "frozen")

    @Test fun notePaused() = help("WalletNotePaused-light", "pending_paused")

    @Test fun font200At390() = capture("Wallet-font200-w390-light", fontScale = 2f)

    @Test fun font200Dark() = capture("Wallet-font200-w390-dark", dark = true, fontScale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun font200At320() = capture("Wallet-font200-w320-light", fontScale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun font200LongAt320() = capture("state-long-font200-w320-light", "long_amounts", fontScale = 2f)

    @Test
    @Config(qualifiers = "w840dp-h1000dp-xhdpi")
    fun wide() = capture("Wallet-w840-light")

    private fun stale(dark: Boolean) = stale("WalletStale-GW05-${if (dark) "dark" else "light"}", dark)

    private fun stale(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.seedCache()
        host.api.answer = WalletVisualFixtures.offline()
        capture(name, dark = dark, fontScale = fontScale)
    }

    private fun offline(
        name: String,
        dark: Boolean,
    ) {
        host.api.answer = WalletVisualFixtures.offline()
        capture(name, dark = dark)
    }

    private fun frozenAccount(
        name: String,
        dark: Boolean,
        fontScale: Float = 1f,
    ) {
        host.env.risk = { AccountRisk("frozen", "abnormal_trade", "2026-11-15T00:00:00+08:00") }
        capture(name, "risk", dark = dark, fontScale = fontScale)
    }

    private fun frozenNotice(dark: Boolean) {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch("risk", dark = dark, statusBar = true)
        rule.mainClock.autoAdvance = false
        rule.walletTag(WalletTags.WALLET_WITHDRAW).performClick()
        shoot("WalletFrozenNotice-${if (dark) "dark" else "light"}")
    }

    private fun mixed(
        name: String,
        dark: Boolean,
    ) {
        host.api.answer = WalletVisualFixtures.ok(JsonObject(WalletVisualFixtures.summary() + ("credit_overdue" to JsonPrimitive(true))))
        capture(name, dark = dark)
    }

    private fun zero(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.api.answer = WalletVisualFixtures.ok(WalletVisualFixtures.zero())
        capture(name, dark = dark, fontScale = fontScale)
    }

    private val balance = setOf("withdrawable_fen")
    private val estimates = setOf("estimated_total_fen", "estimated_fen", "pending_credit_fen", "pending_credit_paused_fen")

    private fun missing(
        name: String,
        fields: Set<String>,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.api.answer = WalletVisualFixtures.ok(JsonObject(WalletVisualFixtures.summary("frozen") - fields))
        capture(name, dark = dark, fontScale = fontScale)
    }

    /** 余额取不到、【重试】等待中，200% 字号：320 宽两个按钮并排，280 宽（分屏、折叠屏外屏）换行。 */
    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun missingBalanceRetryingFont200At320() = retrying("WalletMissingBalance-retrying-font200-w320-light")

    @Test
    @Config(qualifiers = "w280dp-h844dp-xhdpi")
    fun missingBalanceRetryingFont200At280() = retrying("WalletMissingBalance-retrying-font200-w280-light")

    private fun retrying(name: String) {
        host.api.answer = WalletVisualFixtures.ok(JsonObject(WalletVisualFixtures.summary() - balance))
        host.launch(fontScale = 2f, statusBar = true)
        host.api.hold = CompletableDeferred()
        rule.walletText("重试").performClick()
        rule.waitForIdle()
        shoot(name)
    }

    private fun loading(dark: Boolean) {
        host.api.hold = CompletableDeferred()
        capture("state-loading-${if (dark) "dark" else "light"}", dark = dark)
    }

    private fun error(dark: Boolean) {
        host.api.answer = WalletVisualFixtures.failure()
        capture("state-error-${if (dark) "dark" else "light"}", dark = dark)
    }

    private fun help(
        name: String,
        key: String,
        summary: String = "normal",
    ) {
        host.launch(summary, statusBar = true)
        rule.onNodeWithContentDescription(WalletDraftTexts.text("wallet.help.${key}_label")).performClick()
        rule.walletTag(WalletTags.HELP_SHEET).assertExists()
        rule.waitForIdle()
        // 浮层在独立 Window，整屏 capture 包含背景及 Sheet，不能只拍正文节点。
        captureScreenRoboImage("src/test/snapshots/wallet-v/$name.png")
    }

    private fun capture(
        name: String,
        summary: String = "normal",
        dark: Boolean = false,
        fontScale: Float = 1f,
        hidden: Boolean = false,
    ) {
        host.launch(summary, dark, fontScale, hidden, statusBar = true)
        if (host.api.hold == null &&
            host.api.answer is com.couli.core.network.ApiResult.Success
        ) {
            rule.walletTag(WalletTags.WALLET_HERO).assertExists()
        }
        if (host.api.hold != null) rule.onNodeWithContentDescription("加载中").assertExists()
        if (host.api.answer == WalletVisualFixtures.failure()) rule.walletTag(WalletTags.WALLET_ERROR).assertExists()
        shoot(name)
    }

    private fun shoot(name: String) {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(300)
        rule.onRoot().captureRoboImage("src/test/snapshots/wallet-v/$name.png")
    }
}
