package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import kotlinx.serialization.json.JsonElement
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
 * 「我的」余额卡显示什么（BR-TEXT-01「钱包汇总口径」、BR-FUND-18；规格 app-me §2）：预估收益、其中已收货、最早预计几月结算、入账核对中。
 * 先按资料（getMe）显示两个数，摘要（getWalletSummary）回来后整张卡换成摘要这一份；摘要读不到时仍是资料的两个数，已收货写「—」。
 * 任何时候都不把两份混着用，也不推算、不补 0。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每种组合一条
class MeBalanceSummaryTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeBalanceHost(rule) }

    @After fun close() = host.close()

    private fun launch(vararg changes: Pair<String, JsonElement?>) {
        host.api.summary = MeBalanceFixtures.ok(MeBalanceFixtures.summary(*changes))
        host.launch()
    }

    /** 整张卡都来自摘要：三个金额紧跟各自的标签，资料的两个数不再出现。 */
    private fun assertWholeSummary() {
        host.assertAmounts("¥21", "¥47", "¥34")
        host.assertShows("预估收益¥47其中已收货¥34")
    }

    // ---------------------------------------------------------------- 三行内容

    @Test fun theWholeCardComesFromTheSummary() {
        launch()
        assertWholeSummary()
        host.assertShows("最早预计11月结算")
        host.assertDoesNotShow("入账核对中", "冻结中", "已提现")
        host.assertFailedBlocks(0)
        host.assertNoNotice()
    }

    /** 月份与「入账核对中」是两件事，都有就都写，各占一行。 */
    @Test fun monthAndCheckingAreBothWrittenOnTheirOwnLines() {
        launch("credit_overdue" to JsonPrimitive(true))
        assertWholeSummary()
        host.assertShows("最早预计11月结算入账核对中")
        assertTrue("各占一行：${host.drawn()}", host.drawn().none { "结算" in it && "入账核对中" in it })
    }

    @Test fun checkingAloneWritesNoMonth() {
        launch("credit_overdue" to JsonPrimitive(true), "next_credit_period" to JsonNull)
        assertWholeSummary()
        host.assertShows("入账核对中")
        host.assertDoesNotShow("最早预计", "结算")
    }

    @Test fun neitherMonthNorCheckingLeavesOnlyTheAmounts() {
        launch("next_credit_period" to JsonNull)
        assertWholeSummary()
        host.assertDoesNotShow("最早预计", "入账核对中")
    }

    @Test fun aMonthOfNextYearCarriesTheYear() {
        launch("next_credit_period" to JsonPrimitive("2027-01"))
        host.assertShows("最早预计2027年1月结算")
    }

    /** 已收货为 0 是确实为 0，照常写。 */
    @Test fun zeroReceivedIsWrittenAsZero() {
        launch("pending_credit_fen" to MeBalanceFixtures.fen(0), "estimated_fen" to MeBalanceFixtures.fen(4_700))
        host.assertAmounts("¥21", "¥47", "¥0")
        host.assertShows("其中已收货¥0")
    }

    // ---------------------------------------------------------------- 摘要还没回来、读不到

    @Test fun amountsOfTheProfileShowUntilTheSummaryArrives() {
        host.api.hold(MeBalanceApi.SUMMARY)
        host.launch()
        assertEquals("读到资料后取一次摘要", 1, host.api.count(MeBalanceApi.SUMMARY))
        assertEquals(listOf("¥12.34", "¥56.78"), host.amounts().take(2))
        host.assertDoesNotShow("¥0", "最早预计", "入账核对中")
        host.assertFailedBlocks(0)
        host.assertWithdrawEnabled()
        host.answer(MeBalanceApi.SUMMARY, 0, MeBalanceFixtures.ok(MeBalanceFixtures.summary()))
        assertWholeSummary()
        host.assertShows("最早预计11月结算")
    }

    @Test fun anUnavailableSummaryKeepsTheProfileAmounts() = keepsProfile(MeVisualFixtures.failure())

    @Test fun anOfflineSummaryKeepsTheProfileAmounts() = keepsProfile(MeVisualFixtures.offline())

    @Test fun aMalformedSummaryKeepsTheProfileAmounts() = keepsProfile(MeBalanceFixtures.ok(JsonObject(emptyMap())))

    /** 金额类型不对：这一份不能用，其余字段也不借。 */
    @Test fun aSummaryWithAWrongTypeIsNotUsedAtAll() =
        keepsProfile(MeBalanceFixtures.ok(MeBalanceFixtures.summary("pending_credit_fen" to JsonPrimitive("3400"))))

    private fun keepsProfile(answer: ApiResult) {
        host.api.summary = answer
        host.launch()
        host.assertAmounts("¥12.34", "¥56.78", MeBalanceHost.DASH)
        host.assertShows("其中已收货—")
        host.assertSpokenMissing("其中已收货")
        host.assertDoesNotShow("最早预计", "入账核对中")
        host.assertFailedBlocks(0)
        host.assertNoNotice()
    }

    // ---------------------------------------------------------------- 两份数据不混用

    /** 摘要缺一项时那一格写「—」，不拿资料的数补，也不拿另外两项相加减。 */
    @Test fun aGapInTheSummaryIsNotFilledFromElsewhere() {
        listOf(null, JsonNull).forEachIndexed { index, gap ->
            host.api.summary = MeBalanceFixtures.ok(MeBalanceFixtures.summary("estimated_total_fen" to gap))
            if (index == 0) host.launch() else host.refresh()
            host.assertAmounts("¥21", MeBalanceHost.DASH, "¥34")
            host.assertSpokenMissing("预估收益")
            host.api.summary = MeBalanceFixtures.ok(MeBalanceFixtures.summary("pending_credit_fen" to gap))
            host.refresh()
            host.assertAmounts("¥21", "¥47", MeBalanceHost.DASH)
            host.assertSpokenMissing("其中已收货")
            host.assertShows("最早预计11月结算")
            host.assertFailedBlocks(0)
        }
    }

    /** 刷新途中新的资料先到、摘要后到：等的时候可提现与预估出自同一份；新摘要读不到就按新资料，不一直留着旧摘要。 */
    @Test fun aRefreshNeverMixesTheTwoSources() {
        launch()
        assertWholeSummary()
        host.api.me =
            MeBalanceFixtures.ok(
                MeBalanceFixtures.me(
                    "available_fen" to MeBalanceFixtures.fen(7_100),
                    "withdrawable_fen" to MeBalanceFixtures.fen(7_100),
                    "estimated_total_fen" to MeBalanceFixtures.fen(8_200),
                ),
            )
        host.api.hold(MeBalanceApi.SUMMARY)
        host.refresh()
        assertOneSource()
        host.answer(MeBalanceApi.SUMMARY, 0, MeVisualFixtures.failure())
        host.assertAmounts("¥71", "¥82", MeBalanceHost.DASH)
        host.assertDoesNotShow("最早预计", "入账核对中")
        host.api.letGo(MeBalanceApi.SUMMARY)
        host.api.summary =
            MeBalanceFixtures.ok(
                MeBalanceFixtures.summary(
                    "withdrawable_fen" to MeBalanceFixtures.fen(7_300),
                    "estimated_total_fen" to MeBalanceFixtures.fen(8_500),
                    "pending_credit_fen" to MeBalanceFixtures.fen(7_200),
                ),
            )
        host.refresh()
        host.assertAmounts("¥73", "¥85", "¥72")
    }

    private fun assertOneSource() {
        val shown = host.amounts().take(2)
        assertTrue("可提现与预估出自同一份：${host.drawn()}", shown == listOf("¥21", "¥47") || shown == listOf("¥71", "¥82"))
        if (shown.first() == "¥71") host.assertDoesNotShow("¥34", "最早预计") else host.assertShows("其中已收货¥34")
    }

    /** 只收最新一次：先发的摘要后到，不盖掉后发的。 */
    @Test fun anOlderSummaryArrivingLateIsIgnored() {
        host.api.hold(MeBalanceApi.SUMMARY)
        host.launch()
        host.refresh()
        assertEquals("两次读取各取一次", 2, host.api.count(MeBalanceApi.SUMMARY))
        host.answer(MeBalanceApi.SUMMARY, 1, MeBalanceFixtures.ok(MeBalanceFixtures.summary()))
        assertWholeSummary()
        host.answer(
            MeBalanceApi.SUMMARY,
            0,
            MeBalanceFixtures.ok(MeBalanceFixtures.summary("withdrawable_fen" to MeBalanceFixtures.fen(9_900))),
        )
        assertWholeSummary()
    }
}
