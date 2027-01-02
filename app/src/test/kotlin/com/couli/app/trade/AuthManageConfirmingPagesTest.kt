@file:Suppress("MagicNumber")

package com.couli.app.trade

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.AppRouting
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiResult
import com.couli.core.network.SessionIdentity
import com.couli.core.router.SessionState
import com.couli.feature.trade.AuthCredential
import com.couli.feature.trade.AuthManageRow
import com.couli.feature.trade.AuthStepResult
import com.couli.feature.trade.TradeOperations
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 等授权结果期间有不止一个授权管理页（前一页已离开，或被新的一页盖在下面）：一个 AppTrade、几个页面执行器，不画界面，只看发出的请求、
 * 每一页的状态与提示（08 BR-ID-17 细则；页面规格 app-auth-manage §2「授权回来的结果」）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class AuthManageConfirmingPagesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val api = AuthManageVisualApi()
    private val ports = AuthManageVisualPorts()
    private val pages = mutableListOf<Page>()
    private var identity = member(loginEpoch = 1)
    private val trade: AppTrade by lazy {
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.CLEANED_AND_RECORDED }.also { it.settleAtStartup() }
        AppTrade(
            api = api,
            store = null,
            routing = AppRouting(context, gate).also { it.session.value = SessionState.PHONE_BOUND },
            tracker = Provider { error("not used") },
            baichuan = ports,
            webCode = ports,
            ports = ports,
            sessionIdentity = { identity },
        )
    }

    private fun member(loginEpoch: Long) =
        SessionIdentity(known = true, account = "fixture-member-a", loginEpoch = loginEpoch, partition = null)

    /** 一个授权管理页：执行器随自己的作用域（同 ViewModel），离开时两样一起结束。 */
    private inner class Page {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val c = trade.authManageController(scope)

        init {
            pages += this
            c.load()
            idle()
        }

        fun tap() {
            c.authorize("taobao")
            idle()
        }

        fun leave() {
            c.leave()
            scope.cancel()
            idle()
        }

        fun row() =
            c.state.value.rows
                .first { it.platform == "taobao" }

        fun authorized(): Boolean = row().authorized
    }

    @After fun close() {
        pages.forEach(Page::leave)
        api.releaseAll()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun nextList(name: String) {
        api.sticky[TradeOperations.LIST_UNION_BINDINGS] = AuthManageVisualFixtures.list(name)
    }

    private fun lists() = api.count(TradeOperations.LIST_UNION_BINDINGS)

    private fun grants() = api.count(TradeOperations.GET_UNION_AUTH_URL)

    private fun binds() = api.calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    private fun answerBinding(result: ApiResult) {
        binds().first().result.complete(result)
        idle()
    }

    /** 第一页发起淘宝授权，凭证已提交、没有结果。 */
    private fun pageWithABindingInFlight(): Page {
        nextList("both_unbound")
        api.sticky[TradeOperations.GET_UNION_AUTH_URL] = AuthManageVisualFixtures.grant("taobao_web_code")
        val page = Page()
        page.tap()
        assertEquals("前提：绑定已提交", 1, binds().size)
        return page
    }

    @Test fun p01_aNewPageCannotStartASecondAuthorizationWhileTheFirstIsUnanswered() {
        pageWithABindingInFlight().leave()
        val page = Page()
        page.tap()
        page.tap()
        assertEquals("等结果期间不再取授权地址", 1, grants())
        assertEquals("不再拉起授权", 1, ports.launches)
        assertEquals("不再提交绑定", 1, binds().size)
        answerBinding(AuthManageVisualFixtures.failure("c30151"))
        page.tap()
        assertEquals("有了结果就能重新发起", 2, binds().size)
    }

    @Test fun p02_leavingThePageDoesNotCancelTheSubmittedBinding() {
        val page = pageWithABindingInFlight()
        val owner = checkNotNull(binds().single().call.ownership) { "绑定请求带归属" }
        page.leave()
        assertFalse("离开页面不取消已提交的绑定", owner in api.cancelled)
        assertTrue("离开之后它的结果仍然有人认", owner.stillOwned())
    }

    @Test fun p03_aSuccessRefreshesOnlyThePageInFront() {
        val below = pageWithABindingInFlight()
        below.c.onBackground()
        val front = Page()
        val before = lists()
        nextList("all_active")
        answerBinding(AuthManageVisualFixtures.bound())
        assertEquals("只有最上面那一页刷新一次", before + 1, lists())
        assertTrue("最上面那一页显示已授权", front.authorized())
        assertNull("成功不出失败提示", front.c.state.value.toast)
        front.leave()
        below.c.onForeground()
        idle()
        assertTrue("下面那一页回来后显示结果后的样子", below.authorized())
        assertNull("不补提示", below.c.state.value.toast)
    }

    @Test fun p04_aRefusalIsToldOnlyOnThePageInFront() {
        val below = pageWithABindingInFlight()
        below.c.onBackground()
        val front = Page()
        answerBinding(AuthManageVisualFixtures.failure("c30151"))
        assertNotNull("最上面那一页提示", front.c.state.value.toast)
        assertNull("下面那一页不提示", below.c.state.value.toast)
        front.leave()
        below.c.onForeground()
        idle()
        assertNull("回来也不补提示", below.c.state.value.toast)
        assertFalse("没有变成已授权", below.authorized())
        below.tap()
        assertEquals("可以重新发起", 2, binds().size)
    }

    /** 30104 要用户重新授权：发起的那一页已经不在，就不替用户再拉起，也不再提交。 */
    @Test fun p05_anExpiredCredentialAfterLeavingDoesNotReopenTheAuthorizationPage() {
        pageWithABindingInFlight().leave()
        val page = Page()
        page.tap()
        assertEquals("前提：等结果期间发不出第二次", 1, binds().size)
        answerBinding(AuthManageVisualFixtures.failure("c30104_once"))
        assertEquals("不自动拉起授权页", 1, ports.launches)
        assertEquals("不自动再提交", 1, binds().size)
        assertEquals("不再取授权地址", 1, grants())
        assertEquals(
            "最上面那一页说授权已过期",
            "error.30104",
            page.c.state.value.toast
                ?.key,
        )
        assertFalse("没有变成已授权", page.authorized())
        page.tap()
        assertEquals("用户再点才重新授权", 2, ports.launches)
        assertEquals("重新授权后提交新凭证", 2, binds().size)
    }

    // 下面两条会话身份不变：只靠 AppTrade 的清理

    @Test fun p06_endingTheSessionForgetsTheConfirmation() = assertForgottenAfter { onSessionEnded() }

    @Test fun p07_switchingTheEnvironmentForgetsTheConfirmation() = assertForgottenAfter { clearForEnvironmentSwitch() }

    private fun assertForgottenAfter(clear: AppTrade.() -> Unit) {
        pageWithABindingInFlight().leave()
        val page = Page()
        assertEquals("前提：还在确认", setOf("taobao"), page.c.state.value.confirming)
        trade.clear()
        idle()
        assertEquals("清理之后没有在确认的平台", emptySet<String>(), page.c.state.value.confirming)
        answerBinding(AuthManageVisualFixtures.failure("c30151"))
        assertNull("旧结果不提示", page.c.state.value.toast)
        page.tap()
        assertEquals("可以重新发起", 2, binds().size)
    }

    // ---------------------------------------------------------------- 凭证还没回来

    /** 第一页拉起授权、凭证没回；返回等凭证的那一步。 */
    private fun pageInTheAuthorizationPage(): Pair<Page, CompletableDeferred<AuthStepResult>> {
        nextList("both_unbound")
        api.sticky[TradeOperations.GET_UNION_AUTH_URL] = AuthManageVisualFixtures.grant("taobao_web_code")
        val step = CompletableDeferred<AuthStepResult>()
        ports.hold = step
        val page = Page()
        page.tap()
        assertEquals("前提：拉起一次，凭证没回", 1 to 0, ports.launches to binds().size)
        ports.hold = CompletableDeferred()
        return page to step
    }

    private fun give(
        step: CompletableDeferred<AuthStepResult>?,
        result: AuthStepResult = AuthStepResult.Credential(AuthCredential.WebCode("fixture-code")),
    ) {
        checkNotNull(step).complete(result)
        idle()
    }

    @Test fun p08_twoPagesSubmitOneBindingWhenBothCredentialsComeBack() {
        val (below, first) = pageInTheAuthorizationPage()
        below.c.onBackground()
        val front = Page()
        front.tap()
        assertEquals("第二页不再取授权地址、不再拉起", 1 to 1, grants() to ports.launches)
        give(first)
        give(ports.hold)
        assertEquals("只提交一次绑定", 1, binds().size)
        answerBinding(AuthManageVisualFixtures.failure("c30151"))
        assertNotNull("结果说给最上面那一页", front.c.state.value.toast)
    }

    @Test fun p09_cancellingInTheAuthorizationPageLetsTheOtherPageStart() {
        val (below, first) = pageInTheAuthorizationPage()
        below.c.onBackground()
        val front = Page()
        front.tap()
        assertEquals("前提：第一页还在授权", 1, ports.launches)
        give(first, AuthStepResult.Cancelled)
        front.tap()
        assertEquals("取消之后第二页可以发起", 2, ports.launches)
    }

    @Test fun p10_aCredentialFromBeforeSigningInAgainIsNotSubmitted() {
        val (page, first) = pageInTheAuthorizationPage()
        trade.onSessionEnded()
        identity = member(loginEpoch = 3)
        give(first)
        assertEquals("绑定请求为零", 0, binds().size)
        assertNull("不提示", page.c.state.value.toast)
        page.tap()
        give(ports.hold)
        assertEquals("重新点一次照常提交", 1, binds().size)
    }

    // ---------------------------------------------------------------- 停用（30153）与更早发出的列表查询

    /** 第一页提交绑定后离开，第二页打开、它的第一次列表查询没有结果。 */
    private fun newPageStillLoading(): Page {
        pageWithABindingInFlight().leave()
        api.sticky.remove(TradeOperations.LIST_UNION_BINDINGS)
        return Page().also { assertEquals("前提：查询一次、没有结果", 2, lists()) }
    }

    private fun answerList(name: String) {
        api.held(TradeOperations.LIST_UNION_BINDINGS).result.complete(AuthManageVisualFixtures.list(name))
        idle()
    }

    private fun assertBlockedAndStopped(page: Page) {
        assertTrue("显示停用", page.row().blocked)
        assertFalse("不给【去授权】", page.row().canAuthorize)
        page.tap()
        assertEquals("发不出授权", 1, grants())
    }

    private fun assertALaterQueryDecides(page: Page) {
        page.c.load()
        idle()
        assertTrue("没查到之前仍是停用", page.row().blocked)
        answerList("both_unbound")
        assertTrue("之后发出的查询说未授权：可以发起", page.row().canAuthorize)
    }

    @Test fun p11_anEarlierListCannotUndoABlockedResult() {
        val page = newPageStillLoading()
        answerBinding(AuthManageVisualFixtures.failure("c30153"))
        answerList("both_unbound")
        assertBlockedAndStopped(page)
        assertEquals("不多查", 2, lists())
        assertALaterQueryDecides(page)
    }

    @Test fun p12_aBlockedResultAfterTheListIsShown() {
        val page = newPageStillLoading()
        answerList("both_unbound")
        answerBinding(AuthManageVisualFixtures.failure("c30153"))
        assertBlockedAndStopped(page)
        assertEquals("不多查", 2, lists())
        assertALaterQueryDecides(page)
    }

    /** 停用到的时候没有页面在眼前：更早发出的查询一样盖不掉。 */
    @Test fun p13_anEarlierListCannotUndoABlockedResultThatArrivedInTheBackground() {
        val page = newPageStillLoading()
        page.c.onBackground()
        answerBinding(AuthManageVisualFixtures.failure("c30153"))
        answerList("both_unbound")
        assertTrue("显示停用", page.row().blocked)
        page.c.onForeground()
        idle()
        assertBlockedAndStopped(page)
        assertNull("不补提示", page.c.state.value.toast)
    }

    /** 停用和更早发出的列表都是上一次登录的结果：哪一种都不带给下一次登录，为它重新查一次。 */
    @Test fun p14_theEarlierUnboundListIsNotCarriedToTheNextSignIn() = assertNotCarriedToTheNextSignIn("both_unbound")

    @Test fun p15_theEarlierActiveListIsNotCarriedToTheNextSignIn() = assertNotCarriedToTheNextSignIn("all_active")

    @Test fun p16_theEarlierBlockedListIsNotCarriedToTheNextSignIn() = assertNotCarriedToTheNextSignIn("both_blocked")

    private fun assertNotCarriedToTheNextSignIn(earlier: String) {
        val page = newPageStillLoading()
        answerBinding(AuthManageVisualFixtures.failure("c30153"))
        identity = member(loginEpoch = 2)
        answerList(earlier)
        assertEquals("旧列表不上屏", emptyList<AuthManageRow>(), page.c.state.value.rows)
        assertEquals("为这次登录重新查一次", 3, lists())
        answerList("taobao_unbound")
        assertTrue("按这次登录的结果：可以发起", page.row().canAuthorize)
        assertEquals("不再多查", 3, lists())
    }

    /** 更早发出的列表到的时候暂时不知道是谁：不用它；知道还是原来那次登录之后重新查，查到之前都发不出授权。 */
    @Test fun p17_anEarlierListCannotUndoABlockedResultWhileTheIdentityIsUnknown() {
        val page = newPageStillLoading()
        answerBinding(AuthManageVisualFixtures.failure("c30153"))
        identity = SessionIdentity.unknown(loginEpoch = 1)
        answerList("both_unbound")
        assertNothingToAuthorize(page, "不知道是谁")
        identity = member(loginEpoch = 1)
        assertNothingToAuthorize(page, "知道是谁了")
        page.c.onForeground()
        idle()
        assertEquals("回到前台重新查一次", 3, lists())
        assertNothingToAuthorize(page, "还没查到")
        answerList("blocked")
        assertBlockedAndStopped(page)
    }

    private fun assertNothingToAuthorize(
        page: Page,
        what: String,
    ) {
        assertFalse(
            "$what：不给【去授权】",
            page.c.state.value.rows
                .any { it.canAuthorize },
        )
        page.tap()
        assertEquals("$what：发不出授权", 1, grants())
    }
}
