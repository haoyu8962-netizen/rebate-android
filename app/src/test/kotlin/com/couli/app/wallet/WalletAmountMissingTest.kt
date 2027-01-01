package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.wallet.WalletDraftTexts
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
 * 钱包首页的金额缺失（BR-TEXT-10 细则「金额缺失」；规格 app-wallet §1「金额取不到」、§2、§3、§6 V-3）：字段为 null 或没有这个字段都算缺失，0 不算。
 * 单项缺失只那一格写「—」；可提现余额缺失时余额卡换成加载失败、不能提现；预估金额全部缺失时只有预估一块换成加载失败；
 * 金额隐藏时一律写遮罩，看不出缺没缺。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每个缺失范围一条
class WalletAmountMissingTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WalletVisualTestHost(rule) }

    @After fun close() = host.close()

    /** 每一格金额都不同、都不是 0，哪一格变了一眼可查：可提现 2.34、冻结 10、已提现 5、预估 56.78、已收货 34.56、暂缓 4.56。 */
    private val full = JsonObject(WalletVisualFixtures.summary("frozen") + ("pending_credit_paused_fen" to JsonPrimitive(456)))

    private fun JsonObject.without(vararg keys: String) = JsonObject(this - keys.toSet())

    private fun JsonObject.nulled(vararg keys: String) = JsonObject(this + keys.associateWith { JsonNull })

    private fun launch(
        data: JsonObject,
        hidden: Boolean = false,
    ) {
        host.api.answer = WalletVisualFixtures.ok(data)
        host.launch(hidden = hidden)
    }

    private fun refresh(data: JsonObject) = host.refresh(WalletVisualFixtures.ok(data))

    private fun nodes(match: (SemanticsNode) -> Boolean): List<SemanticsNode> =
        rule.onAllNodes(SemanticsMatcher("页面节点", match), useUnmergedTree = true).fetchSemanticsNodes()

    private fun drawn(): List<String> = nodes { it.walletRenderedText() != null }.mapNotNull { it.walletRenderedText() }

    private fun spoken(): List<String> =
        nodes { true }.flatMap {
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                it.config
                    .getOrNull(SemanticsProperties.Text)
                    .orEmpty()
                    .map { text -> text.text }
        }

    private fun assertDrawn(
        text: String,
        times: Int = 1,
    ) = assertEquals("「$text」的个数：${drawn()}", times, drawn().count { it == text })

    /** 页面上的金额（带「¥」的字）与占位，按 [expected] 原样各一处。 */
    private fun assertAmounts(vararg expected: String) =
        assertEquals(expected.sorted(), drawn().filter { '¥' in it || DASH in it }.sorted())

    private fun assertSpokenMissing(label: String) {
        val texts = spoken()
        assertEquals("「$label」读作暂时取不到：$texts", 1, texts.count { it.startsWith(label) && it.endsWith(MISSING) })
        assertTrue("不读占位符号：$texts", texts.none { DASH in it })
    }

    private fun assertFailedBlocks(count: Int) {
        assertDrawn(FAILED, count)
        assertDrawn(RETRY, count)
    }

    /** 【提现】点不动：按钮不在或置灰，直接触发回调（含读取限流期间）也不问资格、不跳转。 */
    private fun assertWithdrawBlocked() {
        val buttons = rule.onAllNodes(hasTestTag(WalletTags.WALLET_WITHDRAW), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("【提现】置灰", buttons.all { SemanticsProperties.Disabled in it.config })
        val reads = host.api.rulesReads()
        val tap = {
            rule.runOnIdle { host.controller.withdraw(host.controller.state.value.version) }
            rule.waitForIdle()
        }
        tap()
        rule.runOnIdle { host.gates.read.start(60_000) }
        tap()
        rule.runOnIdle { host.gates.read.reset() }
        rule.waitForIdle()
        assertTrue("不跳转：${host.env.opened}", host.env.opened.isEmpty())
        assertEquals("不问资格", reads, host.api.rulesReads())
    }

    private fun assertWithdrawEnabled() {
        rule.walletTag(WalletTags.WALLET_WITHDRAW).assertIsEnabled()
    }

    // ---------------------------------------------------------------- 单项缺失：只那一格写「—」

    @Test fun missingFrozenAmountShowsADashOnlyThere() =
        single("frozen_fen", "冻结中", "¥2.34", DASH, "¥5", "¥56.78", "其中已收货 ¥34.56", "其中 ¥4.56 暂缓入账")

    @Test fun missingWithdrawnShowsADashOnlyThere() =
        single("withdrawn_fen", "已提现", "¥2.34", "¥10", DASH, "¥56.78", "其中已收货 ¥34.56", "其中 ¥4.56 暂缓入账")

    @Test fun missingEstimatedShowsADashOnlyThere() =
        single("estimated_total_fen", "预估收益", "¥2.34", "¥10", "¥5", DASH, "其中已收货 ¥34.56", "其中 ¥4.56 暂缓入账")

    @Test fun missingReceivedShowsADashOnlyThere() =
        single("pending_credit_fen", "其中已收货", "¥2.34", "¥10", "¥5", "¥56.78", "其中已收货 $DASH", "其中 ¥4.56 暂缓入账")

    private fun single(
        field: String,
        label: String,
        vararg amounts: String,
    ) {
        launch(full.without(field))
        val check = {
            assertAmounts(*amounts)
            assertSpokenMissing(label)
            assertFailedBlocks(0)
            assertWithdrawEnabled()
            rule.walletTag(WalletTags.WALLET_STALE).assertDoesNotExist()
        }
        check()
        // 刷新拿到完整的一份就恢复；字段为 null 与没有字段一样，也不留着上一次的金额
        refresh(full)
        assertAmounts("¥2.34", "¥10", "¥5", "¥56.78", "其中已收货 ¥34.56", "其中 ¥4.56 暂缓入账")
        refresh(full.nulled(field))
        check()
    }

    /** 「其中 ¥x 暂缓入账」缺金额时整句不出。 */
    @Test fun missingPausedDropsTheWholeSentence() {
        launch(full.without("pending_credit_paused_fen"))
        assertAmounts("¥2.34", "¥10", "¥5", "¥56.78", "其中已收货 ¥34.56")
        assertEquals(0, rule.walletTextCount("暂缓入账"))
        assertFailedBlocks(0)
        assertWithdrawEnabled()
    }

    /** 页面上不显示的两项缺失：显示的金额照常，不拿别的字段去凑。 */
    @Test fun missingAmountsThatAreNotShownChangeNothing() {
        launch(full.without("available_fen", "estimated_fen"))
        assertAmounts("¥2.34", "¥10", "¥5", "¥56.78", "其中已收货 ¥34.56", "其中 ¥4.56 暂缓入账")
        assertFailedBlocks(0)
        assertWithdrawEnabled()
    }

    /** 0 不算缺失，缺失也不算 0：其余都是 0 而有一项缺失时，不当成新用户。 */
    @Test fun aMissingAmountIsNotTreatedAsZeroForNewUsers() {
        val hint = WalletDraftTexts.text("wallet.estimate.empty_hint")
        launch(WalletVisualFixtures.zero())
        assertDrawn(hint)
        listOf("frozen_fen", "withdrawn_fen", "estimated_total_fen", "pending_credit_fen").forEach { field ->
            refresh(WalletVisualFixtures.zero().without(field))
            assertDrawn(hint, 0)
            assertEquals("$field 写占位：${drawn()}", 1, drawn().count { DASH in it })
        }
    }

    // ---------------------------------------------------------------- 可提现余额缺失：余额卡加载失败、不能提现

    private fun assertBalanceFailed() {
        assertFailedBlocks(1)
        assertDrawn(WalletDraftTexts.text("state.load_failed.desc"))
        assertAmounts("¥56.78", "其中已收货 ¥34.56", "其中 ¥4.56 暂缓入账")
        assertDrawn("冻结中", 0)
        assertDrawn("已提现", 0)
        rule.walletTag(WalletTags.WALLET_ERROR).assertDoesNotExist()
        rule.walletTag(WalletTags.ENTRY_LEDGER).assertExists()
        assertWithdrawBlocked()
    }

    @Test fun absentBalanceFailsTheBalanceCardAndBlocksWithdraw() {
        launch(full.without("withdrawable_fen"))
        assertBalanceFailed()
    }

    @Test fun balanceMissingAfterARefreshDoesNotKeepTheOldOne() {
        launch(full)
        assertWithdrawEnabled()
        refresh(full.nulled("withdrawable_fen"))
        assertBalanceFailed()
        refresh(full)
        assertFailedBlocks(0)
        assertDrawn("¥2.34")
        assertWithdrawEnabled()
    }

    @Test fun balanceRetryReadsOnceAndStaysBlockedUntilTheBalanceArrives() {
        launch(full.nulled("withdrawable_fen"))
        assertFailedBlocks(1)
        val held = CompletableDeferred<Unit>().also { host.api.hold = it }
        host.api.answer = WalletVisualFixtures.ok(full)
        retryTwiceWhileWaiting()
        assertWithdrawBlocked()
        held.complete(Unit)
        rule.waitForIdle()
        assertFailedBlocks(0)
        assertDrawn("¥2.34")
        assertWithdrawEnabled()
        host.assertSummaryReads(2)
    }

    /** 点【重试】：按钮字换成加载中，等待时再点不重复请求。 */
    private fun retryTwiceWhileWaiting() {
        rule.walletText(RETRY).performClick()
        rule.waitForIdle()
        host.assertSummaryReads(2)
        assertDrawn(LOADING)
        assertDrawn(RETRY, 0)
        rule.walletText(LOADING).performClick()
        rule.waitForIdle()
        host.assertSummaryReads(2)
    }

    /** 余额还不知道时断了网：旧数据的提示条会让【提现】可点，但余额缺失仍不放行，也不编出金额。 */
    @Test fun goingOfflineWithoutABalanceStillBlocksWithdraw() {
        launch(full.without("withdrawable_fen"))
        host.refresh(WalletVisualFixtures.offline())
        rule.walletTag(WalletTags.WALLET_STALE).assertExists()
        assertAmounts("¥56.78", "其中已收货 ¥34.56", "其中 ¥4.56 暂缓入账")
        assertWithdrawBlocked()
    }

    /** 待抵扣金额决定能不能提：不知道有没有待抵扣时不放行，不当成没有；其他块照常。 */
    @Test fun missingDebtBlocksWithdrawAndLeavesTheEstimateAlone() {
        launch(full.without("negative_fen"))
        assertDrawn("¥56.78")
        assertDrawn("其中已收货 ¥34.56")
        assertEquals("不写待抵扣 0", 0, rule.walletTextCount("待抵扣 ¥"))
        assertWithdrawBlocked()
    }

    // ---------------------------------------------------------------- 预估金额全部缺失：只有预估一块加载失败

    private val estimates = arrayOf("estimated_total_fen", "estimated_fen", "pending_credit_fen", "pending_credit_paused_fen")

    private fun assertEstimateFailed() {
        assertFailedBlocks(1)
        assertDrawn(WalletDraftTexts.text("state.load_failed.desc"))
        assertAmounts("¥2.34", "¥10", "¥5")
        assertEquals(0, rule.walletTextCount("其中已收货"))
        assertEquals("整块换掉，月份也不留", 0, rule.walletTextCount("最早预计"))
        assertWithdrawEnabled()
    }

    @Test fun absentEstimatesFailOnlyTheEstimateBlock() {
        launch(full.without(*estimates))
        assertEstimateFailed()
        rule.walletTag(WalletTags.WALLET_WITHDRAW).performClick()
        rule.waitForIdle()
        assertEquals("【提现】照常", listOf("Withdraw"), host.env.opened.map { it.first })
    }

    @Test fun nullEstimatesAfterARefreshDoNotKeepTheOldOnes() {
        launch(full)
        refresh(full.nulled(*estimates))
        assertEstimateFailed()
        refresh(full)
        assertFailedBlocks(0)
        assertDrawn("¥56.78")
    }

    /** 没有暂缓入账时，这一块显示的金额就是预估收益与其中已收货，两个都没有即全部缺失（与「我的」同一判断）。 */
    @Test fun bothShownEstimatesMissingFailTheBlockWhenNothingIsPaused() {
        launch(JsonObject(full + ("pending_credit_paused_fen" to JsonPrimitive(0))).nulled("estimated_total_fen", "pending_credit_fen"))
        assertEstimateFailed()
    }

    @Test fun estimateRetryReadsOnceWhileTheBalanceCardStaysUsable() {
        launch(full.nulled(*estimates))
        assertFailedBlocks(1)
        val held = CompletableDeferred<Unit>().also { host.api.hold = it }
        host.api.answer = WalletVisualFixtures.ok(full)
        retryTwiceWhileWaiting()
        assertAmounts("¥2.34", "¥10", "¥5")
        assertWithdrawEnabled()
        held.complete(Unit)
        rule.waitForIdle()
        assertFailedBlocks(0)
        assertAmounts("¥2.34", "¥10", "¥5", "¥56.78", "其中已收货 ¥34.56", "其中 ¥4.56 暂缓入账")
        assertWithdrawEnabled()
        host.assertSummaryReads(2)
    }

    @Test fun everyAmountMissingShowsNoAmountAndBlocksWithdraw() {
        launch(full.without(*full.keys.filter { it.endsWith("_fen") }.toTypedArray()))
        assertAmounts()
        assertTrue("两块都说加载失败：${drawn()}", drawn().count { it == FAILED } == 2)
        assertWithdrawBlocked()
    }

    // ---------------------------------------------------------------- 金额隐藏：照样写遮罩

    /** 隐藏时画的字和读出来的话，与金额都在时完全一样。 */
    @Test fun hiddenAmountsLookTheSameWhetherOrNotTheyAreMissing() {
        val base = JsonObject(full + ("pending_credit_paused_fen" to JsonPrimitive(0)))
        launch(base, hidden = true)
        val drawnBefore = drawn()
        val spokenBefore = spoken()
        assertEquals("对照：五处遮罩", 5, drawnBefore.count { MASK in it })
        val cases =
            listOf("withdrawable_fen", "frozen_fen", "withdrawn_fen", "estimated_total_fen", "pending_credit_fen").map { arrayOf(it) } +
                listOf(estimates)
        cases.forEach { fields ->
            refresh(base.without(*fields))
            val name = fields.joinToString()
            assertEquals("$name：显示", drawnBefore, drawn())
            assertEquals("$name：读屏", spokenBefore, spoken())
            assertEquals(
                "$name：不靠颜色透露",
                host.rebate,
                rule
                    .walletText("预估收益")
                    .walletTextLayout()
                    .layoutInput.style.color,
            )
        }
    }

    @Test fun hiddenMissingBalanceStillBlocksWithdraw() {
        launch(full.without("withdrawable_fen"), hidden = true)
        assertDrawn(FAILED, 0)
        assertEquals("余额写遮罩", 5, drawn().count { it.endsWith(MASK) })
        assertWithdrawBlocked()
    }

    /** 余额缺失后再隐藏：读「金额已隐藏」，不再读「暂时取不到」。 */
    @Test fun hidingAfterwardsReplacesTheFailureWithTheMask() {
        launch(full.nulled("withdrawable_fen", "frozen_fen"))
        assertFailedBlocks(1)
        rule.runOnIdle { host.mask.toggle() }
        rule.waitForIdle()
        assertFailedBlocks(0)
        assertAmounts()
        assertTrue("不读暂时取不到：${spoken()}", spoken().none { MISSING in it })
        listOf("可提现余额", "冻结中").forEach { label ->
            assertEquals("$label：${spoken()}", 1, spoken().count { it.startsWith(label) && it.endsWith("金额已隐藏") })
        }
        rule.runOnIdle { host.mask.toggle() }
        rule.waitForIdle()
        assertFailedBlocks(1)
    }

    private companion object {
        const val DASH = "—"
        const val MASK = "****"
        const val MISSING = "暂时取不到"
        const val FAILED = "加载失败"
        const val RETRY = "重试"
        const val LOADING = "加载中"
    }
}
