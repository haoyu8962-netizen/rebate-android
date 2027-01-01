package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.wallet.WalletDraftTexts
import com.couli.core.wallet.WalletTexts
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

/**
 * 「现在不能提」的去处（WAL-19、WAL-20）。依据：BR-TEXT-14 表 B 30303.account_frozen、30303.self_purchase_required 两行，表 C「提现页·前置引导按钮」一行，
 * BR-WDR-07 细则「前置步骤的回流」（用户点了才去，保留金额，不提交），规格 app-withdraw §3「现在不能提」的去处按钮。
 * 能不能提只看服务端给的结论，这里不验判断。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawBlockExitTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawVisualTestHost(rule) }

    @After fun close() = host.close()

    // ---------------------------------------------------------------- 三种去处

    @Test fun frozenAccountOffersCustomerServiceBelowTheReason() {
        blocked(30303, "account_frozen")
        host.input()
        host.settleEstimate()
        val before = host.api.events.toList()
        exitBelow("提现已暂停，如有疑问请联系客服", "联系客服").performTouchInput { click(center) }
        assertEquals("与同页安全校验弹窗同一个客服出口", listOf("Withdraw"), host.env.appeals)
        assertEquals("不打开别的页面", 0, host.env.opened.size)
        untouched(before)
    }

    @Test fun missingSelfPurchaseOffersHomeBelowTheReason() {
        blocked(30303, "self_purchase_required")
        host.input()
        host.settleEstimate()
        val before = host.api.events.toList()
        exitBelow("需有近期已确认收货的自购订单才能提现", "去首页逛逛").performTouchInput { click(center) }
        assertEquals("去首页，不带参数", listOf("Home" to JsonObject(emptyMap())), host.env.opened)
        assertEquals(0, host.env.appeals.size)
        untouched(before)
    }

    @Test fun payeeNameMismatchOffersChangingTheAccountInsteadOfBinding() {
        blocked(30307)
        host.input()
        host.settleEstimate()
        val before = host.api.events.toList()
        exitBelow("收款账号姓名与实名姓名不一致，请修改收款账号", "修改收款账号").performTouchInput { click(center) }
        rule.onNodeWithText("去绑定收款账号").assertDoesNotExist()
        assertEquals(listOf("PayoutAccount"), host.env.opened.map { it.first })
        untouched(before)
    }

    /** 提交后才收到 30307、当时页面不可见：回来看到的手动入口也写【修改收款账号】。 */
    @Test fun payeeNameMismatchAfterSubmitUsesTheSameWords() {
        submitHidden(30307)
        rule.onNodeWithText("去绑定收款账号").assertDoesNotExist()
        rule.onNode(hasText("修改收款账号") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("PayoutAccount"), host.env.opened.map { it.first })
        assertEquals("不自动重交", 1, host.api.writes().size)
    }

    // ---------------------------------------------------------------- 边界

    /** 只提示的码、30303 的其他原因、不认识的码和原因：没有任何去处按钮。 */
    @Test fun otherReasonsStayPlainNotices() {
        blocked(30301)
        val plain =
            listOf(30301, 30302, 30306, 10006, 44001, 39999).map { it to null } +
                listOf("below_min", "daily_count", "monthly_count", "payee_daily_count", "payee_daily_users", "not_in_contract", null)
                    .map { 30303 to it }
        plain.forEach { (code, reason) ->
            again(rules(false, code, reason))
            rule.onNodeWithTag(WalletTags.WITHDRAW_GUIDE).assertExists()
            noExit("$code/$reason")
        }
    }

    /** 能提的时候，即使带着码也不出原因和去处。 */
    @Test fun noExitWhileWithdrawingIsAllowed() {
        host.api.rules = WithdrawVisualFixtures.ok(rules(true, 30303, "account_frozen"))
        host.launch()
        rule.onNodeWithTag(WalletTags.WITHDRAW_GUIDE).assertDoesNotExist()
        noExit("can_withdraw=true")
    }

    /** 换了账号之后，上一个账号画出来的按钮再点没有反应。 */
    @Test fun anExitDrawnForThePreviousAccountDoesNothing() {
        blocked(30303, "account_frozen")
        val old =
            checkNotNull(
                rule
                    .onNode(hasText("联系客服") and hasClickAction())
                    .fetchSemanticsNode()
                    .config[SemanticsActions.OnClick]
                    .action,
            )
        host.api.rules = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.rules())
        rule.runOnIdle {
            host.env.epoch++
            host.env.user = "withdraw-visual-next"
            host.model.controller.onSessionChanged()
            old()
        }
        rule.waitForIdle()
        assertEquals(0, host.env.appeals.size)
        assertEquals(0, host.env.opened.size)
    }

    // ---------------------------------------------------------------- 按钮的字取规则登记的键

    @Test fun realNameButtonReadsItsRegisteredKey() = readsKey("withdraw.go_real_name", 30304)

    @Test fun payoutAccountButtonReadsItsRegisteredKey() = readsKey("withdraw.go_payout_account", 30305)

    @Test fun laborAgreementButtonReadsItsRegisteredKey() = readsKey("withdraw.go_labor_agreement", 10004)

    @Test fun rulesButtonReadsItsRegisteredKey() = readsKey("withdraw.go_rules", 30309)

    @Test fun homeButtonReadsItsRegisteredKey() = readsKey("favorites.go_home", 30303, "self_purchase_required")

    @Test fun manualEntryAfterSubmitReadsTheRegisteredKey() {
        host.texts = renamed("withdraw.go_labor_agreement")
        submitHidden(10004, """{"consent_type":"labor_agreement"}""")
        rule.onNode(hasText(RENAMED) and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("LaborAgreement"), host.env.opened.map { it.first })
    }

    /** 文案没被后台改过时，四个按钮的字就是 BR-TEXT-14 表 C 那一行。 */
    @Test fun fourButtonsKeepTheirRegisteredWords() {
        blocked(30304)
        listOf(30304 to "去实名认证", 30305 to "去绑定收款账号", 10004 to "去签署劳务协议", 30309 to "查看提现规则").forEach { (code, words) ->
            again(rules(false, code, null))
            rule.onAllNodes(hasText(words) and hasClickAction()).assertCountEquals(1)
        }
        assertEquals("去实名认证", WalletDraftTexts.text("withdraw.go_real_name"))
    }

    // ---------------------------------------------------------------- 工具

    private fun rules(
        can: Boolean,
        code: Int,
        reason: String?,
    ): JsonObject =
        JsonObject(
            WithdrawVisualFixtures.rules(if (can) "normal" else "blocked_30306") +
                mapOf("block_code" to JsonPrimitive(code), "block_reason" to (reason?.let(::JsonPrimitive) ?: JsonNull)),
        )

    private fun blocked(
        code: Int,
        reason: String? = null,
    ) {
        host.api.rules = WithdrawVisualFixtures.ok(rules(false, code, reason))
        host.api.estimate = host.api.rules
        host.launch()
    }

    /** 同一页回到前台重取规则。 */
    private fun again(rules: JsonObject) {
        host.api.rules = WithdrawVisualFixtures.ok(rules)
        rule.runOnIdle { host.model.controller.onResume() }
        rule.waitForIdle()
    }

    /** 提交之后、结果到达之前离开前台，结果到了再回来。 */
    private fun submitHidden(
        code: Int,
        data: String = "{}",
    ) {
        val hold = CompletableDeferred<Unit>()
        host.api.writeHold = hold
        host.api.write = WithdrawVisualFixtures.failure(code, data)
        host.launch()
        host.input()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).performClick()
        rule.runOnIdle {
            host.model.controller.onVisibility(false)
            hold.complete(Unit)
        }
        rule.waitForIdle()
        rule.runOnIdle { host.model.controller.onVisibility(true) }
        rule.waitForIdle()
        assertEquals("前提：没有自动跳走", 0, host.env.opened.size)
    }

    private fun exitBelow(
        reason: String,
        label: String,
    ): SemanticsNodeInteraction {
        val sentence = rule.onNodeWithText(reason).performScrollTo().fetchSemanticsNode()
        val button = rule.onNode(hasText(label) and hasClickAction()).performScrollTo()
        assertTrue("去处在原因句下方", button.fetchSemanticsNode().positionInRoot.y >= sentence.positionInRoot.y + sentence.size.height)
        return button
    }

    /** 点去处不提交、不重发读取、不改已填金额。 */
    private fun untouched(before: List<String>) {
        rule.waitForIdle()
        assertEquals(before, host.api.events)
        assertEquals(0, host.api.writes().size)
        assertEquals(0, host.keys)
        assertEquals("10", host.model.controller.state.value.amountText)
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsNotEnabled()
    }

    private fun noExit(case: String) {
        EXITS.forEach { label ->
            val found = rule.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().size
            assertEquals("$case 不该有【$label】", 0, found)
        }
    }

    private fun readsKey(
        key: String,
        code: Int,
        reason: String? = null,
    ) {
        host.texts = renamed(key)
        blocked(code, reason)
        rule.onNode(hasText(RENAMED) and hasClickAction()).assertExists("$code 的按钮要取键 $key")
    }

    /** 只把一个键改成别的字，其余照常。 */
    private fun renamed(target: String): WalletTexts =
        object : WalletTexts by WalletDraftTexts {
            override fun text(key: String): String = if (key == target) RENAMED else WalletDraftTexts.text(key)
        }

    private companion object {
        const val RENAMED = "后台改过的按钮字"
        val EXITS = listOf("联系客服", "去首页逛逛", "修改收款账号", "去实名认证", "去绑定收款账号", "去签署劳务协议", "查看提现规则")
    }
}
