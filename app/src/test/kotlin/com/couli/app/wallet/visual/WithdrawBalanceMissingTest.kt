package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.wallet.walletRenderedText
import com.couli.core.network.ApiResult
import com.couli.core.wallet.WalletDraftTexts
import com.couli.feature.wallet.RETRY_SUFFIX
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 提现页读不到可提现余额（字段为 null 或没有这个字段；0 不算）。依据：BR-TEXT-10 细则「金额缺失」（缺的是这一块操作的依据时整块加载失败，依赖它的操作
 * 置灰，不让用户在缺数时提交）；规格 app-withdraw §1「局部取不到」、§2「页头」「时效句」、§3。只有余额卡换成加载失败加【重试】，收款账号照常；
 * 金额框、【全部提现】、【提交】置灰，快捷金额、本次上限、两句时效说明不出。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每种缺失与时机一条
class WithdrawBalanceMissingTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawVisualTestHost(rule) }

    @After fun close() = host.close()

    // ---------------------------------------------------------------- 进页就没有余额

    @Test fun anAbsentBalanceFailsOnlyTheBalanceCard() {
        opened(missing())
        onlyTheBalanceCardFailed()
    }

    @Test fun aNullBalanceFailsOnlyTheBalanceCard() {
        opened(with("withdrawable_fen" to JsonNull))
        onlyTheBalanceCardFailed()
    }

    private fun onlyTheBalanceCardFailed() {
        assertBalanceFailed()
        assertTrue("整页没有金额：${drawn()}", drawn().none { MONEY.containsMatchIn(it) })
        assertTrue("说明句照通用的一句：${drawn()}", WalletDraftTexts.text("state.load_failed.desc") in drawn())
        rule.onAllNodes(hasText(RETRY) and hasClickAction()).assertCountEquals(1)
        rule.onNodeWithTag(WalletTags.WITHDRAW_REMAINING).assertDoesNotExist()
        // 在原位置：收款账号上面；收款账号照常
        val payout = rule.onNodeWithTag(WalletTags.WITHDRAW_PAYOUT).fetchSemanticsNode().boundsInRoot
        val title =
            rule
                .onNodeWithText(FAILED, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("余额卡在收款账号上面：$title / $payout", title.bottom <= payout.top)
        rule.onNodeWithText("支付宝 138****5678", useUnmergedTree = true).assertExists()
    }

    @Test fun theAmountBoxAndBothButtonsAreGreyAndNothingIsOffered() {
        opened(missing())
        assertBalanceFailed()
        rule.onNodeWithTag(WalletTags.WITHDRAW_INPUT).assertIsNotEnabled()
        rule.onNodeWithTag(WalletTags.WITHDRAW_ALL).assertIsNotEnabled().performClick()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(WalletTags.WITHDRAW_MAX).assertDoesNotExist()
        listOf(500, 1000).forEach { rule.onNodeWithTag(WalletTags.WITHDRAW_QUICK_PREFIX + it).assertDoesNotExist() }
        timing(shown = false)
        rule.onNodeWithText(WalletDraftTexts.text("withdraw.realname_placeholder"), useUnmergedTree = true).assertDoesNotExist()
        assertEquals("", amount())
        nothingSent()
    }

    /** 直接触发按钮的回调也一样：不填金额、不生成幂等键、不发请求。 */
    @Test fun theCallbacksDoNothingWithoutABalance() {
        opened(missing())
        assertBalanceFailed()
        rule.runOnIdle {
            val controller = host.model.controller
            val version = controller.state.value.version
            val owner = controller.flow.owner
            host.model.fillAll(version, owner)
            host.model.fillQuick(version, 1000, owner)
            controller.submit(version, owner, 1000)
        }
        rule.waitForIdle()
        assertEquals("", amount())
        nothingSent()
    }

    /** 服务端本来就说不能提、又缺余额：仍是余额卡一块失败，不写 ¥0。 */
    @Test fun aBlockedAnswerWithoutABalanceStillFailsTheCard() {
        opened(JsonObject(WithdrawVisualFixtures.rules("blocked_30305") - "withdrawable_fen"))
        assertBalanceFailed()
        assertTrue("${drawn()}", drawn().none { MONEY.containsMatchIn(it) })
        rule.onNodeWithTag(WalletTags.WITHDRAW_INPUT).assertIsNotEnabled()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled()
        timing(shown = false)
    }

    // ---------------------------------------------------------------- 填好金额之后余额没了

    /** 回到前台重读没有余额：不留旧余额，已填金额保留，【提交】置灰；之前画出来的【提交】再点也不发。 */
    @Test fun losingTheBalanceAfterFillingInBlocksSubmitAndDropsTheOldBalance() {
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
        answer(missing())
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
        assertBalanceFailed()
        assertFalse("不留旧余额：${drawn()}", BALANCE in drawn())
        blockedSubmit()
        rule.runOnIdle { old() }
        rule.waitForIdle()
        nothingSent()
    }

    /** 填金额后的估算答复里没有余额：页头取最新一次的结果，同样不能提交。 */
    @Test fun anEstimateAnswerWithoutABalanceBlocksSubmit() {
        host.api.estimate = WithdrawVisualFixtures.ok(JsonObject(WithdrawVisualFixtures.rules("estimated") - "withdrawable_fen"))
        host.launch()
        host.input()
        host.settleEstimate()
        assertBalanceFailed()
        assertFalse("不留旧余额：${drawn()}", BALANCE in drawn())
        blockedSubmit()
    }

    // ---------------------------------------------------------------- 重试

    @Test fun retryBringsTheBalanceBackAndSubmitsTheKeptAmountOnce() {
        filled()
        answer(missing())
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
        assertBalanceFailed()
        val reads = reads()
        answer(WithdrawVisualFixtures.rules(), WithdrawVisualFixtures.rules("estimated"))
        retry().performClick()
        rule.waitForIdle()
        assertEquals("点一次只读一次", reads + 1, reads())
        assertEquals(0, failures())
        assertTrue("${drawn()}", BALANCE in drawn())
        rule.onNodeWithTag(WalletTags.WITHDRAW_INPUT).assertIsEnabled()
        rule.onNodeWithTag(WalletTags.WITHDRAW_ALL).assertIsEnabled()
        timing(shown = true)
        nothingSent()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(listOf("{\"amount_fen\":1000}"), host.api.writes().map { it.body })
    }

    /** 重试仍没有余额、服务端错误、超时、断网：余额卡还在说没取到，【重试】还在，始终不能提交。 */
    @Test fun aRetryThatDoesNotHelpKeepsTheCardAndTheButton() {
        opened(missing())
        assertBalanceFailed()
        listOf(
            WithdrawVisualFixtures.ok(missing()),
            WithdrawVisualFixtures.failure(),
            ApiResult.TransportFailure("timeout", null, null, pendingKeyUnknown = false),
            ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false),
        ).forEachIndexed { index, result ->
            host.api.rules = result
            retry().performClick()
            rule.waitForIdle()
            assertEquals("第 ${index + 1} 次：点一次只读一次", index + 2, reads())
            assertTrue("第 ${index + 1} 次：还在说没取到：${drawn()}", drawn().any { it == FAILED || it == OFFLINE })
            assertTrue("第 ${index + 1} 次：不写余额：${drawn()}", drawn().none { MONEY.containsMatchIn(it) })
            rule.onNodeWithTag(WalletTags.WITHDRAW_LOAD_ERROR).assertDoesNotExist()
            rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled()
        }
        nothingSent()
    }

    /** 限流：【重试】在禁用期内不可点。 */
    @Test fun aRateLimitedRetryGreysTheButton() {
        opened(missing())
        assertBalanceFailed()
        host.api.rules = WithdrawVisualFixtures.failure(42901)
        retry().performClick()
        rule.waitForIdle()
        val reads = reads()
        // 收款账号同时被限流，那一格也有自己的【重试】，同样不可点
        val buttons = rule.onAllNodes(RETRY_BUTTON)
        assertTrue("余额卡的【重试】还在", buttons.fetchSemanticsNodes().isNotEmpty())
        repeat(buttons.fetchSemanticsNodes().size) { buttons[it].assertIsNotEnabled().performClick() }
        rule.waitForIdle()
        assertEquals(reads, reads())
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled()
    }

    /** 重试还没回来：再点不重复请求，也不能提交；回来了才恢复。 */
    @Test fun repeatedTapsWhileWaitingReadOnceAndStayBlocked() {
        filled()
        answer(missing())
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
        assertBalanceFailed()
        val reads = reads()
        val held = CompletableDeferred<Unit>().also { host.api.estimateHold = it }
        answer(WithdrawVisualFixtures.rules(), WithdrawVisualFixtures.rules("estimated"))
        retry().performClick()
        rule.waitForIdle()
        repeat(2) {
            val again = rule.onAllNodes(RETRY_BUTTON or (hasText(LOADING) and hasClickAction()))
            if (again.fetchSemanticsNodes().isNotEmpty()) again[0].performClick()
            rule.waitForIdle()
        }
        assertEquals("等待中只有一个请求", reads + 1, reads())
        assertFalse("等待中不写余额：${drawn()}", BALANCE in drawn())
        blockedSubmit()
        rule.runOnIdle { held.complete(Unit) }
        rule.waitForIdle()
        assertTrue("${drawn()}", BALANCE in drawn())
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsEnabled()
    }

    /** 换账号之后，上一个账号迟到的重取结果不用：当前账号仍是没取到余额。 */
    @Test fun aLateRetryOfThePreviousAccountIsDropped() {
        filled()
        answer(missing())
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
        assertBalanceFailed()
        val held = CompletableDeferred<Unit>().also { host.api.estimateHold = it }
        retry().performClick()
        rule.waitForIdle()
        rule.runOnIdle {
            host.env.epoch++
            host.env.user = "withdraw-visual-next"
            host.model.controller.onSessionChanged()
        }
        rule.waitForIdle()
        assertBalanceFailed()
        host.api.estimate =
            WithdrawVisualFixtures.ok(JsonObject(WithdrawVisualFixtures.rules("estimated") + ("withdrawable_fen" to JsonPrimitive(8765))))
        rule.runOnIdle { held.complete(Unit) }
        rule.waitForIdle()
        assertBalanceFailed()
        assertFalse("上一个账号的余额：${drawn()}", "¥87.65" in drawn())
        assertEquals("新账号的金额框是空的", "", amount())
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled()
        nothingSent()
    }

    // ---------------------------------------------------------------- 与缺失分开的几种

    /** 余额就是 0：照写 ¥0，不算没取到。 */
    @Test fun aZeroBalanceIsShownAsZero() {
        opened(JsonObject(WithdrawVisualFixtures.rules("blocked_below_min") + ("withdrawable_fen" to JsonPrimitive(0))))
        assertEquals("${drawn()}", 1, drawn().count { it == "¥0" })
        assertEquals(0, failures())
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled()
    }

    /** 余额不是整数分：不猜数值，说加载失败，不能提交。 */
    @Test fun anUnreadableBalanceIsNeverTurnedIntoANumber() {
        val bad = listOf(JsonPrimitive("1234"), JsonPrimitive(12.5), JsonPrimitive(true), JsonObject(emptyMap()))
        opened(with("withdrawable_fen" to bad.first()))
        bad.forEach { value ->
            answer(with("withdrawable_fen" to value))
            rule.runOnIdle { host.model.controller.retry() }
            rule.waitForIdle()
            assertTrue("$value：说加载失败：${drawn()}", failures() > 0)
            assertTrue("$value：不写金额：${drawn()}", drawn().none { MONEY.containsMatchIn(it) })
            assertEquals("$value：没有可点的【提交】", 0, enabledSubmits())
        }
    }

    /** 缺的是本次上限：不拿余额顶替，不写「本次最多可提」，【全部提现】填不出金额。 */
    @Test fun aMissingLimitIsNotReplacedByTheBalance() {
        opened(JsonObject(WithdrawVisualFixtures.rules() - "max_withdrawable_fen"))
        assertTrue("${drawn()}", drawn().none { it == "¥0" || "本次最多可提" in it })
        rule.runOnIdle {
            val controller = host.model.controller
            host.model.fillAll(controller.state.value.version, controller.flow.owner)
        }
        rule.waitForIdle()
        assertEquals("", amount())
        nothingSent()
    }

    /** 上一笔还在待确认：照旧只处理那一笔，缺余额不影响确认入口，也没有【提交】。 */
    @Test fun aPendingWithdrawalStaysUsableWithoutABalance() {
        host.api.pending = WithdrawVisualFixtures.pending()
        opened(missing())
        rule.onNodeWithTag(WalletTags.PENDING_CARD).assertExists()
        rule.onNodeWithTag(WalletTags.PENDING_CONFIRM).assertIsEnabled()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertDoesNotExist()
        nothingSent()
    }

    // ---------------------------------------------------------------- 工具

    private fun missing() = JsonObject(WithdrawVisualFixtures.rules() - "withdrawable_fen")

    private fun with(vararg fields: Pair<String, JsonElement>) = JsonObject(WithdrawVisualFixtures.rules() + fields)

    /** 接下来不带金额、带金额的规则答复。 */
    private fun answer(
        rules: JsonObject,
        estimate: JsonObject = rules,
    ) {
        host.api.rules = WithdrawVisualFixtures.ok(rules)
        host.api.estimate = WithdrawVisualFixtures.ok(estimate)
    }

    private fun opened(rules: JsonObject) {
        answer(rules)
        host.launch()
    }

    private fun filled() {
        host.launch()
        host.input()
        host.settleEstimate()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsEnabled()
    }

    private fun assertBalanceFailed() {
        rule.onNodeWithTag(WalletTags.WITHDRAW_LOAD_ERROR).assertDoesNotExist()
        assertEquals("余额卡写「加载失败」：${drawn()}", 1, failures())
        rule.onAllNodes(RETRY_BUTTON).assertCountEquals(1)
        assertTrue("不写 ¥0、不写「—」：${drawn()}", drawn().none { it == "¥0" || DASH in it })
    }

    private fun drawn(): List<String> =
        rule
            .onAllNodes(SemanticsMatcher("画出来的字") { it.walletRenderedText() != null }, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { it.walletRenderedText() }

    private fun failures() = drawn().count { it == FAILED }

    private fun retry(): SemanticsNodeInteraction = rule.onNode(RETRY_BUTTON).performScrollTo()

    private fun reads() = host.api.calls.count { it.operationId == "getWithdrawRules" }

    private fun amount() = host.model.controller.state.value.amountText

    private fun enabledSubmits() =
        rule
            .onAllNodes(hasTestTag(WalletTags.WITHDRAW_SUBMIT))
            .fetchSemanticsNodes()
            .count { SemanticsProperties.Disabled !in it.config }

    private fun nothingSent() {
        assertEquals("不提交", 0, host.api.writes().size)
        assertEquals("不生成提现幂等键", 0, host.keys)
    }

    private fun blockedSubmit() {
        assertEquals("前提：金额已填，置灰不是因为没填", "10", amount())
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled().performClick()
        rule.waitForIdle()
        nothingSent()
    }

    private fun timing(shown: Boolean) {
        val lines = listOf(rule.onNodeWithTag(WalletTags.WITHDRAW_SLA), rule.onNodeWithText("提交后不能自行撤销，如需撤销请联系客服"))
        lines.forEach { if (shown) it.assertExists() else it.assertDoesNotExist() }
    }

    private companion object {
        const val FAILED = "加载失败"
        const val OFFLINE = "网络不可用"
        const val RETRY = "重试"
        const val LOADING = "加载中"
        const val DASH = "—"
        const val BALANCE = "¥12.34"
        val MONEY = Regex("¥-?[0-9]")

        /** 余额卡的【重试】（重取失败时页顶错误条自带的那个不算）。 */
        val RETRY_BUTTON: SemanticsMatcher =
            hasText(RETRY) and hasClickAction() and hasTestTag(WalletTags.WITHDRAW_READ_ERROR + RETRY_SUFFIX).not()
    }
}
