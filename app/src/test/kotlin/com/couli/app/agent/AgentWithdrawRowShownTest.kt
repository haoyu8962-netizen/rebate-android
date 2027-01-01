package com.couli.app.agent

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.CallSiteIdentityPin
import com.couli.app.CallSiteTokens
import com.couli.app.me.AppMe
import com.couli.app.me.IdentityGapsConsentSupport
import com.couli.app.routing.RouteDestination
import com.couli.app.shell.shellRoutePages
import com.couli.core.agent.AgentContextTicket
import com.couli.core.agent.AgentController
import com.couli.core.agent.AgentDraftTexts
import com.couli.core.agent.AgentIdentity
import com.couli.core.agent.AgentOwnershipEvent
import com.couli.core.agent.ApiAgentContractPort
import com.couli.core.designsystem.CouliAnnouncer
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.me.MeDraftTexts
import com.couli.core.router.GuardDecision
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteNavigator
import com.couli.core.router.RouteRequest
import com.couli.core.router.SessionState
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.feature.agent.AgentTags
import com.couli.feature.me.MeTags
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 设置页【撤回 AI 服务同意】什么时候出（BR-AI-13 细则）：真实设置页 → AppAgent → ApiClient → 假服务的 GET /v1/agent/sessions/current。
 * - 查得到：已同意（有没有会话都算）→ 出；30501、10001、10005、10004 且 consent_type 是 ai_third_party → 不出；
 * - 查不到（断网、5xx、限流、别的答复）→ 照常出，不挡住撤回；
 * - 基本模式、本机已知 AI 助手没开放 → 不查也不出；
 * - 这次查询只定这一行出不出：不弹 AI 同意弹窗、不跳登录或绑手机、不提示。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@Suppress("TooManyFunctions", "LargeClass")
class AgentWithdrawRowShownTest {
    @get:Rule val rule = createComposeRule()
    private val server = MockWebServer()
    private val service = Service()
    private val navigator = Recorder()
    private lateinit var tokens: CallSiteTokens
    private lateinit var world: IdentityGapsConsentSupport
    private lateinit var me: AppMe
    private lateinit var agent: AppAgent
    private var config: JsonObject? = null

    /** 服务端记下同意或撤回、结果回到主线程的那一刻。 */
    private var recorded: () -> Unit = {}
    private val spoken = mutableListOf<String>()

    /** 设置页在不在、页面有没有接 AI 助手（同一次组合里切换）。 */
    private var open by mutableStateOf(true)
    private var withAgent by mutableStateOf(true)

    @Before
    fun start() {
        SharedPreferencesPendingBackend(ApplicationProvider.getApplicationContext<Context>()).delete()
        server.dispatcher = service
        server.start()
    }

    @After
    fun stop() {
        service.release()
        server.shutdown()
    }

    // ---------------------------------------------------------------- 已同意：出

    @Test
    fun aCurrentSessionShowsTheRow() {
        service.current = { ok("""{"session":{"session_id":"s-1"}}""") }
        launch()
        assertShownAfterOneQuery()
    }

    /** 已同意、此刻没有会话：session 是 null，同样出。 */
    @Test
    fun noSessionYetStillShowsTheRow() {
        service.current = { ok("""{"session":null}""") }
        launch()
        assertShownAfterOneQuery()
    }

    // ---------------------------------------------------------------- 不出的四种答复

    @Test
    fun aiNotOpenForThisPersonHidesTheRow() = assertHiddenBy(30501)

    @Test
    fun loginRequiredHidesTheRowWithoutGoingToLogin() = assertHiddenBy(10001)

    @Test
    fun loginRequiredForAGuestHidesTheRowWithoutGoingToLogin() = assertHiddenBy(10001, member = false)

    @Test
    fun phoneRequiredHidesTheRowWithoutGoingToBindPhone() = assertHiddenBy(10005)

    @Test
    fun aiConsentMissingHidesTheRowWithoutAskingForIt() = assertHiddenBy(10004, AI_CONSENT)

    private fun assertHiddenBy(
        code: Int,
        data: String = "null",
        member: Boolean = true,
    ) {
        service.current = { failure(code, data) }
        launch(member = member)
        eventually("$code：这一行不出") {
            followSession()
            service.currents() > 0 && !rowShown()
        }
        followSession()
        settle()
        assertTrue("$code：之后也不出", !rowShown())
        assertQuiet(code)
    }

