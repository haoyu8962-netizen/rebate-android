package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 一笔记录四个金额都取不到、点了【重试】之后的归属与限流（提现记录规格 §1「金额取不到」、§4 getWithdrawal；BR-TEXT-10 细则「金额缺失」）：
 * 换了登录之后才回来的结果不用；被限流时记录和【重试】都还在，不连续请求。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawRecordsMissingAmountOwnerTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawRecordsVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun aLateRetryOfThePreviousLoginIsDropped() {
        opened()
        val held = CompletableDeferred<Unit>().also { host.api.detailHold = it }
        host.api.detailAnswers[ID] = ok(good())
        retry().performClick()
        rule.waitForIdle()
        // 重新登录：列表按新登录重取，这一笔仍没有金额
        host.api.detailHold = null
        host.api.detailAnswers[ID] = ok(noAmounts())
        rule.runOnIdle {
            host.env.epoch++
            host.controller.onSessionChanged()
        }
        rule.waitForIdle()
        rule.recordText(FAILED, ID).assertIsDisplayed()
        rule.runOnIdle { held.complete(Unit) }
        rule.waitForIdle()
        rule.recordText(FAILED, ID).assertIsDisplayed()
        assertFalse("上一次登录的金额：${rule.drawnTexts()}", rule.drawnTexts().any { "¥" in it })
    }

    @Test fun aRateLimitedRetryKeepsTheRecordAndStopsAsking() {
        opened()
        host.api.detailAnswers[ID] = WithdrawRecordsVisualFixtures.failure(42901)
        retry().performClick()
        rule.waitForIdle()
        val calls = host.api.calls.size
        retry().performClick()
        rule.waitForIdle()
        assertEquals("禁用期内不再请求", calls, host.api.calls.size)
        rule.record(ID).assertIsDisplayed()
        rule.recordText(FAILED, ID).assertIsDisplayed()
        assertFalse(rule.drawnTexts().any { "¥" in it })
    }

    private fun opened() {
        host.api.answer = ok(WithdrawRecordsVisualFixtures.list(noAmounts()))
        host.launch()
        rule.recordText(FAILED, ID).assertIsDisplayed()
    }

    private fun retry() =
        rule.onNode(hasText("重试") and hasClickAction() and hasAnyAncestor(hasTestTag(WalletTags.RECORD_PREFIX + ID))).performScrollTo()

    private fun good() = WithdrawRecordsVisualFixtures.detail("independent")

    private fun noAmounts() = JsonObject(good() - setOf("amount_fen", "fee_fen", "tax_fen", "net_fen"))

    private fun ok(data: JsonObject) = WithdrawRecordsVisualFixtures.ok(data)

    private companion object {
        const val ID = "INDEPENDENT"
        const val FAILED = "加载失败"
    }
}
