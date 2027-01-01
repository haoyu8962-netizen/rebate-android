package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.core.wallet.WalletDraftTexts
import com.couli.feature.wallet.EstimateUi
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 余额卡加载失败时的【重试】与说明（规格 app-withdraw「局部取不到」、BR-TEXT-14 表 C「通用状态键」）：只重取余额，失败原因写在这张卡里，页面上只有
 * 一处说法、一个【重试】；服务端给的「现在不能提」的原因照常显示。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawBalanceRetryTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun retryLeavesThePayoutAccountAlone() {
        opened()
        val payouts = count("getPayoutAccount")
        retry()
        assertEquals(2, count("getWithdrawRules"))
        assertEquals("已读到的收款账号不重取", payouts, count("getPayoutAccount"))
        rule.onNodeWithTag(WalletTags.WITHDRAW_PAYOUT).assertExists()
    }

    @Test fun waitingShowsLoadingOnTheButton() {
        opened()
        host.api.readHold = CompletableDeferred()
        retry()
        rule.onNode(hasText(WalletDraftTexts.text("state.loading")) and hasClickAction()).assertIsNotEnabled()
        rule.onAllNodes(RETRY).assertCountEquals(0)
        rule.runOnIdle {
            host.model.controller.retryBalance()
            host.model.controller.retryBalance()
        }
        rule.waitForIdle()
        assertEquals(2, count("getWithdrawRules"))
        rule.runOnIdle { host.api.readHold?.complete(Unit) }
        rule.waitForIdle()
        rule.onAllNodes(RETRY).assertCountEquals(1)
    }

    /** 错误码的说明带追踪号后 6 位；断网说网络不可用。都写在余额卡里，不再另起一条。 */
    @Test fun aFailedRetrySaysWhyInTheCardOnly() {
        opened()
        host.api.rules = WithdrawVisualFixtures.failure()
        retry()
        rule.onNodeWithText("abc123", substring = true, useUnmergedTree = true).assertExists()
        oneNoticeOnly()
        host.api.rules = ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false)
        retry()
        rule.onNodeWithText(WalletDraftTexts.text("net.unavailable"), useUnmergedTree = true).assertExists()
        oneNoticeOnly()
    }

    /** 填过金额：没有余额时不留「预计到账」，也不停在「计算中」。 */
    @Test fun theEstimateIsNotKept() {
        host.launch()
        host.input()
        host.settleEstimate()
        rule.onNodeWithTag(WalletTags.WITHDRAW_ESTIMATE).assertExists()
        host.api.estimate = WithdrawVisualFixtures.ok(JsonObject(WithdrawVisualFixtures.rules("estimated") - FIELD))
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
        rule.onNodeWithTag(WalletTags.WITHDRAW_ESTIMATE).assertDoesNotExist()
        assertEquals(EstimateUi.Hidden, host.model.controller.state.value.estimate)
    }

    /** 连着两次回到前台，先回来的那次没有余额：更晚的还在等，也不留着之前的数；【重试】等最后那次回来才能再点。 */
    @Test fun anEarlierAnswerWithoutABalanceTakesTheOldEstimateAway() {
        host.launch()
        host.input()
        host.settleEstimate()
        rule.onNodeWithTag(WalletTags.WITHDRAW_ESTIMATE).assertExists()
        val complete = host.api.estimate
        val sent = count("getWithdrawRules")
        val holds = List(2) { CompletableDeferred<Unit>() }
        holds.forEach {
            host.api.estimateHold = it
            rule.runOnIdle { host.model.controller.onResume() }
            rule.waitForIdle()
        }
        host.api.estimate = WithdrawVisualFixtures.ok(JsonObject(WithdrawVisualFixtures.rules("estimated") - FIELD))
        answer(holds[0])
        rule.onNodeWithTag(WalletTags.WITHDRAW_ESTIMATE).assertDoesNotExist()
        assertEquals(EstimateUi.Hidden, host.model.controller.state.value.estimate)
        rule.onNode(hasText(WalletDraftTexts.text("state.loading")) and hasClickAction()).assertIsNotEnabled()
        rule.runOnIdle { host.model.controller.retryBalance() }
        assertEquals(sent + 2, count("getWithdrawRules"))
        host.api.estimate = complete
        answer(holds[1])
        rule.onNodeWithTag(WalletTags.WITHDRAW_ESTIMATE).assertExists()
        rule.onAllNodes(RETRY).assertCountEquals(0)
    }

    private fun answer(hold: CompletableDeferred<Unit>) {
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
    }

    @Test fun theServersReasonStaysWithItsWayOut() {
        host.api.rules = WithdrawVisualFixtures.ok(JsonObject(WithdrawVisualFixtures.rules("blocked_30305") - FIELD))
        host.launch()
        rule.onNodeWithTag(WalletTags.WITHDRAW_GUIDE).assertExists()
        rule.onNodeWithTag(WalletTags.WITHDRAW_GUIDE_BUTTON).performClick()
        rule.waitForIdle()
        assertEquals(listOf("PayoutAccount"), host.env.opened.map { it.first })
    }

    private fun opened() {
        host.api.rules = WithdrawVisualFixtures.ok(JsonObject(WithdrawVisualFixtures.rules() - FIELD))
        host.launch()
    }

    private fun retry() {
        rule.onNode(RETRY).performClick()
        rule.waitForIdle()
    }

    private fun oneNoticeOnly() {
        rule.onNodeWithTag(WalletTags.WITHDRAW_READ_ERROR).assertDoesNotExist()
        rule.onAllNodes(RETRY).assertCountEquals(1)
    }

    private fun count(operation: String) = host.api.calls.count { it.operationId == operation }

    private companion object {
        const val FIELD = "withdrawable_fen"
        val RETRY = hasText(WalletDraftTexts.text("state.retry")) and hasClickAction()
    }
}