    // ---------------------------------------------------------------- 查不到：照常出

    @Test
    fun disconnectedKeepsTheRow() {
        service.current = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        assertKept(null)
    }

    @Test
    fun serverErrorKeepsTheRow() = assertKeptBy(50001)

    @Test
    fun serviceUnavailableKeepsTheRow() = assertKeptBy(50301)

    @Test
    fun vendorTimeoutKeepsTheRow() = assertKeptBy(50401)

    /** 网关直接回 503、正文不是约定的结构。 */
    @Test
    fun gatewayErrorPageKeepsTheRow() {
        service.current = { MockResponse().setResponseCode(503).setBody("<html></html>") }
        assertKept(null)
    }

    /** 限流：照常出；禁用期内再进设置页不再查。 */
    @Test
    fun rateLimitedKeepsTheRowAndDoesNotAskAgainDuringTheWait() {
        service.current = { failure(42901).setHeader("Retry-After", "60") }
        assertKept(42901)
        val asked = service.currents()
        reopen()
        assertTrue("禁用期内再进：照常出", rowShown())
        assertEquals("禁用期内不再查", asked, service.currents())
    }

    @Test
    fun anUnknownCodeKeepsTheRow() = assertKeptBy(39999)

    /** 10004 说的是别的同意（隐私政策）、没写是哪一种、或写了不认识的值：不等于没同意 AI。 */
    @Test
    fun consentMissingForSomethingElseKeepsTheRow() = assertKeptBy(10004, """{"consent_type":"privacy"}""")

    @Test
    fun consentMissingWithoutATypeKeepsTheRow() = assertKeptBy(10004)

    @Test
    fun consentMissingWithAnUnknownTypeKeepsTheRow() = assertKeptBy(10004, """{"consent_type":"a_type_nobody_knows"}""")

    private fun assertKeptBy(
        code: Int,
        data: String = "null",
    ) {
        service.current = { failure(code, data) }
        assertKept(code)
    }

    private fun assertKept(code: Int?) {
        launch()
        eventually("进设置页查一次") { service.currents() > 0 }
        settle()
        eventually("查不到现在有没有同意：照常出") { rowShown() }
        assertQuiet(code)
    }

    // ---------------------------------------------------------------- 不查也不出

    @Test
    fun basicModeNeitherAsksNorShows() {
        prepare()
        rule.runOnUiThread { world.privacy.withdraw() }
        CallSiteIdentityPin.idleUntil { world.privacy.conclusion == PrivacyState.BASIC_MODE }
        show()
        assertNeitherAskedNorShown()
    }

    @Test
    fun agentTurnedOffNeitherAsksNorShows() {
        config = json("""{"agent":{"enabled":false}}""")
        launch()
        assertNeitherAskedNorShown()
    }

    @Test
    fun agentEntryHiddenNeitherAsksNorShows() {
        config = json("""{"features":{"flags":{"agent.entry.visible":false}},"agent":{"enabled":true}}""")
        launch()
        assertNeitherAskedNorShown()
    }

    private fun assertNeitherAskedNorShown() {
        settle()
        assertTrue("先正：设置页已显示", settingsShown())
        assertTrue("不出", !rowShown())
        assertEquals("不查", 0, service.currents())
        assertQuiet(null)
    }

    /** 本机已经知道这个归属的 AI 同意失效了：不出。 */
    @Test
    fun consentKnownToHaveLapsedHidesTheRow() {
        service.current = { failure(10004, AI_CONSENT) }
        prepare()
        rule.runOnUiThread {
            val owner = agent.identity().ownerKey
            assertTrue("先正：记下失效", agent.consentLapse.lapse(owner, owner, null))
        }
        show()
        eventually("AI 同意已失效：不出") { !rowShown() }
        settle()
        assertTrue(!rowShown())
        assertQuiet(10004)
    }

