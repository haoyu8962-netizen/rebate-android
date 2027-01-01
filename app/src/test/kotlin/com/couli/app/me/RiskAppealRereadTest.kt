package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.RiskAppealKit.Companion.appeal
import com.couli.app.me.RiskAppealKit.Companion.appealing
import com.couli.app.me.RiskAppealKit.Companion.page
import com.couli.app.me.RiskAppealKit.Companion.risk
import com.couli.core.network.ApiResult
import com.couli.core.network.LocalRejectReason
import com.couli.feature.me.MeTags
import kotlinx.coroutines.CompletableDeferred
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
 * 申诉页填好表单后回前台重读：能不能提交要看账号状态和最近一条账户申诉（BR-ID-36 ①、「同一时刻最多 1 条处理中」），两样都读完并核对够格之前不发提交请求，
 * 写好的说明留着；账号状态一到就已经不够格的，不等申诉记录，当场收起表单。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions")
class RiskAppealRereadTest {
    @get:Rule val rule = createComposeRule()
    private val kit by lazy { RiskAppealKit(rule) }
    private val host get() = kit.host

    @After fun tearDown() = kit.close()

    // ---------------------------------------------------------------- 还没读完

    @Test fun submittingWaitsForTheAccountState() = waitsFor { kit.hold(RiskVisualApi.GET_ME) }

    @Test fun submittingWaitsForTheAppealList() = waitsFor { kit.holdList() }

    @Test fun submittingWaitsForTheLaterPagesOfTheAppealList() =
        waitsFor {
            kit.api.once(RiskVisualApi.LIST_APPEALS, page(ORDER, next = "c2"))
            kit.holdLaterPages()
        }

    /** 又回了一次前台：前一轮的答复晚到不算数，等最新一轮。 */
    @Test fun submittingWaitsForTheLatestReread() {
        openFilled(risk("banned"))
        val first = kit.holdList()
        host.resume()
        val second = kit.holdList()
        host.resume()
        host.release(first)
        kit.assertSubmitPaused("最新一轮还没读完")
        host.release(second)
        kit.assertSubmitsOnce("最新一轮读完")
    }

    @Test fun aFormReopenedWhileRereadingCannotBeSubmittedYet() {
        kit.server(risk("banned"), UPHELD)
        kit.openAppeal()
        val list = kit.holdList()
        host.resume()
        if (host.has(MeTags.APPEAL_AGAIN)) host.tap(MeTags.APPEAL_AGAIN)
        if (host.has(MeTags.APPEAL_INPUT)) {
            host.input(RiskVisualFixtures.input)
            kit.assertSubmitPaused("申诉记录还没读完")
        }
        host.release(list)
        kit.fill()
        kit.assertSubmitsOnce("读完")
    }

    // ---------------------------------------------------------------- 账号状态已经不够格，申诉记录还没到

    @Test fun theFormClosesOnceTheAccountIsNormalWithoutWaitingForTheList() = closesAtOnce(risk("normal"))

    @Test fun theFormClosesOnceTheAccountIsAppealingWithoutWaitingForTheList() {
        closesAtOnce(appealing("banned"), appeal("processing"))
        assertTrue("显示申诉进度", host.has(MeTags.APPEAL_PROGRESS))
    }

    @Test fun theFormClosesOnceTheAccountIsNormalWhileTheListIsStillPaging() = closesAtOnce(risk("normal"), paging = true)

    @Test fun theFormClosesOnceTheAccountIsAppealingWhileTheListIsStillPaging() {
        closesAtOnce(appealing("frozen"), appeal("processing"), paging = true)
        assertTrue("显示申诉进度", host.has(MeTags.APPEAL_PROGRESS))
    }

    @Test fun theReopenedFormClosesOnceTheAccountIsNormalWithoutWaitingForTheList() =
        closesAtOnce(risk("normal"), UPHELD, opened = listOf(UPHELD))

