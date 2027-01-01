package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.me.MeLevel
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import kotlinx.serialization.json.JsonObject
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
 * 「我的」什么时候取钱包摘要（getWalletSummary）：读到资料之后取一次，请求固定这一次进入时的账号，换号、离开之后迟到的结果不显示。
 * 封禁的人（含封禁后申诉中）调不了这个接口（BR-ID-31 白名单、BR-ID-36），冷静期的受限会话也不在它的范围里（BR-ID-27），都不发。
 * 每条「不发」都带一次放行对照。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每种身份、时机一条
class MeBalanceReadsTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeBalanceHost(rule) }

    @After fun close() = host.close()

    private val full = MeBalanceFixtures.ok(MeBalanceFixtures.summary())

    private fun summaries() = host.api.count(MeBalanceApi.SUMMARY)

    private fun risk(
        state: String,
        previous: String? = null,
    ) {
        host.api.me = MeBalanceFixtures.ok(MeBalanceFixtures.me(risk = MeBalanceFixtures.risk(state, previous)))
    }

    @Test fun theSummaryIsReadOnceAfterTheProfile() {
        host.api.hold(MeBalanceApi.ME)
        host.launch()
        assertEquals("还不知道账号状态时不取", 0, summaries())
        host.answer(MeBalanceApi.ME, 0, MeBalanceFixtures.ok(MeBalanceFixtures.me()))
        assertEquals(1, summaries())
        assertEquals(
            MeBalanceFixtures.ACCOUNT,
            host.api
                .sent(MeBalanceApi.SUMMARY)
                .single()
                .expectedAccount,
        )
        host.refresh()
        assertEquals("重新读资料", 2, host.api.count(MeBalanceApi.ME))
        assertEquals("新资料没回来之前不取", 1, summaries())
        host.answer(MeBalanceApi.ME, 1, MeBalanceFixtures.ok(MeBalanceFixtures.me()))
        assertEquals("每读一次资料取一次", 2, summaries())
    }

    @Test fun anUnreadableProfileAsksForNoSummary() {
        host.api.me = MeVisualFixtures.failure()
        host.launch()
        assertEquals(0, summaries())
        host.api.me = MeBalanceFixtures.ok(MeBalanceFixtures.me())
        host.refresh()
        assertEquals("对照：读到资料后取", 1, summaries())
    }

    // ---------------------------------------------------------------- 封禁、受限会话：不发

    @Test fun aBannedMemberNeverAsks() = neverAsks { risk("banned") }

    @Test fun aBannedMemberWhoAppealedNeverAsks() = neverAsks { risk("appealing", "banned") }

    /** 资料没说原处罚，但这次运行遇到过封禁的答复，就按封禁。 */
    @Test fun anAppealAfterABanSeenInThisRunNeverAsks() {
        host.env.banSeen = true
        neverAsks { risk("appealing") }
    }

    private fun neverAsks(restrict: () -> Unit) {
        restrict()
        host.launch()
        host.refresh()
        assertEquals("资料照常读", 2, host.api.count(MeBalanceApi.ME))
        assertEquals("不取摘要", 0, summaries())
        assertEquals("资料的两个数照常显示", listOf("¥12.34", "¥56.78"), host.amounts().take(2))
        host.assertDoesNotShow("¥0")
        // 对照：恢复正常后照常取
        risk("normal")
        host.refresh()
        assertEquals(1, summaries())
        host.assertAmounts("¥21", "¥47", "¥34")
    }

    /** 冻结、冻结后申诉中不在封禁之列，照常取。 */
    @Test fun frozenMembersStillAsk() {
        risk("frozen")
        host.launch()
        assertEquals(1, summaries())
        risk("appealing", "frozen")
        host.refresh()
        assertEquals(2, summaries())
        host.assertAmounts("¥21", "¥47", "¥34")
    }

    /** 已显示摘要之后才被封禁：不再取，也不留着旧摘要当现在的。 */
    @Test fun aBanFoundOnRefreshStopsAskingAndDropsTheOldSummary() {
        host.launch()
        host.assertAmounts("¥21", "¥47", "¥34")
        risk("banned")
        host.refresh()
        assertEquals(1, summaries())
        assertEquals(listOf("¥12.34", "¥56.78"), host.amounts().take(2))
        host.assertDoesNotShow("¥34", "最早预计")
    }

    /** 冷静期的受限会话：下拉会读资料，但不取摘要。 */
    @Test fun aRestrictedSessionNeverAsks() {
        host.env.ledger.scope = "deletion_only"
        host.launch()
        host.refresh()
        assertEquals("下拉读资料", 1, host.api.count(MeBalanceApi.ME))
        assertEquals("不取摘要", 0, summaries())
        host.env.ledger.scope = "full"
        host.refresh()
        assertEquals("对照：完整会话照常取", 1, summaries())
    }

    /** 资料读取途中会话变成受限：读到之后也不取摘要。 */
    @Test fun aSessionRestrictedWhileTheProfileLoadsNeverAsks() {
        host.api.hold(MeBalanceApi.ME)
        host.launch()
        host.env.ledger.scope = "deletion_only"
        host.answer(MeBalanceApi.ME, 0, MeBalanceFixtures.ok(MeBalanceFixtures.me()))
        assertEquals(0, summaries())
        host.env.ledger.scope = "full"
        host.api.letGo(MeBalanceApi.ME)
        host.refresh()
        assertEquals("对照：完整会话照常取", 1, summaries())
    }

    /** 摘要在途时会话变成受限：结果回来也不用，资料的数照常。 */
    @Test fun aSummaryArrivingInARestrictedSessionIsDropped() {
        host.api.hold(MeBalanceApi.SUMMARY)
        host.launch()
        assertEquals(1, summaries())
        host.env.ledger.scope = "deletion_only"
        host.answer(MeBalanceApi.SUMMARY, 0, full)
        assertEquals(listOf("¥12.34", "¥56.78"), host.amounts().take(2))
        host.assertDoesNotShow("¥21", "¥34", "最早预计")
        host.env.ledger.scope = "full"
        host.api.letGo(MeBalanceApi.SUMMARY)
        host.refresh()
        host.assertAmounts("¥21", "¥47", "¥34")
    }

    /** 已显示摘要之后会话变成受限或要强更，回前台时不再读资料：手上的不留，在途的取消；恢复后照常取。 */
    @Test fun aRestrictionFoundOnResumeDropsTheShownAndThePendingSummary() {
        host.launch()
        val ledger = host.env.ledger
        for (restrict in listOf<(Boolean) -> Unit>({ ledger.scope = if (it) "deletion_only" else "full" }, { ledger.forced = it })) {
            host.assertAmounts("¥21", "¥47", "¥34")
            host.api.hold(MeBalanceApi.SUMMARY)
            host.refresh()
            val owner =
                checkNotNull(
                    host.api
                        .sent(MeBalanceApi.SUMMARY)
                        .last()
                        .ownership,
                )
            host.api.hold(MeBalanceApi.ME)
            rule.runOnIdle {
                restrict(true)
                host.controller.autoRefresh()
            }
            rule.waitForIdle()
            assertEquals(listOf("¥12.34", "¥56.78"), host.amounts().take(2))
            host.assertDoesNotShow("¥21", "¥34", "最早预计")
            assertTrue("取消在途的", owner in host.api.cancelled && !owner.stillOwned())
            restrict(false)
            host.api.letGo(MeBalanceApi.ME)
            host.api.letGo(MeBalanceApi.SUMMARY)
            host.refresh()
        }
        host.assertAmounts("¥21", "¥47", "¥34")
    }

    /** 已经不算数的答复：限流、强更都不照它处理，别的读取照常。 */
    @Test fun aFailureThatNoLongerCountsStartsNoPauseAndNoForcedUpdate() {
        host.api.hold(MeBalanceApi.SUMMARY)
        host.launch()
        listOf(MeVisualFixtures.failure(42901), forcedUpdate()).forEachIndexed { index, late ->
            host.env.ledger.scope = "deletion_only"
            host.answer(MeBalanceApi.SUMMARY, index, late)
            assertFalse("读取没有进禁用期", host.deps.gates.read.active)
            assertEquals("不进强更", 0, host.env.forceUpdates)
            host.env.ledger.scope = "full"
            host.refresh()
            assertEquals("资料照常能读", index + 2, host.api.count(MeBalanceApi.ME))
            assertEquals("摘要照常能取", index + 2, summaries())
        }
    }

    @Test fun guestsNeverAsk() {
        val member = host.env.identity()
        host.env.ledger.identityFlow.value = member.copy(level = MeLevel.GUEST, account = null)
        host.launch()
        assertEquals(0, host.api.calls.size)
        host.env.ledger.identityFlow.value = member
        rule.waitForIdle()
        assertEquals("对照：登录后取", 1, summaries())
    }

    // ---------------------------------------------------------------- 限流、强更

    /** 摘要收到 42901：禁用期内不再取，资料的两个数照常，不弹提示。 */
    @Test fun aRateLimitedSummaryIsNotAskedAgainDuringThePause() {
        host.api.summary = MeVisualFixtures.failure(42901)
        host.launch()
        assertEquals(1, summaries())
        host.assertAmounts("¥12.34", "¥56.78", MeBalanceHost.DASH)
        host.assertNoNotice()
        host.api.summary = full
        host.refresh()
        assertEquals("禁用期内不再取", 1, summaries())
    }

    private fun forcedUpdate() =
        ApiResult.Failure(
            10405,
            "",
            JsonObject(emptyMap()),
            MeVisualFixtures.TRACE,
            ErrorEffect(10405, ErrorEffectKind.FORCE_UPDATE, ReplayMode.NONE, false, null),
            null,
        )

    @Test fun aForcedUpdateAnswerEntersTheForcedUpdate() {
        host.api.summary = forcedUpdate()
        host.launch()
        assertEquals(1, summaries())
        assertEquals("进强更一次", 1, host.env.forceUpdates)
    }

    /** 强更生效期间：资料照常读，不取摘要。 */
    @Test fun nothingIsAskedWhileAForcedUpdateIsInEffect() {
        host.env.ledger.forced = true
        host.launch()
        assertEquals(1, host.api.count(MeBalanceApi.ME))
        assertEquals("不取摘要", 0, summaries())
        host.assertAmounts("¥12.34", "¥56.78")
        host.env.ledger.forced = false
        host.refresh()
        assertEquals("对照：强更解除后照常取", 1, summaries())
    }

    // ---------------------------------------------------------------- 换号、离开

    private fun other() =
        MeBalanceFixtures.ok(
            MeBalanceFixtures.me(
                "available_fen" to MeBalanceFixtures.fen(700),
                "withdrawable_fen" to MeBalanceFixtures.fen(700),
                "estimated_total_fen" to MeBalanceFixtures.fen(800),
            ),
        )

    @Test fun aLateSummaryOfThePreviousAccountIsDropped() {
        host.api.hold(MeBalanceApi.SUMMARY)
        host.launch()
        assertEquals(1, summaries())
        host.api.me = other()
        host.signIn(MeBalanceFixtures.OTHER, epoch = 2)
        assertEquals(
            "各取各的",
            listOf(MeBalanceFixtures.ACCOUNT, MeBalanceFixtures.OTHER),
            host.api.sent(MeBalanceApi.SUMMARY).map { it.expectedAccount },
        )
        host.answer(MeBalanceApi.SUMMARY, 0, full)
        assertEquals("上一个账号的摘要不显示", listOf("¥7", "¥8"), host.amounts().take(2))
        host.assertDoesNotShow("¥21", "¥34", "最早预计")
        host.answer(
            MeBalanceApi.SUMMARY,
            1,
            MeBalanceFixtures.ok(
                MeBalanceFixtures.summary(
                    "withdrawable_fen" to MeBalanceFixtures.fen(900),
                    "estimated_total_fen" to MeBalanceFixtures.fen(600),
                    "pending_credit_fen" to MeBalanceFixtures.fen(500),
                ),
            ),
        )
        host.assertAmounts("¥9", "¥6", "¥5")
    }

    /** 换号之后、新账号的资料回来之前，不留着上一个账号的任何金额。 */
    @Test fun nothingOfThePreviousAccountStaysWhileTheNextOneLoads() {
        host.launch()
        host.assertAmounts("¥21", "¥47", "¥34")
        host.api.hold(MeBalanceApi.ME)
        host.signIn(MeBalanceFixtures.OTHER, epoch = 2)
        host.assertAmounts()
        host.assertDoesNotShow("最早预计")
        host.api.hold(MeBalanceApi.SUMMARY)
        host.answer(MeBalanceApi.ME, 0, other())
        assertEquals(listOf("¥7", "¥8"), host.amounts().take(2))
        host.assertDoesNotShow("¥34", "最早预计")
    }

    /** 同一个账号重新登录也算换了一次：上一次登录时发出的摘要作废。 */
    @Test fun aLateSummaryOfThePreviousSignInIsDropped() {
        host.api.hold(MeBalanceApi.SUMMARY)
        host.launch()
        host.signIn(MeBalanceFixtures.ACCOUNT, epoch = 2)
        assertEquals(2, summaries())
        host.answer(MeBalanceApi.SUMMARY, 0, full)
        assertEquals(listOf("¥12.34", "¥56.78"), host.amounts().take(2))
        host.assertDoesNotShow("¥21", "¥34")
    }

    /** 离开「我的」：取消在途的摘要，晚到的不用。 */
    @Test fun leavingCancelsTheSummaryRead() {
        host.api.hold(MeBalanceApi.SUMMARY)
        host.launch()
        assertEquals(1, summaries())
        val owner =
            host.api
                .sent(MeBalanceApi.SUMMARY)
                .single()
                .ownership
        host.leave()
        assertTrue("离开即取消", owner != null && owner in host.api.cancelled)
        host.answer(MeBalanceApi.SUMMARY, 0, full)
        host.comeBack()
        assertEquals("回来重新取", 2, summaries())
        host.assertDoesNotShow("¥21", "¥34", "最早预计")
    }
}