    /**
     * 本机打开 AI 助手时被告知没同意，之后在别的设备上同意了：再进设置页查得到就出、能撤回。只有这一行跟着变，AI 页照旧要在本机点【重新同意】，
     * 也不多发别的 AI 请求。
     */
    @Test
    fun agreeingOnAnotherDeviceBringsTheRowBackAfterALapse() {
        lapseOnTheAgentPage()
        val asked = service.currents()
        service.current = { ok("""{"session":null}""") }
        show()
        eventually("进设置页查一次") { service.currents() == asked + 1 }
        eventually("查到已同意：出") { rowShown() }
        settle()
        assertFalse("AI 页照旧等本机重新同意", agent.requestsAllowed())
        assertEquals("不多发别的 AI 请求", service.currents(), service.agentRequests())
        assertQuiet(10004)
        withdraw()
        eventually("能撤回") { service.withdrawn() }
        eventually("撤回后不出") { !rowShown() }
    }

    /** 本机已知没同意，这次又查不到：照旧不出。 */
    @Test
    fun anUnansweredQueryAfterALapseKeepsTheRowHidden() {
        lapseOnTheAgentPage()
        val asked = service.currents()
        service.current = { failure(50001) }
        show()
        eventually("进设置页查一次") { service.currents() == asked + 1 }
        settle()
        assertTrue("查不到：不出", !rowShown())
        assertQuiet(50001)
    }

    /** 打开 AI 助手，服务端答没同意 AI 服务；随后离开。 */
    private fun lapseOnTheAgentPage() {
        service.current = { failure(10004, AI_CONSENT) }
        prepare()
        rule.runOnUiThread {
            agent.onTab(AppAgent.AGENT_ROUTE)
            agent.ensure()
        }
        CallSiteIdentityPin.idleUntil { agent.consentLapse.blocks(agent.identity().ownerKey) }
        rule.runOnUiThread { agent.onTab("Home") }
        CallSiteIdentityPin.settle()
    }

    // ---------------------------------------------------------------- 时机与归属

    /** 正在退出登录、已经变成游客：这时查不了，先不出；退出完成再按游客查一次，由答复决定。 */
    @Test
    fun signingOutDoesNotShowTheRowToAGuestWhoNeverAgreed() {
        signOut { failure(10004, AI_CONSENT) }
        assertTrue("游客没同意过：不出", !rowShown())
    }

    @Test
    fun signingOutShowsTheRowToAGuestWhoAgreed() {
        signOut { ok("""{"session":null}""") }
        assertTrue("游客同意过：出", rowShown())
    }

    private fun signOut(guest: () -> MockResponse) {
        service.current = { request -> if (request.bearer() == null) guest() else ok("""{"session":null}""") }
        launch()
        eventually("会员已同意：出") { rowShown() }
        rule.runOnUiThread {
            agent.beginIdentityChange(AgentOwnershipEvent.LOGOUT)
            tokens.inner.clear()
            world.routing.updateSession(SessionState.GUEST, resumePending = false)
            me.syncIdentity()
            agent.sync()
        }
        settle()
        assertTrue("退出途中：不出", !rowShown())
        assertEquals("退出途中：不查", 0, service.currentsBy(null))
        rule.runOnUiThread { agent.endIdentityChange(AgentOwnershipEvent.LOGOUT) }
        eventually("退出完成：按游客查一次") { service.currentsBy(null) == 1 }
        settle()
        assertEquals("只查一次", 1, service.currentsBy(null))
    }

    /** 每次进设置页重新查：上次不出，之后在别处同意了，再进就出；反过来也一样。 */
    @Test
    fun enteringAgainAsksAgain() {
        service.current = { failure(10004, AI_CONSENT) }
        launch()
        eventually("没同意：不出") { service.currents() > 0 && !rowShown() }
        val first = service.currents()
        service.current = { ok("""{"session":null}""") }
        reopen()
        eventually("再进重新查") { service.currents() == first + 1 }
        eventually("已同意：出") { rowShown() }
        service.current = { failure(30501) }
        reopen()
        eventually("关了：不出") { service.currents() == first + 2 && !rowShown() }
    }

    /** 换了账号：按新账号重新查；旧账号迟到的「已同意」不能让这一行出来。 */
    @Test
    fun aLateAnswerForTheOldAccountDoesNotShowTheRowForTheNewOne() {
        service.holdFor = CallSiteIdentityPin.ACCESS_A
        service.current = { request ->
            if (request.bearer() == CallSiteIdentityPin.ACCESS_A) ok("""{"session":null}""") else failure(10004, AI_CONSENT)
        }
        launch()
        eventually("A 的查询已发出") { service.currentsBy(CallSiteIdentityPin.ACCESS_A) == 1 }
        switchToB()
        eventually("按 B 重新查：不出") { service.currentsBy(CallSiteIdentityPin.ACCESS_B) > 0 && !rowShown() }
        service.release()
        settle()
        assertTrue("A 迟到的结果不算 B 的", !rowShown())
        assertQuiet(10004)
    }

