package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import com.couli.core.wallet.WalletRoutes
import com.couli.feature.wallet.RecordsSnapshot
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 提现记录页的版式与出口（真实页面与控制器，只换网络）：三步进度、展开后的先后、收起行的【修改收款账号】、空记录的【去提现】、
 * 翻页失败、断网时的旧列表。依据：提现记录规格 §2、§3，BR-TEXT-18 细则「提现对账」。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawRecordsLayoutPageTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawRecordsVisualTestHost(rule) }

    @After fun close() = host.close()

    // ------------------------------------------------------------------ 三步进度（WAL-35）

    /** 读屏一句话说完三步；没成功的那一步用状态标题，不推断后面的步骤。 */
    @Test
    fun progressSaysWhereEachStatusStopped() {
        val expected =
            linkedMapOf(
                "pending" to "审核进行中，打款未开始，到账未开始",
                "auto_deciding" to "审核进行中，打款未开始，到账未开始",
                "approved" to "审核进行中，打款未开始，到账未开始",
                "paying" to "审核已完成，打款进行中，到账未开始",
                "paid" to "审核已完成，打款已完成，到账已完成",
                "manual" to "审核已完成，打款已完成，到账已完成",
                "rejected" to "审核未通过，打款已停止，到账已停止",
                "failed" to "审核已完成，打款未成功，到账已停止",
            )
        host.launch("empty")
        expected.forEach { (name, sentence) ->
            show(WithdrawRecordsVisualFixtures.detail(name))
            rule.onNodeWithTag(PROGRESS).assertDoesNotExist()
            host.toggle(WithdrawRecordsVisualFixtures.id(name))
            val spoken =
                rule
                    .onNodeWithTag(PROGRESS)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.ContentDescription)
            assertEquals(name, listOf(sentence), spoken)
            host.toggle(WithdrawRecordsVisualFixtures.id(name))
        }
    }

    /** 不认识的状态不画进度，记录照常显示。 */
    @Test
    fun unknownStatusHasNoProgress() {
        host.launch("empty")
        show(WithdrawRecordsVisualFixtures.detail("unknown"))
        host.toggle(WithdrawRecordsVisualFixtures.id("unknown"))
        rule.onNodeWithTag(PROGRESS).assertDoesNotExist()
        rule.onNodeWithTag(WalletTags.RECORD_DETAIL_PREFIX + WithdrawRecordsVisualFixtures.id("unknown")).assertExists()
    }

    /** 展开后先是进度，再是说明句、明细，最后【修改收款账号】【联系客服】。 */
    @Test
    fun expandedCardOrder() {
        host.launch("empty")
        show(WithdrawRecordsVisualFixtures.detail("failed"))
        host.toggle(FAILED)
        val tops =
            listOf(
                top(PROGRESS),
                rule
                    .onNode(hasText("收款支付宝账号状态异常", substring = true), useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .boundsInRoot.top,
                rule
                    .onNode(hasText("申请时间"), useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .boundsInRoot.top,
                top(WalletTags.RECORD_CHANGE_ACCOUNT),
                top(WalletTags.RECORD_CS),
            )
        assertEquals("自上而下：$tops", tops.sorted().distinct(), tops)
    }

    // ------------------------------------------------------------------ 收起行的【修改收款账号】（WAL-38）

    @Test
    fun collapsedFailedRowOpensPayoutAccountWithoutExpanding() {
        host.launch("empty")
        show(WithdrawRecordsVisualFixtures.detail("failed"))
        rule.onNodeWithTag(WalletTags.RECORD_CHANGE_ACCOUNT).assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(listOf(WalletRoutes.PAYOUT_ACCOUNT), host.env.opened.map { it.first })
        assertTrue("不展开", state().expanded.isEmpty())
        assertFalse("不取详情", host.api.calls.any { it.operationId == "getWithdrawal" })
    }

    /** 没有 fail_action、或通道不认识：收起行也不出按钮。 */
    @Test
    fun collapsedRowHasNoButtonWithoutFailActionOrKnownChannel() {
        host.launch("empty")
        val failed = WithdrawRecordsVisualFixtures.detail("failed")
        listOf(
            WithdrawRecordsVisualFixtures.detail("failed_other"),
            WithdrawRecordsVisualFixtures.detail("rejected"),
            JsonObject(failed + ("payout_channel" to JsonPrimitive("future_channel"))),
        ).forEach { item ->
            show(item)
            rule.onNodeWithTag(WalletTags.RECORD_CHANGE_ACCOUNT).assertDoesNotExist()
        }
    }

    // ------------------------------------------------------------------ 空记录的【去提现】（WAL-41）

    @Test
    fun emptyStateOpensWithdrawOnce() {
        host.launch("empty")
        rule.onNode(hasText("去提现") and hasClickAction()).assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(listOf(WalletRoutes.WITHDRAW), host.env.opened.map { it.first })
        host.assertCalls("listWithdrawals")
    }

    /** 换号后、刷新后，旧画面上的点击不再打开提现页。 */
    @Test
    fun staleEmptyStateDoesNotOpenWithdraw() {
        host.launch("empty")
        val old = state().version
        host.refresh(ok(WithdrawRecordsVisualFixtures.page("empty")))
        rule.runOnIdle { host.controller.withdraw(old) }
        assertTrue(host.env.opened.isEmpty())
        rule.runOnIdle {
            host.env.epoch++
            host.controller.withdraw(state().version)
        }
        assertTrue(host.env.opened.isEmpty())
    }

    // ------------------------------------------------------------------ 翻页失败（WAL-42）

    @Test
    fun pagingFailureShowsLoadFailedAndRetryAppends() {
        host.api.nextHold = null
        host.api.nextAnswer = WithdrawRecordsVisualFixtures.failure()
        host.launch("pagination")
        rule.onNodeWithText("加载失败").assertIsDisplayed()
        rule.onNodeWithTag(WalletTags.RECORDS_LOAD_MORE).assertTextEquals("重试").assertIsEnabled()
        host.api.nextAnswer = ok(WithdrawRecordsVisualFixtures.page("next"))
        rule.onNodeWithTag(WalletTags.RECORDS_LOAD_MORE).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("加载失败").assertDoesNotExist()
        assertEquals(listOf("PENDING", "FOCUS"), state().items.map { it.withdrawalId })
    }

    /** 翻页被限流：【重试】置灰，禁用期内不再发请求。 */
    @Test
    fun rateLimitedPagingDisablesRetry() {
        host.api.nextHold = null
        host.api.nextAnswer = limited()
        host.launch("pagination")
        rule.onNodeWithTag(WalletTags.RECORDS_LOAD_MORE).assertIsNotEnabled()
        rule.runOnIdle { host.controller.loadMore() }
        rule.waitForIdle()
        host.assertCalls("listWithdrawals", "listWithdrawals")
    }

    /** 页脚只写「加载失败」；限流、带排查码的服务端错误另出轻提示，超时和断网不另说。 */
    @Test
    fun pagingFailureKeepsTheFooterShortAndSaysTheReasonOnce() {
        host.api.nextHold = null
        host.api.nextAnswer = WithdrawRecordsVisualFixtures.failure()
        host.launch("pagination")
        rule.onNodeWithTag(WalletTags.RECORDS_ERROR).assertTextEquals("加载失败")
        rule.onNodeWithText("abc123", substring = true).assertIsDisplayed()
        assertEquals("records-visual-abc123", state().toast?.traceId)
    }

    @Test
    fun rateLimitedPagingSaysSo() {
        host.api.nextHold = null
        host.api.nextAnswer = limited()
        host.launch("pagination")
        rule.onNodeWithTag(WalletTags.RECORDS_ERROR).assertTextEquals("加载失败")
        assertEquals("error.42901", state().toast?.key)
    }

    @Test
    fun pagingTimeoutIsNotCalledOffline() {
        host.api.nextHold = null
        host.api.nextAnswer = ApiResult.TransportFailure("timeout", null, null, pendingKeyUnknown = false)
        host.launch("pagination")
        rule.onNodeWithTag(WalletTags.RECORDS_ERROR).assertTextEquals("加载失败")
        assertEquals("state.timeout", state().moreError?.key)
        assertNull(state().toast)
    }

    /** 服务端给了记录但一条都读不出、内容解不开、没有统一外壳：都是加载失败，用没有错误码的那一句，不是没有记录，也不说服务端出错。 */
    @Test
    fun anUnreadableFirstPageIsAFailureNotAnEmptyList() {
        val oneBadRecord = JsonObject(mapOf("items" to JsonArray(listOf(JsonObject(emptyMap()))), "next_cursor" to JsonNull))
        host.api.answer = ok(oneBadRecord)
        host.launch("list")
        listOf(
            ok(oneBadRecord),
            ok(JsonObject(emptyMap())),
            ApiResult.TransportFailure("no_envelope", null, null, pendingKeyUnknown = false),
        ).forEach { answer ->
            host.refresh(answer)
            assertEquals(RecordsSnapshot.ERROR, state().phase)
            assertEquals("state.load_failed.desc", state().error?.key)
            assertFalse(state().offline)
            rule.onNodeWithText("内容没有加载出来，请重试").assertIsDisplayed()
            rule.onNodeWithTag(WalletTags.RECORDS_EMPTY).assertDoesNotExist()
        }
    }

    // ------------------------------------------------------------------ 断网（WAL-43）

    /** 有旧列表：黄条写明数据时间，重试期间黄条不消失，成功后清掉。 */
    @Test
    fun offlineKeepsTheListAndSaysHowOldItIs() {
        host.launch("paying")
        host.refresh(offline())
        rule.onNodeWithText("网络不可用，以下为 今天", substring = true).assertIsDisplayed()
        rule.record("PAYING").assertIsDisplayed()
        rule.onNodeWithTag(WalletTags.RECORDS_REFRESH_ERROR).assertDoesNotExist()
        rule.onNodeWithTag(STALE_RETRY).assertTextEquals("重试").assertIsEnabled()

        val hold = CompletableDeferred<Unit>()
        host.api.hold = hold
        host.api.answer = ok(WithdrawRecordsVisualFixtures.page("paid"))
        rule.onNodeWithTag(STALE_RETRY).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(STALE).assertIsDisplayed()
        rule.onNodeWithTag(STALE_RETRY).assertTextEquals("加载中").assertIsNotEnabled()

        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        rule.onNodeWithTag(STALE).assertDoesNotExist()
        assertEquals(listOf("PAID"), state().items.map { it.withdrawalId })
    }

    /** 列表长过一屏、停在最顶上：断网黄条出现时看得见，不被顶到屏外。 */
    @Test
    @Config(qualifiers = "w390dp-h600dp-xhdpi")
    fun offlineBarIsVisibleAtTheTopOfALongList() {
        host.launch("list", fontScale = 2f)
        host.refresh(offline())
        rule.onNodeWithTag(STALE).assertIsDisplayed()
        rule.onNodeWithTag(STALE_RETRY).assertIsDisplayed()
    }

    /** 服务端报错不是断网：仍用错误条，不说「网络不可用」。 */
    @Test
    fun serverErrorIsNotCalledOffline() {
        host.launch("paying")
        host.refresh(offline())
        host.refresh(WithdrawRecordsVisualFixtures.failure())
        rule.onNodeWithTag(WalletTags.RECORDS_REFRESH_ERROR).assertIsDisplayed()
        rule.onNodeWithTag(STALE).assertDoesNotExist()
    }

    /** 没有旧列表：整页「网络不可用」，不当成没有提现记录；重试成功后显示列表。 */
    @Test
    fun offlineWithoutAListIsAFullPageState() {
        host.api.answer = offline()
        host.launch()
        rule.onNodeWithText("网络不可用").assertIsDisplayed()
        rule.onNodeWithText("请检查网络后重试").assertIsDisplayed()
        rule.onNodeWithTag(WalletTags.RECORDS_EMPTY).assertDoesNotExist()
        host.api.answer = ok(WithdrawRecordsVisualFixtures.page("paying"))
        rule.onNodeWithText("重试").performClick()
        rule.waitForIdle()
        rule.record("PAYING").assertIsDisplayed()
    }

    /** 没有旧列表时读取超时：是「加载失败，网络不稳定」，不说成网络不可用；重试成功后显示列表（BR-TEXT-14 表 C state.timeout）。 */
    @Test
    fun timeoutWithoutAListIsNotCalledOffline() {
        host.api.answer = ApiResult.TransportFailure("timeout", null, null, pendingKeyUnknown = false)
        host.launch()
        rule.onNodeWithText("加载失败").assertIsDisplayed()
        rule.onNodeWithText("网络不稳定，请重试").assertIsDisplayed()
        rule.onNodeWithText("网络不可用").assertDoesNotExist()
        rule.onNodeWithTag(WalletTags.RECORDS_EMPTY).assertDoesNotExist()
        host.api.answer = ok(WithdrawRecordsVisualFixtures.page("paying"))
        rule.onNodeWithText("重试").performClick()
        rule.waitForIdle()
        rule.record("PAYING").assertIsDisplayed()
    }

    /** 换号后断网：不留上一个账号的列表和数据时间。 */
    @Test
    fun accountSwitchWhileOfflineShowsNothingOfThePreviousAccount() {
        host.launch("paying")
        host.api.answer = offline()
        rule.runOnIdle {
            host.env.epoch++
            host.controller.onSessionChanged()
        }
        rule.waitForIdle()
        assertEquals(RecordsSnapshot.ERROR, state().phase)
        assertTrue(state().items.isEmpty())
        rule.onNodeWithTag(STALE).assertDoesNotExist()
        rule.record("PAYING").assertDoesNotExist()
    }

    // ------------------------------------------------------------------ 到账时间跨年（WAL-34）、收起行字段顺序（WAL-69）

    @Test
    fun paidAtOfLastYearKeepsTheYear() {
        host.launch("empty")
        show(JsonObject(WithdrawRecordsVisualFixtures.detail("paid") + ("paid_at" to JsonPrimitive("2025-12-31T15:59:00Z"))))
        host.toggle("PAID")
        assertTrue(rule.drawnTexts().toString(), "2025-12-31 23:59" in rule.drawnTexts())
    }

    /** 同一月份下的多张单各自成卡，顺序与服务端一致。 */
    @Test
    fun rowsKeepTheServerOrder() {
        val items = listOf("paying", "failed", "paid").map { WithdrawRecordsVisualFixtures.detail(it) }
        host.api.answer = ok(JsonObject(WithdrawRecordsVisualFixtures.list(items.first()) + ("items" to JsonArray(items))))
        host.launch()
        assertEquals(listOf("PAYING", "FAILED", "PAID"), state().items.map { it.withdrawalId })
        val tops = listOf("PAYING", "FAILED", "PAID").map { top(WalletTags.RECORD_PREFIX + it) }
        assertEquals(tops.sorted().distinct(), tops)
    }

    // ------------------------------------------------------------------ 工具

    private fun state(): RecordsSnapshot = host.controller.state.value

    private fun top(tag: String): Float =
        rule
            .onNodeWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot.top

    private fun show(item: JsonObject) {
        host.api.detailAnswers[(item.getValue("withdrawal_id") as JsonPrimitive).content] = ok(item)
        host.refresh(ok(WithdrawRecordsVisualFixtures.list(item)))
        assertEquals("前置：只有这一张单", 1, state().items.size)
    }

    private fun ok(data: JsonObject) = WithdrawRecordsVisualFixtures.ok(data)

    private fun offline() = ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false)

    private fun limited() =
        ApiResult.Failure(
            42901,
            "",
            JsonObject(emptyMap()),
            "records-visual-abc123",
            ErrorEffect(42901, ErrorEffectKind.TOAST, ReplayMode.NONE, false, disableMillis = 60_000),
            null,
        )

    private companion object {
        const val PROGRESS = "record_progress"
        const val STALE = "records_stale"
        const val STALE_RETRY = "records_stale_retry"
        const val FAILED = "FAILED"
    }
}
