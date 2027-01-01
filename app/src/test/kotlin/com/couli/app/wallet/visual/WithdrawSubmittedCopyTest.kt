package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.wallet.FormOwner
import com.couli.feature.wallet.WalletTags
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
 * 提现页自己的提交成功说法（WAL-29）：只有「已提交」这一句（BR-TEXT-14 表 C withdraw_detail.submitted；docs/changes/20261229「提现提交后只出一句『已提交』」）。
 * 换到提现记录之后的那一次见 AppWalletIntegrationTest。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawSubmittedCopyTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun successIsNotReadOutInAnyOtherWords() {
        submit()
        assertEquals("前提：已换到提现记录", listOf("WithdrawRecords"), host.env.replaced.map { it.first })
        val other = host.spoken.filter { it.contains("提现申请") || it.contains("审核中") || it.contains("正在打开") }
        assertEquals("读屏不说别的句子", emptyList<String>(), other)
        assertTrue("「已提交」至多一次：${host.spoken}", host.spoken.count { it == SUBMITTED } <= 1)
    }

    @Test fun aRejectedPageChangeShowsOnlySubmittedAndKeepsTheRecordsEntry() {
        host.env.acceptReplace = false
        submit()
        rule.onNodeWithText(SUBMITTED).assertExists()
        assertFalse("这张卡已经说过，不再留给提现记录页", host.deps.submitted.take(FormOwner(host.env.account(), host.env.epoch), "W_VISUAL_C"))
        assertEquals(0, rule.onAllNodesWithText("正在打开", substring = true).fetchSemanticsNodes().size)
        rule.onNode(hasText("查看提现记录") and hasClickAction()).performClick()
        assertEquals(listOf("WithdrawRecords"), host.env.opened.map { it.first })
        assertEquals("这张卡仍拦住再次提交", 1, host.api.writes().size)
    }

    /** 重建后恢复的表单只知道「本页有过提现操作」，不能说成已提交。 */
    @Test fun aRestoredFormDoesNotClaimSubmitted() {
        host.saved["withdraw.succeeded"] = true
        host.launch()
        rule.onNodeWithText("本页已有提现操作，请到提现记录查看结果").assertExists()
        rule.onNodeWithText(SUBMITTED).assertDoesNotExist()
        assertEquals(0, host.spoken.count { it.contains(SUBMITTED) })
        assertEquals(0, host.api.writes().size)
    }

    private fun submit() {
        host.api.write = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.obj("""{"withdrawal_id":"W_VISUAL_C"}"""))
        host.launch()
        host.input()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).performClick()
        rule.waitForIdle()
        assertEquals(1, host.api.writes().size)
    }

    private companion object {
        const val SUBMITTED = "已提交"
    }
}
