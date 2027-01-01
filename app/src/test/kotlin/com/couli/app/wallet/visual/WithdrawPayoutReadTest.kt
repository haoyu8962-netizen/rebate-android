package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 收款账号读不到（WAL-21）。依据：BR-WDR-02 细则「客户端查询失败…」①（失败进错误重试态，严禁当成未绑定）；规格 app-withdraw「局部取不到」「时效句」两行
 * （那一格换成加载失败加【重试】，【提交】置灰，两句时效说明都不出）；BR-TEXT-14 表 C state.load_failed.title、state.retry。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawPayoutReadTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun aFailedReadShowsLoadFailedInItsOwnPlaceNotAsUnbound() {
        unreadable()
        val failed = rule.onAllNodesWithText(LOAD_FAILED, substring = true, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("收款账号那一格写「加载失败」", failed.isNotEmpty())
        val balance = rule.onNodeWithTag(WalletTags.WITHDRAW_BALANCE).fetchSemanticsNode().boundsInRoot
        assertTrue("在原位置（余额卡下面），不是页顶一条", failed.all { it.boundsInRoot.top >= balance.bottom })
        rule.onAllNodes(hasText(RETRY) and hasClickAction()).assertCountEquals(1)
        rule.onNodeWithText("去绑定收款账号").assertDoesNotExist()
        rule.onNodeWithText("请先绑定收款账号").assertDoesNotExist()
        rule.onNodeWithTag(WalletTags.WITHDRAW_GUIDE).assertDoesNotExist()
    }

    @Test fun aFailedReadHidesBothTimingLines() {
        unreadable()
        timing(shown = false)
    }

    @Test fun aFailedReadDisablesSubmitAndSendsNothing() {
        unreadable()
        blockedSubmit()
    }

    @Test fun aTimedOutReadBehavesTheSame() {
        unreadable(ApiResult.TransportFailure("timeout", null, null, pendingKeyUnknown = false))
        assertNotEquals(0, loadFailed())
        timing(shown = false)
        blockedSubmit()
    }

    /** 断网时标题用「加载失败」还是「网络不可用」由通用状态的取法决定，这里只要求原位置有说法、有【重试】、不能提交。 */
    @Test fun anOfflineReadBehavesTheSame() {
        unreadable(ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false))
        blockedSubmit()
        timing(shown = false)
        val offline = rule.onAllNodesWithText("网络不可用", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size
        assertTrue("收款账号那一格说明没取到", loadFailed() + offline > 0)
        rule.onAllNodes(hasText(RETRY) and hasClickAction()).assertCountEquals(1)
        rule.onNodeWithText("去绑定收款账号").assertDoesNotExist()
    }

    /** 5xxxx 的说明仍带追踪号后 6 位（BR-TEXT-14 表 C「加载失败」一行）。 */
    @Test fun aServerErrorKeepsItsTraceTail() {
        unreadable()
        rule.onNodeWithText("abc123", substring = true, useUnmergedTree = true).assertExists()
    }

    /** 绑定了但缺必填字段：按取不到处理，不写成未绑定，也不拿剩下的字段拼一行。 */
    @Test fun anIncompleteAccountCountsAsUnreadable() {
        unreadable(WithdrawVisualFixtures.ok(JsonObject(WithdrawVisualFixtures.payout() - "masked_account")))
        assertNotEquals(0, loadFailed())
        rule.onNodeWithText("去绑定收款账号").assertDoesNotExist()
        timing(shown = false)
        blockedSubmit()
    }

    @Test fun retrySuccessRestoresTheAccountTimingLinesAndSubmit() {
        unreadable()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled()
        host.api.payout = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.payout())
        retry().performClick()
        rule.waitForIdle()
        rule.onNodeWithText(ACCOUNT, useUnmergedTree = true).assertExists()
        assertEquals(0, loadFailed())
        timing(shown = true)
        assertEquals("已填金额保留", "10", host.model.controller.state.value.amountText)
        assertEquals("重试不提交", 0, host.api.writes().size)
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(listOf("{\"amount_fen\":1000}"), host.api.writes().map { it.body })
    }

    @Test fun retryFailureStaysUnreadableAndEachTapReadsOnce() {
        unreadable()
        repeat(2) { round ->
            retry().performClick()
            rule.waitForIdle()
            assertEquals("每点一次只读一次", round + 2, payoutReads())
            assertNotEquals(0, loadFailed())
        }
        blockedSubmit()
    }

    /** 限流：同样是读不到；【重试】在禁用期内不可点。 */
    @Test fun aRateLimitedReadDisablesSubmitAndRetry() {
        filled()
        host.api.payout = WithdrawVisualFixtures.failure(42901)
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
        assertNotEquals(0, loadFailed())
        val reads = payoutReads()
        retry().assertIsNotEnabled().performClick()
        assertEquals(reads, payoutReads())
        blockedSubmit()
    }

    /** 原来读到过、回到前台重读失败：旧账号不再当成当前账号。 */
    @Test fun aFailedRereadDropsThePreviousAccount() {
        filled()
        host.api.payout = WithdrawVisualFixtures.failure()
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
        rule.onNodeWithText(ACCOUNT, useUnmergedTree = true).assertDoesNotExist()
        assertNotEquals(0, loadFailed())
        timing(shown = false)
        blockedSubmit()
    }

    /** 上面那一刻，之前画出来的【提交】再点也不发。 */
    @Test fun aSubmitDrawnBeforeTheFailedRereadSendsNothing() {
        filled()
        val old =
            checkNotNull(
                rule
                    .onNodeWithTag(WalletTags.WITHDRAW_SUBMIT)
                    .assertIsEnabled()
                    .fetchSemanticsNode()
                    .config[SemanticsActions.OnClick]
                    .action,
            )
        host.api.payout = WithdrawVisualFixtures.failure()
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
        rule.runOnIdle { old() }
        rule.waitForIdle()
        assertEquals(0, host.api.writes().size)
        assertEquals(0, host.keys)
    }

    /** 还在读：不能提交，也不说失败、不说未绑定。 */
    @Test fun submitWaitsForTheAccountWhileItIsStillLoading() {
        val hold = CompletableDeferred<Unit>()
        host.api.payoutHold = hold
        host.launch()
        host.input()
        host.settleEstimate()
        assertEquals(0, loadFailed())
        rule.onNodeWithText("去绑定收款账号").assertDoesNotExist()
        blockedSubmit()
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        rule.onNodeWithText(ACCOUNT, useUnmergedTree = true).assertExists()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsEnabled()
    }

    /** 没绑定是读到了的结论：由服务端 30305 引导，不走加载失败。 */
    @Test fun anUnboundAccountIsGuidedNotShownAsFailed() {
        host.api.rules = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.rules("blocked_30305"))
        host.api.payout = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.payout("empty"))
        host.launch()
        assertEquals(0, loadFailed())
        rule.onNode(hasText("去绑定收款账号") and hasClickAction()).assertExists()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled()
    }

    /** 未实名时账号接口回 30304：只按未实名引导。 */
    @Test fun anUnverifiedUserIsGuidedNotShownAsFailed() {
        host.api.rules = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.rules("blocked_30304"))
        host.api.payout = WithdrawVisualFixtures.failure(30304)
        host.launch()
        assertEquals(0, loadFailed())
        rule.onNode(hasText("去实名认证") and hasClickAction()).assertExists()
    }

    /** 换号之后，上一个账号迟到的收款账号不顶替当前账号「读不到」的结论。 */
    @Test fun aLateAccountOfThePreviousUserDoesNotCoverTheCurrentFailure() {
        val late = CompletableDeferred<Unit>()
        host.api.payoutHold = late
        host.launch()
        host.api.payoutHold = null
        host.api.payout = WithdrawVisualFixtures.failure()
        rule.runOnIdle {
            host.env.epoch++
            host.env.user = "withdraw-visual-next"
            host.model.controller.onSessionChanged()
        }
        rule.waitForIdle()
        host.input()
        host.settleEstimate()
        rule.runOnIdle { late.complete(Unit) }
        rule.waitForIdle()
        rule.onNodeWithText(ACCOUNT, useUnmergedTree = true).assertDoesNotExist()
        assertNotEquals(0, loadFailed())
        blockedSubmit()
    }

    /** 登录世代先变、页面还没收到换代通知时结果到达：不用这个结果，也不停在加载中，给【重试】。 */
    @Test fun aResultFromAnOlderSessionEndsTheLoadingWithoutBeingUsed() {
        val hold = CompletableDeferred<Unit>()
        host.api.payoutHold = hold
        host.launch()
        host.input()
        host.settleEstimate()
        rule.runOnIdle {
            host.env.epoch++
            hold.complete(Unit)
        }
        rule.waitForIdle()
        rule.onNodeWithText(ACCOUNT, useUnmergedTree = true).assertDoesNotExist()
        assertNotEquals(0, loadFailed())
        rule.onAllNodes(hasText(RETRY) and hasClickAction()).assertCountEquals(1)
        blockedSubmit()
    }

    // ---------------------------------------------------------------- 工具

    private fun filled() {
        host.launch()
        host.input()
        host.settleEstimate()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsEnabled()
    }

    private fun unreadable(result: ApiResult = WithdrawVisualFixtures.failure()) {
        host.api.payout = result
        host.launch()
        host.input()
        host.settleEstimate()
    }

    private fun loadFailed() = rule.onAllNodesWithText(LOAD_FAILED, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun retry(): SemanticsNodeInteraction = rule.onNode(hasText(RETRY) and hasClickAction()).performScrollTo()

    private fun payoutReads() = host.api.calls.count { it.operationId == "getPayoutAccount" }

    private fun timing(shown: Boolean) {
        val sla = rule.onNodeWithTag(WalletTags.WITHDRAW_SLA)
        val irrevocable = rule.onNodeWithText("提交后不能自行撤销，如需撤销请联系客服")
        if (shown) {
            sla.assertExists()
            irrevocable.assertExists()
        } else {
            sla.assertDoesNotExist()
            irrevocable.assertDoesNotExist()
        }
    }

    private fun blockedSubmit() {
        assertEquals("前提：金额已填，置灰不是因为没填", "10", host.model.controller.state.value.amountText)
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled().performClick()
        rule.waitForIdle()
        assertEquals(0, host.api.writes().size)
        assertEquals("不生成提现幂等键", 0, host.keys)
    }

    private companion object {
        const val LOAD_FAILED = "加载失败"
        const val RETRY = "重试"
        const val ACCOUNT = "支付宝 138****5678"
    }
}