    /** 反过来：旧账号迟到的「没同意」不能把新账号的这一行收掉。 */
    @Test
    fun aLateAnswerForTheOldAccountDoesNotHideTheRowForTheNewOne() {
        service.holdFor = CallSiteIdentityPin.ACCESS_A
        service.current = { request ->
            if (request.bearer() == CallSiteIdentityPin.ACCESS_A) failure(10004, AI_CONSENT) else ok("""{"session":null}""")
        }
        launch()
        eventually("A 的查询已发出") { service.currentsBy(CallSiteIdentityPin.ACCESS_A) == 1 }
        switchToB()
        eventually("按 B 重新查：出") { service.currentsBy(CallSiteIdentityPin.ACCESS_B) > 0 && rowShown() }
        service.release()
        settle()
        assertTrue("A 迟到的结果不算 B 的", rowShown())
    }

    // ---------------------------------------------------------------- 撤回之后

    /** 撤回成功：给出「已撤回」的提示，这一行不再出。 */
    @Test
    fun theRowIsGoneAfterAWithdrawal() {
        service.current = { if (service.withdrawn()) failure(10004, AI_CONSENT) else ok("""{"session":null}""") }
        launch()
        eventually("已同意：出") { rowShown() }
        withdraw()
        eventually("记录撤回") { service.withdrawn() }
        eventually("撤回后有提示") { shown(AgentDraftTexts.text("agent.draft.withdraw.done")) }
        eventually("撤回后不出") { !rowShown() }
        settle()
        assertTrue(!rowShown())
        assertQuiet(10004)
    }

    /** 撤回还在路上，进页那次查询先回来说没同意：行先收起，撤回成功的提示照样给。 */
    @Test
    fun theWithdrawalNoticeSurvivesAnEarlierAnswerToTheQuery() {
        launch()
        eventually("已同意：出") { rowShown() }
        val asked = service.currents()
        service.holdFor = CallSiteIdentityPin.ACCESS_A
        service.current = { failure(10004, AI_CONSENT) }
        val consent = CountDownLatch(1)
        service.consent = {
            consent.await(HOLD_S, TimeUnit.SECONDS)
            ok("null")
        }
        reopen()
        eventually("再进又查一次") { service.currents() == asked + 1 }
        withdraw()
        eventually("撤回已发出") { service.consents() == 1 }
        service.release()
        eventually("查到没同意：行收起") { !rowShown() }
        consent.countDown()
        eventually("撤回后有提示") { shown(AgentDraftTexts.text("agent.draft.withdraw.done")) }
        assertTrue(!rowShown())
    }

    /** 「已撤回」还显示着就换了人：马上收起，下一个人看不到，也不留空的一组。 */
    @Test
    fun theWithdrawalNoticeIsNotLeftForTheNextAccount() {
        service.current = { if (service.withdrawn()) failure(10004, AI_CONSENT) else ok("""{"session":null}""") }
        launch()
        eventually("已同意：出") { rowShown() }
        withdraw()
        eventually("撤回后有提示") { shown(AgentDraftTexts.text("agent.draft.withdraw.done")) }
        switchToB()
        assertNull("换人时提示已清", agent.withdrawNotice.value)
        eventually("界面上也收起") { !shown(AgentDraftTexts.text("agent.draft.withdraw.done")) }
        assertTrue(!rowShown())
    }

    /** 撤回还在路上就换了人，随后才记录成功：不对下一个人说「已撤回」。 */
    @Test
    fun aWithdrawalSettledAfterSwitchingSaysNothingToTheNextAccount() {
        service.current = { ok("""{"session":null}""") }
        val consent = CountDownLatch(1)
        service.consent = {
            consent.await(HOLD_S, TimeUnit.SECONDS)
            ok("null")
        }
        launch()
        eventually("已同意：出") { rowShown() }
        withdraw()
        eventually("撤回已发出") { service.consents() == 1 }
        switchToB()
        eventually("按 B 查到已同意：出") { service.currentsBy(CallSiteIdentityPin.ACCESS_B) > 0 && rowShown() }
        consent.countDown()
        eventually("撤回已结算") { !agent.withdrawing.value }
        settle()
        assertNull(agent.withdrawNotice.value)
        assertTrue(!shown(AgentDraftTexts.text("agent.draft.withdraw.done")))
    }

