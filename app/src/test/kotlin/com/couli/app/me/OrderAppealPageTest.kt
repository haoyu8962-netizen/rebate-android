package com.couli.app.me

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.RouteDestination
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.SKELETON_DELAY_MILLIS
import com.couli.core.designsystem.SKELETON_MIN_STAY_MILLIS
import com.couli.core.me.MeLocalStore
import com.couli.core.me.OrderAppeal
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.ReplayMode
import com.couli.core.orders.OrderDraftTexts
import com.couli.feature.me.AppealConfig
import com.couli.feature.me.AppealScreen
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import com.couli.feature.me.MeTags
import com.couli.feature.me.OrderAppealStatusIcon
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 订单申诉页（BR-ID-36；design/specs/app-appeal-order.md）：路由参数 → 真实 AppealScreen → 真实执行器，订单文案由 App 层按订单页同一套给；
 * 只替换传输层与环境出口（[RiskVisualApi]、[RiskVisualEnv]）。没带 order_id 的账户申诉由 RiskVisualAppealTest 等原有用例管，这里只核对没走岔。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions", "LargeClass") // 逐条验收
class OrderAppealPageTest {
    @get:Rule val rule = createComposeRule()

    private val env = RiskVisualEnv()
    private val api = RiskVisualApi()
    private val service = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val keys = mutableListOf<String>()
    private var leave: () -> Unit = {}
    private var shown by mutableStateOf(true)

    @After fun tearDown() {
        rule.runOnUiThread {
            api.hold?.complete(Unit)
            service.cancel()
        }
    }