    /** 账号状态仍是封禁，后面的页里已有处理中的申诉。 */
    @Test fun theFormTurnsIntoProgressWhenALaterPageHasAnAppealBeingHandled() {
        openFilled(risk("banned"))
        val submit = host.clickAction(host.node(MeTags.APPEAL_SUBMIT))
        kit.server(risk("banned"), appeal("processing"))
        kit.api.once(RiskVisualApi.LIST_APPEALS, page(ORDER, next = "c2"))
        val later = kit.holdLaterPages()
        host.resume()
        kit.assertSubmitPaused("第二页还没到")
        host.release(later)
        assertTrue("显示申诉进度", host.has(MeTags.APPEAL_PROGRESS))
        kit.assertNoWayToAppeal("已有处理中的申诉")
        rule.runOnUiThread { submit() }
        host.idle()
        assertEquals("不发提交请求", 0, kit.submits())
    }

    // ---------------------------------------------------------------- 读取失败，再重试

    @Test fun afterTheAccountStateFailsARetryBringsTheFormBack() = comesBackAfterARetry(RiskVisualApi.GET_ME, FAILED)

    @Test fun afterTheAppealListFailsARetryBringsTheFormBack() = comesBackAfterARetry(RiskVisualApi.LIST_APPEALS, FAILED)

    @Test fun afterALaterPageFailsARetryBringsTheFormBack() {
        comesBackAfterARetry(RiskVisualApi.LIST_APPEALS, page(ORDER, next = "c2"), FAILED)
    }

    @Test fun afterLosingTheNetworkARetryBringsTheFormBack() =
        comesBackAfterARetry(RiskVisualApi.LIST_APPEALS, ApiResult.TransportFailure("disconnect", null, null, false))

    /** 读取被静默作废（没有结果、也没有提示）：同样给重试，不停在读取中。 */
    @Test fun afterASilentlyDroppedReadARetryBringsTheFormBack() = comesBackAfterARetry(RiskVisualApi.LIST_APPEALS, DROPPED)

    @Test fun afterASilentlyDroppedAccountReadARetryBringsTheFormBack() = comesBackAfterARetry(RiskVisualApi.GET_ME, DROPPED)

    @Test fun aRetryThatFindsTheAccountNormalDoesNotBringTheFormBack() = staysClosedAfterARetry(risk("normal"))

    @Test fun aRetryThatFindsTheAccountAppealingDoesNotBringTheFormBack() {
        staysClosedAfterARetry(appealing("banned"), appeal("processing"))
        assertTrue("显示申诉进度", host.has(MeTags.APPEAL_PROGRESS))
    }

    // ---------------------------------------------------------------- 提交已经发出

    @Test fun aSubmissionAlreadySentStillTurnsIntoProgress() {
        openFilled(risk("banned"))
        kit.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.ok(RiskVisualFixtures.submitted(RiskVisualFixtures.input))
        val answer = kit.hold(RiskVisualApi.SUBMIT)
        host.tap(MeTags.APPEAL_SUBMIT)
        kit.server(appealing("banned"), appeal("processing"))
        val list = kit.holdList()
        host.resume()
        host.release(answer)
        assertTrue("显示申诉进度", host.has(MeTags.APPEAL_PROGRESS))
        host.release(list)
        assertTrue("重读的答复晚到，仍是申诉进度", host.has(MeTags.APPEAL_PROGRESS))
        assertEquals("只提交过一次", 1, kit.submits())
    }

    @Test fun aSubmissionThatFailsWhileRereadingCanBeSentAgainAfterwards() {
        openFilled(risk("banned"))
        kit.api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.failure()
        val answer = kit.hold(RiskVisualApi.SUBMIT)
        host.tap(MeTags.APPEAL_SUBMIT)
        val list = kit.holdList()
        host.resume()
        host.release(answer)
        assertTrue("提示提交失败", host.has(MeTags.APPEAL_ERROR))
        kit.assertSubmitPaused("申诉记录还没读完")
        host.release(list)
        kit.assertSubmitsOnce("读完")
        assertEquals("前后共两次", 2, kit.submits())
    }

