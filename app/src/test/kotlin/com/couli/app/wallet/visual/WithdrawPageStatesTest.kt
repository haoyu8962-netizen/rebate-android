package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.productPixels
import com.couli.core.network.ApiResult
import com.couli.core.wallet.WalletDraftTexts
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 提现页的进页加载、整页取不到、预计到账说明与待确认一屏（WAL-23、24、28、30）。
 * 依据：规格 app-withdraw §1「进页加载、整页取不到」「上一笔结果未知」、§3 文案键；BR-TEXT-14 表 C；稿 cashForm.pending / still。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawPageStatesTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawVisualTestHost(rule) }

    @After fun close() = host.close()

    // ---------------------------------------------------------------- 进页加载

    @Test fun loadingDrawsBlocksAndADisabledSubmitAndSaysLoadingOnce() {
        host.api.readHold = CompletableDeferred()
        host.launch()
        val spoken =
            rule
                .onAllNodes(hasContentDescription(LOADING))
                .assertCountEquals(1)
                .fetchSemanticsNodes()
                .single()
        assertEquals(LiveRegionMode.Polite, spoken.config[SemanticsProperties.LiveRegion])
        val muted = host.colors.getValue("background.muted")
        val image = rule.productPixels()
        assertTrue("骨架要看得见", image.recordColorCount(spoken.boundsInRoot, muted.argb()) > 1_000)
        rule.onNodeWithText(SUBMIT).assertIsNotEnabled().performClick()
        assertEquals(0, host.api.writes().size)
        rule.onNodeWithTag(WalletTags.WITHDRAW_INPUT).assertDoesNotExist()
        rule.runOnIdle { host.api.readHold!!.complete(Unit) }
        rule.waitForIdle()
        rule.onAllNodes(hasContentDescription(LOADING)).assertCountEquals(0)
        rule.onNodeWithTag(WalletTags.WITHDRAW_INPUT).assertExists()
    }

    @Test fun loadingKeepsThePendingCardAboveTheSkeleton() {
        host.api.readHold = CompletableDeferred()
        host.api.pending = WithdrawVisualFixtures.pending()
        host.launch()
        val card = rule.onNodeWithTag(WalletTags.PENDING_CARD).fetchSemanticsNode().boundsInRoot
        val skeleton = rule.onNode(hasContentDescription(LOADING)).fetchSemanticsNode().boundsInRoot
        assertTrue(card.bottom < skeleton.top)
    }

    // ---------------------------------------------------------------- 整页取不到

    @Test fun offlineSaysNetworkUnavailable() {
        host.api.rules = ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false)
        failedPage("网络不可用", "请检查网络后重试")
    }

    @Test fun aServerErrorSaysLoadFailedWithItsTraceTail() {
        host.api.rules = WithdrawVisualFixtures.failure()
        failedPage("加载失败", "abc123")
    }

    @Test fun aTimeoutIsNotCalledOffline() {
        host.api.rules = ApiResult.TransportFailure("timeout", null, null, pendingKeyUnknown = false)
        failedPage("加载失败", "网络不稳定，请重试")
    }

    @Test fun unusableDataSaysTheContentDidNotLoad() {
        host.api.rules = WithdrawVisualFixtures.ok()
        failedPage("加载失败", "内容没有加载出来，请重试")
    }

    // ---------------------------------------------------------------- 预计到账说明

    @Test fun estimateHelpUsesItsOwnThreeSentences() {
        host.launch()
        host.input()
        host.settleEstimate()
        rule.onNodeWithContentDescription("预计到账说明").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(WalletTags.HELP_SHEET).assertExists()
        listOf("预计到账", "预计到账 = 提现金额 − 手续费 − 代扣个税；本次有手续费或代扣个税时会列在预计到账后面", "以实际到账为准")
            .forEach { rule.onNodeWithText(it).assertExists() }
        rule.onNodeWithText(WalletDraftTexts.text("wallet.help.fee_tax")).assertDoesNotExist()
        rule.onNodeWithTag(WalletTags.HELP_OK).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(WalletTags.HELP_SHEET).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 待确认只剩一张卡

    @Test fun pendingShowsOnlyItsCardAndTwoStackedFullWidthButtons() {
        host.api.pending = WithdrawVisualFixtures.pending()
        host.launch()
        listOf(
            WalletTags.WITHDRAW_BALANCE,
            WalletTags.WITHDRAW_INPUT,
            WalletTags.WITHDRAW_PAYOUT,
            WalletTags.WITHDRAW_SLA,
            WalletTags.WITHDRAW_SUBMIT,
            WalletTags.WITHDRAW_RULES_LINK,
        ).forEach { rule.onNodeWithTag(it).assertDoesNotExist() }
        val card = rule.onNodeWithTag(WalletTags.PENDING_CARD).fetchSemanticsNode().boundsInRoot
        val confirm =
            rule
                .onNodeWithTag(WalletTags.PENDING_CONFIRM)
                .assertIsEnabled()
                .fetchSemanticsNode()
                .boundsInRoot
        val abandon =
            rule
                .onNodeWithTag(WalletTags.PENDING_ABANDON)
                .assertIsEnabled()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("按钮在卡片外面", card.bottom < confirm.top)
        assertTrue("【确认】在上", confirm.bottom < abandon.top)
        listOf(confirm, abandon).forEach {
            assertEquals(card.left, it.left, 1f)
            assertEquals(card.right, it.right, 1f)
        }
        val image = rule.productPixels()
        assertEquals("卡里没有黄色提示条", 0, image.recordColorCount(card, host.colors.getValue("status.warning.background").argb()))
        assertTrue("【放弃】浅品牌色", image.recordColorCount(abandon, host.colors.getValue("brand.subtle").argb()) > 1_000)
        val title = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        title.assertCountEquals(1)
    }

    @Test fun abandoningBringsTheFormBack() {
        WithdrawVisualScenes(rule, host).show("abandoned")
        rule.onNodeWithTag(WalletTags.PENDING_CARD).assertDoesNotExist()
        rule.onNodeWithTag(WalletTags.WITHDRAW_INPUT).assertIsEnabled()
        host.input()
        host.settleEstimate()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).assertIsEnabled()
        assertEquals("放弃不等于重新提交", 0, host.api.writes().size)
    }

    private fun failedPage(
        title: String,
        message: String,
    ) {
        host.launch()
        rule.onNodeWithTag(WalletTags.WITHDRAW_LOAD_ERROR).assertExists()
        rule.onNodeWithText(title).assertExists()
        rule.onNodeWithText(message, substring = true).assertExists()
        rule.onNodeWithTag(WalletTags.WITHDRAW_INPUT).assertDoesNotExist()
        rule.onNodeWithText(SUBMIT).assertDoesNotExist()
        host.api.rules = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.rules())
        rule.onNode(hasText("重试") and hasClickAction()).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(WalletTags.WITHDRAW_LOAD_ERROR).assertDoesNotExist()
        rule.onNodeWithTag(WalletTags.WITHDRAW_INPUT).assertExists()
    }

    private companion object {
        const val LOADING = "加载中"
        const val SUBMIT = "提交"
    }
}