    private fun launch(
        params: String = """{"order_id":"$ORDER"}""",
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val deps =
            MeDeps(
                api,
                env,
                MeGates(service, clock = { NOW }),
                AppMeTexts,
                MeLocalStore(ApplicationProvider.getApplicationContext<Context>()).also { it.clearAll() },
                clock = { NOW },
                newKey = { "key-${keys.size + 1}".also { keys += it } },
                service = service,
            )
        val page = RouteDestination("Appeal", params, readonly = false)
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                CouliTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) {
                        if (shown) AppealScreen(AppealConfig(deps, {}, { leave = it }, appealOrderId(page), ::orderAppealLabels))
                    }
                }
            }
        }
        settle()
    }

    private fun settle() {
        repeat(ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    private fun answer(
        order: String = order(),
        vararg appeals: String,
    ) {
        api.answers[GET_ORDER] = ok(order)
        api.answers[RiskVisualApi.LIST_APPEALS] = ok(list(*appeals))
    }

    private fun has(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun shows(text: String): Boolean {
        val nodes = rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true)
        return nodes.fetchSemanticsNodes().isNotEmpty()
    }

    private fun editable() =
        rule.onNode(
            hasSetTextAction() and (hasTestTag(MeTags.APPEAL_INPUT) or hasAnyAncestor(hasTestTag(MeTags.APPEAL_INPUT))),
            useUnmergedTree = true,
        )

    private fun input(text: String) {
        editable().performTextReplacement(text)
        settle()
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        settle()
    }

    /** 渲染时那份点击回调：连点与旧画面重放都用它。 */
    private fun clickAction(tag: String): () -> Unit {
        val action = rule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.OnClick]
        return { action.action?.invoke() }
    }

    private fun submits(): List<ApiCall> = api.calls.filter { it.operationId == RiskVisualApi.SUBMIT }

    private fun assertForm(what: String) = assertTrue("$what：提交态", has(MeTags.APPEAL_INPUT) && has(MeTags.APPEAL_SUBMIT))

    private fun assertNoForm(what: String) = assertFalse("$what：不出提交", has(MeTags.APPEAL_INPUT) || has(MeTags.APPEAL_SUBMIT))

    /** 只影响这一笔订单：账户申诉的几个去处与处理时限都不出现。 */
    private fun assertNoAccountActions() {
        listOf("去钱包", "开始使用", "注销", "退出登录", "工作日", "小时内").forEach { assertFalse(it, shows(it)) }
    }

    // ---------------------------------------------------------------- 入口

    @Test fun routeParamDecidesOrderOrAccount() {
        fun id(params: String) = appealOrderId(RouteDestination("Appeal", params, readonly = false))
        assertEquals(ORDER, id("""{"order_id":"$ORDER"}"""))
        listOf("{}", """{"order_id":""}""", """{"order_id":12}""", """{"order_id":null}""", "").forEach { assertNull(it, id(it)) }
    }

    @Test fun withoutAnOrderItIsTheAccountAppeal() {
        api.answers[RiskVisualApi.GET_ME] = RiskVisualFixtures.ok(RiskVisualFixtures.me("risk_frozen"))
        // 有订单申诉在处理中，不影响账户申诉的提交
        api.answers[RiskVisualApi.LIST_APPEALS] = ok(list(appeal("a")))
        api.answers[RiskVisualApi.SUBMIT] = ok(appeal("new", type = "account"))
        launch("{}")
        assertEquals("账户申诉不取订单", 0, api.count(GET_ORDER))
        input(" 请核查 ")
        tap(MeTags.APPEAL_SUBMIT)
        assertEquals(Json.parseToJsonElement("""{"target_type":"account","content":"请核查"}"""), body(submits().single()))
    }

    // ---------------------------------------------------------------- 提交

    @Test fun submitSendsThisOrderAndTurnsIntoProgress() {
        answer()
        launch()
        assertEquals("不看账户的风险状态", 0, api.count(RiskVisualApi.GET_ME))
        assertForm("没有申诉")
        listOf("订单号", ORDER_NO, "订单", OrderDraftTexts.text("order_reason.BLACKLIST.title"), DESC).forEach { assertTrue(it, shows(it)) }
        assertNoAccountActions()
        rule.onNodeWithTag(MeTags.APPEAL_SUBMIT).assertIsNotEnabled()
        input("  \n ")
        rule.onNodeWithTag(MeTags.APPEAL_SUBMIT).assertIsNotEnabled()
        input(" \n请核查这笔订单 ")
        api.answers[RiskVisualApi.SUBMIT] = ok(appeal("new", content = "请核查这笔订单"))
        tap(MeTags.APPEAL_SUBMIT)
        val expected = """{"target_type":"order","target_id":"$ORDER","content":"请核查这笔订单"}"""
        assertEquals(Json.parseToJsonElement(expected), body(submits().single()))
        assertTrue(has(MeTags.APPEAL_PROGRESS))
        assertNoForm("提交成功")
        assertTrue("申诉内容", shows("请核查这笔订单"))
        assertNoAccountActions()
    }

    @Test fun repeatedClicksSendOnceAndEachClickHasItsOwnKey() {
        answer()
        launch()
        input("请核查")
        val held = CompletableDeferred<Unit>().also { api.hold = it }
        api.once(RiskVisualApi.SUBMIT, ApiResult.TransportFailure("disconnect", null, null, false))
        val click = clickAction(MeTags.APPEAL_SUBMIT)
        rule.runOnUiThread { repeat(3) { click() } }
        settle()
        assertEquals("连点只发一次", 1, submits().size)
        rule.runOnUiThread { held.complete(Unit) }
        settle()
        assertForm("结果未知，留在表单")
        assertTrue("说明还在", shows("请核查"))
        assertEquals("不自动重发", 1, submits().size)
        api.answers[RiskVisualApi.SUBMIT] = ok(appeal("new"))
        tap(MeTags.APPEAL_SUBMIT)
        assertEquals(2, submits().size)
        assertNotEquals("再点是新的幂等键", submits()[0].idempotencyKey, submits()[1].idempotencyKey)
    }

    // ---------------------------------------------------------------- 找这笔订单的申诉

    @Test fun processingAppealOpensProgressDirectly() {
        answer(order(pending = true), appeal("a", content = "之前写的说明"))
        launch()
        assertTrue(has(MeTags.APPEAL_PROGRESS) && shows("之前写的说明"))
        assertNoForm("处理中")
        assertTrue(shows(text("appeal.progress.no_repeat")))
        assertNoAccountActions()
        tap(MeTags.APPEAL_CS)
        assertEquals(listOf("Appeal"), env.cs)
    }

    @Test fun appealsOfOthersDoNotCount() {
        answer(order(), appeal("b", order = "ord-b"), appeal("account", type = "account"))
        launch()
        assertForm("只有别的申诉")
    }

    @Test fun appealOnTheSecondPageIsFound() {
        api.answers[GET_ORDER] = ok(order())
        api.once(RiskVisualApi.LIST_APPEALS, ok(list(appeal("b", order = "ord-b"), next = "c 2")))
        api.once(RiskVisualApi.LIST_APPEALS, ok(list(appeal("a", "upheld"))))
        launch()
        assertTrue(has(MeTags.APPEAL_RESULT))
        assertEquals(listOf(null, "cursor=c%202"), api.calls.filter { it.operationId == RiskVisualApi.LIST_APPEALS }.map { it.query })
    }

    @Test fun failedSecondPageIsALoadFailureNotAForm() {
        api.answers[GET_ORDER] = ok(order())
        api.once(RiskVisualApi.LIST_APPEALS, ok(list(next = "c2")))
        api.once(RiskVisualApi.LIST_APPEALS, failure(50001))
        launch()
        assertTrue(has(MeTags.APPEAL_LOAD_ERROR))
        assertNoForm("第 2 页失败")
    }

    private fun failsToLoad(
        answer: ApiResult,
        title: String,
        message: String,
    ) {
        answer()
        api.answers[GET_ORDER] = answer
        launch()
        assertTrue(has(MeTags.APPEAL_LOAD_ERROR))
        rule.onNodeWithText(title).assertExists()
        rule.onNodeWithText(message).assertExists()
        rule.onNodeWithText(text("state.retry")).assertIsEnabled()
        assertNoForm(title)
    }

    private fun transport(kind: String) = ApiResult.TransportFailure(kind, null, null, pendingKeyUnknown = false)

    @Test fun offlineSaysThereIsNoNetwork() = failsToLoad(transport("disconnect"), text("net.unavailable"), text("net.unavailable.desc"))

    @Test fun timeoutIsNotCalledOffline() = failsToLoad(transport("timeout"), text("state.load_failed.title"), text("state.timeout"))

    @Test fun anUnreadableAnswerSaysItDidNotLoad() = failsToLoad(ok("{}"), text("state.load_failed.title"), text("state.load_failed.desc"))

    @Test fun anErrorCodeUsesItsOwnSentence() {
        answer()
        api.answers[GET_ORDER] = failure(50401)
        launch()
        rule.onNodeWithText(text("state.load_failed.title")).assertExists()
        val sentence = text("error.50401").replace("{trace6}", "050401")
        assertTrue(sentence, shows(sentence))
    }

    @Test fun retryAfterAFailureOpensTheForm() {
        failsToLoad(transport("timeout"), text("state.load_failed.title"), text("state.timeout"))
        answer()
        rule.onNodeWithText(text("state.retry")).performClick()
        settle()
        assertForm("重试读到了")
    }

    /** 页面还在、请求却被静默作废：不停在骨架，给提示和【重试】。 */
    @Test fun aSilentlyDroppedOrderCanBeRetried() {
        failsToLoad(DROPPED, text("state.load_failed.title"), text("me.unfinished"))
        answer()
        rule.onNodeWithText(text("state.retry")).performClick()
        settle()
        assertForm("重试读到了")
    }

    @Test fun aSilentlyDroppedListCanBeRetried() {
        answer()
        api.once(RiskVisualApi.LIST_APPEALS, DROPPED)
        launch()
        assertTrue(has(MeTags.APPEAL_LOAD_ERROR) && shows(text("me.unfinished")))
        assertNoForm("申诉记录没读到")
        rule.onNodeWithText(text("state.retry")).performClick()
        settle()
        assertForm("重试读到了")
    }

    private fun loadingSpoken() = rule.onAllNodes(spokenContains(text("state.loading"))).fetchSemanticsNodes().size

    @Test fun aSlowOrderShowsASkeletonThatOnlyReadsLoading() {
        rule.mainClock.autoAdvance = false
        answer()
        api.hold = CompletableDeferred()
        api.holdOp = GET_ORDER
        launch()
        rule.mainClock.advanceTimeBy(SKELETON_DELAY_MILLIS / 2)
        assertEquals("刚开始等先留空", 0, loadingSpoken())
        rule.mainClock.advanceTimeBy(SKELETON_DELAY_MILLIS)
        assertEquals("骨架只读一次", 1, loadingSpoken())
        assertFalse("画面上没有这几个字", shows(text("state.loading")))
        assertNoForm("还没读到")
        rule.onRoot().captureRoboImage("src/test/snapshots/order-appeal-v/loading-light.png")
        rule.runOnUiThread { api.hold?.complete(Unit) }
        settle()
        rule.mainClock.advanceTimeBy(SKELETON_MIN_STAY_MILLIS * 3)
        assertEquals(0, loadingSpoken())
        assertForm("读到后")
    }

    @Test fun timeoutSnapshot() {
        failsToLoad(transport("timeout"), text("state.load_failed.title"), text("state.timeout"))
        rule.onRoot().captureRoboImage("src/test/snapshots/order-appeal-v/load-timeout-light.png")
    }

    @Test fun searchStopsAtTheLimitAndFallsBackToTheOrder() {
        api.answers[GET_ORDER] = ok(order(pending = true))
        api.answers[RiskVisualApi.LIST_APPEALS] = ok(list(next = "more"))
        launch()
        assertEquals(OrderAppeal.MAX_PAGES, api.count(RiskVisualApi.LIST_APPEALS))
        assertTrue(has(MeTags.APPEAL_PROGRESS))
        assertNoForm("到上限仍没找到，订单标着申诉中")
    }

    @Test fun pendingOrderWithoutARecordIsInProgress() {
        answer(order(pending = true))
        launch()
        assertTrue(has(MeTags.APPEAL_PROGRESS))
        assertNoForm("订单标着申诉中")
    }

    // ---------------------------------------------------------------- 结果

    @Test fun resubmitIsShownOnlyWhenTheServerAllows() {
        answer(order(), appeal("a", "upheld", extra = ",\"can_resubmit\":true"))
        launch()
        assertTrue(has(MeTags.APPEAL_RESULT) && has(MeTags.APPEAL_AGAIN))
        assertTrue(shows(text("appeal.result.upheld")))
        assertNoForm("维持结果")
        assertNoAccountActions()
        tap(MeTags.APPEAL_AGAIN)
        assertForm("再次申诉")
    }

    @Test fun resubmitIsHiddenWhenFalse() {
        answer(order(), appeal("a", "upheld", extra = ",\"can_resubmit\":false"))
        launch()
        assertTrue(has(MeTags.APPEAL_RESULT))
        assertFalse(has(MeTags.APPEAL_AGAIN) || shows(text("appeal.result.next.resubmit")))
    }

    @Test fun resubmitIsHiddenWhenTheFieldIsMissing() {
        answer(order(), appeal("a", "upheld"))
        launch()
        assertTrue(has(MeTags.APPEAL_RESULT))
        assertFalse(has(MeTags.APPEAL_AGAIN) || shows(text("appeal.result.next.resubmit")))
    }

    @Test fun passedAppealHasNoWayToAppealAgain() {
        answer(order(), appeal("a", "revoked", extra = ",\"can_resubmit\":true"))
        launch()
        assertTrue(has(MeTags.APPEAL_RESULT) && shows(text("appeal.result.passed")))
        assertFalse(has(MeTags.APPEAL_AGAIN))
        assertNoAccountActions()
    }

    // ---------------------------------------------------------------- 提交失败

    @Test fun usedUpHidesTheFormAndResubmit() {
        answer(order(), appeal("a", "upheld", extra = ",\"can_resubmit\":true"))
        launch()
        tap(MeTags.APPEAL_AGAIN)
        input("再核查一次")
        api.answers[RiskVisualApi.SUBMIT] = failure(30418)
        tap(MeTags.APPEAL_SUBMIT)
        assertTrue("回到维持结果并说明原因", has(MeTags.APPEAL_RESULT) && shows(text("error.30418")))
        assertNoForm("30418")
        assertFalse(has(MeTags.APPEAL_AGAIN) || shows(text("appeal.result.next.resubmit")))
    }

    @Test fun usedUpOnTheFirstFormAlsoCloses() {
        answer()
        launch()
        input("请核查")
        api.answers[RiskVisualApi.SUBMIT] = failure(30418)
        tap(MeTags.APPEAL_SUBMIT)
        assertTrue(shows(text("error.30418")) && shows(ORDER_NO))
        assertNoForm("30418")
    }

    @Test fun orderGoneOnSubmitCloses() {
        answer()
        launch()
        input("请核查")
        api.answers[RiskVisualApi.SUBMIT] = failure(30701)
        tap(MeTags.APPEAL_SUBMIT)
        assertTrue(shows(text("error.30701")))
        assertNoForm("30701")
    }

    @Test fun orderGoneOnLoadHasNoFormAndNoRetry() {
        answer()
        api.answers[GET_ORDER] = failure(30701)
        launch()
        assertTrue(shows(text("error.30701")))
        assertNoForm("30701")
        assertFalse(shows(text("state.retry")))
        assertEquals("订单取不到就不再取列表", 0, api.count(RiskVisualApi.LIST_APPEALS))
    }

    @Test fun invalidContentIsMarkedAtTheField() {
        answer()
        launch()
        input("请核查")
        api.answers[RiskVisualApi.SUBMIT] = failure(20001)
        tap(MeTags.APPEAL_SUBMIT)
        assertForm("20001")
        assertTrue("在输入框旁提示，说明还在", has(MeTags.APPEAL_ERROR) && shows(text("error.20001")) && shows("请核查"))
        input("改一下")
        assertFalse("改了就收起提示", has(MeTags.APPEAL_ERROR))
    }

    @Test fun rateLimitDisablesTheButton() {
        answer()
        launch()
        input("请核查")
        api.answers[RiskVisualApi.SUBMIT] = failure(42901)
        val click = clickAction(MeTags.APPEAL_SUBMIT)
        tap(MeTags.APPEAL_SUBMIT)
        assertTrue(shows(text("error.42901")) && shows("请核查"))
        rule.onNodeWithTag(MeTags.APPEAL_SUBMIT).assertIsNotEnabled()
        rule.runOnUiThread { click() }
        settle()
        assertEquals("禁用期内旧回调也不发", 1, submits().size)
    }

    @Test fun forcedUpdateGoesToTheUpdateFlow() {
        answer()
        launch()
        input("请核查")
        api.answers[RiskVisualApi.SUBMIT] = failure(10405)
        tap(MeTags.APPEAL_SUBMIT)
        assertEquals(1, env.forceUpdates)
        assertForm("交给强更页")
        rule.onNodeWithTag(MeTags.APPEAL_SUBMIT).assertIsEnabled()
    }

    // ---------------------------------------------------------------- 换账号与离开

    @Test fun switchingAccountClearsTheDraftAndDropsTheOldResponse() {
        answer()
        launch()
        input("旧账号写的说明")
        val held = CompletableDeferred<Unit>().also { api.hold = it }
        api.once(RiskVisualApi.SUBMIT, ok(appeal("old", content = "旧账号写的说明")))
        tap(MeTags.APPEAL_SUBMIT)
        rule.runOnUiThread { env.identityFlow.value = RiskVisualEnv.member(RiskVisualEnv.ACCOUNT_B, epoch = 2) }
        settle()
        assertForm("新账号自己的提交态")
        assertFalse("草稿清空", shows("旧账号写的说明"))
        assertEquals("按新账号重新读取", RiskVisualEnv.ACCOUNT_B, api.calls.last { it.operationId == GET_ORDER }.expectedAccount)
        rule.runOnUiThread { held.complete(Unit) }
        settle()
        assertForm("旧响应不落到新账号")
        assertFalse(has(MeTags.APPEAL_PROGRESS) || shows("旧账号写的说明"))
    }

    @Test fun lateRateLimitOfTheOldAccountDoesNotBlockTheNewOne() {
        answer()
        launch()
        input("旧账号写的说明")
        val held = CompletableDeferred<Unit>().also { api.hold = it }
        api.once(RiskVisualApi.SUBMIT, failure(42901))
        tap(MeTags.APPEAL_SUBMIT)
        rule.runOnUiThread { env.identityFlow.value = RiskVisualEnv.member(RiskVisualEnv.ACCOUNT_B, epoch = 2) }
        settle()
        rule.runOnUiThread { held.complete(Unit) }
        settle()
        input("新账号写的说明")
        rule.onNodeWithTag(MeTags.APPEAL_SUBMIT).assertIsEnabled()
        assertFalse(has(MeTags.APPEAL_ERROR))
    }

    @Test fun leavingKeepsTheRequestAndDoesNotTouchThePage() {
        answer()
        launch()
        input("请核查")
        val held = CompletableDeferred<Unit>().also { api.hold = it }
        api.once(RiskVisualApi.SUBMIT, failure(10405))
        tap(MeTags.APPEAL_SUBMIT)
        val sent = submits().single()
        rule.runOnUiThread {
            leave()
            shown = false
        }
        settle()
        assertTrue("已发出的提交仍有效", sent.ownership?.stillOwned?.invoke() == true)
        rule.runOnUiThread { held.complete(Unit) }
        settle()
        assertEquals("强更不因离开而丢", 1, env.forceUpdates)
        assertEquals(1, submits().size)
    }

    // ---------------------------------------------------------------- 当前状态的图标（与订单详情同一份映射）

    @Test fun statusIconFollowsTheOrderStatus() {
        fun icon(status: String) = orderAppealLabels(Json.parseToJsonElement(order(status = status)) as JsonObject).statusIcon
        assertEquals(OrderAppealStatusIcon.INFO, icon("INVALID"))
        assertEquals(OrderAppealStatusIcon.WARNING, icon("CLAWED_BACK"))
        assertEquals(OrderAppealStatusIcon.CHECK, icon("CREDITED"))
        assertEquals(OrderAppealStatusIcon.CLOCK, icon("REVIEWING"))
        assertEquals(OrderAppealStatusIcon.INFO, icon("FUTURE_STATUS"))
    }

    @Test fun invalidFormSnapshot() = snapshot("form-invalid-light", order())

    @Test fun clawedFormSnapshot() = snapshot("form-clawed-dark", order(status = "CLAWED_BACK"), dark = true)

    @Test fun clawedLargeTextSnapshot() = snapshot("form-clawed-font200", order(status = "CLAWED_BACK"), fontScale = 2f)

    private fun snapshot(
        name: String,
        order: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        answer(order)
        launch(dark = dark, fontScale = fontScale)
        assertForm(name)
        rule.onRoot().captureRoboImage("src/test/snapshots/order-appeal-v/$name.png")
    }

    // ---------------------------------------------------------------- 深色与 200% 字号（图写到 build/，不作基准）

    @Test fun darkAndLargeTextForm() {
        answer()
        launch(dark = true, fontScale = 2f)
        assertForm("深色 200%")
        assertLaidOut("order-appeal-form-dark-200", MeTags.APPEAL_SUBMIT)
    }

    @Test fun darkProgress() {
        answer(order(pending = true), appeal("a"))
        launch(dark = true)
        assertLaidOut("order-appeal-progress-dark")
    }

    @Test fun largeTextResult() {
        answer(order(), appeal("a", "upheld", extra = ",\"can_resubmit\":true"))
        launch(fontScale = 2f)
        assertLaidOut("order-appeal-upheld-200", MeTags.APPEAL_AGAIN)
    }

    @Test fun lightForm() {
        answer()
        launch()
        assertLaidOut("order-appeal-form-light", MeTags.APPEAL_SUBMIT)
    }

    private fun assertLaidOut(
        name: String,
        button: String? = null,
    ) {
        val root = rule.onAllNodes(isRoot()).fetchSemanticsNodes().first()
        val view = (root.root as ViewRootForTest).view
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(image)) }
        val file = File("build/outputs/order-appeal/$name.png").also { it.parentFile?.mkdirs() }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        button?.let {
            val bounds = rule.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot
            assertTrue("$name：按钮在屏内", bounds.left >= 0f && bounds.right <= view.width && bounds.bottom <= view.height)
            assertTrue("$name：触达区不小于 48dp", bounds.height >= MIN_TOUCH * view.resources.displayMetrics.density)
        }
    }

    private companion object {
        const val ROUNDS = 4
        val DROPPED: ApiResult = ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED)
        const val MIN_TOUCH = 48
        const val NOW = 1_760_000_000_000L
        const val ORDER = "ord-a"
        const val ORDER_NO = "3768888888888888888"
        const val GET_ORDER = "getOrder"
        val DESC: String get() = text("appeal.form.desc.order")

        fun text(key: String): String = AppMeTexts.text(key)

        fun body(call: ApiCall): JsonObject = Json.parseToJsonElement(call.body.orEmpty()) as JsonObject

        fun ok(data: String): ApiResult = ApiResult.Success(Json.parseToJsonElement(data), "trace-000123", null)

        fun failure(code: Int): ApiResult {
            val kind =
                when (code) {
                    42901 -> ErrorEffectKind.DISABLE_BUTTON
                    10405 -> ErrorEffectKind.FORCE_UPDATE
                    else -> ErrorEffectKind.GENERIC_ERROR
                }
            val effect = ErrorEffect(code, kind, ReplayMode.NONE, false, disableMillis = if (code == 42901) 30_000L else null)
            return ApiResult.Failure(code, "", JsonObject(emptyMap()), "trace-000$code", effect, null)
        }

        fun list(
            vararg items: String,
            next: String? = null,
        ): String = """{"items":[${items.joinToString(",")}],"next_cursor":${next?.let { "\"$it\"" } ?: "null"}}"""

        @Suppress("LongParameterList") // 契约字段逐项给
        fun appeal(
            id: String,
            status: String = "processing",
            type: String = "order",
            order: String = ORDER,
            content: String = "请核查",
            extra: String = "",
        ): String =
            """{"appeal_id":"$id","target_type":"$type","target_id":${if (type == "order") "\"$order\"" else "null"},""" +
                """"status":"$status","content":"$content","created_at":"2026-10-05T09:30:00+08:00",""" +
                """"closed_at":${if (status == "processing") "null" else "\"2026-10-06T10:00:00+08:00\""}$extra}"""

        fun order(
            pending: Boolean = false,
            status: String = "INVALID",
        ): String =
            """{"order_id":"$ORDER","platform":"taobao","title":"测试剃须刀","image_url":null,"pay_amount_fen":19900,"quantity":1,""" +
                """"order_no":"$ORDER_NO","display_status":"$status","reason":"BLACKLIST","est_rebate_fen":0,""" +
                """"paid_at":"2026-10-01T10:00:00+08:00","is_other_product":false,"product_key":null,"reason_action":["APPEAL"],""" +
                """"timeline":[],"expected_credit_period":null,"credit_overdue":false,"actual_fen":null,"clawback_fen":null,""" +
                """"appeal_pending":$pending,"is_price_compare":false}"""
    }
}
