package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.wallet.FormOwner
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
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
 * 提现提交成功后延后进提现记录（APP-09 共性第 37、41、52 条；规格 app-withdraw §1「提交成功」）：页面不可见时不换页，回到可见再换，只换一次；
 * 这一步属于提交时的那次登录，登录变了（换账号、同一账号重新登录）就不再做，清空通知到达之前、之后都一样。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawDeferredOwnerTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun submittedInTheBackgroundOpensTheRecordOnceForTheSameLogin() {
        submitInTheBackground()
        shown(true)
        assertEquals("同一次登录：换到这一笔的提现记录", listOf(record()), host.env.replaced)
        assertTrue("提现记录页说一次「已提交」", host.deps.submitted.take(owner(), ID))
        shown(false)
        shown(true)
        assertEquals("只换一次", 1, host.env.replaced.size)
        assertSubmittedOnce()
    }

    @Test fun submittedInTheBackgroundDoesNotOpenTheRecordForAnotherAccount() = noRecordAfterALogin(NEXT_USER)

    @Test fun submittedInTheBackgroundDoesNotOpenTheRecordAfterLoggingInAgain() = noRecordAfterALogin(host.env.user)

    private fun noRecordAfterALogin(user: String) {
        submitInTheBackground()
        login(user)
        shown(true)
        assertNothingOpened("页面还没清空")
        assertFalse("不替这次登录留「已提交」", host.deps.submitted.take(owner(), ID))
        shown(false)
        rule.runOnIdle { host.model.controller.onSessionChanged() }
        shown(true)
        assertNothingOpened("页面清空之后")
        assertSubmittedOnce()
    }

    /** 回来时会话暂时读不出：先不换页也不丢结果，同一次登录读得出时（不用再离开一次）补上这一次。 */
    @Test fun theRecordOpensOnceWhenTheSameLoginBecomesReadableAgain() {
        submitInTheBackground()
        host.env.unreadable = true
        shown(true)
        assertNothingOpened("会话读不出")
        readable()
        assertEquals("同一次登录恢复", listOf(record()), host.env.replaced)
        assertTrue("提现记录页说一次「已提交」", host.deps.submitted.take(owner(), ID))
        readable()
        shown(false)
        shown(true)
        assertEquals("只换一次", 1, host.env.replaced.size)
        assertSubmittedOnce()
    }

    /** 恢复时页面又被盖住：等它回到可见再换。 */
    @Test fun aLoginReadableAgainWhileHiddenOpensTheRecordOnReturn() {
        submitInTheBackground()
        host.env.unreadable = true
        shown(true)
        shown(false)
        readable()
        assertNothingOpened("恢复时不可见")
        shown(true)
        assertEquals(listOf(record()), host.env.replaced)
        assertSubmittedOnce()
    }

    /** 读得出之后发现换了登录：旧结果作废。 */
    @Test fun theResultIsDroppedWhenTheReadableLoginIsAnotherOne() {
        submitInTheBackground()
        host.env.unreadable = true
        shown(true)
        login(NEXT_USER)
        readable()
        shown(false)
        shown(true)
        assertNothingOpened("恢复后是另一次登录")
        assertFalse(host.deps.submitted.take(owner(), ID))
        assertSubmittedOnce()
    }

    /** 成功时换页被拒、人还停在本页：同一次登录下次回来再换。 */
    @Test fun aRefusedChangeIsRetriedOnceOnReturnForTheSameLogin() {
        submitWhileTheChangeIsRefused()
        shown(false)
        shown(true)
        assertEquals(listOf(record()), host.env.replaced)
        shown(false)
        shown(true)
        assertEquals("只换一次", 1, host.env.replaced.size)
        assertSubmittedOnce()
    }

    /** 换页被拒之后换了登录：回来时不再替新的登录换页。 */
    @Test fun aRefusedChangeIsDroppedForAnotherAccount() {
        submitWhileTheChangeIsRefused()
        shown(false)
        login(NEXT_USER)
        shown(true)
        assertNothingOpened("换页被拒之后换了账号")
        assertSubmittedOnce()
    }

    /** 提交在途时登录已经换了、页面还没清空：成功到达时页面就在眼前，也不换页。 */
    @Test fun successArrivingAfterALoginChangeDoesNotOpenTheRecord() {
        val hold = submitHeld()
        login(NEXT_USER)
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        shown(false)
        shown(true)
        assertNothingOpened("登录先变、成功后到")
        assertSubmittedOnce()
    }

    // ---------------------------------------------------------------- 工具

    private fun submitHeld(): CompletableDeferred<Unit> {
        val hold = CompletableDeferred<Unit>()
        host.api.writeHold = hold
        host.api.write = WithdrawVisualFixtures.ok(WithdrawVisualFixtures.obj("""{"withdrawal_id":"$ID"}"""))
        host.launch()
        host.input()
        rule.onNodeWithTag(WalletTags.WITHDRAW_SUBMIT).performClick()
        rule.waitForIdle()
        assertSubmittedOnce()
        return hold
    }

    /** 提交在途时页面转入后台，成功在后台到达。 */
    private fun submitInTheBackground() {
        val hold = submitHeld()
        shown(false)
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        assertTrue("前提：提交已成功", host.model.controller.state.value.successPending)
        assertNothingOpened("不可见时")
    }

    /** 页面可见时成功，但换页没有被受理。 */
    private fun submitWhileTheChangeIsRefused() {
        host.env.acceptReplace = false
        val hold = submitHeld()
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        assertTrue("前提：已提交，仍停在本页", host.model.controller.state.value.submittedShown)
        assertNothingOpened("换页没有受理")
        host.env.acceptReplace = true
    }

    private fun shown(visible: Boolean) {
        rule.runOnIdle { host.model.controller.onVisibility(visible) }
        rule.waitForIdle()
    }

    /** 会话恢复可读：App 把这份身份发给页面。 */
    private fun readable() {
        host.env.unreadable = false
        rule.runOnIdle { host.model.controller.onIdentity(host.env.identitySnapshot()) }
        rule.waitForIdle()
    }

    /** 登录换成 [user]；页面的清空通知还没到。 */
    private fun login(user: String) =
        rule.runOnIdle {
            host.env.user = user
            host.env.epoch += 1
        }

    private fun owner() = FormOwner(host.env.user, host.env.epoch)

    private fun record() = "WithdrawRecords" to JsonObject(mapOf("withdrawal_id" to JsonPrimitive(ID)))

    private fun assertNothingOpened(case: String) {
        assertEquals("$case：不换页", emptyList<Pair<String, JsonObject>>(), host.env.replaced)
        assertEquals("$case：不打开别的页面", emptyList<Pair<String, JsonObject>>(), host.env.opened)
    }

    private fun assertSubmittedOnce() = assertEquals("全程只提交一次", 1, host.api.writes().size)

    private companion object {
        const val ID = "W-deferred-0001"
        const val NEXT_USER = "withdraw-visual-next"
    }
}
