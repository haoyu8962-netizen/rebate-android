package com.couli.app.purchase

import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.product.ProductTags
import com.couli.feature.trade.PurchaseDialog
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.TradeTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** 授权没完成、返利停用、查不到授权结果时的三个出口（BR-TEXT-14 buy.not_now、BR-ID-18、BR-ID-22）：从真实的购买按钮走到屏幕上的框。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
class PurchaseExitsTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PurchaseVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun assertButtons(vararg expected: String) {
        val nodes = buttons()
        assertEquals(expected.toList(), nodes.map { it.texts() })
        nodes.zipWithNext().forEach { (above, below) ->
            assertTrue("一个一行，竖着排", above.boundsInRoot.bottom <= below.boundsInRoot.top)
        }
    }

    /** 框里能点的按钮，从上到下。 */
    private fun buttons(): List<SemanticsNode> =
        rule
            .onAllNodes(hasClickAction() and hasAnyAncestor(isDialog()))
            .fetchSemanticsNodes()
            .filter { it.texts().isNotEmpty() }
            .sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left }))

    private fun SemanticsNode.texts(): String = config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString("") { it.text }

    private fun dialogs() = rule.onAllNodes(isDialog()).fetchSemanticsNodes().size

    private fun inDialog(text: String) = rule.onNode(hasText(text) and hasAnyAncestor(isDialog()), useUnmergedTree = true)

    private fun exits(
        scenario: String,
        main: String,
    ) {
        host.launch()
        host.prepare(scenario, rule)
        assertButtons(main, NO_REBATE, NOT_NOW)
        val sent = host.api.calls.size
        rule.button(NOT_NOW).performClick()
        rule.waitForIdle()
        assertEquals("框关掉", 0, dialogs())
        rule.onNodeWithTag(ProductTags.BUY).assertIsDisplayed()
        assertEquals("不发请求", sent, host.api.calls.size)
        assertEquals("不外跳", emptyList<String>(), host.ports.jumps)
        assertEquals("不打开别的页", 0, host.routes.size + host.contacts)
        assertNull("不提示", host.controller.state.value.toast)
    }

    @Test fun declinedOffersNotNow() = exits("declined", "重试")

    @Test fun failedOffersNotNow() = exits("failed", "重试")

    @Test fun rebateStoppedOffersNotNow() = exits("blocked", "联系客服")

    @Test fun rebateBlocked30103OffersNotNow() = exits("blocked30103", "联系客服")

    @Test fun rebateBlocked30151OffersNotNow() = exits("blocked30151", "联系客服")

    /** 价格暂时确认不了的框不在这一条里。 */
    @Test fun anUnconfirmedPriceKeepsItsTwoButtons() {
        host.launch()
        host.prepare("unconfirmed", rule)
        rule.button("稍后再试").assertIsDisplayed()
        rule.button(NO_REBATE).assertIsDisplayed()
        rule.button(NOT_NOW).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 拼多多授权回来

    private fun returnFromPdd() {
        host.launch("pdd_coupon")
        host.buy()
        host.fail(30111, JsonObject(mapOf("auth_jump" to PurchaseVisualFixtures.plan("h5", "https://auth.example.test/pdd"))))
        rule.onNodeWithTag(TradeTags.AUTHORIZE).performClick()
        rule.waitForIdle()
        rule.runOnIdle {
            host.controller.onBackground()
            host.controller.onForeground()
        }
        rule.waitForIdle()
        assertEquals("前提：查一次授权结果", 1, host.count(QUERY))
    }

    private fun result(data: String) {
        rule.runOnIdle { host.api.succeed(Json.parseToJsonElement(data).jsonObject, QUERY) }
        rule.waitForIdle()
    }

    private fun assertChecking() {
        rule.onNode(hasText("正在确认授权结果"), useUnmergedTree = true).assertIsDisplayed()
        for (text in listOf("取消", "重试", RECHECK, NO_REBATE, NOT_NOW)) rule.button(text).assertDoesNotExist()
        assertEquals("不说已授权", emptyList<String>(), rule.pageTexts().filter { "已授权" in it || "授权成功" in it })
    }

    @Test fun comingBackSaysItIsBeingChecked() {
        returnFromPdd()
        assertChecking()
        assertEquals("确认期间没有发 open", 1, host.count(TradeOperations.OPEN_LINK))
        result("""{"items":[{"platform":"pdd","status":"active"}]}""")
        assertEquals("接着买一次", 2, host.count(TradeOperations.OPEN_LINK))
        rule.onNode(hasText("正在确认授权结果"), useUnmergedTree = true).assertDoesNotExist()
    }

    /** 系统返回键按在最上面的弹层窗口上。 */
    @Suppress("DEPRECATION")
    private fun pressBack() {
        val dialog = checkNotNull(ShadowDialog.getLatestDialog())
        assertTrue("前提：有弹层", dialog.isShowing)
        rule.runOnIdle { dialog.onBackPressed() }
        // 收起有动画，走完再看
        rule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        rule.waitForIdle()
    }

    /** 正在确认没有取消：按返回键，说明还看得见，不留看不见的窗口；查到结果照常往下走。 */
    @Test fun backDoesNotHideTheCheck() {
        returnFromPdd()
        pressBack()
        assertChecking()
        pressBack()
        assertChecking()
        result("""{"items":[{"platform":"pdd","status":"unbound"}]}""")
        assertButtons("重试", NO_REBATE, NOT_NOW)
        pressBack()
        assertEquals("出口框照常能用返回键关掉", 0, dialogs())
        assertEquals(1, host.count(TradeOperations.OPEN_LINK))
    }

    /** 点了【去授权】、淘宝那边还没结果；返回的 Deferred 完成就是授权结果到了。 */
    private fun waitForTaobao(): CompletableDeferred<Unit> {
        val hold = CompletableDeferred<Unit>().also { host.ports.authHold = it }
        host.launch()
        host.auth()
        rule.onNodeWithTag(TradeTags.AUTHORIZE).performClick()
        rule.waitForIdle()
        assertEquals("前提：在等授权", PurchaseDialog.AuthSheet("taobao", busy = true), host.controller.state.value.dialog)
        return hold
    }

    private fun closeButton() = rule.onNode(hasContentDescription("关闭") and hasAnyAncestor(isDialog()))

    private fun swipeDown() {
        rule.onNodeWithTag(TradeTags.AUTH_SHEET).performTouchInput { swipe(center, center.copy(y = center.y + SWIPE_PX)) }
        rule.mainClock.advanceTimeBy(SETTLE_MILLIS)
        rule.waitForIdle()
    }

    /** 等淘宝授权时能取消：说明收起、给三个出口；之后才到的授权结果不绑定、不接着买，用户再点重试照常授权。 */
    private fun cancelWhileWaiting(cancel: () -> Unit) {
        val hold = waitForTaobao()
        cancel()
        rule.onNodeWithTag(TradeTags.AUTH_SHEET).assertDoesNotExist()
        assertButtons("重试", NO_REBATE, NOT_NOW)
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        assertButtons("重试", NO_REBATE, NOT_NOW)
        assertEquals("取消之后不绑定", 0, host.count(TradeOperations.BIND_UNION))
        assertEquals("不接着买", 1, host.count(TradeOperations.OPEN_LINK))
        assertEquals("不外跳", emptyList<String>(), host.ports.jumps)
        rule.button("重试").performClick()
        rule.waitForIdle()
        host.fail(30101, PurchaseVisualFixtures.auth)
        rule.onNodeWithTag(TradeTags.AUTHORIZE).performClick()
        rule.waitForIdle()
        assertEquals("重新授权一次", 2, host.ports.webAuthorizations.size)
        assertEquals("这次照常绑定", 1, host.count(TradeOperations.BIND_UNION))
    }

    @Test fun theCloseButtonCancelsTheWait() =
        cancelWhileWaiting {
            closeButton().assertIsDisplayed().assertHasClickAction().assertIsEnabled()
            closeButton().performClick()
            rule.mainClock.advanceTimeBy(SETTLE_MILLIS)
            rule.waitForIdle()
        }

    @Test fun backCancelsTheWait() = cancelWhileWaiting(::pressBack)

    @Test fun swipingDownCancelsTheWait() = cancelWhileWaiting(::swipeDown)

    /** 拿到授权、结果在确认：没有关闭按钮，返回键、下滑都不收起半屏；确认好了接着买一次。 */
    @Test fun nothingHidesTheTaobaoCheck() {
        val hold = waitForTaobao()
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        assertChecking()
        closeButton().assertDoesNotExist()
        pressBack()
        assertChecking()
        swipeDown()
        assertChecking()
        rule.runOnIdle { host.api.succeed(JsonObject(mapOf("status" to JsonPrimitive("active"))), TradeOperations.BIND_UNION) }
        rule.waitForIdle()
        assertEquals("接着买一次", 2, host.count(TradeOperations.OPEN_LINK))
        rule.onNodeWithTag(TradeTags.AUTH_SHEET).assertDoesNotExist()
    }

    /** 还没点【去授权】：返回键照常关掉说明，给三个出口。 */
    @Test fun backClosesTheAuthorisationSheetBeforeItStarts() {
        host.launch()
        host.auth()
        rule.onNodeWithTag(TradeTags.AUTH_SHEET).assertIsDisplayed()
        pressBack()
        rule.onNodeWithTag(TradeTags.AUTH_SHEET).assertDoesNotExist()
        assertButtons("重试", NO_REBATE, NOT_NOW)
    }

    @Test fun comingBackWithoutAuthorisingOffersTheExits() {
        returnFromPdd()
        assertChecking()
        result("""{"items":[{"platform":"pdd","status":"unbound"}]}""")
        inDialog("未授权将无法获得返利").assertIsDisplayed()
        assertButtons("重试", NO_REBATE, NOT_NOW)
        assertEquals(1, host.count(TradeOperations.OPEN_LINK))
    }

    /** 查不到结果：照实说，给三个出口；重新查询时又回到正在确认。 */
    private fun unknown(code: Int) {
        returnFromPdd()
        rule.runOnIdle { host.api.fail(code, op = QUERY) }
        rule.waitForIdle()
        inDialog("暂时无法确认授权结果").assertIsDisplayed()
        rule
            .onNode(hasText("可以重新查询，未授权将无法获得返利", substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .assertIsDisplayed()
        assertButtons(RECHECK, NO_REBATE, NOT_NOW)
        assertEquals("不当成已授权", 1, host.count(TradeOperations.OPEN_LINK))
    }

    @Test fun anUnknownResultOffersToCheckAgain() {
        unknown(50001)
        rule.button(RECHECK).performClick()
        rule.waitForIdle()
        assertEquals("再查一次", 2, host.count(QUERY))
        assertChecking()
        assertEquals(1, host.count(TradeOperations.OPEN_LINK))
    }

    /** 限流期间再查、无返利购买都发不出去：两个按钮一起置灰，框留着；到期恢复，点一次发一次。 */
    @Test fun nothingCanBeSentWhileRateLimited() {
        unknown(42901)
        for (text in listOf(RECHECK, NO_REBATE)) {
            rule.button(text).assertIsNotEnabled()
            rule.button(text).performClick()
            rule.waitForIdle()
        }
        rule.button(NOT_NOW).assertIsEnabled()
        assertButtons(RECHECK, NO_REBATE, NOT_NOW)
        assertEquals("没再查", 1, host.count(QUERY))
        assertEquals("没发 open", 1, host.count(TradeOperations.OPEN_LINK))
        host.pass(LIMIT_MILLIS)
        rule.button(RECHECK).assertIsEnabled()
        rule.button(NO_REBATE).assertIsEnabled()
        rule.button(NO_REBATE).performClick()
        rule.waitForIdle()
        assertBoughtWithoutRebate()
    }

    private fun inDialogBody(text: String) =
        rule.onNode(hasText(text, substring = true) and hasAnyAncestor(isDialog()), useUnmergedTree = true)

    /** 限流期间两个按钮点不动，框里说明原因（error.42901）；到期之后不再说，正文照旧。 */
    @Test fun theDialogSaysWhyNothingCanBeSent() {
        unknown(42901)
        inDialogBody(TOO_OFTEN).assertIsDisplayed()
        host.pass(LIMIT_MILLIS)
        rule.button(RECHECK).assertIsEnabled()
        inDialogBody(TOO_OFTEN).assertDoesNotExist()
        inDialogBody("可以重新查询，未授权将无法获得返利").assertIsDisplayed()
    }

    /** 不是限流就不说操作太频繁。 */
    @Test fun anotherFailureDoesNotSayTooOften() {
        unknown(50001)
        inDialogBody(TOO_OFTEN).assertDoesNotExist()
    }

    /** 淘宝绑定时被限流，也说同一句。 */
    @Test fun aRateLimitedBindSaysWhy() {
        host.launch()
        host.auth()
        rule.onNodeWithTag(TradeTags.AUTHORIZE).performClick()
        rule.waitForIdle()
        rule.runOnIdle { host.api.fail(42901, op = TradeOperations.BIND_UNION) }
        rule.waitForIdle()
        inDialog("暂时无法确认授权结果").assertIsDisplayed()
        rule.button(RECHECK).assertIsNotEnabled()
        inDialogBody(TOO_OFTEN).assertIsDisplayed()
        assertEquals("不当成已授权", 1, host.count(TradeOperations.OPEN_LINK))
    }

    /** 限流期间【先不买了】照常能关。 */
    @Test fun notNowStillWorksWhileRateLimited() {
        unknown(42901)
        rule.button(NOT_NOW).performClick()
        rule.waitForIdle()
        assertEquals(0, dialogs())
        host.pass(LIMIT_MILLIS)
        assertEquals("不再查", 1, host.count(QUERY))
        assertEquals("不发 open", 1, host.count(TradeOperations.OPEN_LINK))
    }

    @Test fun anUnknownResultCanBeLeftAlone() {
        unknown(50001)
        rule.button(NOT_NOW).performClick()
        rule.waitForIdle()
        assertEquals(0, dialogs())
        assertEquals("不再查", 1, host.count(QUERY))
        assertEquals("不发 open", 1, host.count(TradeOperations.OPEN_LINK))
    }

    @Test fun anUnknownResultCanStillBuyWithoutRebate() {
        unknown(50001)
        rule.button(NO_REBATE).performClick()
        rule.waitForIdle()
        assertBoughtWithoutRebate()
    }

    private fun assertBoughtWithoutRebate() {
        assertEquals(2, host.count(TradeOperations.OPEN_LINK))
        assertTrue(
            host.api
                .last()
                .call.body
                .orEmpty()
                .contains("\"no_rebate\":true"),
        )
    }

    private companion object {
        const val QUERY = TradeOperations.LIST_UNION_BINDINGS
        const val NOT_NOW = "先不买了"
        const val NO_REBATE = "仍去购买（无返利）"
        const val RECHECK = "重新查询"
        const val TOO_OFTEN = "操作太频繁，请稍后再试"

        /** 42901 没带等多久时，缺省禁用的时长。 */
        const val LIMIT_MILLIS = 5_000L
        const val SETTLE_MILLIS = 1_000L
        const val SWIPE_PX = 1_200f
    }
}
