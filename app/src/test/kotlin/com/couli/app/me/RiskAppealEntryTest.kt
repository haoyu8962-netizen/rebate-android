package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.me.RiskAppealKit.Companion.appeal
import com.couli.app.me.RiskAppealKit.Companion.page
import com.couli.app.me.RiskAppealKit.Companion.risk
import com.couli.app.me.RiskVisualTestHost.Companion.APPEAL
import com.couli.core.network.ApiResult
import com.couli.core.network.LocalRejectReason
import com.couli.feature.me.MeTags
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
 * 账号状态页的主按钮与申诉页用同一个判断：有处理中的账户申诉就是【查看申诉进度】，不给提交（BR-ID-36「同一时刻最多 1 条处理中」、BR-TEXT-14 表 C 账号状态页）；
 * 申诉记录还没读到结论时不给【提交申诉】，读到过的沿用上次的结论。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions")
class RiskAppealEntryTest {
    @get:Rule val rule = createComposeRule()
    private val kit by lazy { RiskAppealKit(rule) }
    private val host get() = kit.host

    @After fun tearDown() = kit.close()

    // ---------------------------------------------------------------- 账号状态先到（封禁 / 冻结），随后读到处理中的申诉

    @Test fun bothPagesShowProgressForABannedAccountWithAnAppealBeingHandled() {
        bothPagesShowProgress("banned")
        kit.assertSays("账号已被限制使用")
        assertTrue("联系客服、退出登录照常", host.has(MeTags.RISK_CS) && host.has(MeTags.RISK_LOGOUT))
    }

    @Test fun bothPagesShowProgressForAFrozenAccountWithAnAppealBeingHandled() {
        bothPagesShowProgress("frozen")
        kit.assertSays("提现已暂停")
        assertTrue("冻结有返回", kit.hasBack())
    }

    // ---------------------------------------------------------------- 第一次读，还没有结论

    @Test fun aBannedAccountIsNotOfferedAnAppealUntilTheListArrives() {
        waitsForTheList("banned")
        assertTrue("联系客服、退出登录照常", host.has(MeTags.RISK_CS) && host.has(MeTags.RISK_LOGOUT))
    }

    @Test fun aFrozenAccountIsNotOfferedAnAppealUntilTheListArrives() = waitsForTheList("frozen")

    @Test fun anAppealBeingHandledIsNeverPrecededByAnOfferToSubmit() {
        kit.server(risk("banned"), appeal("processing"))
        val list = kit.holdList()
        kit.openRisk()
        kit.assertRiskOffersNoSubmit("申诉记录还没到")
        host.release(list)
        assertShowsProgress("申诉记录已到")
    }

    @Test fun anAppealIsNotOfferedWhileTheListIsStillPaging() {
        kit.server(risk("banned"))
        kit.api.once(RiskVisualApi.LIST_APPEALS, page(ORDER, next = "c2"))
        val later = kit.holdLaterPages()
        kit.openRisk()
        assertEquals("第二页已发出", 2, kit.lists().size)
        kit.assertRiskOffersNoSubmit("第二页还没到")
        host.release(later)
        kit.assertRiskOffersSubmit("读完了，没有账户申诉")
    }

    // ---------------------------------------------------------------- 翻到上限以后

    @Test fun aFailedRetryAfterTheLimitStillOffersNoAppeal() {
        kit.server(risk("banned"))
        repeat(PAGE_LIMIT) { kit.api.once(RiskVisualApi.LIST_APPEALS, page(ORDER, next = "c${it + 2}")) }
        kit.openRisk()
        kit.eventually("申诉记录这一节读取失败") { host.has(MeTags.RISK_APPEALS_ERROR) }
        kit.assertRiskOffersNoSubmit("翻到上限")

        kit.api.once(RiskVisualApi.LIST_APPEALS, RiskVisualFixtures.failure())
        val list = kit.holdList()
        host.tap(MeTags.RISK_APPEALS_RETRY)
        kit.assertRiskOffersNoSubmit("重试还没读完")
        host.release(list)
        kit.eventually("重试失败") { host.has(MeTags.RISK_APPEALS_ERROR) }
        kit.assertRiskOffersNoSubmit("重试失败")

        host.tap(MeTags.RISK_APPEALS_RETRY)
        assertFalse("读取成功", host.has(MeTags.RISK_APPEALS_ERROR))
        kit.assertRiskOffersSubmit("读完了，没有账户申诉")
    }

    // ---------------------------------------------------------------- 读到过结论，再重读

    @Test fun anAccountOutOfAppealsIsNotOfferedOneWhileRereading() =
        keepsTheLastConclusion(appeal("upheld", can = false)) { kit.assertRiskOffersNoSubmit(it) }

    @Test fun anAppealBeingHandledStaysInProgressWhileRereading() = keepsTheLastConclusion(appeal("processing")) { assertShowsProgress(it) }

