package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliFormat
import com.couli.feature.me.MeTags
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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
 * 「我的」余额卡的金额取不到（BR-TEXT-10 细则「金额缺失」；规格 app-me §1「金额取不到」、§2、§3）：字段为 null 或没有这个字段都算缺失，0 不算。
 * 可提现余额缺失：余额一块加载失败、【提现】置灰，预估照常；预估收益与其中已收货都缺失：只有预估一块加载失败，可提现余额与【提现】照常；
 * 金额隐藏时一律写遮罩，看不出缺没缺。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每个缺失范围一条
class MeBalanceMissingTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeBalanceHost(rule) }

    @After fun close() = host.close()

    private fun summary(vararg changes: Pair<String, JsonElement?>) {
        host.api.summary = MeBalanceFixtures.ok(MeBalanceFixtures.summary(*changes))
    }

    /** 只有资料可用（摘要读不到），资料里缺 [changes]。 */
    private fun profileOnly(vararg changes: Pair<String, JsonElement?>) {
        host.api.me = MeBalanceFixtures.ok(MeBalanceFixtures.me(*changes))
        host.api.summary = MeVisualFixtures.failure()
    }

    private fun assertBalanceFailed(vararg others: String) {
        rule.meTag(MeTags.ME_ERROR).assertDoesNotExist()
        host.assertFailedBlocks(1)
        host.assertShows("内容没有加载出来，请重试")
        host.assertShows("可提现余额")
        host.assertAmounts(*others)
        host.assertWithdrawBlocked()
    }

    private fun assertEstimateFailed(balance: String) {
        rule.meTag(MeTags.ME_ERROR).assertDoesNotExist()
        host.assertFailedBlocks(1)
        host.assertShows("内容没有加载出来，请重试")
        host.assertAmounts(balance)
        host.assertDoesNotShow("其中已收货", "最早预计", "入账核对中")
        host.assertWithdrawEnabled()
    }

    // ---------------------------------------------------------------- 资料里缺，摘要也读不到

    @Test fun aProfileWithoutTheBalanceFailsOnlyTheBalanceBlock() {
        listOf(null, JsonNull).forEachIndexed { index, gap ->
            profileOnly("withdrawable_fen" to gap)
            if (index == 0) host.launch() else host.refresh()
            assertBalanceFailed("¥56.78", MeBalanceHost.DASH)
        }
    }

    @Test fun aProfileWithoutTheEstimateFailsOnlyTheEstimateBlock() {
        listOf(null, JsonNull).forEachIndexed { index, gap ->
            profileOnly("estimated_total_fen" to gap)
            if (index == 0) host.launch() else host.refresh()
            assertEstimateFailed("¥12.34")
        }
    }

    /** 可用余额决定有没有待抵扣：不知道时不放行，也不当成没有。 */
    @Test fun aProfileWithoutTheAvailableAmountBlocksWithdraw() {
        profileOnly("available_fen" to null)
        host.launch()
        rule.meTag(MeTags.ME_ERROR).assertDoesNotExist()
        host.assertShows("预估收益¥56.78")
        host.assertDoesNotShow("¥0", "待抵扣")
        host.assertWithdrawBlocked()
    }

    /** 资料里缺、摘要里有：整张卡用摘要，不留加载失败。 */
    @Test fun aCompleteSummaryCoversTheGapsInTheProfile() {
        val profile = MeBalanceFixtures.me("available_fen" to null, "withdrawable_fen" to null, "estimated_total_fen" to null)
        host.api.me = MeBalanceFixtures.ok(profile)
        host.launch()
        host.assertAmounts("¥21", "¥47", "¥34")
        host.assertFailedBlocks(0)
        host.assertWithdrawEnabled()
    }

    /** 类型不对不是缺失：整份资料不能用，与原来一样整页加载失败。 */
    @Test fun aWrongTypeStillFailsTheWholePage() {
        listOf("available_fen", "withdrawable_fen", "estimated_total_fen").forEachIndexed { index, field ->
            host.api.me = MeBalanceFixtures.ok(MeBalanceFixtures.me(field to JsonPrimitive("1234")))
            if (index == 0) host.launch() else host.refresh()
            rule.meTag(MeTags.ME_ERROR).assertExists()
            rule.meTag(MeTags.ME_BALANCE).assertDoesNotExist()
            host.assertAmounts()
        }
    }

    // ---------------------------------------------------------------- 摘要里缺

    @Test fun aSummaryWithoutTheBalanceFailsOnlyTheBalanceBlock() {
        listOf(null, JsonNull).forEachIndexed { index, gap ->
            summary("withdrawable_fen" to gap)
            if (index == 0) host.launch() else host.refresh()
            assertBalanceFailed("¥47", "¥34")
            host.assertShows("最早预计11月结算")
        }
    }

    /** 不知道有没有待抵扣时不放行；预估照常。 */
    @Test fun aSummaryWithoutTheDebtBlocksWithdraw() {
        summary("negative_fen" to null)
        host.launch()
        host.assertShows("预估收益¥47其中已收货¥34")
        host.assertDoesNotShow("¥12.34", "¥0", "账户有待抵扣金额")
        host.assertWithdrawBlocked()
    }

    @Test fun aSummaryWithoutEstimatesFailsOnlyTheEstimateBlock() {
        listOf(null, JsonNull).forEachIndexed { index, gap ->
            summary("estimated_total_fen" to gap, "pending_credit_fen" to gap)
            if (index == 0) host.launch() else host.refresh()
            assertEstimateFailed("¥21")
        }
        host.tapWithdraw()
        assertEquals("【提现】照常", listOf("Withdraw"), host.opened)
    }

    @Test fun everythingMissingFailsBothBlocksAndShowsNoAmount() {
        summary("withdrawable_fen" to null, "estimated_total_fen" to null, "pending_credit_fen" to null)
        host.launch()
        host.assertFailedBlocks(2)
        host.assertAmounts()
        host.assertWithdrawBlocked()
    }

    // ---------------------------------------------------------------- 重试

    /** 每个读取接口在 [action] 里最多发一次。 */
    private fun assertReadsOnce(action: () -> Unit) {
        val before = host.api.calls.size
        action()
        val sent =
            host.api.calls
                .drop(before)
                .map { it.operationId }
        assertTrue("点了要重取", sent.any { it == MeBalanceApi.SUMMARY || it == MeBalanceApi.ME })
        assertEquals("不重复请求：$sent", sent.distinct(), sent)
    }

    @Test fun balanceRetryReadsOnceAndTheButtonSaysLoading() {
        summary("withdrawable_fen" to null)
        host.launch()
        host.assertFailedBlocks(1)
        host.api.hold(MeBalanceApi.SUMMARY)
        assertReadsOnce { host.tapRetry(times = 2) }
        assertEquals("按钮换成加载中：${host.drawn()}", 1, host.drawnCount(MeBalanceHost.LOADING))
        assertEquals(0, host.drawnCount(MeBalanceHost.RETRY))
        host.assertAmounts("¥47", "¥34")
        host.assertWithdrawBlocked()
        host.answer(MeBalanceApi.SUMMARY, 0, MeBalanceFixtures.ok(MeBalanceFixtures.summary()))
        host.assertFailedBlocks(0)
        host.assertAmounts("¥21", "¥47", "¥34")
        host.assertWithdrawEnabled()
    }

    /** 资料里缺余额、摘要读不到：点【重试】后拿到了就恢复。 */
    @Test fun balanceRetryRecoversFromAnUnreadableSummary() {
        profileOnly("withdrawable_fen" to null)
        host.launch()
        host.assertFailedBlocks(1)
        host.api.me = MeBalanceFixtures.ok(MeBalanceFixtures.me())
        summary()
        host.tapRetry()
        host.assertFailedBlocks(0)
        host.assertAmounts("¥21", "¥47", "¥34")
        host.assertWithdrawEnabled()
    }

    /** 预估【重试】只重取预估：资料不再读，可提现余额与【提现】在等待中照常。 */
    @Test fun estimateRetryReadsOnceWhileTheBalanceStaysUsable() {
        summary("estimated_total_fen" to null, "pending_credit_fen" to null)
        host.launch()
        assertEstimateFailed("¥21")
        val profiles = host.api.count(MeBalanceApi.ME)
        host.api.hold(MeBalanceApi.SUMMARY)
        assertReadsOnce { host.tapRetry(times = 2) }
        assertEquals("不重读资料", profiles, host.api.count(MeBalanceApi.ME))
        assertEquals("按钮换成加载中：${host.drawn()}", 1, host.drawnCount(MeBalanceHost.LOADING))
        host.assertAmounts("¥21")
        host.assertWithdrawEnabled()
        host.answer(MeBalanceApi.SUMMARY, 0, MeBalanceFixtures.ok(MeBalanceFixtures.summary()))
        host.assertFailedBlocks(0)
        host.assertAmounts("¥21", "¥47", "¥34")
    }

    /** 预估【重试】又失败：还是只有这一块说没取到，不弹提示，能再试。 */
    @Test fun aFailedEstimateRetryLeavesTheBalanceAloneAndCanBeTriedAgain() {
        summary("estimated_total_fen" to null, "pending_credit_fen" to null)
        host.launch()
        assertEstimateFailed("¥21")
        host.api.summary = MeVisualFixtures.failure()
        host.tapRetry()
        assertEstimateFailed("¥21")
        host.assertNoNotice()
        summary()
        host.tapRetry()
        host.assertFailedBlocks(0)
        host.assertAmounts("¥21", "¥47", "¥34")
    }

    // ---------------------------------------------------------------- 金额隐藏

    /** 隐藏时三处都写遮罩、都读「金额已隐藏」；月份与核对中不是金额，照常写。 */
    @Test fun hidingMasksAllThreeAmountsOnScreenAndInSpeech() {
        summary("credit_overdue" to JsonPrimitive(true))
        host.launch(hidden = true)
        host.assertAmounts(MeBalanceHost.MASK, MeBalanceHost.MASK, MeBalanceHost.MASK)
        host.assertShows("最早预计11月结算入账核对中")
        val said = host.spoken()
        listOf("可提现余额", "预估收益", "其中已收货").forEach { label ->
            assertEquals("$label：$said", 1, said.count { it.startsWith(label) && it.endsWith(MeBalanceHost.HIDDEN) })
        }
        listOf(1_234L, 5_678L, 2_100L, 4_700L, 3_400L).forEach { fen ->
            assertTrue("读屏不念金额：$said", said.none { CouliFormat.moneySpoken(fen) in it || CouliFormat.money(fen) in it })
        }
        assertTrue("读屏不念遮罩字符：$said", said.none { MeBalanceHost.MASK in it })
    }

    /** 隐藏时画的字和读出来的话，与金额都在时完全一样：看不出缺没缺。 */
    @Test fun hiddenAmountsLookTheSameWhetherOrNotTheyAreMissing() {
        host.launch(hidden = true)
        val drawn = host.drawn()
        val spoken = host.spoken()
        host.assertAmounts(MeBalanceHost.MASK, MeBalanceHost.MASK, MeBalanceHost.MASK)
        listOf(
            arrayOf("withdrawable_fen"),
            arrayOf("estimated_total_fen"),
            arrayOf("pending_credit_fen"),
            arrayOf("estimated_total_fen", "pending_credit_fen"),
        ).forEach { fields ->
            summary(*fields.map { it to JsonNull }.toTypedArray())
            host.refresh()
            val name = fields.joinToString()
            assertEquals("$name：显示", drawn, host.drawn())
            assertEquals("$name：读屏", spoken, host.spoken())
        }
    }

    @Test fun aHiddenMissingBalanceStillBlocksWithdraw() {
        summary("withdrawable_fen" to null)
        host.launch(hidden = true)
        host.assertFailedBlocks(0)
        host.assertAmounts(MeBalanceHost.MASK, MeBalanceHost.MASK, MeBalanceHost.MASK)
        host.assertWithdrawBlocked()
        host.toggleMask()
        assertBalanceFailed("¥47", "¥34")
    }
}