    /**
     * 撤回记录成功的那一刻刚好换成了 B：只是 A 的撤回。B 的 AI 同意世代、带着商品去问 AI 的情境都不动，也不对 B 提示；B 的这一行按 B 自己的答复出。
     */
    @Test
    fun aWithdrawalRecordedJustAfterSwitchingLeavesTheNextAccountAlone() {
        service.current = { ok("""{"session":null}""") }
        launch()
        eventually("已同意：出") { rowShown() }
        var next: AgentIdentity? = null
        recorded = {
            becomeB()
            next = agent.identity()
            agent.openWithContext(AgentContextTicket(agent.contextSource { true }, json("""{"product_key":"taobao:item-b"}""")))
        }
        withdraw()
        eventually("撤回已结算") { next != null && !agent.withdrawing.value }
        settle()
        assertEquals("B 的归属不变", next, agent.identity())
        assertNull("不对 B 提示", agent.withdrawNotice.value)
        assertTrue("B 已同意：出", rowShown())
        rule.runOnUiThread { agent.ensure() }
        assertEquals(
            "B 带去的情境还在",
            "agent.context.product",
            agent.controller.value
                ?.snapshot
                ?.value
                ?.contextLabelKey,
        )
    }

    /** 同一个人退出又登录、撤回随后记录成功：仍是他的撤回，AI 同意世代照常加一。 */
    @Test
    fun aWithdrawalRecordedAfterSigningInAgainStillCounts() {
        service.current = { ok("""{"session":null}""") }
        launch()
        eventually("已同意：出") { rowShown() }
        var before: AgentIdentity? = null
        recorded = {
            world.routing.updateSession(SessionState.GUEST, resumePending = false)
            tokens.inner.clear()
            tokens.inner.save(CallSiteIdentityPin.ACCESS_A, CallSiteIdentityPin.REFRESH_A, "full", CallSiteIdentityPin.ACCOUNT_A)
            world.routing.updateSession(SessionState.PHONE_BOUND, resumePending = false)
            before = agent.identity()
        }
        withdraw()
        eventually("撤回已结算") { before != null && !agent.withdrawing.value }
        assertEquals(before?.copy(aiConsent = checkNotNull(before).aiConsent + 1), agent.identity())
    }

    /** 撤回没有记录成功：不当成已撤回，这一行还在、可以再点。 */
    @Test
    fun theRowStaysAfterAFailedWithdrawal() {
        service.current = { ok("""{"session":null}""") }
        service.consent = { failure(50001) }
        launch()
        eventually("已同意：出") { rowShown() }
        withdraw()
        eventually("撤回没成功有提示") { shown(AgentController.errorText(50001, TRACE)) }
        eventually("这一行还在") { rowShown() }
        assertEquals("一次确认一次请求", 1, service.consents())
    }

    // ---------------------------------------------------------------- 版面

    /** 这一行不出时，整组都不在：下面的退出登录与没接 AI 助手时在同一位置，不留空卡片。 */
    @Test
    fun hidingTheRowLeavesNoEmptyCard() {
        withAgent = false
        service.current = { failure(10004, AI_CONSENT) }
        launch()
        val without = logoutTop()
        rule.runOnUiThread { withAgent = true }
        eventually("没同意：不出") { service.currents() > 0 && !rowShown() }
        settle()
        assertEquals("退出登录的位置不变", without, logoutTop(), 0.5f)
    }

    /** 「已撤回」浮在页面上：这一组收起后不留空卡片，提示出现、消失都不再挪动【退出登录】；只播报一次。 */
    @Test
    fun theWithdrawalNoticeFloatsAboveThePage() {
        withAgent = false
        service.current = { ok("""{"session":null}""") }
        launch()
        val without = logoutTop()
        rule.runOnUiThread { withAgent = true }
        eventually("已同意：出") { rowShown() }
        withdraw()
        assertNoticeFloats(AgentDraftTexts.text("agent.draft.withdraw.done"), without)
        assertTrue(!rowShown())
    }