    // ---------------------------------------------------------------- 工具

    private fun openFilled(
        risk: JsonObject,
        vararg appeals: JsonObject,
    ) {
        kit.server(risk, *appeals)
        kit.openAppeal()
        kit.fill()
    }

    /** 重读停在 [hold] 挂住的那一步：不能提交；读完仍够格：能提交。 */
    private fun waitsFor(hold: () -> CompletableDeferred<Unit>) {
        openFilled(risk("banned"))
        val submit = host.clickAction(host.node(MeTags.APPEAL_SUBMIT))
        val gate = hold()
        host.resume()
        kit.assertSubmitPaused("还没读完")
        rule.runOnUiThread { submit() }
        host.idle()
        assertEquals("重读之前渲染的按钮也不发请求", 0, kit.submits())
        host.release(gate)
        kit.assertSubmitsOnce("读完")
    }

    /** 封禁时写好说明，重读的账号状态是 [now]：申诉记录还没到（或还在翻页）就已经没有表单；[appeals] 到了也不回来。 */
    private fun closesAtOnce(
        now: JsonObject,
        vararg appeals: JsonObject,
        opened: List<JsonObject> = emptyList(),
        paging: Boolean = false,
    ) {
        openFilled(risk("banned"), *opened.toTypedArray())
        val submit = host.clickAction(host.node(MeTags.APPEAL_SUBMIT))
        kit.server(now, *appeals)
        if (paging) kit.api.once(RiskVisualApi.LIST_APPEALS, page(ORDER, next = "c2"))
        val list = if (paging) kit.holdLaterPages() else kit.holdList()
        host.resume()
        if (host.has(MeTags.APPEAL_SUBMIT)) host.tap(MeTags.APPEAL_SUBMIT)
        rule.runOnUiThread { submit() }
        host.idle()
        assertEquals("不发提交请求", 0, kit.submits())
        kit.assertNoWayToAppeal("申诉记录还没到")
        host.release(list)
        kit.assertNoWayToAppeal("申诉记录已到")
        assertFalse("读取成功", host.has(MeTags.APPEAL_LOAD_ERROR))
    }

    /** 重读时 [operation] 依次答复 [answers]（最后一个是失败）：整页读取失败，不能提交。 */
    private fun failsToReread(
        operation: String,
        vararg answers: ApiResult,
    ) {
        openFilled(risk("banned"))
        val submit = host.clickAction(host.node(MeTags.APPEAL_SUBMIT))
        answers.forEach { kit.api.once(operation, it) }
        host.resume()
        assertTrue("整页读取失败", host.has(MeTags.APPEAL_LOAD_ERROR))
        kit.assertNoWayToAppeal("没读到")
        rule.runOnUiThread { submit() }
        host.idle()
        assertEquals("不发提交请求", 0, kit.submits())
    }

    private fun comesBackAfterARetry(
        operation: String,
        vararg answers: ApiResult,
    ) {
        failsToReread(operation, *answers)
        val list = kit.holdList()
        retry()
        kit.assertNoWayToAppeal("重试还没读完")
        host.release(list)
        kit.assertSubmitsOnce("重试成功")
    }

    private fun staysClosedAfterARetry(
        now: JsonObject,
        vararg appeals: JsonObject,
    ) {
        failsToReread(RiskVisualApi.LIST_APPEALS, FAILED)
        kit.server(now, *appeals)
        retry()
        assertFalse("读取成功", host.has(MeTags.APPEAL_LOAD_ERROR))
        kit.assertNoWayToAppeal("重试后不够格")
    }

    private fun retry() = host.tap(rule.onNodeWithText(AppMeTexts.text("me.retry")))

    private companion object {
        val ORDER = appeal("upheld", target = "order")

        /** 最近一次维持，还能再申诉。 */
        val UPHELD = appeal("upheld", can = true)
        val FAILED: ApiResult = RiskVisualFixtures.failure()
        val DROPPED: ApiResult = ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED)
    }
}
