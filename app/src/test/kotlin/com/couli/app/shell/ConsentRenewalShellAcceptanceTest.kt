package com.couli.app.shell

import android.app.Application
import android.content.Context
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.AppPrivacy
import com.couli.app.privacy.ConsentRenewalCoordinator
import com.couli.app.privacy.ConsentRenewalState
import com.couli.app.routing.AppRouting
import com.couli.app.routing.ROUTE_PAGE_TAG_PREFIX
import com.couli.app.routing.RoutingPrivacyHooks
import com.couli.app.update.AppUpdate
import com.couli.app.update.FORCE_UPDATE_PAGE_TAG
import com.couli.app.update.StoreAccess
import com.couli.app.update.UPDATE_PROMPT_TAG
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.ConsentDemand
import com.couli.core.network.SessionIdentity
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.core.update.MemoryUpdateStore
import com.couli.core.update.UpdateCheckOutcome
import com.couli.core.update.UpdateCheckResult
import com.couli.core.update.UpdateGate
import com.couli.core.update.UpdateStoreListing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * 运行中补同意弹窗的验收（BR-ID-11 细则「包内协议副本」②、BR-ID-12）：真协调器 + 真外壳（导航、隐私闸门、强更都是真的，接线同 AppModule），
 * 只有线上接口是替身。被 10004 拦下的请求用网络层同一个入口（awaitConsent）代表；真实 HTTP 的重放见 ConsentRenewalWiringTest。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class ConsentRenewalShellAcceptanceTest {
    @get:Rule
    val rule = createComposeRule()

    private class MemoryPrivacyStore(
        override var consentedVersion: String?,
    ) : PrivacyStore {
        override var decisionRaw: String = "consented"
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = false
    }

    private object NoStores : StoreAccess {
        override val installSource: String? = null

        override fun canOpen(storeKey: String) = false

        override fun open(storeKey: String) = false
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val server = ConsentRenewalServer()
    private val accepted = mutableListOf<Pair<String, Int>>()
    private val declined = mutableListOf<String>()
    private val checkAnswer = CompletableDeferred<UpdateCheckOutcome>()
    private var shown by mutableStateOf(true)
    private lateinit var privacy: AppPrivacy
    private lateinit var routing: AppRouting
    private lateinit var update: AppUpdate
    private lateinit var navController: NavHostController
    private val renewal by lazy {
        ConsentRenewalCoordinator(
            api = { server },
            identity = { SessionIdentity(known = true, account = ACCOUNT, loginEpoch = 1, partition = "p-1") },
            consented = { privacy.conclusion == PrivacyState.CONSENTED },
            onAccepted = { account, version -> accepted += account to version },
            scope = scope,
            clock = ::now,
            onDeclined = {
                declined += it
                privacy.declineRenewal()
            },
        )
    }

    @Before
    fun clearPending() {
        SharedPreferencesPendingBackend(context).delete()
    }

    @After
    fun stop() {
        checkAnswer.cancel()
        scope.cancel()
    }

    // ---------------------------------------------------------------- 同意

    @Test
    fun aBlockedCallOpensTheDialogAndAgreeingLetsItGoOnFromTheSamePage() {
        showShell()
        repeat(2) { rule.onNodeWithTag(HOME_TAG).performClick() }
        openSettings()
        val stack = backStack()

        val waiting = List(3) { ask() }
        dialog().assertIsDisplayed()
        rule.onNodeWithText(RENEWAL_TITLE).assertIsDisplayed()
        assertUnderlyingPageUnreachable()
        assertFalse("看到不等于同意", waiting.any { it.isCompleted })
        assertTrue(server.reports.isEmpty())

        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()

        assertEquals("只上报一次", 1, server.reports.size)
        assertEquals(listOf(ACCOUNT to 3), accepted)
        assertEquals("等着的都放行", listOf(true, true, true), waiting.map { it.getCompleted() })
        assertNoRenewalDialog()
        assertTrue(declined.isEmpty())
        assertEquals("返回栈原样", stack, backStack())
        rule.onNodeWithTag(ROUTE_PAGE_TAG_PREFIX + "Settings").assertIsDisplayed()
        rule.runOnIdle { navController.popBackStack() }
        rule.onNodeWithText("2").assertIsDisplayed()
        rule.onNodeWithTag(HOME_TAG).performClick()
        rule.onNodeWithText("3").assertIsDisplayed()
    }

    @Test
    fun tappingAgreeQuicklyReportsOnce() {
        val answer = CompletableDeferred<Unit>()
        server.override = {
            if (it.operationId == ConsentRenewalServer.REPORT) answer.await()
            null
        }
        showShell()
        val waiting = ask()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performTouchInput {
            repeat(4) {
                click()
                advanceEventTime(20)
            }
        }
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsNotEnabled()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).assertIsNotEnabled()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performTouchInput { click() }
        assertFalse(waiting.isCompleted)
        answer.complete(Unit)
        settle()
        assertEquals(1, server.reports.size)
        assertTrue(waiting.getCompleted())
        assertNoRenewalDialog()
    }

    /** 同一帧里两次激活（读屏双击、辅助服务）：界面还没来得及置灰。 */
    @Test
    fun twoActivationsBeforeTheScreenUpdatesReportOnce() {
        showShell()
        val waiting = ask()
        val agree = rule.onNodeWithTag(PRIVACY_AGREE_TAG).fetchSemanticsNode()
        val click = checkNotNull(agree.config[SemanticsActions.OnClick].action)
        rule.runOnUiThread { repeat(2) { click() } }
        settle()
        assertTrue(waiting.getCompleted())
        assertEquals(1, server.reports.size)
        assertEquals(1, accepted.size)
    }

    // ---------------------------------------------------------------- 不同意

    @Test
    fun refusingNeedsTheSecondNoticeAndBackIsNotARefusal() {
        showShell()
        openSettings()
        val waiting = ask()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        rule.onNodeWithText(SECOND_TITLE).assertIsDisplayed()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).assertDoesNotExist()
        rule.onNodeWithTag(PRIVACY_STILL_DISAGREE_TAG).assertIsDisplayed()

        pressBack()
        rule.onNodeWithText(RENEWAL_TITLE).assertIsDisplayed()
        rule.onNodeWithTag(PRIVACY_STILL_DISAGREE_TAG).assertDoesNotExist()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsEnabled()
        assertFalse(waiting.isCompleted)
        assertTrue("返回不算拒绝", declined.isEmpty())
        pressBack()
        rule.onNodeWithText(RENEWAL_TITLE).assertIsDisplayed()

        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        rule.onNodeWithTag(PRIVACY_STILL_DISAGREE_TAG).assertIsDisplayed()
        rule.mainClock.advanceTimeBy(SECOND_NOTICE_WAIT_MILLIS)
        rule.onNodeWithTag(PRIVACY_STILL_DISAGREE_TAG).performTouchInput {
            click()
            advanceEventTime(20)
            click()
        }
        settle()

        assertEquals("只回调一次", listOf(ACCOUNT), declined)
        assertFalse(waiting.getCompleted())
        assertTrue("没有上报", server.reports.isEmpty())
        assertNoRenewalDialog()
        assertEquals(PrivacyState.BASIC_MODE, privacy.conclusion)
        rule.onNodeWithTag(BASIC_MODE_PAGE_TAG).assertIsDisplayed()
        assertFalse("基本模式里不再问", ask().getCompleted())
    }

    @Test
    fun agreeingInTheSecondNoticeIsAnOrdinaryAgreement() {
        showShell()
        val waiting = ask()
        rule.onNodeWithText(ConsentRenewalServer.LAST_PARAGRAPH).assertIsDisplayed()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        assertTrue(waiting.getCompleted())
        assertEquals(1, server.reports.size)
        assertTrue(declined.isEmpty())
        assertNoRenewalDialog()
    }

    @Test
    fun aTextLoadedDuringTheSecondNoticeMustBeShownBeforeAgreement() {
        val articleArrived = CompletableDeferred<Unit>()
        server.override = {
            if (it.operationId == "getArticle") articleArrived.await()
            null
        }
        showShell()
        val waiting = ask()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsNotEnabled()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        rule.onNodeWithText(SECOND_TITLE).assertIsDisplayed()

        articleArrived.complete(Unit)
        settle()
        assertTrue(renewal.state.value is ConsentRenewalState.Ready)
        rule.onNodeWithText(ConsentRenewalServer.LAST_PARAGRAPH).assertDoesNotExist()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsEnabled().performClick()
        rule.onNodeWithText(SECOND_TITLE).assertDoesNotExist()
        rule.onNodeWithText(ConsentRenewalServer.LAST_PARAGRAPH).assertIsDisplayed()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsEnabled()
        assertTrue(server.reports.isEmpty())
        assertFalse(waiting.isCompleted)

        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        rule.onNodeWithText(SECOND_TITLE).assertIsDisplayed()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        assertEquals(1, server.reports.size)
        assertTrue(waiting.getCompleted())
    }

    @Test
    fun aQuickSecondRefusalDoesNotSkipTheNotice() {
        showShell()
        val waiting = ask()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText(SECOND_TITLE).assertIsDisplayed()
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithTag(PRIVACY_STILL_DISAGREE_TAG).performClick()
        rule.onNodeWithText(SECOND_TITLE).assertIsDisplayed()
        assertTrue(declined.isEmpty())
        assertFalse(waiting.isCompleted)

        rule.mainClock.advanceTimeBy(SECOND_NOTICE_WAIT_MILLIS)
        rule.onNodeWithTag(PRIVACY_STILL_DISAGREE_TAG).performClick()
        rule.mainClock.autoAdvance = true
        settle()
        assertEquals(listOf(ACCOUNT), declined)
        assertFalse(waiting.getCompleted())
        assertNoRenewalDialog()
    }

    @Test
    fun backAndTouchesOutsideDoNotCloseTheFirstLayer() {
        showShell()
        val waiting = ask()
        repeat(3) { pressBack() }
        touchOutside()
        dialog().assertIsDisplayed()
        rule.onNodeWithText(RENEWAL_TITLE).assertIsDisplayed()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).assertIsDisplayed()

        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        touchOutside()
        rule.onNodeWithText(SECOND_TITLE).assertIsDisplayed()

        assertFalse(waiting.isCompleted)
        assertTrue(declined.isEmpty())
        assertEquals(PrivacyState.CONSENTED, privacy.conclusion)
    }

    // ---------------------------------------------------------------- 首启弹窗、更新

    @Test
    fun theLaunchPromptComesFirst() {
        showShell(consentedVersion = "0")
        rule.onNodeWithTag(LAUNCH_PRIVACY_TAG).assertIsDisplayed()
        assertFalse("不等，照旧交回错误", ask().getCompleted())
        assertNoRenewalDialog()
        rule.onAllNodes(isDialog()).assertCountEquals(1)
        assertTrue(server.calls.isEmpty())

        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        rule.onNodeWithTag(LAUNCH_PRIVACY_TAG).assertDoesNotExist()
        ask()
        dialog().assertIsDisplayed()
    }

    @Test
    fun aForcedUpdateComesFirst() {
        showShell(updateResult = updateResult(min = "1.1.0"))
        rule.onNodeWithTag(FORCE_UPDATE_PAGE_TAG).assertIsDisplayed()
        assertFalse(ask().getCompleted())
        assertNoRenewalDialog()
        assertTrue(server.calls.isEmpty())
        assertTrue(declined.isEmpty())
    }

    @Test
    fun aForcedUpdateFoundWhileAskingReplacesTheDialog() {
        showShell()
        val waiting = ask()
        dialog().assertIsDisplayed()
        checkAnswer.complete(UpdateCheckOutcome.Success(updateResult(min = "1.1.0")))
        settle()
        rule.onNodeWithTag(FORCE_UPDATE_PAGE_TAG).assertIsDisplayed()
        assertNoRenewalDialog()
        assertFalse(waiting.getCompleted())
        assertTrue("不算拒绝", declined.isEmpty())
        assertEquals(PrivacyState.CONSENTED, privacy.conclusion)
    }

    /** 可关闭的更新提示让位，补完同意再出现；不同时有两层弹窗。 */
    @Test
    fun theOptionalUpdatePromptWaitsForTheDialog() {
        showShell(updateResult = updateResult(min = "1.0.0", recommended = "1.1.0"))
        rule.onNodeWithTag(UPDATE_PROMPT_TAG).assertIsDisplayed()
        ask()
        dialog().assertIsDisplayed()
        rule.onNodeWithTag(UPDATE_PROMPT_TAG).assertDoesNotExist()
        rule.onAllNodes(isDialog()).assertCountEquals(1)
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        assertNoRenewalDialog()
        rule.onNodeWithTag(UPDATE_PROMPT_TAG).assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 宿主进出

    @Test
    fun leavingTheScreenEndsTheWaitWithoutARefusalAndTheNextOneAsksAgain() {
        showShell()
        val waiting = ask()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        rule.runOnIdle { shown = false }
        settle()
        assertFalse(waiting.getCompleted())
        assertTrue(declined.isEmpty())
        assertEquals(PrivacyState.CONSENTED, privacy.conclusion)
        assertFalse("没有界面时不等", ask().getCompleted())

        rule.runOnIdle { shown = true }
        settle()
        assertNoRenewalDialog()
        val again = ask()
        rule.onNodeWithText(RENEWAL_TITLE).assertIsDisplayed()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        assertTrue(again.getCompleted())
        assertTrue(declined.isEmpty())
    }

    @Test
    fun rebuildingTheActivityNeitherHangsNorRefuses() {
        val restoration = StateRestorationTester(rule)
        wire("1", null)
        restoration.setContent { Shell() }
        settle()
        val waiting = ask()
        dialog().assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        settle()
        assertFalse(waiting.getCompleted())
        assertTrue(declined.isEmpty())
        assertNoRenewalDialog()
        ask()
        dialog().assertIsDisplayed()
    }

    /**
     * 两个界面先后重叠：主界面是 singleTop，别的 App 在自己的任务里用链接拉起时会有第二个实例；关掉再马上打开时，旧实例的销毁也在新实例显示之后。
     * 后离开的那个不能把还在显示的这个一起关掉。
     */
    @Test
    fun anOlderScreenLeavingDoesNotTurnTheDialogOffForTheOneStillShowing() {
        wire("1", null)
        var older by mutableStateOf(true)
        var newer by mutableStateOf(false)
        rule.setContent {
            if (older) ConsentRenewalHost(renewal, ConsentRenewalState.Hidden, web = null)
            if (newer) ConsentRenewalHost(renewal, ConsentRenewalState.Hidden, web = null)
        }
        rule.runOnIdle { newer = true }
        rule.runOnIdle { older = false }
        settle()
        assertTrue("还有界面在显示", rule.runOnIdle { renewal.enabled })
    }

    // ---------------------------------------------------------------- 失败与限流

    @Test
    fun aRateLimitedReportCanBeRetriedOnlyWhenTheTimeIsUp() {
        server.override = { if (it.operationId == ConsentRenewalServer.REPORT) ConsentRenewalServer.rateLimited(WAIT_MILLIS) else null }
        showShell()
        val waiting = ask()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        retryButton().assertIsNotEnabled().performTouchInput { click() }
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsNotEnabled()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).assertIsEnabled()

        rule.mainClock.advanceTimeBy(WAIT_MILLIS - MARGIN_MILLIS)
        retryButton().assertIsNotEnabled().performTouchInput { click() }
        assertEquals("没到时间不发", 1, server.reports.size)

        server.override = { null }
        rule.mainClock.advanceTimeBy(MARGIN_MILLIS * 2)
        retryButton().assertIsEnabled().performClick()
        settle()
        assertEquals(2, server.reports.size)
        assertTrue(waiting.getCompleted())
        assertNoRenewalDialog()
    }

    /** 去二次说明再回来，不能绕过或重新开始等待。 */
    @Test
    fun visitingTheSecondNoticeDoesNotRestartTheWait() {
        server.override = { ConsentRenewalServer.rateLimited(WAIT_MILLIS) }
        showShell()
        ask()
        retryButton().assertIsNotEnabled()
        rule.mainClock.advanceTimeBy(WAIT_MILLIS / 2)
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).performClick()
        pressBack()
        retryButton().assertIsNotEnabled()
        rule.mainClock.advanceTimeBy(WAIT_MILLIS / 2 + MARGIN_MILLIS)
        retryButton().assertIsEnabled()
    }

    @Test
    fun aTextThatCannotBeFetchedCanBeRetriedOrRefusedButNotAgreedTo() {
        server.override = { ConsentRenewalServer.OFFLINE }
        showShell()
        val waiting = ask()
        dialog().assertIsDisplayed()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsNotEnabled()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).assertIsEnabled()
        server.override = { null }
        retryButton().assertIsEnabled().performClick()
        settle()
        rule.onNodeWithText(ConsentRenewalServer.LAST_PARAGRAPH).assertIsDisplayed()
        rule.onNodeWithTag(CONSENT_RENEWAL_RETRY_TAG).assertDoesNotExist()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsEnabled()
        assertFalse(waiting.isCompleted)
    }

    @Test
    fun aVersionPublishedWhileReadingHasToBeReadBeforeAgreeing() {
        showShell()
        val waiting = ask()
        server.version = 4
        server.body = articleJson(paragraphJson("第四版正文"))
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        assertTrue("没看过的不上报", server.reports.isEmpty())
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsNotEnabled()
        retryButton().performClick()
        settle()
        rule.onNodeWithText("第四版正文").assertIsDisplayed()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).performClick()
        settle()
        assertTrue(waiting.getCompleted())
        assertEquals(listOf(ACCOUNT to 4), accepted)
    }

    // ---------------------------------------------------------------- 接线与工具

    private fun now(): Long = START_MILLIS + rule.mainClock.currentTime

    private fun updateResult(
        min: String,
        recommended: String = min,
    ) = UpdateCheckResult(
        minSupported = min,
        recommended = recommended,
        latest = "1.2.0",
        defaultStore = "huawei",
        stores = listOf(UpdateStoreListing("huawei", "1.2.0")),
    )

    /** 接线同 AppModule：隐私冷启动 → 强更冷启动 → Router 订阅两者；补同意跟着隐私结论走。[cached] 是上一次进程留下的更新结论。 */
    private fun wire(
        consentedVersion: String,
        cached: UpdateCheckResult?,
    ) {
        val gate =
            PrivacyGate(MemoryPrivacyStore(consentedVersion), clock = ::now, bundledPolicyVersion = "1").apply {
                withdrawalCleanup = {}
                retryScheduler = RetryScheduler { _, _ -> }
            }
        privacy = AppPrivacy(gate, environmentSettled = { true }, clock = ::now).also { it.coldStart() }
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val store = MemoryUpdateStore()
        val updateGate =
            UpdateGate(store, clock = ::now, appVersion = "1.0.0", platform = "android", channel = "official", installSource = null)
        if (cached != null) {
            updateGate.apply(cached, now())
            checkAnswer.complete(UpdateCheckOutcome.Success(cached))
        }
        update =
            AppUpdate(
                gate = updateGate,
                store = store,
                checker = { checkAnswer.await() },
                stores = NoStores,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                canCheck = { privacy.conclusion == PrivacyState.CONSENTED },
                clock = ::now,
            )
        privacy.onConclusionChanged { update.onCheckAllowedChanged() }
        update.coldStart()
        routing =
            AppRouting(
                context,
                environment,
                clock = ::now,
                initialPrivacy = privacy.conclusion,
                privacyHooks =
                    RoutingPrivacyHooks(
                        promptShowing = { privacy.promptShowing },
                        credentialsReadable = { privacy.credentialAccess.readable() },
                    ),
                initialUpdate = update.routerUpdate,
            )
        update.onRouterUpdate { routing.update.value = it }
        privacy.onConclusionChanged { routing.privacy.value = it }
        privacy.onConsentEvent(routing::onConsentEvent)
        privacy.onConclusionChanged { renewal.onSessionChanged() }
    }

    private fun showShell(
        consentedVersion: String = "1",
        updateResult: UpdateCheckResult? = null,
    ) {
        wire(consentedVersion, updateResult)
        rule.setContent { if (shown) Shell() }
        settle()
    }

    @Composable
    private fun Shell() {
        navController = rememberNavController()
        AppShell(
            routing = routing,
            privacy = privacy,
            homeContent = {
                var taps by rememberSaveable { mutableIntStateOf(0) }
                Box(Modifier.fillMaxSize().testTag(HOME_TAG).clickable { taps += 1 }) { Text("$taps") }
            },
            navController = navController,
            update = update,
            consentRenewal = renewal,
        )
    }

    /** 一次被 10004 拦下、正在等用户的请求。 */
    private fun ask(): Deferred<Boolean> {
        val demand = ConsentDemand(ACCOUNT, loginEpoch = 1, epochs = CallEpochs(0, 0), startedAtMillis = now() + 1)
        return rule.runOnIdle { scope.async { renewal.awaitConsent(demand) } }.also { settle() }
    }

    private fun settle() {
        repeat(3) { rule.waitForIdle() }
    }

    private fun openSettings() {
        rule.runOnIdle { routing.router.open(RouteRequest("Settings", JsonObject(emptyMap()), RouteSource.IN_APP)) }
        rule.onNodeWithTag(ROUTE_PAGE_TAG_PREFIX + "Settings").assertIsDisplayed()
    }

    private fun backStack() = rule.runOnIdle { navController.currentBackStack.value.map { it.id } }

    private fun dialog() = rule.onNodeWithTag(CONSENT_RENEWAL_TAG)

    private fun retryButton() = rule.onNodeWithTag(CONSENT_RENEWAL_RETRY_TAG)

    private fun assertNoRenewalDialog() = dialog().assertDoesNotExist()

    private fun pressBack() {
        settle()
        rule.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        settle()
    }

    /** 弹窗窗口接走全部触摸与按键：没有「不拦截」类的标志，点弹窗外也只交给它自己。 */
    private fun assertUnderlyingPageUnreachable() {
        rule.runOnIdle {
            val dialog = ShadowDialog.getLatestDialog()
            assertTrue(dialog.isShowing)
            val passThrough =
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            assertEquals(0, checkNotNull(dialog.window).attributes.flags and passThrough)
        }
    }

    private fun touchOutside() {
        rule.runOnUiThread {
            val dialog = ShadowDialog.getLatestDialog()
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_OUTSIDE).forEach { action ->
                val event = MotionEvent.obtain(0L, 10L, action, OUTSIDE, OUTSIDE, 0)
                dialog.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        settle()
    }

    private companion object {
        const val ACCOUNT = "account-A"
        const val HOME_TAG = "test_home"
        const val SECOND_TITLE = "温馨提示"
        const val SECOND_NOTICE_WAIT_MILLIS = 500L
        const val START_MILLIS = 1_800_000_000_000L
        const val WAIT_MILLIS = 7_000L
        const val MARGIN_MILLIS = 200L
        const val OUTSIDE = -40f
    }
}