    /** 没撤回成功的提示同样浮在页面上，这一行和【退出登录】都不动。 */
    @Test
    fun theFailureNoticeFloatsAboveThePage() {
        service.current = { ok("""{"session":null}""") }
        service.consent = { failure(50001) }
        launch()
        eventually("已同意：出") { rowShown() }
        val before = logoutTop()
        withdraw()
        assertNoticeFloats(AgentController.errorText(50001, TRACE), before)
        assertTrue(rowShown())
    }

    private fun assertNoticeFloats(
        text: String,
        logout: Float,
    ) {
        eventually("有提示") { shown(text) }
        assertEquals("提示在时：退出登录的位置", logout, logoutTop(), 0.5f)
        rule.mainClock.advanceTimeBy(NOTICE_MS)
        eventually("提示到时间收起") { !shown(text) }
        assertEquals("提示收起后：退出登录的位置", logout, logoutTop(), 0.5f)
        assertEquals("只播报一次", 1, spoken.count { it == text })
    }

    /** 撤回还在路上就进了通知设置子页：结果照常结算，回到设置页也不补提示。 */
    @Test
    fun aWithdrawalSettledInASubPageSaysNothing() {
        service.current = { ok("""{"session":null}""") }
        val consent = CountDownLatch(1)
        service.consent = {
            consent.await(HOLD_S, TimeUnit.SECONDS)
            ok("null")
        }
        launch()
        eventually("已同意：出") { rowShown() }
        withdraw()
        eventually("撤回已发出") { service.consents() == 1 }
        rule.onNodeWithText(MeDraftTexts.text("settings.notify")).performClick()
        eventually("进了通知设置子页") { tagged(MeTags.NOTIFY_PAGE) }
        consent.countDown()
        eventually("撤回已结算") { !agent.withdrawing.value }
        settle()
        assertNull(agent.withdrawNotice.value)
        assertEquals(emptyList<String>(), spoken.filter { it == AgentDraftTexts.text("agent.draft.withdraw.done") })
    }

    /** 撤回要先绑手机：还停在设置主页面才打开绑手机页。 */
    @Test
    fun aWithdrawalThatNeedsAPhoneOpensBindPhoneFromTheSettingsPage() {
        service.current = { ok("""{"session":null}""") }
        service.consent = { failure(10005) }
        launch()
        eventually("已同意：出") { rowShown() }
        withdraw()
        eventually("去绑手机") { navigator.opened.toList() == listOf("BindPhone") }
    }

    /** 已经进了内部子页，要绑手机的答复才到：不把人带走。 */
    @Test
    fun aWithdrawalThatNeedsAPhoneStaysInTheSubPage() {
        service.current = { ok("""{"session":null}""") }
        val consent = CountDownLatch(1)
        service.consent = {
            consent.await(HOLD_S, TimeUnit.SECONDS)
            failure(10005)
        }
        launch()
        eventually("已同意：出") { rowShown() }
        withdraw()
        eventually("撤回已发出") { service.consents() == 1 }
        rule.onNodeWithText(MeDraftTexts.text("settings.notify")).performClick()
        eventually("进了通知设置子页") { tagged(MeTags.NOTIFY_PAGE) }
        consent.countDown()
        eventually("撤回已结算") { !agent.withdrawing.value }
        settle()
        assertEquals("不跳绑手机", emptyList<String>(), navigator.opened.toList())
    }

    // ---------------------------------------------------------------- 装配

    private fun launch(member: Boolean = true) {
        prepare(member)
        show()
    }

    private fun prepare(member: Boolean = true) {
        tokens = if (member) CallSiteIdentityPin.memberA() else CallSiteIdentityPin.guest()
        world = IdentityGapsConsentSupport(server, tokens)
        if (!member) world.routing.updateSession(SessionState.GUEST, resumePending = false)
        val main = Handler(Looper.getMainLooper())
        rule.runOnUiThread {
            me = world.me()
            val port = ApiAgentContractPort(world.client, { task -> main.post(task) }, allowed = { agent.requestsAllowed() })
            agent =
                AppAgent(
                    client = world.client,
                    tokens = tokens,
                    routing = world.routing,
                    privacy = world.privacy,
                    port = { port },
                    envKey = { "test" },
                    configData = { config },
                    mask = MutableStateFlow(false),
                    track = {},
                    serverForced = {},
                    trade = null,
                    consentRecorded = { recorded() },
                    clock = { IdentityGapsConsentSupport.NOW },
                ).also { it.connect() }
            world.routing.attach(navigator)
        }
    }

