package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import com.couli.feature.wallet.WalletTags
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
 * 钱包页点【提现】（BR-WDR-05 细则「冻结时的【提现】按钮」、BR-TEXT-01；规格 app-wallet §1、§2、§4、§6）：每次先问 getWithdrawRules，
 * 答复是 30303 account_frozen 时留在本页出一句轻提示（屏幕下半部），其余情况（含读取失败）进提现页；等待时按钮显示加载、不能连点。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每种答复与时机一条
class WalletWithdrawTapTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WalletVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun button() = rule.walletTag(WalletTags.WALLET_WITHDRAW)

    private fun tap() {
        button().performClick()
        rule.waitForIdle()
    }

    private fun answer(
        index: Int,
        result: ApiResult,
    ) {
        rule.runOnIdle { host.api.heldRules!![index].complete(result) }
        rule.waitForIdle()
    }

    private fun assertStayedWithNotice() {
        assertTrue("留在钱包页：${host.env.opened}", host.env.opened.isEmpty())
        assertEquals(1, rule.walletTextCount(FROZEN))
    }

    private fun assertOpenedWithdrawOnce() {
        assertEquals(listOf("Withdraw" to JsonObject(emptyMap())), host.env.opened)
        assertEquals("进提现页时本页不出冻结提示", 0, rule.walletTextCount(FROZEN))
        assertTrue("不得有写请求", host.api.pendingWrites.isEmpty())
    }

    private fun holdRules() {
        host.api.heldRules = mutableListOf()
    }

    // ---------------------------------------------------------------- 冻结：留在本页

    @Test fun frozenAnswerStaysOnWalletWithTheContractSentence() {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch("risk")
        button().assertIsEnabled()
        tap()
        assertStayedWithNotice()
        host.assertSummaryReads(1, rules = 1)
    }

    /** 冻结与否只看 getWithdrawRules 的答复，不看摘要里有没有暂停原因。 */
    @Test fun frozenAnswerStaysEvenWhenTheSummaryCarriesNoPause() {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch()
        tap()
        assertStayedWithNotice()
        host.assertSummaryReads(1, rules = 1)
    }

    @Test fun frozenNoticeSitsInTheLowerHalfOfTheScreen() {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch("risk")
        tap()
        val page = rule.walletTag(WalletTags.WALLET_PAGE).walletBounds()
        val toasts = rule.walletTextCount(FROZEN)
        assertEquals("先要有这句提示", 1, toasts)
        val notice = rule.walletText(FROZEN).walletBounds()
        assertTrue("提示 $notice 应整个在页面 $page 的下半部", notice.top >= page.center.y && notice.bottom <= page.bottom)
    }

    @Test fun eachTapAsksAgainAndTheButtonStaysUsableAfterTheFrozenAnswer() {
        host.api.rules = WalletVisualFixtures.frozenRules()
        host.launch("risk")
        tap()
        assertStayedWithNotice()
        button().assertIsEnabled()
        tap()
        assertStayedWithNotice()
        host.assertSummaryReads(1, rules = 2)
        // 解冻后再点就能进提现页，不记住上一次的答复
        host.api.rules = WalletVisualFixtures.rules()
        tap()
        assertEquals(listOf("Withdraw"), host.env.opened.map { it.first })
        host.assertSummaryReads(1, rules = 3)
    }

    // ---------------------------------------------------------------- 其余情况：进提现页

    @Test fun allowedAnswerOpensWithdrawAfterOneRead() = opens(WalletVisualFixtures.rules())

    @Test fun anotherBlockReasonOpensWithdraw() = opens(WalletVisualFixtures.rules(30303, "daily_count"))

    @Test fun unverifiedAnswerOpensWithdraw() = opens(WalletVisualFixtures.rules(30304))

    @Test fun offlineReadOpensWithdraw() = opens(WalletVisualFixtures.offline())

    @Test fun serverErrorOpensWithdraw() = opens(WalletVisualFixtures.failure())

    @Test fun malformedAnswerOpensWithdraw() = opens(WalletVisualFixtures.ok(JsonObject(emptyMap())))

    private fun opens(answer: ApiResult) {
        host.api.rules = answer
        host.launch()
        tap()
        assertOpenedWithdrawOnce()
        host.assertSummaryReads(1, rules = 1)
    }

    /** 收到 42901：照样进提现页，并进入读请求共用的禁用期。 */
    @Test fun rateLimitedReadOpensWithdrawAndStartsTheSharedPause() {
        host.api.rules = WalletVisualFixtures.failure(42901)
        host.launch()
        tap()
        assertOpenedWithdrawOnce()
        host.assertSummaryReads(1, rules = 1)
        assertTrue("读请求共用禁用期", host.gates.read.active)
    }

    /** 已在禁用期内：不再发请求，也不让按钮没反应。 */
    @Test fun tapWithinTheSharedPauseSendsNothingAndOpensWithdraw() {
        host.launch()
        rule.runOnIdle { host.gates.read.start(60_000) }
        rule.waitForIdle()
        tap()
        assertOpenedWithdrawOnce()
        host.assertSummaryReads(1)
    }

    @Test fun zeroBalanceStillAsksAndOpensWithdraw() {
        host.api.answer = WalletVisualFixtures.ok(zeroBalance())
        host.api.rules = WalletVisualFixtures.rules(30301)
        host.launch()
        button().assertIsEnabled()
        tap()
        assertOpenedWithdrawOnce()
        host.assertSummaryReads(1, rules = 1)
    }

    private fun zeroBalance(): JsonObject {
        val zero = JsonPrimitive(0)
        return JsonObject(WalletVisualFixtures.summary() + mapOf("available_fen" to zero, "withdrawable_fen" to zero))
    }

    // ---------------------------------------------------------------- 等待与重复点击

    @Test fun waitingShowsLoadingAndIgnoresFurtherTaps() {
        holdRules()
        host.launch()
        val version =
            host.controller.state.value.version
        tap()
        assertTrue("答复回来之前不跳转", host.env.opened.isEmpty())
        assertEquals(1, host.api.rulesReads())
        button().assertIsNotEnabled()
        val node = button().fetchSemanticsNode()
        val spoken = node.config.getOrNull(SemanticsProperties.StateDescription).orEmpty() + node.walletReadout()
        assertTrue("按钮显示加载：$spoken", spoken.contains("加载中"))
        tap()
        // 重组之前的第二次点击（旧回调）也不再受理
        rule.runOnIdle { host.controller.withdraw(version) }
        rule.waitForIdle()
        assertEquals("等待时不重复发", 1, host.api.rulesReads())
        answer(0, WalletVisualFixtures.rules())
        assertOpenedWithdrawOnce()
        button().assertIsEnabled()
        host.assertSummaryReads(1, rules = 1)
    }

    @Test fun twoTapsInOneFrameSendOneRead() {
        holdRules()
        host.launch()
        val version =
            host.controller.state.value.version
        rule.runOnIdle {
            host.controller.withdraw(version)
            host.controller.withdraw(version)
        }
        rule.waitForIdle()
        assertEquals(1, host.api.rulesReads())
        answer(0, WalletVisualFixtures.rules())
        assertOpenedWithdrawOnce()
    }

    /** 等待期间摘要刷新完成（还是同一个账号）不作废这次点击。 */
    @Test fun aSummaryRefreshWhileWaitingKeepsTheTap() {
        holdRules()
        host.launch()
        tap()
        assertEquals(1, host.api.rulesReads())
        host.refresh(WalletVisualFixtures.ok())
        answer(0, WalletVisualFixtures.rules())
        assertOpenedWithdrawOnce()
    }

    // ---------------------------------------------------------------- 等待期间摘要变了：按最新的摘要定

    @Test fun lateAnswerIsDroppedOnceWithdrawIsClosed() = droppedAfter(WalletVisualFixtures.ok(WalletVisualFixtures.summary("disabled")))

    @Test fun lateAnswerIsDroppedOnceThereIsDebt() = droppedAfter(WalletVisualFixtures.ok(WalletVisualFixtures.summary("negative")))

    @Test fun lateAnswerIsDroppedAfterAFailedRefresh() = droppedAfter(WalletVisualFixtures.failure())

    @Test fun lateAnswerIsDroppedOnceTheBalanceIsUnknown() =
        droppedAfter(WalletVisualFixtures.ok(JsonObject(WalletVisualFixtures.summary() - "withdrawable_fen")))

    /** 问不到资格时本来也进提现页；这时同样先看最新的摘要。 */
    @Test fun lateOfflineAnswerIsDroppedOnceWithdrawIsClosed() =
        droppedAfter(WalletVisualFixtures.ok(WalletVisualFixtures.summary("disabled")), WalletVisualFixtures.offline())

    private fun droppedAfter(
        refreshed: ApiResult,
        late: ApiResult = WalletVisualFixtures.rules(),
    ) {
        holdRules()
        host.launch()
        tap()
        assertEquals("先有一次在途的读取", 1, host.api.rulesReads())
        host.refresh(refreshed)
        answer(0, late)
        assertTrue("此时不能提现，不跳转：${host.env.opened}", host.env.opened.isEmpty())
        // 恢复之后要重新点，不补跳
        host.refresh(WalletVisualFixtures.ok())
        assertTrue("恢复后不补跳", host.env.opened.isEmpty())
        button().assertIsEnabled()
        tap()
        assertEquals(2, host.api.rulesReads())
        answer(1, WalletVisualFixtures.rules())
        assertOpenedWithdrawOnce()
    }

    /** 只看答复回来那一刻：中途关过又开了，照常进提现页。 */
    @Test fun aClosureThatEndedBeforeTheAnswerKeepsTheTap() {
        holdRules()
        host.launch()
        tap()
        host.refresh(WalletVisualFixtures.ok(WalletVisualFixtures.summary("disabled")))
        host.refresh(WalletVisualFixtures.ok())
        answer(0, WalletVisualFixtures.rules())
        assertOpenedWithdrawOnce()
    }

    // ---------------------------------------------------------------- 从点到打开只受理一次

    @Test fun twoTapsInOneFrameWithinTheSharedPauseOpenOnce() {
        val owner = Page()
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        host.launch(lifecycle = owner)
        val version =
            host.controller.state.value.version
        rule.runOnIdle {
            host.gates.read.start(60_000)
            host.controller.withdraw(version)
            host.controller.withdraw(version)
        }
        rule.waitForIdle()
        assertOpenedWithdrawOnce()
        assertEquals("禁用期内不发", 0, host.api.rulesReads())
        assertOpensAgainAfterReturning(owner)
    }

    /** 答复刚到、还没离开本页时的又一次点击，也属于同一次。 */
    @Test fun aTapInTheFrameThatOpensWithdrawIsIgnored() {
        val owner = Page()
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        host.launch(lifecycle = owner)
        holdRules()
        val version =
            host.controller.state.value.version
        tap()
        rule.runOnIdle {
            host.api.heldRules!![0].complete(WalletVisualFixtures.rules())
            host.controller.withdraw(version)
        }
        rule.waitForIdle()
        assertOpenedWithdrawOnce()
        assertEquals("不再问一次", 1, host.api.rulesReads())
        host.api.heldRules = null
        assertOpensAgainAfterReturning(owner)
    }

    /** 去了提现页（本页被盖住）再回来，【提现】又能点。 */
    private fun assertOpensAgainAfterReturning(owner: Page) {
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        rule.runOnIdle { host.gates.read.reset() }
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        assertEquals("回来不补跳", 1, host.env.opened.size)
        button().assertIsEnabled()
        tap()
        assertEquals(listOf("Withdraw", "Withdraw"), host.env.opened.map { it.first })
    }

    /** 上一个账号刚点开过，不占用新账号的点击：换号之后不用等就能点。 */
    @Test fun theNextAccountCanTapWithoutWaiting() {
        host.launch()
        tap()
        assertOpenedWithdrawOnce()
        host.switchAccount("wallet-visual-other")
        button().assertIsEnabled()
        tap()
        assertEquals(listOf("Withdraw", "Withdraw"), host.env.opened.map { it.first })
        assertEquals(
            "新账号自己问一次",
            "wallet-visual-other",
            host.api.calls
                .last()
                .expectedAccount,
        )
        assertEquals(2, host.api.rulesReads())
    }

    // ---------------------------------------------------------------- 强更、会话结束与账号

    @Test fun forcedUpdateDoesNotOpenWithdraw() {
        host.api.rules =
            ApiResult.Failure(
                10405,
                "",
                JsonObject(emptyMap()),
                WalletVisualFixtures.TRACE,
                ErrorEffect(10405, ErrorEffectKind.FORCE_UPDATE, ReplayMode.NONE, false, null),
                null,
            )
        host.launch()
        tap()
        assertTrue("强更不跳转", host.env.opened.isEmpty())
        assertEquals("进强更", 1, host.env.forceUpdates)
        host.assertSummaryReads(1, rules = 1)
    }

    @Test fun endedSessionDoesNotOpenWithdraw() {
        host.api.rules = ApiResult.SessionEnded(ErrorEffect(0, ErrorEffectKind.CLEAR_SESSION_LOGIN, ReplayMode.NONE, false, null))
        host.launch()
        tap()
        assertTrue("会话结束不跳转", host.env.opened.isEmpty())
        assertEquals(0, host.env.forceUpdates)
        host.assertSummaryReads(1, rules = 1)
    }

    // ---------------------------------------------------------------- 有全局落点的答复：本页不跳转、不提示

    /** 封禁（BR-ID-31）：由全局落点展示封禁说明，本页什么都不做。 */
    @Test fun bannedAnswerLeavesTheLandingToTheApp() = staysQuietly(answered(10006))

    /** 注销冷静期（BR-ID-27）。 */
    @Test fun deletionCoolingAnswerDoesNotOpenWithdraw() = staysQuietly(answered(10007, "stage" to "cooling"))

    /** 低于最低支持版本（BR-ID-01 细则）：进强更。 */
    @Test fun belowMinimumVersionAnswerOnlyEntersTheForcedUpdate() {
        staysQuietly(answered(10405, "min_supported_version" to "2.0.0"))
        assertEquals("进强更一次", 1, host.env.forceUpdates)
    }

    /** refresh_token 失效：清会话、去登录。 */
    @Test fun revokedSessionAnswerDoesNotOpenWithdraw() = staysQuietly(answered(10404))

    /** 令牌过期后刷新被拒：码还是 10002，效果已是清会话、去登录。 */
    @Test fun refusedRefreshDoesNotOpenWithdraw() = staysQuietly(answered(10002).endedBy(ErrorEffectKind.CLEAR_SESSION_LOGIN))

    /** 同上，此时正低于最低版本：清会话、停在强更页。 */
    @Test fun refusedRefreshBelowMinimumVersionDoesNotOpenWithdraw() =
        staysQuietly(answered(10002).endedBy(ErrorEffectKind.CLEAR_SESSION_STAY_FORCE_UPDATE))

    /** 断网显示旧数据时【提现】可点，答复是封禁也一样不跳转。 */
    @Test fun bannedAnswerOverOldDataLeavesTheLandingToTheApp() {
        host.seedCache()
        host.api.answer = WalletVisualFixtures.offline()
        staysQuietly(answered(10006))
    }

    /** 对照：同一张错误表里的普通读取失败，照常进提现页。 */
    @Test fun tableServerErrorOpensWithdraw() = opens(answered(50001))

    /** 错误表给了跳转目标、但不是账号状态页面的，也是普通读取失败。 */
    @Test fun tableErrorPointingAtAnotherPageOpensWithdraw() = opens(answered(50302))

    @Test fun timedOutReadOpensWithdraw() = opens(ApiResult.TransportFailure("timeout", null, null, pendingKeyUnknown = false))

    private fun staysQuietly(result: ApiResult) {
        host.api.rules = result
        host.launch()
        val before = drawn()
        tap()
        assertEquals("不打开提现页：${host.env.opened}", 0, withdrawOpens())
        assertEquals("不弹提示，画面与点之前一样", before, drawn())
        button().assertIsEnabled()
        host.assertSummaryReads(1, rules = 1)
        // 按钮已恢复：再点会重新问，能提现就进提现页
        host.api.rules = WalletVisualFixtures.rules()
        tap()
        assertEquals(1, withdrawOpens())
        host.assertSummaryReads(1, rules = 2)
    }

    private fun withdrawOpens(): Int = host.env.opened.count { it.first == "Withdraw" }

    private fun drawn(): List<String> =
        rule
            .onAllNodes(SemanticsMatcher("画出来的字") { it.walletRenderedText() != null }, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { it.walletRenderedText() }

    /** getWithdrawRules 答复 [code]，效果由网络层的错误表给出。 */
    private fun answered(
        code: Int,
        vararg data: Pair<String, String>,
    ): ApiResult.Failure {
        val body = JsonObject(data.associate { (key, value) -> key to JsonPrimitive(value) })
        val input =
            ErrorActionInput(
                code = code,
                data = body,
                operation = ApiOperations.all.getValue(WalletVisualApi.RULES),
                headers = emptyMap(),
                isReplay = false,
                state = ErrorActionState(UpdateRaw.SUPPORTED, SessionScopeRaw.FULL, "1.0.0"),
            )
        return ApiResult.Failure(code, "", body, WalletVisualFixtures.TRACE, ErrorActionMapper.map(input), null)
    }

    private fun ApiResult.Failure.endedBy(kind: ErrorEffectKind) =
        copy(effect = effect.copy(kind = kind, replay = ReplayMode.NONE, registerPending = false))

    /** 摘要与点【提现】的读取都固定本页账号，换号后固定新账号。 */
    @Test fun everyReadIsPinnedToThePageAccount() {
        holdRules()
        host.launch()
        tap()
        host.switchAccount("wallet-visual-other")
        tap()
        assertEquals(
            listOf(
                "getWalletSummary" to "wallet-visual-user",
                WalletVisualApi.RULES to "wallet-visual-user",
                "getWalletSummary" to "wallet-visual-other",
                WalletVisualApi.RULES to "wallet-visual-other",
            ),
            host.api.calls.map { it.operationId to it.expectedAccount },
        )
    }

    // ---------------------------------------------------------------- 迟到的答复

    @Test fun lateFrozenAnswerOfThePreviousAccountSaysNothingToTheNextOne() = lateAnswerAfterSwitch(WalletVisualFixtures.frozenRules())

    @Test fun lateAllowedAnswerOfThePreviousAccountDoesNotNavigateTheNextOne() = lateAnswerAfterSwitch(WalletVisualFixtures.rules())

    private fun lateAnswerAfterSwitch(late: ApiResult) {
        holdRules()
        host.launch()
        tap()
        assertEquals("先有一次在途的读取", 1, host.api.rulesReads())
        host.switchAccount("wallet-visual-other")
        // 新账号的按钮不被上一个账号的等待占住
        button().assertIsEnabled()
        answer(0, late)
        assertTrue("上一个账号的答复不跳转", host.env.opened.isEmpty())
        assertEquals("上一个账号的答复不提示", 0, rule.walletTextCount(FROZEN))
        tap()
        assertEquals("新账号自己再问一次", 2, host.api.rulesReads())
        answer(1, WalletVisualFixtures.rules())
        assertOpenedWithdrawOnce()
    }

    @Test fun lateAnswerAfterLeavingThePageDoesNotNavigate() {
        holdRules()
        host.launch()
        tap()
        assertEquals("先有一次在途的读取", 1, host.api.rulesReads())
        host.leavePage()
        answer(0, WalletVisualFixtures.rules())
        assertTrue(host.env.opened.isEmpty())
    }

    /** 点完之后又去了别的页（本页被盖住）：答复回来不再把用户拉去提现页，回到本页也不补跳。 */
    @Test fun lateAnswerAfterThePageIsCoveredDoesNotNavigate() {
        holdRules()
        val owner = Page()
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        host.launch(lifecycle = owner)
        tap()
        assertEquals("先有一次在途的读取", 1, host.api.rulesReads())
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        answer(0, WalletVisualFixtures.rules())
        assertTrue("被盖住时不跳转", host.env.opened.isEmpty())
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        assertTrue("回到本页不补跳", host.env.opened.isEmpty())
        button().assertIsEnabled()
    }

    private class Page : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    // ---------------------------------------------------------------- 断网显示旧数据

    @Test fun offlineOldDataKeepsWithdrawTappableAndOpensWithdraw() {
        host.seedCache()
        host.api.answer = WalletVisualFixtures.offline()
        host.api.rules = WalletVisualFixtures.offline()
        host.launch()
        rule.walletTag(WalletTags.WALLET_STALE).assertExists()
        button().assertIsEnabled()
        tap()
        assertOpenedWithdrawOnce()
        host.assertSummaryReads(1, rules = 1)
    }

    @Test fun goingOfflineAfterLoadingKeepsWithdrawTappable() {
        host.launch()
        host.refresh(WalletVisualFixtures.offline())
        rule.walletTag(WalletTags.WALLET_STALE).assertExists()
        button().assertIsEnabled()
        tap()
        assertOpenedWithdrawOnce()
    }

    @Test fun offlineOldDataWithDebtStaysGrey() = offlineGrey("negative")

    @Test fun offlineOldDataWithWithdrawClosedStaysGrey() = offlineGrey("disabled")

    private fun offlineGrey(name: String) {
        host.seedCache(name)
        host.api.answer = WalletVisualFixtures.offline()
        host.launch()
        rule.walletTag(WalletTags.WALLET_STALE).assertExists()
        button().assertIsNotEnabled()
        tap()
        rule.runOnIdle {
            host.controller
                .withdraw(
                    host.controller.state.value.version,
                )
        }
        assertTrue(host.env.opened.isEmpty())
        host.assertSummaryReads(1)
    }

    private companion object {
        const val FROZEN = "提现已暂停，如有疑问请联系客服"
    }
}
