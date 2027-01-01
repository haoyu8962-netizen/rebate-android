package com.couli.app.account

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.wallet.WalletTags
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 收款账号保存成功直接回上一页（docs/changes/20261229-去掉误导的设置说法.md；design/specs/app-payout-account.md「保存成功回发起页」）：从哪个页面进来
 * 就回哪个页面，只返回一次，不出「收款账号已保存」。真实外壳、导航与网络层，只有传输层是假服务。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PayoutSavedReturnTest : AccountHarness() {
    @Test fun fromWithdrawRecordsReturnsToTheRecords() = returnsTo("Wallet", "WithdrawRecords")

    @Test fun fromWalletReturnsToTheWallet() = returnsTo("Wallet")

    @Test fun fromHomeReturnsHome() = returnsTo()

    @Test fun fromWithdrawReturnsToTheWithdrawPage() = returnsTo("Wallet", "Withdraw")

    /** 保存期间切到后台、回来：只返回一次，再切一次后台也不再多退一页。 */
    @Test fun savedInBackgroundReturnsOnceWhenBackInForeground() {
        start("Wallet", "WithdrawRecords")
        val hold = holdSave()
        save()
        idleUntil("保存在途") { all("PUT", PAYOUT).size == 1 }
        hostTo(Lifecycle.State.CREATED)
        val before = workSnapshot()
        hold.countDown()
        workSince(before, "后台里的保存结算")
        hostTo(Lifecycle.State.RESUMED)
        assertReturned("Wallet", "WithdrawRecords")
        hostTo(Lifecycle.State.CREATED)
        hostTo(Lifecycle.State.RESUMED)
        assertEquals("不再多退一页", listOf("Wallet", "WithdrawRecords"), stack())
    }

    /** 保存期间被别的页面盖住：不动盖在上面的页面，回到收款账号页时才返回。 */
    @Test fun savedWhileCoveredLeavesTheCoveringPageAlone() {
        start("Wallet")
        val hold = holdSave()
        save()
        idleUntil("保存在途") { all("PUT", PAYOUT).size == 1 }
        open("Help")
        idleUntil("帮助页盖住") { top() == "Help" }
        hold.countDown()
        settle()
        settle()
        assertEquals("盖在上面的页面不动", listOf("Wallet", "PayoutAccount", "Help"), stack())
        composeRule.runOnUiThread { navController.popBackStack() }
        assertReturned("Wallet")
    }

    @Test fun doubleTapSavesOnceAndReturnsOnce() {
        start("Wallet", "WithdrawRecords")
        val hold = holdSave()
        fill()
        repeat(2) { composeRule.onNodeWithTag(WalletTags.PAYOUT_SAVE, useUnmergedTree = true).performClick() }
        idleUntil("保存在途") { all("PUT", PAYOUT).isNotEmpty() }
        hold.countDown()
        assertReturned("Wallet", "WithdrawRecords")
        assertEquals("只保存一次", 1, all("PUT", PAYOUT).size)
    }

    /** 换账号之后，上一个账号的保存成功才到：不替新会话关页面。 */
    @Test fun lateSuccessOfThePreviousAccountDoesNotCloseThePage() {
        start("Wallet")
        val hold = holdSave()
        save()
        idleUntil("保存在途") { all("PUT", PAYOUT).size == 1 }
        switchSession(USER_B)
        val before = stack()
        hold.countDown()
        settle()
        settle()
        assertEquals("栈不变", before, stack())
    }

    /** 放弃上一笔时得到「已经处理完成」：停在收款账号页，说明结果并显示这个账号（BR-TEXT-14 表 C pending_confirm.already_done）。 */
    @Test fun abandonFindingTheSaveAlreadyDoneStaysOnThePage() {
        start("Wallet")
        enqueue("PUT", PAYOUT) {
            // 服务端已保存，回答没有送达
            serverState.results[it.key.orEmpty()] = 0 to SAVED
            saved()
            MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        }
        save()
        idleUntil("待确认") { has(WalletTags.PENDING_CARD) }
        click(WalletTags.PENDING_ABANDON)
        idleUntil("放弃的二次确认") { has(WalletTags.ABANDON_DIALOG) }
        composeRule.onNodeWithText("确定放弃", useUnmergedTree = true).performClick()
        idleUntil("放弃有结论") { top() != "PayoutAccount" || !has(WalletTags.PENDING_CARD) }
        settle()
        assertEquals("作废接口调了一次", 1, all("POST", ABANDON).size)
        assertEquals("停在收款账号页", listOf("Wallet", "PayoutAccount"), stack())
        assertTrue("说明上一次提交已经处理完成", hasText(ALREADY_DONE) || announcedText(ALREADY_DONE))
        assertTrue("显示已保存的账号", has(WalletTags.PAYOUT_BOUND) && hasText("fi***@example.com"))
        hostTo(Lifecycle.State.CREATED)
        hostTo(Lifecycle.State.RESUMED)
        assertEquals("切后台回来仍停在本页", listOf("Wallet", "PayoutAccount"), stack())
    }

    /** 保存失败：留在本页，已填内容还在；再点保存成功才返回。 */
    @Test fun failureStaysAndTheRetryReturns() {
        start("Wallet")
        enqueueCode("PUT", PAYOUT, 50001)
        save()
        idleUntil("错误提示") { has(WalletTags.PAYOUT_ERROR) }
        assertEquals("失败不返回", listOf("Wallet", "PayoutAccount"), stack())
        enqueue("PUT", PAYOUT) { saved() }
        click(WalletTags.PAYOUT_SAVE)
        assertReturned("Wallet")
    }

    // ---------------------------------------------------------------- 搭建

    private fun returnsTo(vararg origin: String) {
        start(*origin)
        enqueue("PUT", PAYOUT) { saved() }
        save()
        assertReturned(*origin)
    }

    private fun start(vararg origin: String) {
        launch(withWallet = true)
        idleUntil("会话就绪") { login.phoneChecksSettled() && wallet?.realnameVerified() == true }
        (origin.toList() + "PayoutAccount").forEach { route ->
            composeRule.runOnUiThread { checkNotNull(wallet).open(route, JsonObject(emptyMap())) }
            idleUntil(route) { top() == route }
        }
        idleUntil("收款账号表单") { has(WalletTags.PAYOUT_LOGON) }
    }

    private fun fill() {
        type(WalletTags.PAYOUT_LOGON, "fixture@example.com")
        type(WalletTags.PAYOUT_PAYEE, "测试三")
    }

    private fun save() {
        fill()
        click(WalletTags.PAYOUT_SAVE)
    }

    /** 保存成功的回答；之后的读取也回这个账号。 */
    private fun saved(): MockResponse {
        repeat(LATER_READS) { enqueue("GET", PAYOUT) { envelope(SAVED) } }
        return envelope(SAVED)
    }

    /** 保存的回答挂在服务端，放行后回成功。 */
    private fun holdSave(): CountDownLatch {
        val hold = CountDownLatch(1)
        enqueue("PUT", PAYOUT) {
            hold.await(HOLD_S, TimeUnit.SECONDS)
            saved()
        }
        return hold
    }

    /** 保存有了结论（回到上一页，或停在本页显示已绑定）之后核对。 */
    private fun assertReturned(vararg origin: String) {
        idleUntil("保存有结论") { top() != "PayoutAccount" || has(WalletTags.PAYOUT_BOUND) }
        settle()
        assertEquals("保存成功回上一页，只退一页", origin.toList(), stack())
        assertFalse("不出「收款账号已保存」", hasText(SAVED_TEXT) || announcedText(SAVED_TEXT))
    }

    @Suppress("UNCHECKED_CAST")
    private fun hostTo(state: Lifecycle.State) {
        (composeRule as AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>)
            .activityRule.scenario
            .moveToState(state)
        settle()
    }

    private companion object {
        const val PAYOUT = "/v1/me/payout-account"
        const val HOLD_S = 60L
        const val LATER_READS = 8
        const val SAVED_TEXT = "收款账号已保存"
        const val ALREADY_DONE = "上一次提交已经处理完成"
        const val SAVED =
            """{"payout_method":"alipay","masked_account":"fi***@example.com","masked_payee_name":"**三",""" +
                """"change_remaining_this_month":1}"""
    }
}
