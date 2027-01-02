package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.SKELETON_DELAY_MILLIS
import com.couli.core.designsystem.SKELETON_MIN_STAY_MILLIS
import com.couli.core.network.ApiResult
import com.couli.feature.me.AccountTags
import com.couli.feature.me.DeleteAccountController
import com.couli.feature.me.MeTags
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

/** 账号状态页、申诉页第一次打开：等得久了才出骨架，「加载中」只给读屏读；没读到时按原因说（BR-TEXT-14 表 C）。注销页、再点「我的」回顶也在这里。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeLoadingAndFailureTest {
    @get:Rule val rule = createComposeRule()
    private val hosts = lazy { RiskVisualTestHost(rule) }
    private val host by hosts
    private val mine = lazy { MeVisualTestHost(rule) }

    @After fun close() {
        if (hosts.isInitialized()) host.close()
        if (mine.isInitialized()) mine.value.close()
    }

    private fun t(key: String) = AppMeTexts.text(key).also { assertTrue(key, it.isNotEmpty()) }

    private fun open(page: String) {
        host.api.holdOp = RiskVisualApi.GET_ME
        if (page == RISK) host.launchRisk(wait = false) else host.launchAppeal(wait = false)
    }

    private fun slow(page: String) {
        rule.mainClock.autoAdvance = false
        val gate = host.holdSubmit()
        open(page)
        rule.mainClock.advanceTimeBy(SKELETON_DELAY_MILLIS / 2)
        assertEquals("刚开始等先留空", 0, loadingSpoken())
        rule.mainClock.advanceTimeBy(SKELETON_DELAY_MILLIS)
        assertEquals("骨架只读一次「加载中」", 1, loadingSpoken())
        assertEquals("画面上没有这几个字", 0, host.count(t("state.loading")))
        host.release(gate)
        rule.mainClock.advanceTimeBy(SHORTLY)
        assertEquals("读到了，骨架还没到收起的时候", 1, loadingSpoken())
        assertFalse("正文没出来，底栏也不先出来", host.has(if (page == RISK) MeTags.RISK_PRIMARY else MeTags.APPEAL_SUBMIT))
        rule.mainClock.advanceTimeBy(SKELETON_MIN_STAY_MILLIS * 2)
        rule.mainClock.advanceTimeBy(SKELETON_MIN_STAY_MILLIS)
        assertEquals(0, loadingSpoken())
        assertTrue("读到后是内容", host.has(if (page == RISK) MeTags.RISK_TITLE else MeTags.APPEAL_INPUT))
        assertTrue("底栏一起出来", host.has(if (page == RISK) MeTags.RISK_PRIMARY else MeTags.APPEAL_SUBMIT))
    }

    private fun loadingSpoken(): Int =
        rule
            .onAllNodes(spokenContains(t("state.loading")))
            .fetchSemanticsNodes()
            .size

    @Test fun aSlowAccountStatusShowsASkeleton() = slow(RISK)

    @Test fun aSlowAppealShowsASkeleton() = slow(APPEAL)

    @Test fun aQuickAnswerNeverShowsTheSkeleton() {
        rule.mainClock.autoAdvance = false
        open(RISK)
        repeat(20) {
            rule.mainClock.advanceTimeBy(50)
            assertEquals(0, loadingSpoken())
        }
        assertTrue(host.has(MeTags.RISK_TITLE))
    }

    private fun fails(
        page: String,
        answer: ApiResult,
        title: String,
        message: String,
    ) {
        host.api.answers[RiskVisualApi.GET_ME] = answer
        if (page == RISK) host.launchRisk() else host.launchAppeal()
        assertTrue(host.has(if (page == RISK) MeTags.RISK_ERROR else MeTags.APPEAL_LOAD_ERROR))
        rule.onNodeWithText(title).assertExists()
        rule.onNodeWithText(message).assertExists()
        rule.onNodeWithText(t("state.retry")).assertIsEnabled()
        assertEquals("只有没网时才说没网", title == t("net.unavailable"), host.count(t("net.unavailable")) == 1)
    }

    private fun transport(kind: String) = ApiResult.TransportFailure(kind, null, null, pendingKeyUnknown = false)

    @Test fun accountStatusOffline() = fails(RISK, transport("disconnect"), t("net.unavailable"), t("net.unavailable.desc"))

    @Test fun accountStatusTimeout() = fails(RISK, transport("timeout"), t("state.load_failed.title"), t("state.timeout"))

    @Test fun accountStatusUnreadable() =
        fails(
            RISK,
            ApiResult.Success(JsonObject(emptyMap()), "trace-000001", null),
            t("state.load_failed.title"),
            t("state.load_failed.desc"),
        )

    @Test fun appealOffline() = fails(APPEAL, transport("disconnect"), t("net.unavailable"), t("net.unavailable.desc"))

    @Test fun appealTimeout() = fails(APPEAL, transport("timeout"), t("state.load_failed.title"), t("state.timeout"))

    /** 账号状态页里申诉记录那一节没读到：超时说网络不稳定，不说没网；页面其余部分照常。 */
    @Test fun aSectionTimeoutIsNotCalledOffline() {
        host.api.answers[RiskVisualApi.LIST_APPEALS] = transport("timeout")
        host.launchRisk()
        host.settle("申诉记录没读到") { host.has(MeTags.RISK_APPEALS_ERROR) }
        rule.onNodeWithText(t("state.timeout"), substring = true).assertExists()
        assertFalse(host.has(MeTags.RISK_ERROR))
    }

    @Test
    @Config(qualifiers = "w390dp-h500dp-xhdpi")
    fun tappingMeAgainScrollsToTheTopWithoutLoading() {
        val page = mine.value
        page.launch()
        val scroll = page.deps.tabScroll.of(page.env.identity())
        val calls = page.api.calls.size
        repeat(2) {
            rule.runOnUiThread { scroll.dispatchRawDelta(200f) }
            rule.waitForIdle()
            assertTrue("先滚下去", scroll.value > 0)
            rule.runOnUiThread { assertTrue(page.again.tryEmit(Unit)) }
            rule.waitForIdle()
            assertEquals(0, scroll.value)
        }
        assertEquals("只滚动，不重新请求", calls, page.api.calls.size)
    }

    // ---------------------------------------------------------------- 注销页

    /** 资金一直没读到：说明是 [message]，勾选与【申请注销】都不可用，逐个换成 [answers] 重试也一样；读到后才能勾选。 */
    private fun fundsFail(
        message: String,
        vararg answers: ApiResult,
    ) {
        answers.forEachIndexed { index, answer ->
            host.api.answers[DeleteAccountController.GET_WALLET] = answer
            if (index == 0) host.launchDeletion() else host.tap(AccountTags.DELETE_FUNDS_RETRY)
            assertTrue("第 $index 个", host.has(AccountTags.DELETE_FUNDS_ERROR))
            host.node(AccountTags.DELETE_FUNDS_ERROR).assertTextEquals(message)
            host.node(AccountTags.DELETE_WAIVER).assertIsNotEnabled()
            host.node(AccountTags.DELETE_SUBMIT).assertIsNotEnabled()
        }
        host.api.answers[DeleteAccountController.GET_WALLET] = RiskVisualFixtures.ok(FUNDS)
        host.tap(AccountTags.DELETE_FUNDS_RETRY)
        assertTrue("重试读到了", host.has(AccountTags.DELETE_WITHDRAWABLE))
        host.node(AccountTags.DELETE_WAIVER).assertIsEnabled()
    }

    @Test fun fundsMissingAFieldSayTheyDidNotLoad() =
        fundsFail(t("state.load_failed.desc"), *FUND_FIELDS.map { RiskVisualFixtures.ok(JsonObject(FUNDS - it)) }.toTypedArray())

    @Test fun fundsOfTheWrongTypeSayTheyDidNotLoad() =
        fundsFail(
            t("state.load_failed.desc"),
            *FUND_FIELDS.map { RiskVisualFixtures.ok(JsonObject(FUNDS + (it to JsonPrimitive("12.34")))) }.toTypedArray(),
        )

    /** 服务端真的报错：用它的错误码，带追踪号。 */
    @Test fun fundsRefusedByTheServerKeepTheTraceNumber() {
        val sentence = t("error.50001").replace("{trace6}", RiskVisualFixtures.trace.takeLast(6))
        fundsFail(sentence, RiskVisualFixtures.failure(50001))
    }

    /** 资金读到了而骨架还没收起：先不能勾选，和两个金额一起恢复。 */
    @Test fun theWaiverWaitsForTheFundsSkeleton() {
        rule.mainClock.autoAdvance = false
        host.api.holdOp = DeleteAccountController.GET_WALLET
        val gate = host.holdSubmit()
        host.launchDeletion()
        rule.mainClock.advanceTimeBy(SKELETON_DELAY_MILLIS + SKELETON_DELAY_MILLIS / 2)
        assertEquals("资金区是骨架", 1, loadingSpoken())
        host.node(AccountTags.DELETE_WAIVER).assertIsNotEnabled()
        host.release(gate)
        rule.mainClock.advanceTimeBy(SHORTLY)
        assertEquals("读到了，骨架还没到收起的时候", 1, loadingSpoken())
        host.node(AccountTags.DELETE_WAIVER).assertIsNotEnabled()
        rule.mainClock.advanceTimeBy(SKELETON_MIN_STAY_MILLIS * 2)
        assertTrue(host.has(AccountTags.DELETE_WITHDRAWABLE))
        host.node(AccountTags.DELETE_WAIVER).assertIsEnabled()
    }

    /** 注销进度读不懂：说没有加载出来，能重试。 */
    @Test fun anUnreadableDeletionSaysItDidNotLoad() {
        host.api.answers[DeleteAccountController.GET_DELETION] = RiskVisualFixtures.ok(JsonObject(emptyMap()))
        host.launchDeletion()
        assertTrue(host.has(AccountTags.DELETE_LOAD_ERROR))
        rule.onNodeWithText(t("state.load_failed.title")).assertExists()
        rule.onNodeWithText(t("state.load_failed.desc")).assertExists()
        host.api.answers[DeleteAccountController.GET_DELETION] = RiskVisualFixtures.ok(JsonNull)
        rule.onNodeWithText(t("state.retry")).assertIsEnabled().performClick()
        host.idle()
        assertTrue("重试读到了", host.has(AccountTags.DELETE_WITHDRAWABLE))
    }

    private companion object {
        /** 骨架最短停留时间之内。 */
        const val SHORTLY = 50L
        val FUNDS = RiskVisualTestHost.FUNDS
        val FUND_FIELDS = listOf("withdrawable_fen", "estimated_total_fen", "negative_fen")
        const val RISK = "risk"
        const val APPEAL = "appeal"
    }
}