    private fun show() {
        rule.setContent {
            val nav = rememberNavController()
            // 生产由外壳接上；没有它就没有导航票据，任何结果都不会再打开页面
            SideEffect { world.routing.navTickets.attach(nav) }
            CompositionLocalProvider(LocalCouliAnnouncer provides CouliAnnouncer { spoken += it }) {
                CouliTheme {
                    if (open) {
                        val pages =
                            shellRoutePages(
                                world.routing,
                                world.privacy,
                                nav,
                                {},
                                me = me,
                                agent = if (withAgent) agent else null,
                            )
                        pages.getValue("Settings")(RouteDestination("Settings", "{}", readonly = false))
                    }
                }
            }
        }
        eventually("先正：设置页已显示") { settingsShown() }
    }

    private fun reopen() {
        rule.runOnUiThread { open = false }
        eventually("离开设置页") { !settingsShown() }
        rule.runOnUiThread { open = true }
        eventually("回到设置页") { settingsShown() }
        settle()
    }

    /** A 退出、B 登录（经过游客态，与真实登录一致）。 */
    private fun switchToB() {
        rule.runOnUiThread {
            tokens.inner.clear()
            world.routing.updateSession(SessionState.GUEST, resumePending = false)
            me.syncIdentity()
        }
        settle()
        rule.runOnUiThread { becomeB() }
        settle()
    }

    private fun becomeB() {
        tokens.inner.save(CallSiteIdentityPin.ACCESS_B, CallSiteIdentityPin.REFRESH_B, "full", CallSiteIdentityPin.ACCOUNT_B)
        world.routing.updateSession(SessionState.PHONE_BOUND, resumePending = false)
        me.syncIdentity()
        agent.sync()
    }

    /** 网络层收到 10001 会结束这一代登录；生产里登录模块随之把会话改成游客，这里照做。 */
    private fun followSession() {
        if (tokens.accessToken != null || world.routing.session.value == SessionState.GUEST) return
        rule.runOnUiThread {
            world.routing.updateSession(SessionState.GUEST, resumePending = false)
            me.syncIdentity()
            agent.sync()
        }
    }

    private fun withdraw() {
        rule.onNodeWithTag(AgentTags.WITHDRAW_ROW).performScrollTo().performClick()
        idle()
        rule.onNodeWithTag(AgentTags.WITHDRAW_CONFIRM).performClick()
        idle()
    }

    // ---------------------------------------------------------------- 量具

    private fun assertShownAfterOneQuery() {
        eventually("进设置页查一次") { service.currents() == 1 }
        settle()
        assertTrue("已同意：出", rowShown())
        assertEquals("只查一次", 1, service.currents())
        assertQuiet(null)
    }

