package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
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

/**
 * 预估收益一块自己的【重试】（规格 app-wallet §1「金额取不到」、§2 预估区；BR-TEXT-10 细则「金额缺失」）：没取到时只有这一块说失败，余额主卡与【提现】
 * 保持点之前的样子；取到了整份更新。余额未知、整页刷新失败时不能提现的限制不因它放松。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每种失败与先后一条
class WalletEstimateRetryTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WalletVisualTestHost(rule) }

    @After fun close() = host.close()

    private val full = WalletVisualFixtures.summary("frozen")
    private val withoutEstimates =
        JsonObject(full - setOf("estimated_total_fen", "estimated_fen", "pending_credit_fen", "pending_credit_paused_fen"))

    // ---------------------------------------------------------------- 没取到：只有预估一块说失败

    @Test fun aServerErrorStaysInTheEstimateBlock() = staysInTheBlock(WalletVisualFixtures.failure())

    @Test fun unusableDataStaysInTheEstimateBlock() = staysInTheBlock(WalletVisualFixtures.ok(JsonObject(emptyMap())))

    @Test fun aTimeoutStaysInTheEstimateBlock() =
        staysInTheBlock(
            ApiResult.TransportFailure("timeout", null, null, pendingKeyUnknown = false),
        )

    @Test fun goingOfflineStaysInTheEstimateBlock() = staysInTheBlock(WalletVisualFixtures.offline())

    private fun staysInTheBlock(answer: ApiResult) {
        launch(withoutEstimates)
        assertBalanceCardUnchanged {
            retryEstimate(answer)
            host.assertSummaryReads(2)
        }
        button().assertIsEnabled()
        // 还能再试，仍只影响这一块
        assertBalanceCardUnchanged {
            retryEstimate(answer)
            host.assertSummaryReads(3)
        }
        button().performClick()
        rule.waitForIdle()
        assertEquals("【提现】照常", listOf("Withdraw"), host.env.opened.map { it.first })
    }

    /** 42901：读请求进入共用禁用期，预估一块的【重试】置灰；余额主卡与【提现】照常。 */
    @Test fun rateLimitingGreysOnlyTheEstimateRetry() {
        launch(withoutEstimates)
        assertBalanceCardUnchanged { retryEstimate(WalletVisualFixtures.failure(42901)) }
        assertTrue("前提：进入禁用期", host.gates.read.active)
        button().assertIsEnabled()
        estimateRetry().performClick()
        rule.waitForIdle()
        host.assertSummaryReads(2)
    }

    /** 点了【提现】正在等答复时预估重试失败：这次点击照常进提现页。 */
    @Test fun aFailedEstimateRetryDoesNotCancelAWithdrawTap() {
        host.api.heldRules = mutableListOf()
        launch(withoutEstimates)
        button().performClick()
        rule.waitForIdle()
        retryEstimate(WalletVisualFixtures.failure())
        rule.runOnIdle {
            host.api.heldRules!!
                .single()
                .complete(WalletVisualFixtures.rules())
        }
        rule.waitForIdle()
        assertEquals(listOf("Withdraw"), host.env.opened.map { it.first })
    }

    /** 断网显示上次数据时重试失败：断网条还在，【提现】仍可点。 */
    @Test fun anOfflineBarShownBeforeStaysAsItWas() {
        launch(withoutEstimates)
        host.refresh(WalletVisualFixtures.offline())
        assertEquals("前提：断网条", 1, rule.walletTextCount(OFFLINE))
        retryEstimate(WalletVisualFixtures.failure())
        assertEquals("断网条不变", 1, rule.walletTextCount(OFFLINE))
        rule.walletTag(WalletTags.WALLET_REFRESH_ERROR).assertDoesNotExist()
        button().assertIsEnabled()
    }

    // ---------------------------------------------------------------- 取到了：整份更新

    @Test fun aSuccessfulRetryUpdatesTheWholePage() {
        launch(withoutEstimates)
        retryEstimate(WalletVisualFixtures.failure())
        retryEstimate(WalletVisualFixtures.ok(JsonObject(full + ("withdrawable_fen" to JsonPrimitive(999)))))
        assertEquals("预估一块恢复", 1, rule.walletTextCount("其中已收货"))
        assertEquals("余额也换成新取到的", 1, rule.walletTextCount("¥9.99"))
        assertEquals(0, rule.walletTextCount(RETRY))
        button().assertIsEnabled()
    }

    /** 新取到的这一份里没有余额：余额主卡加载失败，不能提现，不留着上一次的余额。 */
    @Test fun aSuccessfulRetryWithoutABalanceBlocksWithdraw() {
        launch(withoutEstimates)
        val before = heroTexts()
        retryEstimate(WalletVisualFixtures.ok(JsonObject(full - "withdrawable_fen")))
        assertTrue("余额主卡换成加载失败：$before → ${heroTexts()}", FAILED in heroTexts())
        assertWithdrawBlocked()
    }

    // ---------------------------------------------------------------- 原有限制不放松

    @Test fun anUnknownBalanceStaysBlockedAfterAFailedEstimateRetry() {
        launch(JsonObject(withoutEstimates - "withdrawable_fen"))
        retryEstimate(WalletVisualFixtures.failure())
        assertTrue("余额主卡仍是加载失败", FAILED in heroTexts())
        assertWithdrawBlocked()
    }

    /** 整页刷新失败留下的旧数据：【提现】置灰；之后预估重试又失败，不把它放开，成功才恢复。 */
    @Test fun aFailedPageRefreshKeepsWithdrawGreyUntilAReadSucceeds() {
        launch(withoutEstimates)
        host.refresh(WalletVisualFixtures.failure())
        rule.walletTag(WalletTags.WALLET_REFRESH_ERROR).assertExists()
        assertWithdrawBlocked()
        retryEstimate(WalletVisualFixtures.failure())
        rule.walletTag(WalletTags.WALLET_REFRESH_ERROR).assertExists()
        assertWithdrawBlocked()
        retryEstimate(WalletVisualFixtures.ok(full))
        rule.walletTag(WalletTags.WALLET_REFRESH_ERROR).assertDoesNotExist()
        rule.walletTag(WalletTags.WALLET_STALE).assertDoesNotExist()
        button().assertIsEnabled()
    }

    /** 预估重试失败之后整页刷新也失败：按整页失败处理。 */
    @Test fun aPageRefreshFailingAfterwardsIsAPageFailure() {
        launch(withoutEstimates)
        retryEstimate(WalletVisualFixtures.failure())
        host.refresh(WalletVisualFixtures.failure())
        rule.walletTag(WalletTags.WALLET_REFRESH_ERROR).assertExists()
        assertWithdrawBlocked()
    }

    /** 预估重试在途时又整页刷新（下拉、回到本页）：以后发的整页刷新为准，它失败就是整页失败。 */
    @Test fun aPageRefreshTakesOverAPendingEstimateRetry() {
        launch(withoutEstimates)
        val held = CompletableDeferred<Unit>().also { host.api.hold = it }
        estimateRetry().performClick()
        rule.waitForIdle()
        host.refresh(WalletVisualFixtures.failure())
        host.assertSummaryReads(3)
        rule.runOnIdle { held.complete(Unit) }
        rule.waitForIdle()
        rule.walletTag(WalletTags.WALLET_REFRESH_ERROR).assertExists()
        assertWithdrawBlocked()
    }

    /** 整页正在重取（如提现成功之后）时点预估【重试】：取代的是那次整页读取，它没有结果之前失败仍按整页算，不把旧余额当成最新。 */
    @Test fun anEstimateRetryReplacingAPageReadIsAPageFailure() {
        launch(withoutEstimates)
        val held = CompletableDeferred<Unit>().also { host.api.hold = it }
        rule.runOnIdle { host.controller.load() }
        rule.waitForIdle()
        host.api.hold = null
        retryEstimate(WalletVisualFixtures.failure())
        host.assertSummaryReads(3)
        rule.runOnIdle { held.complete(Unit) }
        rule.waitForIdle()
        rule.walletTag(WalletTags.WALLET_REFRESH_ERROR).assertExists()
        assertWithdrawBlocked()
    }

    // ---------------------------------------------------------------- 工具

    private fun launch(data: JsonObject) {
        host.api.answer = WalletVisualFixtures.ok(data)
        host.launch()
        assertEquals("前提：预估一块没取到", 1, rule.onAllNodes(ESTIMATE_RETRY, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    private fun button() = rule.walletTag(WalletTags.WALLET_WITHDRAW)

    private fun estimateRetry() = rule.onNode(ESTIMATE_RETRY, useUnmergedTree = true)

    private fun retryEstimate(answer: ApiResult) {
        host.api.answer = answer
        estimateRetry().performClick()
        rule.waitForIdle()
    }

    private fun heroTexts(): List<String> =
        rule
            .onAllNodes(
                SemanticsMatcher("画出来的字") { it.walletRenderedText() != null } and hasAnyAncestor(hasTestTag(WalletTags.WALLET_HERO)),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            .mapNotNull { it.walletRenderedText() }

    /** [block] 前后余额主卡一字不变，页面上没有旧数据条和整页错误条，预估一块还在说没取到。 */
    private fun assertBalanceCardUnchanged(block: () -> Unit) {
        val before = heroTexts()
        assertTrue("前提：余额主卡有余额：$before", before.any { it.startsWith("¥") })
        block()
        assertEquals("余额主卡维持原样", before, heroTexts())
        rule.walletTag(WalletTags.WALLET_STALE).assertDoesNotExist()
        rule.walletTag(WalletTags.WALLET_REFRESH_ERROR).assertDoesNotExist()
        rule.walletTag(WalletTags.WALLET_ERROR).assertDoesNotExist()
        estimateRetry().assertExists()
    }

    /** 【提现】点不动：置灰或不在，直接触发回调也不问资格、不跳转。 */
    private fun assertWithdrawBlocked() {
        if (rule.onAllNodes(hasTestTag(WalletTags.WALLET_WITHDRAW), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
            button().assertIsNotEnabled()
        }
        rule.runOnIdle { host.controller.withdraw(host.controller.state.value.version) }
        rule.waitForIdle()
        assertTrue("不跳转：${host.env.opened}", host.env.opened.isEmpty())
        assertEquals("不问资格", 0, host.api.rulesReads())
    }

    private companion object {
        const val RETRY = "重试"
        const val FAILED = "加载失败"
        const val OFFLINE = "网络不可用，以下为"
        val ESTIMATE_RETRY =
            SemanticsMatcher("预估一块的【重试】") { it.walletRenderedText() == RETRY } and
                hasAnyAncestor(hasTestTag(WalletTags.WALLET_ESTIMATED))
    }
}
