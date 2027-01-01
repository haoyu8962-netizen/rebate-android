package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.me.MeLevel
import com.couli.core.me.MeView
import com.couli.core.wallet.WalletRoutes
import com.couli.feature.me.MeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * FU-AND-WITHDRAW-DIRECT（D10-2714 ① 方案 A）：「我的」余额卡【提现】直接打开提现申请页（WalletRoutes.WITHDRAW），不再经「我的 → 钱包」一跳；
 * 宫格「钱包」仍进钱包。拦截口径照钱包【提现】（WalletController.withdraw，G11），以 Me 快照里实际有的字段为准：
 * - 渲染时的快照版本不符、身份已变、游客、错误态（没有快照）→ 不动作；
 * - 负余额：balance.available_fen < 0 或钱包摘要 negative_fen > 0 → 置灰、写 error.30302，执行器层也拦；
 *   余额为 0 不算负余额，照常打开（钱包也不按 0 拦，能不能提由提现页 rules 决定）；
 * - 冻结：不看资料里的账号状态，点了先问 getWithdrawRules，按答复定（[MeBalanceWithdrawTest]）；这里的答复都是可以提现；
 * - 提现关闭：看钱包摘要的 withdraw_enabled（[MeBalanceWithdrawTest]）；
 * - 断网缓存态：Me 不做断网缓存（G29，MeRepository「不做断网缓存」），没有 staleAt 一类字段，跳过；刷新失败保留旧快照只给一次提示，本组不钉它。
 * 「我的」执行器只经 MeEnv.open 打开（App 侧再经 Router 与 AppWallet 的实名预取，见 MeWithdrawDirectAppTest）。
 *
 * 先红（00bdbaf）：执行器仍打开 MeView.WALLET，下面每个用例都在「应打开 Withdraw / 不应打开任何页」的断言上变红；本来就成立的拦截断言（版本、身份、
 * 游客、错误态）各带一次放行对照（恢复条件后打开的是 Withdraw），对照在 00bdbaf 上变红。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1032dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeWithdrawDirectTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun routes() = host.env.opened.map { it.first }

    private fun version() = host.deps.repo.state.value.version

    private fun tapWithdraw() {
        rule.meTag(MeTags.ME_WITHDRAW).performClick()
        rule.waitForIdle()
    }

    private fun awaitLoaded() = rule.waitUntil(WAIT_MS) { host.deps.repo.meOf(host.env.identity()) != null }

    @Test fun withdrawOpensWithdrawDirectlyNotWallet() {
        host.launch()
        tapWithdraw()
        assertEquals("「我的」【提现】直达提现申请页", listOf(WalletRoutes.WITHDRAW), routes())
        assertTrue(
            "不带参数（与钱包【提现】同一打开方式）",
            host.env.opened
                .single()
                .second
                .isEmpty(),
        )
        assertTrue("不经钱包", MeView.WALLET !in routes())
        host.assertReads(1, rules = 1)
    }

    @Test fun staleRenderedVersionDoesNothingThenCurrentVersionOpensWithdraw() {
        host.launch()
        val controller = host.controller
        val rendered = version()
        host.refresh(MeVisualFixtures.ok())
        val current = version()
        assertNotEquals("刷新后快照版本前进", rendered, current)
        rule.runOnIdle { controller.withdraw(rendered) }
        assertTrue("渲染时的快照已过期：不动作", host.env.opened.isEmpty())
        rule.runOnIdle { host.controller.withdraw(current) }
        assertEquals("对照：当前版本打开 Withdraw", listOf(WalletRoutes.WITHDRAW), routes())
        host.assertReads(2, rules = 1)
    }

    @Test fun changedIdentityDoesNothingThenNewIdentityOpensWithdraw() {
        host.launch()
        val old = host.controller
        val rendered = version()
        rule.runOnIdle { host.env.identityFlow.value = host.env.identity().copy(epoch = 2) }
        rule.waitForIdle()
        rule.runOnIdle {
            old.withdraw(rendered)
            old.withdraw(version())
        }
        assertTrue("身份已变：旧执行器一律不动作", host.env.opened.isEmpty())
        awaitLoaded()
        tapWithdraw()
        assertEquals("对照：新身份的执行器打开 Withdraw", listOf(WalletRoutes.WITHDRAW), routes())
    }

    @Test fun guestHasNoWithdrawAndDoesNothingThenMemberOpensWithdraw() {
        val member = host.env.identity()
        host.env.identityFlow.value = member.copy(level = MeLevel.GUEST, account = null)
        host.launch()
        rule.meTag(MeTags.ME_WITHDRAW).assertDoesNotExist()
        rule.runOnIdle { host.controller.withdraw(version()) }
        assertTrue("游客：不动作", host.env.opened.isEmpty())
        host.assertReads(0)
        rule.runOnIdle { host.env.identityFlow.value = member }
        rule.waitForIdle()
        awaitLoaded()
        tapWithdraw()
        assertEquals("对照：登录后打开 Withdraw", listOf(WalletRoutes.WITHDRAW), routes())
        host.assertReads(1, rules = 1)
    }

    @Test fun errorStateWithoutSnapshotDoesNothingThenLoadedOpensWithdraw() {
        host.api.answer = MeVisualFixtures.failure()
        host.launch()
        rule.meTag(MeTags.ME_ERROR).assertExists()
        rule.meTag(MeTags.ME_WITHDRAW).assertDoesNotExist()
        rule.runOnIdle { host.controller.withdraw(version()) }
        assertTrue("错误态（没有快照）：不动作", host.env.opened.isEmpty())
        host.api.answer = MeVisualFixtures.ok()
        rule.meTag(MeTags.ME_RETRY).performClick()
        rule.meTag(MeTags.ME_BALANCE).assertExists()
        tapWithdraw()
        assertEquals("对照：重试成功后打开 Withdraw", listOf(WalletRoutes.WITHDRAW), routes())
        host.assertReads(2, summaries = 1, rules = 1)
    }

    @Test fun negativeAvailableDoesNotOpenAnythingEvenFromTheExecutor() {
        host.launch("me_negative")
        tapWithdraw()
        assertTrue("负余额（available_fen < 0）：点按钮不动作（或已置灰）", host.env.opened.isEmpty())
        rule.runOnIdle { host.controller.withdraw(version()) }
        assertTrue("执行器层也拦（与钱包 negativeFen > 0 同口径），不只靠按钮置灰", host.env.opened.isEmpty())
        // test-change ACCT-04：写契约 error.30302 这一句，不写待抵扣金额
        rule.onNodeWithText("账户有待抵扣金额，抵扣完成前暂不能提现", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("待抵扣 ¥", substring = true).assertDoesNotExist()
        host.assertReads(1)
    }

    @Test fun zeroBalanceIsNotNegativeAndStillOpensWithdraw() {
        host.launch("me_new_user")
        tapWithdraw()
        assertEquals("余额为 0 不按负余额拦，交给提现页 rules", listOf(WalletRoutes.WITHDRAW), routes())
        host.assertReads(1, rules = 1)
    }

    @Test fun frozenStillOpensWithdrawAndLeavesTheBlockToRules() {
        host.launch("me_frozen")
        tapWithdraw()
        assertEquals("资料写着冻结、规则说可以提现：按规则打开提现页", listOf(WalletRoutes.WITHDRAW), routes())
        assertNull("不出冻结提示", host.controller.toast.value)
        host.assertReads(1, rules = 1)
    }

    @Test fun walletGridCellStillOpensWalletWhileWithdrawOpensWithdraw() {
        host.env.routes = MeVisualFixtures.routes(public = true)
        host.launch()
        val walletCell = MeView.MEMBER_GRID.first { it.route == MeView.WALLET }
        rule.onNodeWithText(walletCell.item).performScrollTo().performClick()
        rule.waitForIdle()
        rule.meTag(MeTags.ME_WITHDRAW).performScrollTo()
        tapWithdraw()
        assertEquals("宫格「钱包」仍进钱包；【提现】进提现页", listOf(MeView.WALLET, WalletRoutes.WITHDRAW), routes())
        assertTrue(host.env.opened.all { it.second.isEmpty() })
        host.assertReads(1, rules = 1)
    }

    private companion object {
        const val WAIT_MS = 5_000L
    }
}