    /** 查询本身不留别的痕迹：不导航、不弹窗、不提示（[code] 的通用提示句也不出现）。 */
    private fun assertQuiet(code: Int?) {
        assertEquals("不跳登录、绑手机或别的页", emptyList<String>(), navigator.opened.toList())
        assertEquals("不弹隐私同意", emptyList<String>(), navigator.consents.toList())
        assertEquals("不弹任何弹窗", 0, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        assertEquals("不弹 AI 同意", 0, rule.onAllNodesWithTag(AgentTags.CONSENT_DIALOG).fetchSemanticsNodes().size)
        assertNull("不提示", agent.toast.value)
        if (code != null) {
            val generic = AgentController.errorText(code, "")
            assertTrue("不出 $code 的提示句", generic.isEmpty() || !shown(generic, substring = true))
        }
    }

    private fun rowShown(): Boolean = tagged(AgentTags.WITHDRAW_ROW)

    private fun settingsShown(): Boolean = tagged(MeTags.SETTINGS_PAGE)

    private fun tagged(tag: String): Boolean = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun shown(
        text: String,
        substring: Boolean = false,
    ): Boolean = rule.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun logoutTop(): Float {
        val node = rule.onNodeWithTag(MeTags.SETTINGS_LOGOUT, useUnmergedTree = true).fetchSemanticsNode()
        return node.positionInRoot.y / rule.density.density
    }

    private fun idle() {
        repeat(IDLE_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    /** 再留一段观察窗，让迟到的结果落定。 */
    private fun settle() {
        repeat(SETTLE_ROUNDS) {
            idle()
            Thread.sleep(POLL_MS)
        }
        idle()
    }

    private fun eventually(
        what: String,
        done: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (true) {
            idle()
            if (done()) return
            assertTrue(what, System.currentTimeMillis() < deadline)
            Thread.sleep(POLL_MS)
        }
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private class Recorder : RouteNavigator {
        val opened = mutableListOf<String>()
        val consents = mutableListOf<String>()

        override fun open(
            route: String,
            params: JsonObject,
            readonly: Boolean,
        ) {
            opened += route
        }

        override fun showUpgradePrompt(request: RouteRequest) {
            opened += "upgrade:" + request.route
        }

        override fun requestConsent(request: RouteRequest) {
            consents += request.route
        }

        override fun blocked(
            request: RouteRequest,
            decision: GuardDecision,
        ) = Unit
    }

    /** 假服务：按 [current]、[consent] 回答；[holdFor] 这把令牌的查询先扣住，[release] 后才回。刷新令牌一律被拒，其余回空数据。 */
    private class Service : Dispatcher() {
        @Volatile var current: (RecordedRequest) -> MockResponse = { ok("""{"session":null}""") }

        @Volatile var consent: () -> MockResponse = { ok("null") }

        @Volatile var holdFor: String? = null
        private val gate = CountDownLatch(1)
        private val received: MutableList<Pair<String, String?>> = Collections.synchronizedList(mutableListOf())
        private val consentsOk: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty().substringBefore('?')
            received += path to request.bearer()
            return when (path) {
                CURRENT -> {
                    if (holdFor != null && request.bearer() == holdFor) gate.await(HOLD_S, TimeUnit.SECONDS)
                    current(request)
                }

                CONSENTS -> {
                    consent().also { consentsOk += it.getBody()?.readUtf8()?.startsWith("""{"code":0,""") == true }
                }

                REFRESH -> {
                    failure(10001)
                }

                // 账号读得到：设置页自己的读取失败提示不出现，页面上剩下的错误句只可能来自这次查询
                ME -> {
                    ok(ME_DATA)
                }

                else -> {
                    ok("null")
                }
            }
        }

        fun currents(): Int = synchronized(received) { received.count { it.first == CURRENT } }

        fun currentsBy(token: String?): Int = synchronized(received) { received.count { it.first == CURRENT && it.second == token } }

        fun agentRequests(): Int = synchronized(received) { received.count { it.first.startsWith("/v1/agent/") } }

        fun consents(): Int = synchronized(received) { received.count { it.first == CONSENTS } }

        fun withdrawn(): Boolean = synchronized(consentsOk) { consentsOk.any { it } }

        fun release() = gate.countDown()
    }

    private companion object {
        const val CURRENT = "/v1/agent/sessions/current"
        const val CONSENTS = "/v1/consents"
        const val REFRESH = "/v1/auth/refresh"
        const val ME = "/v1/me"
        const val ME_DATA =
            """{"user_id":"user-a","nickname":"测试用户","avatar_url":"","invite_code":null,"inviter_bound":false,""" +
                """"invite_backfill":{"eligible":false,"deadline_at":null},"identity_level":"normal","phone_bound":true,""" +
                """"balance":{"available_fen":0,"withdrawable_fen":0,"estimated_total_fen":0},"union_bindings":[],""" +
                """"realname_status":"none","need_reconsent":false,""" +
                """"risk":{"state":"normal","reason_category":null,"frozen_until":null,"prev_risk_state":null}}"""
        const val AI_CONSENT = """{"consent_type":"ai_third_party"}"""
        const val TRACE = "trace-000321"
        const val NOTICE_MS = 2_100L
        const val WAIT_MS = 5_000L
        const val POLL_MS = 10L
        const val IDLE_ROUNDS = 3
        const val SETTLE_ROUNDS = 20
        const val HOLD_S = 20L

        fun RecordedRequest.bearer(): String? = getHeader("Authorization")?.removePrefix("Bearer ")

        fun ok(data: String): MockResponse = reply(0, data)

        fun failure(
            code: Int,
            data: String = "null",
        ): MockResponse = reply(code, data)

        fun reply(
            code: Int,
            data: String,
        ): MockResponse =
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":$code,"msg":"","data":$data,"trace_id":"$TRACE"}""")
    }
}
