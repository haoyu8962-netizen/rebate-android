package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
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
 * 钱包首页缺金额时点了【重试】、结果还没回来就换了账号：上一个账号的结果不用，当前账号缺的仍说加载失败、仍不能提现
 * （BR-TEXT-10 细则「金额缺失」；规格 app-wallet §1「金额取不到」、§2）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletMissingRetryOwnerTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WalletVisualTestHost(rule) }

    @After fun close() = host.close()

    private val full = WalletVisualFixtures.summary("frozen")

    @Test fun aLateBalanceOfThePreviousAccountIsDropped() {
        lateRetry(JsonObject(full - "withdrawable_fen"))
        val buttons = rule.onAllNodes(hasTestTag(WalletTags.WALLET_WITHDRAW), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("【提现】仍置灰", buttons.all { SemanticsProperties.Disabled in it.config })
        rule.runOnIdle { host.controller.withdraw(host.controller.state.value.version) }
        rule.waitForIdle()
        assertTrue("不跳转", host.env.opened.isEmpty())
        assertEquals("不问资格", 0, host.api.rulesReads())
    }

    @Test fun aLateEstimateOfThePreviousAccountIsDropped() =
        lateRetry(
            JsonObject(full - setOf("estimated_total_fen", "estimated_fen", "pending_credit_fen", "pending_credit_paused_fen")),
        )

    private fun lateRetry(missing: JsonObject) {
        host.api.answer = WalletVisualFixtures.ok(missing)
        host.launch()
        val held = CompletableDeferred<Unit>().also { host.api.hold = it }
        rule.walletText(RETRY).performClick()
        rule.waitForIdle()
        host.api.hold = null
        host.switchAccount("wallet-visual-next")
        assertEquals("前提：新账号同样没取到", 1, rule.walletTextCount(FAILED))
        // 上一个账号的结果现在才到：金额齐全，与新账号的都不同
        host.api.answer =
            WalletVisualFixtures.ok(
                JsonObject(full + mapOf("withdrawable_fen" to JsonPrimitive(8765), "estimated_total_fen" to JsonPrimitive(7654))),
            )
        rule.runOnIdle { held.complete(Unit) }
        rule.waitForIdle()
        assertEquals("仍说加载失败", 1, rule.walletTextCount(FAILED))
        listOf("87.65", "76.54").forEach { assertEquals("不出现上一个账号的 $it", 0, rule.walletTextCount(it)) }
    }

    private companion object {
        const val RETRY = "重试"
        const val FAILED = "加载失败"
    }
}
