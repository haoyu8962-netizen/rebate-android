package com.couli.feature.orders

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.core.orders.OrderAppealLookup
import com.couli.core.orders.OrderAppealRecord
import com.couli.core.orders.OrderAppealResult
import com.couli.core.orders.OrderDetail
import com.couli.core.orders.OrderDraftTexts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 订单详情与申诉页的往返（design/specs/app-order-detail.md §4「从申诉页返回」；BR-ID-36）：走真实页面与真实生命周期事件，只替换传输层与环境出口。
 * 去申诉、查看申诉进度带这笔订单的 order_id；回来只重取一次 getOrder，失败时原内容还在。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class OrderAppealReturnTest {
    @get:Rule val rule = createComposeRule()

    private class Session : OrderEnv {
        var epoch = 1L
        var user = "user-a"
        var forced = 0
        val opened = mutableListOf<Pair<String, JsonObject>>()
        val loaded = mutableListOf<OrderDetail>()

        /** 给了就照 App 的做法用页面交来的 send 查一次申诉，再按它给结论。 */
        var lookup: ((ApiResult) -> OrderAppealLookup)? = null

        override suspend fun latestAppeal(
            orderId: String,
            send: suspend (ApiCall) -> ApiResult,
        ): OrderAppealLookup = lookup?.invoke(send(ApiCall("listAppeals"))) ?: OrderAppealLookup.Unknown

        override fun loggedIn() = true

        override fun sessionEpoch() = epoch

        override fun account() = user

        override fun helpLinks(): JsonObject? = null

        override fun copy(text: String) = true

        override fun open(
            route: String,
            params: JsonObject,
        ) {
            opened += route to params
        }

        override fun forceUpdate() {
            forced += 1
        }

        override fun onDetailLoaded(detail: OrderDetail) {
            loaded += detail
        }
    }

    private class Sends : PageApi {
        val calls = mutableListOf<ApiCall>()
        var answer: ApiResult = ok(detail())
        var hold: CompletableDeferred<Unit>? = null
        var appeals: ApiResult = ApiResult.Success(JsonObject(emptyMap()), "trace-000123", null)
        var appealHold: CompletableDeferred<Unit>? = null

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            if (call.operationId == "listAppeals") {
                val found = appeals
                appealHold?.await()
                return found
            }
            // 先取这次的回答再挂起：换账号之后才放行的是旧账号的响应
            val result = answer
            hold?.await()
            return result
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private val session = Session()
    private val sends = Sends()
    private val owner = Owner()
    private var sessionChanged: () -> Unit = {}

    private fun launch(first: String = detail()) {
        sends.answer = ok(first)
        owner.registry.currentState = Lifecycle.State.RESUMED
        val config =
            OrderDetailConfig(
                sends,
                session,
                OrderDraftTexts,
                cache = null,
                mask = null,
                orderId = ORDER,
                onBack = {},
                clock = { NOW },
                bindSession = { sessionChanged = it },
            )
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { CouliTheme { OrderDetailScreen(config) } }
        }
        settle()
        assertEquals("进页取一次", 1, orders())
    }

    private fun orders() = sends.calls.count { it.operationId == OrderDetailController.GET_OPERATION }

    private fun lookups() = sends.calls.count { it.operationId == "listAppeals" }

    private fun settle() {
        repeat(ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performScrollTo().performClick()
        settle()
    }

    private fun openAppeal() = tap(OrderTags.DETAIL_ACTION_PREFIX + "appeal")

    /** 被别的页面盖住再回来（或退到后台再回前台：本页收到的事件相同）。 */
    private fun leaveAndReturn() {
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        settle()
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        settle()
    }

    private fun has(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun shows(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun assertContentKept(what: String) {
        assertTrue("$what：原内容还在", has(OrderTags.DETAIL_STATUS) && shows(TITLE))
        assertFalse("$what：不整页换成出错", has(OrderTags.DETAIL_ERROR))
    }

    // ---------------------------------------------------------------- 路由参数

    @Test fun appealCarriesThisOrderAndTheOtherButtonsStayEmpty() {
        launch(detail(status = "CLAWED_BACK"))
        openAppeal()
        tap(OrderTags.DETAIL_ACTION_PREFIX + "ledger")
        assertEquals(listOf("Appeal" to APPEAL_PARAMS, "Ledger" to JsonObject(emptyMap())), session.opened)
    }

    @Test fun appealProgressCarriesThisOrder() {
        launch(detail(pending = true, actions = ""))
        rule.onNodeWithText(OrderDraftTexts.text("order_detail.appeal_progress")).performScrollTo().performClick()
        settle()
        assertEquals(listOf("Appeal" to APPEAL_PARAMS), session.opened)
    }

    // ---------------------------------------------------------------- 返回后重取

    @Test fun returningFromAppealRefetchesOnceAndShowsTheNewState() {
        launch()
        openAppeal()
        assertEquals("点按钮本身不重取", 1, sends.calls.size)
        sends.answer = ok(detail(pending = true, actions = ""))
        sends.hold = CompletableDeferred()
        leaveAndReturn()
        assertEquals(2, sends.calls.size)
        assertEquals(OrderDetailController.GET_OPERATION, sends.calls.last().operationId)
        assertEquals(mapOf("order_id" to ORDER), sends.calls.last().pathParams)
        assertContentKept("重取在途")
        sends.hold?.complete(Unit)
        settle()
        assertTrue("换成新状态", shows(OrderDraftTexts.text("order_detail.appeal_pending.title")))
        assertFalse(has(OrderTags.DETAIL_STALE))
        assertEquals("列表那一行也跟着换（G17）", 2, session.loaded.size)
        sends.hold = null
        leaveAndReturn()
        assertEquals("之后的普通回前台不再取", 2, sends.calls.size)
    }

    @Test fun ordinaryForegroundDoesNotRefetch() {
        launch(detail(status = "CLAWED_BACK"))
        leaveAndReturn()
        tap(OrderTags.DETAIL_ACTION_PREFIX + "ledger")
        leaveAndReturn()
        assertEquals("没进过申诉不多取", 1, sends.calls.size)
    }

    @Test fun failedRefetchKeepsTheContentAndOffersRetry() {
        launch()
        listOf(ApiResult.TransportFailure("disconnect", null, null, false), failure(50001)).forEachIndexed { index, result ->
            openAppeal()
            sends.answer = result
            leaveAndReturn()
            assertEquals(index + 2, sends.calls.size)
            assertContentKept("第 ${index + 1} 种失败")
            assertTrue("标出是上次的数据并给【重试】", has(OrderTags.DETAIL_STALE) && has(OrderTags.DETAIL_STALE_RETRY))
        }
        assertEquals("按钮仍可用", 2, session.opened.size)
    }

    @Test fun retryingAfterAFailedRefetchAlsoKeepsTheContent() {
        launch()
        openAppeal()
        sends.answer = failure(50001)
        leaveAndReturn()
        tap(OrderTags.DETAIL_STALE_RETRY)
        assertEquals("【重试】发了一次", 3, sends.calls.size)
        assertContentKept("重试又失败")
        assertTrue("提示条还在，能再试", has(OrderTags.DETAIL_STALE) && has(OrderTags.DETAIL_STALE_RETRY))
        sends.answer = ok(detail())
        tap(OrderTags.DETAIL_STALE_RETRY)
        assertContentKept("重试成功")
        assertFalse("成功后收起提示条", has(OrderTags.DETAIL_STALE))
    }

    @Test fun rateLimitedRefetchKeepsTheContentAndTheBlockStopsTheNextOne() {
        launch()
        openAppeal()
        sends.answer = failure(42901)
        leaveAndReturn()
        assertEquals(2, sends.calls.size)
        assertContentKept("42901")
        rule.onNodeWithTag(OrderTags.DETAIL_STALE_RETRY).assertIsNotEnabled()
        openAppeal()
        leaveAndReturn()
        assertEquals("禁用期内不发", 2, sends.calls.size)
        assertContentKept("禁用期内")
    }

    @Test fun orderGoneShowsTheEmptyState() {
        launch()
        openAppeal()
        sends.answer = failure(30701)
        leaveAndReturn()
        assertTrue(has(OrderTags.DETAIL_EMPTY))
        assertFalse(shows(TITLE))
    }

    @Test fun forcedUpdateIsHandedToTheUpdateFlowOnce() {
        launch()
        openAppeal()
        sends.answer = failure(10405)
        leaveAndReturn()
        assertEquals(1, session.forced)
        assertContentKept("10405")
    }

    // ---------------------------------------------------------------- 申诉结论（listAppeals）

    private fun upheld(again: Boolean) = OrderAppealLookup.Loaded(OrderAppealRecord(OrderAppealResult.UPHELD, again, null))

    private val appealTag = OrderTags.DETAIL_ACTION_PREFIX + "appeal"

    @Test fun appealIsLookedUpOnEntryAndAgainAfterReturning() {
        session.lookup = { upheld(again = true) }
        launch()
        assertEquals("进页查一次", 1, lookups())
        assertTrue(shows(OrderDraftTexts.text("appeal.resubmit")))
        openAppeal()
        session.lookup = { upheld(again = false) }
        leaveAndReturn()
        assertEquals("回来重取订单后再查一次", listOf(2, 2), listOf(orders(), lookups()))
        assertFalse("不能再申诉：按钮收起", has(appealTag))
        assertTrue(has(OrderTags.DETAIL_APPEAL_RESULT))
    }

    /** 页面显示与点击核对用同一个结论：已经收起的按钮，旧回调不再打开申诉。 */
    @Test fun oldAppealCallbackIsRefusedOnceItIsClosed() {
        session.lookup = { upheld(again = false) }
        sends.appealHold = CompletableDeferred()
        launch()
        val click =
            rule
                .onNodeWithTag(appealTag)
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .action!!
        sends.appealHold?.complete(Unit)
        settle()
        assertFalse(has(appealTag))
        rule.runOnUiThread { click() }
        assertTrue(session.opened.isEmpty())
    }

    private val again get() = OrderDraftTexts.text("appeal.resubmit")

    private fun clickOf(tag: String) =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config[SemanticsActions.OnClick]
            .action!!

    /** 进页时已有「维持、还能再提」的结论，打开申诉；回来时新详情已到、新结论还在路上。 */
    private fun returnWithTheLookupOnItsWay(
        next: OrderAppealLookup,
        fresh: String = detail(title = "新标题剃须刀"),
    ) {
        session.lookup = { upheld(again = true) }
        launch()
        assertTrue(has(OrderTags.DETAIL_APPEAL_RESULT) && shows(again))
        openAppeal()
        session.lookup = { next }
        sends.answer = ok(fresh)
        sends.appealHold = CompletableDeferred()
        leaveAndReturn()
        assertEquals("订单已重取，结论在查", listOf(2, 2), listOf(orders(), lookups()))
    }

    private fun releaseLookup() {
        sends.appealHold?.complete(Unit)
        settle()
    }

    @Test fun lastConclusionIsNotShownWhileTheNewOneIsOnItsWay() {
        returnWithTheLookupOnItsWay(upheld(again = false))
        assertTrue("新详情已显示", shows("新标题剃须刀"))
        assertFalse("上一次的结论不再显示", has(OrderTags.DETAIL_APPEAL_RESULT))
        assertFalse("【再次申诉】随结论一起收起", shows(again))
        assertTrue("按没取到结论处理", has(appealTag) && shows(OrderDraftTexts.text("order_action.appeal")))
        val click = clickOf(appealTag)
        releaseLookup()
        assertTrue("新结论回来再显示", has(OrderTags.DETAIL_APPEAL_RESULT))
        assertFalse(has(appealTag))
        rule.runOnUiThread { click() }
        assertEquals("收起的按钮点不动：只有最初那一次", listOf("Appeal" to APPEAL_PARAMS), session.opened)
    }

    /** 等结论期间看得见的按钮就能点，去的是这笔订单的申诉。 */
    @Test fun buttonShownWhileWaitingOpensThisOrdersAppeal() {
        returnWithTheLookupOnItsWay(upheld(again = true))
        assertFalse("等结论期间写【去申诉】，不写【再次申诉】", shows(again))
        openAppeal()
        assertEquals(listOf("Appeal" to APPEAL_PARAMS, "Appeal" to APPEAL_PARAMS), session.opened)
    }

    @Test fun pendingOrderShowsOnlyProgressWhileTheLookupIsOnItsWay() {
        returnWithTheLookupOnItsWay(
            OrderAppealLookup.Loaded(OrderAppealRecord(OrderAppealResult.PROCESSING, false, null)),
            fresh = detail(pending = true),
        )
        assertTrue(shows(OrderDraftTexts.text("order_detail.appeal_pending.title")))
        assertFalse("处理中不带上一次的结论", has(OrderTags.DETAIL_APPEAL_RESULT))
        assertFalse(has(appealTag) || shows(again))
        releaseLookup()
        assertTrue(shows(OrderDraftTexts.text("order_detail.appeal_pending.title")))
        assertFalse(has(OrderTags.DETAIL_APPEAL_RESULT) || has(appealTag))
    }

    @Test fun lastConclusionDoesNotComeBackWhenTheNewLookupFails() {
        returnWithTheLookupOnItsWay(OrderAppealLookup.Unknown)
        assertFalse("等结论期间不显示上一次的结论", has(OrderTags.DETAIL_APPEAL_RESULT))
        releaseLookup()
        assertFalse(has(OrderTags.DETAIL_APPEAL_RESULT) || shows(again))
        assertTrue(has(appealTag))
    }

    /** 订单没重取到：原内容连同结论都留着；之后【重试】成功，结论跟着新详情重查。 */
    @Test fun failedRefetchKeepsTheConclusionUntilARetrySucceeds() {
        session.lookup = { upheld(again = true) }
        launch()
        openAppeal()
        sends.answer = failure(50001)
        leaveAndReturn()
        assertContentKept("重取失败")
        assertTrue("结论随原内容保留", has(OrderTags.DETAIL_STALE) && has(OrderTags.DETAIL_APPEAL_RESULT) && shows(again))
        assertEquals("没有新详情就不查", 1, lookups())
        sends.answer = ok(detail())
        sends.appealHold = CompletableDeferred()
        tap(OrderTags.DETAIL_STALE_RETRY)
        assertFalse(has(OrderTags.DETAIL_STALE))
        assertFalse("新详情到了，旧结论收起", has(OrderTags.DETAIL_APPEAL_RESULT) || shows(again))
        releaseLookup()
        assertTrue(has(OrderTags.DETAIL_APPEAL_RESULT) && shows(again))
    }

    @Test fun failedLookupKeepsTheOrderAndTheButton() {
        session.lookup = { OrderAppealLookup.Unknown }
        sends.appeals = failure(50001)
        launch()
        assertContentKept("查申诉失败")
        assertFalse(has(OrderTags.DETAIL_STALE))
        assertTrue(has(appealTag))
    }

    @Test fun rateLimitedLookupStartsTheSharedBlock() {
        session.lookup = { OrderAppealLookup.Unknown }
        sends.appeals = failure(42901)
        launch()
        assertContentKept("查申诉被限流")
        openAppeal()
        leaveAndReturn()
        assertEquals("禁用期内不再取", 1, orders())
        rule.onNodeWithTag(OrderTags.DETAIL_STALE_RETRY).assertIsNotEnabled()
    }

    @Test fun forcedUpdateFromTheLookupIsHandedOverOnce() {
        session.lookup = { OrderAppealLookup.Unknown }
        sends.appeals = failure(10405)
        launch()
        assertEquals(1, session.forced)
    }

    @Test fun lateLookupOfTheOldAccountIsDropped() {
        session.lookup = { upheld(again = false) }
        val held = CompletableDeferred<Unit>().also { sends.appealHold = it }
        launch()
        session.user = "user-b"
        session.epoch = 2L
        held.complete(Unit)
        settle()
        assertFalse("旧账号的结论不显示", has(OrderTags.DETAIL_APPEAL_RESULT))
        sends.answer = ok(detail(status = "CLAWED_BACK").replace("BLACKLIST", "REFUND"))
        rule.runOnUiThread { sessionChanged() }
        settle()
        assertEquals("换了原因就不查", 1, lookups())
        assertFalse(has(OrderTags.DETAIL_APPEAL_RESULT))
    }

    // ---------------------------------------------------------------- 换账号

    @Test fun nothingIsSentForAnotherAccount() {
        launch()
        openAppeal()
        session.user = "user-b"
        session.epoch = 2L
        leaveAndReturn()
        assertEquals("换了账号、通知还没到：不发", 1, sends.calls.size)
        rule.runOnUiThread { sessionChanged() }
        settle()
        assertEquals("会话通知按新账号重取一次", 2, sends.calls.size)
        leaveAndReturn()
        assertEquals("旧账号打开过申诉的记录不带过来", 2, sends.calls.size)
    }

    @Test fun lateResponseOfTheOldAccountIsDropped() {
        launch()
        openAppeal()
        sends.answer = ok(detail(title = "旧账号的新标题"))
        val held = CompletableDeferred<Unit>().also { sends.hold = it }
        leaveAndReturn()
        assertEquals(2, sends.calls.size)
        session.user = "user-b"
        session.epoch = 2L
        held.complete(Unit)
        settle()
        assertFalse(shows("旧账号的新标题"))
        assertEquals("旧账号的结果不回填列表", 1, session.loaded.size)
    }

    private companion object {
        const val ROUNDS = 3
        const val ORDER = "ord-a"
        const val TITLE = "测试剃须刀"
        const val NOW = 1_760_000_000_000L
        val APPEAL_PARAMS = JsonObject(mapOf("order_id" to JsonPrimitive(ORDER)))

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

        fun detail(
            status: String = "INVALID",
            pending: Boolean = false,
            actions: String = "\"APPEAL\"",
            title: String = TITLE,
        ): String =
            """{"order_id":"$ORDER","platform":"taobao","title":"$title","image_url":null,"pay_amount_fen":19900,"quantity":1,""" +
                """"order_no":"3768888888888888888","display_status":"$status","reason":"BLACKLIST","est_rebate_fen":0,""" +
                """"paid_at":"2026-10-01T10:00:00+08:00","is_other_product":false,"product_key":null,"reason_action":[$actions],""" +
                """"timeline":[],"expected_credit_period":null,"credit_overdue":false,"actual_fen":null,"clawback_fen":null,""" +
                """"appeal_pending":$pending,"is_price_compare":false}"""
    }
}
