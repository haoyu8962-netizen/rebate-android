package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.wallet.WalletVisualFixtures
import com.couli.app.wallet.walletRenderedText
import com.couli.core.generated.ApiOperations
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorActionInput
import com.couli.core.network.ErrorActionMapper
import com.couli.core.network.ErrorActionState
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import com.couli.core.network.SessionScopeRaw
import com.couli.core.network.UpdateRaw
import com.couli.feature.me.MeNotice
import com.couli.feature.me.MeTags
import kotlin.concurrent.thread
import kotlinx.serialization.json.JsonElement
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

/**
 * 「我的」余额卡的【提现】（BR-TEXT-01「钱包汇总口径」、BR-WDR-05 细则「冻结时的【提现】按钮」；规格 app-me §1、§3、§6）：
 * 待抵扣、提现关闭时置灰并说明原因，同时有时只写待抵扣；风控冻结不置灰、不加提示条，点了先问 getWithdrawRules，答复是 30303 account_frozen 时
 * 留在本页、屏幕下半部出一句轻提示；其余情况（含读取失败）进提现页。与钱包页同一套结论。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每种答复与时机一条
class MeBalanceWithdrawTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeBalanceHost(rule) }

    @After fun close() = host.close()

    private fun summary(vararg changes: Pair<String, JsonElement?>) {
        host.api.summary = MeBalanceFixtures.ok(MeBalanceFixtures.summary(*changes))
    }

    private val closed: Pair<String, JsonElement?> = "withdraw_enabled" to JsonPrimitive(false)
    private val paused: Pair<String, JsonElement?> = "risk_paused_reason" to JsonPrimitive("account_frozen")

    private fun rulesReads() = host.api.count(MeBalanceApi.RULES)

    private fun assertReasons(
        debt: Int = 0,
        closed: Int = 0,
    ) {
        assertEquals("待抵扣说明：${host.drawn()}", debt, host.drawnCount(DEBT))
        assertEquals("提现关闭说明：${host.drawn()}", closed, host.drawnCount(CLOSED))
    }

    // ---------------------------------------------------------------- 置灰并说明

    @Test fun debtDisablesWithdrawAndSaysWhy() {
        summary(*MeBalanceFixtures.debt)
        host.launch()
        assertReasons(debt = 1)
        assertBelowTheButton(DEBT)
        host.assertAmounts("¥0", "¥47", "¥34")
        host.assertWithdrawBlocked()
    }

    /** 同时提现关闭、风控暂停：只写待抵扣这一句。 */
    @Test fun debtIsTheOnlyReasonWrittenWhenOthersApplyToo() {
        summary(*MeBalanceFixtures.debt, closed, paused)
        host.launch()
        assertReasons(debt = 1)
        host.assertDoesNotShow("提现已暂停")
        host.assertWithdrawBlocked()
    }

    @Test fun aClosedWithdrawDisablesTheButtonAndSaysWhy() {
        summary(closed)
        host.launch()
        assertReasons(closed = 1)
        assertBelowTheButton(CLOSED)
        host.assertAmounts("¥21", "¥47", "¥34")
        host.assertWithdrawBlocked()
        // 重新开放后恢复
        summary()
        host.refresh()
        assertReasons()
        host.assertWithdrawEnabled()
    }

    private fun assertBelowTheButton(reason: String) {
        val button = rule.meTag(MeTags.ME_WITHDRAW).meBounds()
        val text = rule.onNode(rendered(reason), useUnmergedTree = true).meBounds()
        assertTrue("说明 $text 在【提现】$button 下面", text.top >= button.bottom - 1f)
    }

    private fun rendered(text: String) =
        androidx.compose.ui.test
            .SemanticsMatcher("画出来的「$text」") { it.walletRenderedText() == text }

    /** 摘要还没回来、读不到时，资料里的负余额同样置灰并说明。 */
    @Test fun debtKnownFromTheProfileDisablesWithdrawWithoutTheSummary() {
        host.api.me =
            MeBalanceFixtures.ok(
                MeBalanceFixtures.me("available_fen" to MeBalanceFixtures.fen(-300), "withdrawable_fen" to MeBalanceFixtures.fen(0)),
            )
        host.api.hold(MeBalanceApi.SUMMARY)
        host.launch()
        assertReasons(debt = 1)
        host.assertWithdrawBlocked()
        host.answer(MeBalanceApi.SUMMARY, 0, MeVisualFixtures.failure())
        assertReasons(debt = 1)
        host.assertWithdrawBlocked()
    }

    /** 摘要说没有待抵扣，就按摘要，不再看资料里的旧数。 */
    @Test fun theSummaryDecidesOnceItArrives() {
        host.api.me =
            MeBalanceFixtures.ok(
                MeBalanceFixtures.me("available_fen" to MeBalanceFixtures.fen(-300), "withdrawable_fen" to MeBalanceFixtures.fen(0)),
            )
        host.launch()
        assertReasons()
        host.assertAmounts("¥21", "¥47", "¥34")
        host.assertWithdrawEnabled()
        host.tapWithdraw()
        assertEquals(listOf("Withdraw"), host.opened)
    }

    /** 隐藏金额时说明照写（里面没有金额），余额仍是遮罩。 */
    @Test fun hiddenAmountsKeepTheReason() {
        summary(*MeBalanceFixtures.debt)
        host.launch(hidden = true)
        assertReasons(debt = 1)
        host.assertAmounts(MeBalanceHost.MASK, MeBalanceHost.MASK, MeBalanceHost.MASK)
        host.assertWithdrawBlocked()
    }

    // ---------------------------------------------------------------- 冻结：留在本页

    private fun assertStayedWithNotice() {
        assertTrue("留在「我的」：${host.opened}", host.opened.isEmpty())
        assertEquals("轻提示：${host.drawn()}", 1, host.drawnCount(FROZEN))
    }

    @Test fun aFrozenAnswerStaysHereWithOneSentenceInTheLowerHalf() {
        summary(paused)
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch()
        host.assertWithdrawEnabled()
        assertReasons()
        host.assertDoesNotShow("提现已暂停")
        assertEquals("进页不预取", 0, rulesReads())
        val service = host.drawnCount(SERVICE)
        host.tapWithdraw()
        assertStayedWithNotice()
        assertEquals("不带【联系客服】", service, host.drawnCount(SERVICE))
        assertEquals(1, rulesReads())
        assertEquals(
            MeBalanceFixtures.ACCOUNT,
            host.api
                .sent(MeBalanceApi.RULES)
                .single()
                .expectedAccount,
        )
        val page = rule.meTag(MeTags.ME_PAGE).meBounds()
        val notice = rule.onNode(rendered(FROZEN), useUnmergedTree = true).meBounds()
        assertTrue("提示 $notice 整个在页面 $page 的下半部", notice.top >= page.center.y && notice.bottom <= page.bottom)
        host.assertWithdrawEnabled()
    }

    /** 每次点都重新问：解冻后再点就进提现页。 */
    @Test fun eachTapAsksAgain() {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch()
        host.tapWithdraw()
        assertStayedWithNotice()
        host.api.rules = WalletVisualFixtures.rules()
        host.tapWithdraw()
        assertEquals(listOf("Withdraw"), host.opened)
        assertEquals(2, rulesReads())
    }

    // ---------------------------------------------------------------- 其余情况：进提现页

    @Test fun anAllowedAnswerOpensWithdraw() = opens(WalletVisualFixtures.rules())

    @Test fun anotherReasonOpensWithdraw() = opens(WalletVisualFixtures.rules(30303, "daily_count"))

    @Test fun anUnknownReasonOpensWithdraw() = opens(WalletVisualFixtures.rules(30303, "not_in_contract"))

    @Test fun anUnverifiedAnswerOpensWithdraw() = opens(WalletVisualFixtures.rules(30304))

    @Test fun anOfflineReadOpensWithdraw() = opens(WalletVisualFixtures.offline())

    @Test fun aServerErrorOpensWithdraw() = opens(WalletVisualFixtures.failure())

    @Test fun aMalformedAnswerOpensWithdraw() = opens(WalletVisualFixtures.ok(JsonObject(emptyMap())))

    @Test fun aZeroBalanceIsStillTappable() {
        summary("available_fen" to MeBalanceFixtures.fen(0), "withdrawable_fen" to MeBalanceFixtures.fen(0))
        opens(WalletVisualFixtures.rules(30301))
    }

    /** 摘要读不到不挡提现：照样先问再进。 */
    @Test fun anUnreadableSummaryDoesNotBlockWithdraw() {
        host.api.summary = MeVisualFixtures.failure()
        opens(WalletVisualFixtures.rules())
    }

    private fun opens(answer: ApiResult) {
        host.api.rules = answer
        host.launch()
        host.assertWithdrawEnabled()
        host.tapWithdraw()
        assertEquals("先问一次", 1, rulesReads())
        assertEquals(listOf("Withdraw"), host.opened)
        assertTrue(
            "不带参数",
            host.env.ledger.opened
                .single()
                .second
                .isEmpty(),
        )
        assertEquals("不出冻结提示", 0, host.drawnCount(FROZEN))
    }

    /** 读请求在禁用期内：不发，直接进提现页由它显示，按钮不会点了没反应。 */
    @Test fun aTapDuringTheReadPauseOpensWithdrawWithoutAsking() {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch()
        host.tapWithdraw()
        assertStayedWithNotice()
        val pause = host.deps.gates.read
        rule.runOnIdle { pause.start(60_000) }
        rule.waitForIdle()
        host.tapWithdraw()
        assertEquals(listOf("Withdraw"), host.opened)
        assertEquals("禁用期内不发", 1, rulesReads())
    }

    // ---------------------------------------------------------------- 有全局落点的答复：本页不跳转、不提示

    @Test fun aBannedAnswerLeavesTheLandingToTheApp() = staysQuietly(answered(10006))

    @Test fun aCoolingOffAnswerDoesNotOpenWithdraw() = staysQuietly(answered(10007, "stage" to "cooling"))

    @Test fun anEndedSessionDoesNotOpenWithdraw() =
        staysQuietly(ApiResult.SessionEnded(ErrorEffect(0, ErrorEffectKind.CLEAR_SESSION_LOGIN, ReplayMode.NONE, false, null)))

    @Test fun aForcedUpdateAnswerOnlyEntersTheForcedUpdate() {
        staysQuietly(answered(10405, "min_supported_version" to "2.0.0"))
        assertEquals("进强更一次", 1, host.env.forceUpdates)
    }

    private fun staysQuietly(answer: ApiResult) {
        host.api.rules = answer
        host.launch()
        val before = host.drawn()
        host.tapWithdraw()
        assertEquals("问过一次", 1, rulesReads())
        assertTrue("不打开：${host.opened}", host.opened.isEmpty())
        assertEquals("不弹提示，画面与点之前一样", before, host.drawn())
        host.assertWithdrawEnabled()
    }

    private fun answered(
        code: Int,
        vararg data: Pair<String, String>,
    ): ApiResult {
        val body = JsonObject(data.associate { (key, value) -> key to JsonPrimitive(value) })
        val input =
            ErrorActionInput(
                code = code,
                data = body,
                operation = ApiOperations.all.getValue(MeBalanceApi.RULES),
                headers = emptyMap(),
                isReplay = false,
                state = ErrorActionState(UpdateRaw.SUPPORTED, SessionScopeRaw.FULL, "1.0.0"),
            )
        return ApiResult.Failure(code, "", body, MeVisualFixtures.TRACE, ErrorActionMapper.map(input), null)
    }

    // ---------------------------------------------------------------- 等待与重复点击

    @Test fun waitingShowsLoadingAndIgnoresFurtherTaps() {
        host.api.hold(MeBalanceApi.RULES)
        host.launch()
        host.tapWithdraw()
        assertEquals(1, rulesReads())
        assertTrue("答复回来之前不打开", host.opened.isEmpty())
        assertTrue("等待时不能再点", host.withdrawDisabled())
        val said = host.spoken()
        assertTrue("按钮说明在加载：$said", said.any { MeBalanceHost.LOADING in it } || loadingState())
        host.tapWithdraw()
        host.tapWithdrawTwiceInOneFrame()
        assertEquals("等待时不重复发", 1, rulesReads())
        host.answer(MeBalanceApi.RULES, 0, WalletVisualFixtures.rules())
        assertEquals(listOf("Withdraw"), host.opened)
    }

    private fun loadingState(): Boolean =
        androidx.compose.ui.semantics.SemanticsProperties.StateDescription.let { key ->
            val config = rule.meTag(MeTags.ME_WITHDRAW).fetchSemanticsNode().config
            key in config && MeBalanceHost.LOADING in config[key]
        }

    @Test fun twoTapsInOneFrameAskOnceAndOpenOnce() {
        host.launch()
        host.tapWithdrawTwiceInOneFrame()
        assertEquals(1, rulesReads())
        assertEquals(listOf("Withdraw"), host.opened)
    }

    /** 打开没走成（如实名状态没查到）：提示一句，马上再点仍有反应。没有失败时 1 秒内的第二下算同一次（上一条）。 */
    @Test fun aTapRightAfterAFailedOpenAsksAndOpensAgain() {
        host.launch()
        host.tapWithdraw()
        assertEquals(listOf("Withdraw"), host.opened)
        host.tapWithdraw()
        assertEquals("对照：刚打开，不再受理", 1, rulesReads())
        rule.runOnIdle { host.controller.openFailed(MeNotice("error.50001", 0)) }
        rule.waitForIdle()
        host.tapWithdraw()
        assertEquals(2, rulesReads())
        assertEquals(listOf("Withdraw", "Withdraw"), host.opened)
    }

    // ---------------------------------------------------------------- 刷新等待期间点

    /** 新资料没给余额、新摘要还没回来：上一次的金额不再显示，点【提现】没有反应；摘要回来后恢复。 */
    @Test fun aTapWhileTheNewBalanceIsUnknownDoesNothing() {
        host.launch()
        host.assertWithdrawEnabled()
        host.api.hold(MeBalanceApi.SUMMARY)
        listOf("withdrawable_fen", "available_fen").forEachIndexed { index, field ->
            host.api.me = MeBalanceFixtures.ok(MeBalanceFixtures.me(field to null))
            host.refresh()
            host.assertDoesNotShow("¥21", "¥47", "¥34")
            host.assertShows("加载失败")
            host.assertShows("预估收益¥56.78")
            host.assertWithdrawBlocked()
            host.answer(MeBalanceApi.SUMMARY, index, MeBalanceFixtures.ok(MeBalanceFixtures.summary()))
            host.assertAmounts("¥21", "¥47", "¥34")
            host.assertWithdrawEnabled()
        }
    }

    // ---------------------------------------------------------------- 迟到的答复

    private fun tapAndWait() {
        host.api.hold(MeBalanceApi.RULES)
        host.launch()
        host.tapWithdraw()
        assertEquals("先有一次在途的读取", 1, rulesReads())
    }

    /** 网络层每次写出、重发之前在自己的线程上核对：只看已发布的身份；换号、离开、被盖住之后立刻不许再发。 */
    @Test fun aWaitingTapIsCheckedOnTheNetworkThreadAndStopsOnceRevoked() {
        tapAndWait()
        val first = lastTapAllowed()
        assertTrue("等答复时有效", first())
        rule.runOnIdle { host.env.ledger.identityFlow.value = host.env.identity().copy(account = MeBalanceFixtures.OTHER, epoch = 2) }
        assertFalse("换号之后", first())
        rule.waitForIdle()
        for (revoke in listOf<() -> Unit>({ host.controller.onVisible(false) }, { host.deps.tab.leave() })) {
            host.tapWithdraw()
            val next = lastTapAllowed()
            assertTrue(next())
            rule.runOnIdle {
                revoke()
                assertFalse("作废之后", next())
            }
            rule.waitForIdle()
        }
        assertEquals("核对时不在网络线程现算身份", 0, host.env.identityOffMain)
    }

    private fun lastTapAllowed(): () -> Boolean {
        val owner =
            checkNotNull(
                host.api
                    .sent(MeBalanceApi.RULES)
                    .last()
                    .ownership,
            )
        return {
            var owned = false
            thread { owned = owner.stillOwned() }.join()
            owned
        }
    }

    private fun assertNothingHappened() {
        assertTrue("不打开：${host.opened}", host.opened.isEmpty())
        assertEquals("不提示", 0, host.drawnCount(FROZEN))
    }

    @Test fun aLateAnswerOfThePreviousAccountDoesNothing() {
        tapAndWait()
        host.signIn(MeBalanceFixtures.OTHER, epoch = 2)
        host.answer(MeBalanceApi.RULES, 0, WalletVisualFixtures.rules())
        assertNothingHappened()
        host.assertWithdrawEnabled()
    }

    @Test fun aLateFrozenAnswerOfThePreviousAccountSaysNothing() {
        tapAndWait()
        host.signIn(MeBalanceFixtures.OTHER, epoch = 2)
        host.answer(MeBalanceApi.RULES, 0, WalletVisualFixtures.frozenRules())
        assertNothingHappened()
    }

    @Test fun aLateAnswerAfterLeavingDoesNothing() {
        tapAndWait()
        host.leave()
        host.answer(MeBalanceApi.RULES, 0, WalletVisualFixtures.rules())
        assertNothingHappened()
        host.comeBack()
        assertNothingHappened()
        host.assertWithdrawEnabled()
    }

    /** 等待期间刷新出了待抵扣或提现关闭：按最新的定，不打开。 */
    @Test fun aLateAnswerIsDroppedOnceThereIsDebt() = droppedAfter(MeBalanceFixtures.summary(*MeBalanceFixtures.debt))

    @Test fun aLateAnswerIsDroppedOnceWithdrawIsClosed() = droppedAfter(MeBalanceFixtures.summary(closed))

    private fun droppedAfter(latest: JsonObject) {
        tapAndWait()
        host.api.summary = MeBalanceFixtures.ok(latest)
        host.refresh()
        host.answer(MeBalanceApi.RULES, 0, WalletVisualFixtures.rules())
        assertNothingHappened()
        assertTrue("置灰", host.withdrawDisabled())
    }

    /** 等待期间的普通刷新不作废这次点击。 */
    @Test fun aRefreshWhileWaitingKeepsTheTap() {
        tapAndWait()
        host.refresh()
        host.answer(MeBalanceApi.RULES, 0, WalletVisualFixtures.rules())
        assertEquals(listOf("Withdraw"), host.opened)
    }

    private companion object {
        const val DEBT = "账户有待抵扣金额，抵扣完成前暂不能提现"
        const val CLOSED = "提现功能暂时关闭，请稍后再试"
        const val FROZEN = "提现已暂停，如有疑问请联系客服"
        const val SERVICE = "联系客服"
    }
}