    @Test fun anAccountThatCanAppealKeepsTheEntryWhileRereading() = keepsTheLastConclusion { kit.assertRiskOffersSubmit(it) }

    @Test fun anAccountThatCanAppealAgainKeepsTheEntryWhileRereading() =
        keepsTheLastConclusion(appeal("upheld", can = true)) { kit.assertRiskOffersSubmit(it) }

    /** 第一次的申诉记录还在读，回前台又重读账号状态且失败：那次读取已作废，不能一直停在「还没读完」。 */
    @Test fun aFailedStateRefreshDoesNotLeaveTheListUnreadForever() = settlesTheDroppedList(FAILED)

    /** 同上，重读账号状态时请求被静默作废：页面还在，同样要给提示和【重试】。 */
    @Test fun aSilentlyDroppedStateRefreshDoesNotLeaveTheListUnreadForever() =
        settlesTheDroppedList(ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED))

    /** 禁用期内回前台不发请求，也没有作废在途的申诉记录：它还在读，读到之前仍不给【提交申诉】。 */
    @Test fun aRateLimitedRefreshKeepsWaitingForTheListOnItsWay() {
        kit.server(risk("banned"))
        kit.api.once(RiskVisualApi.LIST_WITHDRAWALS, RiskVisualFixtures.failure(RiskVisualFixtures.code("rateCode")))
        val list = kit.holdList()
        kit.openRisk()
        kit.assertRiskOffersNoSubmit("申诉记录还没到")
        val reads = kit.api.count(RiskVisualApi.GET_ME)
        host.resume()
        kit.eventually("禁用期内没有刷新") { host.has(MeTags.RISK_REFRESH_ERROR) }
        assertEquals("禁用期内不重读账号状态", reads, kit.api.count(RiskVisualApi.GET_ME))
        kit.assertRiskOffersNoSubmit("申诉记录仍在路上")
        host.release(list)
        kit.assertRiskOffersSubmit("读完了，没有账户申诉")
    }

    // ---------------------------------------------------------------- 工具

    private fun bothPagesShowProgress(state: String) {
        kit.server(risk(state), appeal("processing"))
        kit.openRisk()
        assertShowsProgress("账号状态页")
        host.tap(MeTags.RISK_PRIMARY)
        assertEquals("主按钮打开申诉页", listOf(APPEAL), host.env.opened)
        host.push(APPEAL)
        kit.read()
        assertTrue("申诉页：申诉进度", host.has(MeTags.APPEAL_PROGRESS))
        kit.assertNoWayToAppeal("申诉页")
        host.pop()
        assertShowsProgress("返回账号状态页")
    }

    /** 申诉处理中：【查看申诉进度】，说明里也不再请人提交。 */
    private fun assertShowsProgress(why: String) {
        assertEquals("$why：给【查看申诉进度】：${kit.says()}", 1, host.count("查看申诉进度"))
        assertEquals("$why：没有【提交申诉】", 0, host.count("提交申诉"))
        kit.assertSays("申诉处理中")
        kit.assertNeverSays("可以提交申诉", "可以再次提交申诉", "提交申诉、")
    }

    private fun waitsForTheList(state: String) {
        kit.server(risk(state))
        val list = kit.holdList()
        kit.openRisk()
        kit.assertRiskOffersNoSubmit("申诉记录还没到")
        host.release(list)
        kit.assertRiskOffersSubmit("读完了，没有账户申诉")
    }

    private fun settlesTheDroppedList(refresh: ApiResult) {
        kit.server(risk("banned"))
        val list = kit.holdList()
        kit.openRisk()
        kit.assertRiskOffersNoSubmit("申诉记录还没到")
        kit.api.once(RiskVisualApi.GET_ME, refresh)
        host.resume()
        kit.eventually("账号状态没有刷新") { host.has(MeTags.RISK_REFRESH_ERROR) }
        kit.assertRiskOffersSubmit("与第一次就读取失败相同")
        host.release(list)
        kit.assertRiskOffersSubmit("晚到的旧记录不改变入口")
    }

    /** 读到过一次之后回前台重读：还没到、到了但失败，都按 [check] 沿用上次。 */
    private fun keepsTheLastConclusion(
        vararg appeals: JsonObject,
        check: (String) -> Unit,
    ) {
        kit.server(risk("banned"), *appeals)
        kit.openRisk()
        check("第一次读到")
        kit.api.once(RiskVisualApi.LIST_APPEALS, FAILED)
        val list = kit.holdList()
        host.resume()
        check("重读还没到")
        host.release(list)
        kit.eventually("申诉记录这一节读取失败") { host.has(MeTags.RISK_APPEALS_ERROR) }
        check("重读失败")
    }

    private companion object {
        /** 找最近一条账户申诉最多翻几页。 */
        const val PAGE_LIMIT = 10
        val ORDER = appeal("upheld", target = "order")
        val FAILED: ApiResult = RiskVisualFixtures.failure()
    }
}
