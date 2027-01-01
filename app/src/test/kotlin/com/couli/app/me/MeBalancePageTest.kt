package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.wallet.WalletVisualFixtures
import com.couli.core.network.ApiResult
import com.couli.feature.me.MeReader
import com.couli.feature.me.MeTags
import com.couli.feature.me.SettingsController
import kotlinx.coroutines.CompletableDeferred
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

/** 整页加载失败怎么说（BR-TEXT-14 表 C），以及余额卡与页面其余部分的关系：设置页读资料、页面被盖住、说不清原处罚的申诉中。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每种加载失败、每种进出一条
class MeBalancePageTest {
    @get:Rule val rule = createComposeRule()
    private val visual = lazy { MeVisualTestHost(rule) }
    private val page by visual
    private val balance = lazy { MeBalanceHost(rule) }
    private val host by balance

    @After fun close() = listOf(visual, balance).filter { it.isInitialized() }.forEach { it.value.close() }

    // ---------------------------------------------------------------- 整页加载失败

    private fun fails(
        answer: ApiResult,
        title: String,
        message: String,
    ) {
        page.api.answer = answer
        page.launch()
        rule.meTag(MeTags.ME_ERROR).assertExists()
        rule.onNodeWithText(title).assertExists()
        rule.onNodeWithText(message).assertExists()
        rule.onNodeWithText("重试").assertIsEnabled()
        page.api.answer = MeVisualFixtures.ok()
        rule.meTag(MeTags.ME_RETRY).performClick()
        rule.waitForIdle()
        rule.meTag(MeTags.ME_ERROR).assertDoesNotExist()
        rule.meTag(MeTags.ME_BALANCE).assertExists()
    }

    private fun transport(kind: String) = ApiResult.TransportFailure(kind, null, null, pendingKeyUnknown = false)

    private fun text(key: String): String = AppMeTexts.text(key).also { assertTrue(key, it.isNotEmpty()) }

    @Test fun offlineSaysTheNetworkIsUnavailable() = fails(transport("disconnect"), text("net.unavailable"), text("net.unavailable.desc"))

    @Test fun aTimeoutSaysTheNetworkIsUnstable() = fails(transport("timeout"), text("state.load_failed.title"), text("state.timeout"))

    @Test fun anUnreadableAnswerSaysItDidNotLoad() =
        fails(
            ApiResult.Success(JsonObject(emptyMap()), MeVisualFixtures.TRACE, null),
            text("state.load_failed.title"),
            text("state.load_failed.desc"),
        )

    @Test fun anErrorCodeKeepsItsOwnSentence() {
        val sentence = AppMeTexts.format("error.50001", mapOf("trace6" to MeVisualFixtures.TRACE.takeLast(6)))
        page.api.answer = MeVisualFixtures.failure()
        page.launch()
        rule.onNodeWithText(text("state.load_failed.title")).assertExists()
        rule.onNodeWithText(sentence.take(6), substring = true).assertExists()
        rule.onNodeWithText(MeVisualFixtures.TRACE.takeLast(6), substring = true).assertExists()
    }

    // ---------------------------------------------------------------- 余额卡之外

    /** 设置页也读同一份资料，但不显示余额，不取摘要。 */
    @Test fun readingTheProfileForSettingsAsksForNoSummary() {
        host.launch()
        assertEquals(1, host.api.count(MeBalanceApi.SUMMARY))
        rule.runOnIdle { host.deps.repo.refresh(host.env.identity(), MeReader { true }) }
        rule.waitForIdle()
        assertEquals("资料又读了一次", 2, host.api.count(MeBalanceApi.ME))
        assertEquals(1, host.api.count(MeBalanceApi.SUMMARY))
        host.assertAmounts("¥21", "¥47", "¥34")
    }

    /** 从「我的」进设置页再回来；设置页读到的是 [profile]，回来之前按 [next] 安排下一次读取。 */
    private fun visitSettings(
        profile: ApiResult,
        next: () -> Unit,
    ) {
        host.leave()
        host.api.me = profile
        rule.runOnIdle {
            val settings = SettingsController(host.deps, host.env.identity(), entryId = null)
            settings.refresh()
            settings.leave()
        }
        rule.waitForIdle()
        next()
        host.comeBack()
    }

    private val debt =
        MeBalanceFixtures.ok(
            MeBalanceFixtures.me("available_fen" to MeBalanceFixtures.fen(-300), "withdrawable_fen" to MeBalanceFixtures.fen(0)),
        )

    private fun assertDebtFromTheProfile() {
        host.assertAmounts("¥0", "¥56.78", MeBalanceHost.DASH)
        host.assertShows(DEBT)
        host.assertDoesNotShow("¥21", "¥47", "¥34")
        host.assertWithdrawBlocked()
    }

    /** 设置页读到了待抵扣，回到「我的」时刷新失败：按设置页读到的置灰，不再显示上一次的摘要。 */
    @Test fun debtReadBySettingsHoldsWhenTheRefreshOnReturnFails() {
        host.launch()
        host.assertWithdrawEnabled()
        visitSettings(debt) { host.api.me = MeVisualFixtures.offline() }
        assertEquals("设置页不取摘要，回来也没读到资料", 1, host.api.count(MeBalanceApi.SUMMARY))
        assertDebtFromTheProfile()
        // 读到新的一份后照常按摘要
        host.api.me = MeBalanceFixtures.ok(MeBalanceFixtures.me())
        host.refresh()
        host.assertAmounts("¥21", "¥47", "¥34")
        host.assertWithdrawEnabled()
    }

    /** 同上，回来后的刷新迟迟没有结果：等的时候就已经置灰。 */
    @Test fun debtReadBySettingsHoldsWhileTheRefreshOnReturnIsSlow() {
        host.launch()
        visitSettings(debt) { host.api.hold(MeBalanceApi.ME) }
        assertDebtFromTheProfile()
    }

    /** 设置页读到的那份没给余额：不拿上一次的数补。 */
    @Test fun aBalanceMissingInSettingsIsNotFilledFromTheOldSummary() {
        host.launch()
        visitSettings(MeBalanceFixtures.ok(MeBalanceFixtures.me("withdrawable_fen" to null))) { host.api.me = MeVisualFixtures.offline() }
        host.assertFailedBlocks(1)
        host.assertAmounts("¥56.78", MeBalanceHost.DASH)
        host.assertWithdrawBlocked()
    }

    /** 没有待抵扣、只是数变了：回来刷新失败后显示较新的那一份。 */
    @Test fun aFailedRefreshOnReturnShowsTheNewerProfile() {
        host.launch()
        val newer =
            MeBalanceFixtures.me(
                "available_fen" to MeBalanceFixtures.fen(7_100),
                "withdrawable_fen" to MeBalanceFixtures.fen(7_100),
                "estimated_total_fen" to MeBalanceFixtures.fen(8_200),
            )
        visitSettings(MeBalanceFixtures.ok(newer)) { host.api.me = MeVisualFixtures.offline() }
        host.assertAmounts("¥71", "¥82", MeBalanceHost.DASH)
        host.assertWithdrawEnabled()
    }

    /** 上一份摘要写着提现关闭：资料没读到不等于重新开放，仍置灰。 */
    @Test fun aFailedRefreshOnReturnDoesNotReopenAClosedWithdraw() {
        host.api.summary = MeBalanceFixtures.ok(MeBalanceFixtures.summary("withdraw_enabled" to JsonPrimitive(false)))
        host.launch()
        visitSettings(MeBalanceFixtures.ok(MeBalanceFixtures.me())) { host.api.me = MeVisualFixtures.offline() }
        host.assertShows("提现功能暂时关闭，请稍后再试")
        host.assertWithdrawBlocked()
    }

    /** 摘要在途时别的页面读到了更新的资料：晚到的摘要比它旧，盖不掉待抵扣。 */
    @Test fun aSummaryAskedBeforeTheNewerProfileDoesNotHideItsDebt() {
        host.api.hold(MeBalanceApi.SUMMARY)
        host.launch()
        host.api.me = debt
        rule.runOnIdle { host.deps.repo.refresh(host.env.identity(), MeReader { true }) }
        rule.waitForIdle()
        host.answer(MeBalanceApi.SUMMARY, 0, MeBalanceFixtures.ok(MeBalanceFixtures.summary()))
        assertDebtFromTheProfile()
    }

    /** 申诉中但说不清原处罚：可能是封禁，不取摘要，资料照常显示。 */
    @Test fun anAppealOfUnknownOriginAsksForNoSummary() {
        host.api.me = MeBalanceFixtures.ok(MeBalanceFixtures.me(risk = MeBalanceFixtures.risk("appealing")))
        host.launch()
        assertEquals(0, host.api.count(MeBalanceApi.SUMMARY))
        host.assertAmounts("¥12.34", "¥56.78")
        host.assertWithdrawEnabled()
    }

    /** 切走再回来，新的还没取到之前照上次的显示，不先缩回去再展开；这时资料里有了待抵扣就先置灰。 */
    @Test fun comingBackKeepsTheLastCardUntilTheNextAnswer() {
        host.launch()
        host.assertAmounts("¥21", "¥47", "¥34")
        host.api.hold(MeBalanceApi.SUMMARY)
        host.refresh()
        host.leave()
        host.comeBack()
        host.assertAmounts("¥21", "¥47", "¥34")
        host.assertWithdrawEnabled()
        host.leave()
        host.api.me = MeBalanceFixtures.ok(MeBalanceFixtures.me("available_fen" to MeBalanceFixtures.fen(-300)))
        host.comeBack()
        host.assertShows(DEBT)
        host.assertWithdrawBlocked()
    }

    /** 等答复时页面被盖住：那次点击作废，回来也不补跳，按钮恢复可点。 */
    @Test fun aPauseDropsTheWaitingTap() {
        page.launch()
        page.api.rulesHold = CompletableDeferred()
        page.api.rules = WalletVisualFixtures.rules()
        rule.meTag(MeTags.ME_WITHDRAW).performClick()
        rule.waitForIdle()
        val lifecycle = page.lifecycle as LifecycleRegistry
        rule.runOnIdle { lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        rule.runOnIdle { page.api.rulesHold?.complete(Unit) }
        rule.runOnIdle { lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        rule.waitForIdle()
        assertTrue("不打开：${page.env.opened}", page.env.opened.isEmpty())
        rule.meTag(MeTags.ME_WITHDRAW).assertIsEnabled()
    }

    private companion object {
        const val DEBT = "账户有待抵扣金额，抵扣完成前暂不能提现"
    }
}
