package com.couli.app.search

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.purchase.pageTexts
import com.couli.app.purchase.settle
import com.couli.app.search.BuyRulesApi.Companion.PENDING_TRACKS
import com.couli.app.search.BuyRulesApi.Companion.fail
import com.couli.app.search.BuyRulesApi.Companion.jump
import com.couli.app.search.BuyRulesHost.Companion.item
import com.couli.app.search.BuyRulesHost.Companion.json
import com.couli.core.network.ApiResult
import com.couli.core.orders.PendingTrackTags
import com.couli.feature.product.ProductTags
import com.couli.feature.search.SearchTags
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 搜索页与详情页上的购买规则（BR-PRICE-13、BR-PRICE-14、BR-PRICE-08、BR-ATTR-21）：真实页面、导航与购买执行器，从点击走到屏幕上看到的结果。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@Suppress("TooManyFunctions") // 一条规则一个用例
class BuyRulesPageTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { BuyRulesHost(rule) }

    @After fun close() = host.close()

    private val first = item("jd:1", "第一件")
    private val second = item("jd:2", "第二件")
    private val third = item("jd:3", "第三件")

    private val offShelfError: () -> ApiResult = { fail(30141, """{"availability":"off_shelf"}""") }
    private val offShelfAnswer: () -> ApiResult = { jump("scheme", "fixture-shop://item", availability = "off_shelf") }
    private val unsupported: () -> ApiResult = { fail(30121) }

    private fun list() {
        host.api.items = listOf(first, second, third)
        host.search()
        listOf("jd:1", "jd:2", "jd:3").forEach { assertTrue("前提：$it 在列表上", host.hasCard(it)) }
        assertTrue("前提：能买 ${rule.pageTexts()}", host.canBuy("jd:1"))
    }

    private fun noJump() {
        assertEquals("不外跳", emptyList<String>(), host.ports.jumps)
        assertEquals("不复制口令", emptyList<String>(), host.ports.copies)
        assertEquals("不弹框", 0, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        assertFalse("没有【仍去购买（无返利）】", host.shows("仍去购买"))
        assertEquals("只发一次 open", 1, host.opens())
    }

    // ---------------------------------------------------------------- 列表：买不了的商品

    private fun leavesTheList(
        answer: () -> ApiResult,
        sentence: String,
    ) {
        list()
        host.api.open = answer
        host.buy("jd:2")
        assertTrue("说清原因：${rule.pageTexts()}", host.waitFor(sentence))
        rule.onNode(hasText(SIMILAR) and hasClickAction()).assertIsDisplayed()
        rule.settle()
        assertFalse("卡片移走", host.hasCard("jd:2"))
        assertTrue("别的卡还在", host.hasCard("jd:1") && host.hasCard("jd:3"))
        host.buyButton("jd:3").assertIsEnabled()
        noJump()
    }

    @Test fun anOffShelfErrorTakesTheCardOffTheList() = leavesTheList(offShelfError, OFF_SHELF)

    @Test fun anOffShelfAnswerTakesTheCardOffTheList() = leavesTheList(offShelfAnswer, OFF_SHELF)

    @Test fun anUnsupportedProductIsTakenOffTheList() = leavesTheList(unsupported, UNSUPPORTED)

    @Test fun theNoticeLooksForSimilarProductsWithoutTheOriginal() {
        list()
        host.api.open = offShelfError
        host.buy("jd:2")
        assertTrue("${rule.pageTexts()}", host.waitFor(SIMILAR))
        rule.onNode(hasText(SIMILAR) and hasClickAction()).performClick()
        rule.settle()
        assertEquals("Search" to json("""{"q":"第二件","platform":"jd"}"""), host.opened.single())
        assertTrue("同平台的别的商品在", host.hasCard("jd:1"))
        assertFalse("原商品不在", host.hasCard("jd:2"))
        assertEquals("不再发 open", 1, host.opens())
    }

    /** 服务端之后还会返回它：这次运行里不再出现。 */
    @Test fun theProductDoesNotComeBackInAnySearch() {
        list()
        host.api.open = offShelfError
        host.buy("jd:2")
        rule.settle()
        val searches = host.api.count("searchProducts")
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.settle()
        assertTrue("前提：重新搜了一次", host.api.count("searchProducts") > searches)
        assertFalse("同一页再搜", host.hasCard("jd:2"))
        host.openAnotherSearch()
        assertTrue(host.hasCard("jd:1"))
        assertFalse("另开一页搜别的词", host.hasCard("jd:2"))
    }

    @Test fun aRecommendedCardLeavesTheSameWay() {
        host.api.fallback = listOf(first, second)
        host.search()
        assertTrue("前提：推荐卡在", host.hasCard("jd:1") && host.hasCard("jd:2"))
        host.api.open = unsupported
        host.buy("jd:1")
        assertTrue("${rule.pageTexts()}", host.waitFor(UNSUPPORTED))
        rule.settle()
        assertFalse("推荐卡移走", host.hasCard("jd:1"))
        assertTrue(host.hasCard("jd:2"))
        noJump()
    }

    /** 下一张补上来的头一秒，这个位置点了没反应；过后照常。 */
    @Test fun theFreedPositionIgnoresTapsForAMoment() {
        list()
        val place =
            host
                .buyButton("jd:1")
                .fetchSemanticsNode()
                .boundsInRoot.center
        host.api.open = offShelfError
        host.buy("jd:1")
        host.api.open = { jump("scheme", "fixture-shop://item") }
        rule.settle(500)
        tap(place)
        assertEquals("误点不发请求", 1, host.opens())
        assertEquals("误点不进详情", 0, host.opened.size)
        rule.settle(2_500)
        assertFalse(host.hasCard("jd:1"))
        host.buy("jd:2")
        rule.settle()
        assertEquals("过后照常能买", 2, host.opens())
        assertEquals(1, host.ports.jumps.size)
    }

    private fun tap(at: Offset) {
        val origin =
            rule
                .onRoot()
                .fetchSemanticsNode()
                .boundsInRoot.topLeft
        rule.onRoot().performTouchInput { click(at - origin) }
        rule.waitForIdle()
    }

    // ---------------------------------------------------------------- 详情：买不了的商品

    private fun onlyTheTitleIsLeft(sentence: String) {
        assertTrue("一句原因：${rule.pageTexts()}", host.waitFor(sentence))
        rule.settle()
        assertTrue("标题还在", host.shows("第一件"))
        rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag(ProductTags.BUY).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.COUPON).assertDoesNotExist()
        rule.onNode(hasContentDescription("返回")).assertIsDisplayed()
        for (text in listOf("¥", "预估返", "券后", "仍去购买")) assertFalse(text, host.shows(text))
        rule.onNode(hasContentDescription("收藏", substring = true)).assertDoesNotExist()
    }

    private fun detailRefused(
        answer: () -> ApiResult,
        sentence: String,
    ) {
        host.api.items = listOf(first, second)
        host.detail(first)
        rule.onNodeWithTag(ProductTags.BUY).assertIsEnabled()
        host.api.open = answer
        host.buyInDetail()
        onlyTheTitleIsLeft(sentence)
        noJump()
        rule.onNodeWithTag(ProductTags.SEARCH_SIMILAR).performClick()
        rule.settle()
        assertEquals("Search" to json("""{"q":"第一件","platform":"jd"}"""), host.opened.single())
        assertTrue(host.hasCard("jd:2"))
        assertFalse("相似结果里没有原商品", host.hasCard("jd:1"))
        assertEquals("不再发 open", 1, host.opens())
    }

    @Test fun anOffShelfErrorLeavesOnlyTheTitleInDetail() = detailRefused(offShelfError, OFF_SHELF)

    @Test fun anOffShelfAnswerLeavesOnlyTheTitleInDetail() = detailRefused(offShelfAnswer, OFF_SHELF)

    @Test fun anUnsupportedProductLeavesOnlyTheTitleInDetail() = detailRefused(unsupported, UNSUPPORTED)

    /** 同一件商品只有一份已知的样子：详情里发现买不了，回到列表它已经不在，再打开详情还是买不了。 */
    @Test fun theListAndTheDetailKnowTheSameThing() {
        list()
        host.openDetail(first)
        host.api.open = unsupported
        host.buyInDetail()
        assertTrue("${rule.pageTexts()}", host.waitFor(UNSUPPORTED))
        host.back()
        rule.settle()
        assertEquals("Search", host.topRoute())
        assertFalse("列表上已经不在", host.hasCard("jd:1"))
        assertTrue(host.hasCard("jd:2"))
        host.openDetail(first)
        onlyTheTitleIsLeft(UNSUPPORTED)
        assertEquals(1, host.opens())
    }

    /** 详情还留在后面，别的页面先知道了买不了：退回来它也只留标题，不能再买。 */
    @Test fun aDetailLeftBehindLearnsItCannotBeBought() {
        list()
        host.openDetail(first)
        rule.onNodeWithTag(ProductTags.BUY).assertIsEnabled()
        host.openAnotherSearch()
        host.api.open = offShelfError
        host.buy("jd:1")
        assertTrue("${rule.pageTexts()}", host.waitFor(OFF_SHELF))
        host.back()
        assertEquals("ProductDetail", host.topRoute())
        onlyTheTitleIsLeft(OFF_SHELF)
        assertEquals("没有再发 open", 1, host.opens())
    }

    // ---------------------------------------------------------------- 换账号、退出

    private fun refuseFirst() {
        list()
        host.api.open = offShelfError
        host.buy("jd:1")
        rule.settle()
        host.openAnotherSearch()
        assertFalse("前提：这次运行里不再出现", host.hasCard("jd:1"))
        host.back()
    }

    @Test fun signingOutForgetsWhatCouldNotBeBought() {
        refuseFirst()
        host.signOut()
        host.openAnotherSearch()
        assertTrue("退出后重新按服务端返回显示", host.hasCard("jd:1"))
    }

    @Test fun switchingAccountsForgetsWhatCouldNotBeBought() {
        refuseFirst()
        host.switchTo("member-b")
        host.openAnotherSearch()
        assertTrue("换账号后重新按服务端返回显示", host.hasCard("jd:1"))
    }

    @Test fun aLateRefusalForTheFormerAccountChangesNothing() {
        refuseFirst()
        val late = CompletableDeferred<ApiResult>()
        host.api.hold = late
        host.buy("jd:2")
        host.switchTo("member-b")
        rule.runOnIdle { late.complete(offShelfError()) }
        rule.settle()
        assertTrue("新账号的列表不动", host.hasCard("jd:2"))
        host.buyButton("jd:2").assertIsEnabled()
        assertFalse("不提示", host.shows(OFF_SHELF))
        host.openAnotherSearch()
        assertTrue("也没有被记下", host.hasCard("jd:2"))
    }

    /** 同一个人退出又登录：之前那次登录问来的结论也不算。 */
    @Test fun aLateRefusalFromBeforeSigningInAgainChangesNothing() {
        list()
        val late = CompletableDeferred<ApiResult>()
        host.api.hold = late
        host.buy("jd:2")
        host.signInAgain()
        rule.runOnIdle { late.complete(offShelfError()) }
        rule.settle()
        assertTrue("列表不动", host.hasCard("jd:2"))
        assertFalse("不提示", host.shows(OFF_SHELF))
        host.openAnotherSearch()
        assertTrue("也没有被记下", host.hasCard("jd:2"))
    }

    @Test fun aLateDetailFromBeforeSigningInAgainIsNotRemembered() {
        list()
        val late = CompletableDeferred<ApiResult>()
        host.api.holdProduct = late
        host.openDetail(first)
        host.signInAgain()
        rule.runOnIdle { late.complete(offShelfError()) }
        rule.settle()
        host.openAnotherSearch()
        assertTrue("没有被记下", host.hasCard("jd:1"))
    }

    // ---------------------------------------------------------------- 返利为 0

    @Test fun aZeroRebateFromTheListJumpsAndLeavesTheListAsItWas() {
        list()
        val before = rule.pageTexts()
        host.api.open = { jump("scheme", "fixture-shop://item", rebate = 0) }
        host.buy("jd:2")
        rule.settle()
        assertEquals("外跳一次", listOf("scheme:fixture-shop://item"), host.ports.jumps)
        assertEquals(0, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        host.leaveAndReturn()
        assertEquals("回来后列表上的字一个不改", before, rule.pageTexts())
    }

    // ---------------------------------------------------------------- 没装平台 App、平台维护中：先进详情

    private fun openedDetailOf(key: String) =
        assertEquals(
            "先打开这件商品的详情",
            listOf("ProductDetail" to "\"$key\""),
            host.opened.map { (route, params) ->
                route to
                    "${params["product_key"]}"
            },
        )

    private fun notInstalled(
        platform: String,
        step: String,
        vararg lines: String,
    ) {
        host.ports.installation = "false"
        host.ports.launches = false
        host.api.items = listOf(item("$platform:1", "第一件", platform), item("$platform:2", "第二件", platform))
        host.search(platform)
        val list = rule.pageTexts()
        host.api.open = { jump(step, "FIXTURE-VALUE") }
        host.buy("$platform:1")
        rule.settle()
        openedDetailOf("$platform:1")
        lines.forEach { assertTrue("$it：${rule.pageTexts()}", host.shows(it)) }
        assertEquals("打开详情不再发 open", 1, host.opens())
        host.back()
        rule.settle()
        assertEquals("回到列表，按钮和字都是原样", list, rule.pageTexts())
        host.buyButton("$platform:1").assertIsEnabled()
    }

    @Test fun withoutJdTheDetailExplains() = notInstalled("jd", "scheme", "安装京东后下单才有返利")

    @Test fun withoutPddTheDetailExplains() = notInstalled("pdd", "scheme", "安装拼多多后下单才有返利")

    private fun copyTheCode() {
        assertEquals("没点之前剪贴板不变", emptyList<String>(), host.ports.copies)
        rule.onNode(hasText("复制淘口令") and hasClickAction()).performClick()
        rule.settle(500)
        assertEquals("点了复制一次", listOf("FIXTURE-VALUE"), host.ports.copies)
        assertTrue("${rule.pageTexts()}", host.shows("已复制淘口令"))
        assertEquals("不再发 open", 1, host.opens())
    }

    /** 列表上没装淘宝：详情给出说明和【复制淘口令】，不替用户复制；没点就不算外跳，回来不拉。 */
    @Test fun withoutTaobaoTheDetailExplainsAndTheCopyStillCounts() {
        notInstalled("taobao", "copy_tpwd", "安装淘宝后下单才有返利", "复制淘口令")
        assertEquals("没点之前剪贴板不变", emptyList<String>(), host.ports.copies)
        host.leaveAndReturn()
        assertEquals("没复制就没有外跳", 0, host.api.count(PENDING_TRACKS))
        host.buy("taobao:2")
        rule.settle()
        rule.onNode(hasText("复制淘口令") and hasClickAction()).performClick()
        rule.settle(500)
        assertEquals(listOf("FIXTURE-VALUE"), host.ports.copies)
        host.back()
        assertEquals("还没离开过", 0, host.api.count(PENDING_TRACKS))
        host.leaveAndReturn()
        assertEquals("退回列表再去淘宝，回来照常拉一次", 1, host.api.count(PENDING_TRACKS))
        assertEquals("列表上不插卡", 0, pendingCards())
        host.leaveAndReturn()
        assertEquals("同一次外跳只拉一次", 1, host.api.count(PENDING_TRACKS))
    }

    /** 在详情里点了【复制淘口令】，去淘宝再回来：详情拉一次并显示「订单同步中」。 */
    @Test fun goingToTaobaoFromTheDetailWithTheCopiedCodeShowsThePendingCardThere() {
        host.ports.installation = "false"
        host.ports.launches = false
        host.api.items = listOf(item("taobao:1", "第一件", "taobao"))
        host.search("taobao")
        host.api.open = { jump("copy_tpwd", "FIXTURE-VALUE") }
        host.buy("taobao:1")
        rule.settle()
        openedDetailOf("taobao:1")
        copyTheCode()
        host.leaveAndReturn()
        assertEquals("只拉一次", 1, host.api.count(PENDING_TRACKS))
        assertEquals("详情上显示", 1, pendingCards())
        host.back()
        host.leaveAndReturn()
        assertEquals("同一次外跳，退回列表再回来也不再拉", 1, host.api.count(PENDING_TRACKS))
    }

    /** 没有复制口令就没有外跳：离开再回来不拉。 */
    @Test fun aDetailThatOnlyExplainsDoesNotCountAsAJump() {
        host.ports.installation = "false"
        host.ports.launches = false
        host.api.items = listOf(item("jd:1", "第一件", "jd"))
        host.search("jd")
        host.api.open = { jump("scheme", "FIXTURE-VALUE") }
        host.buy("jd:1")
        rule.settle()
        openedDetailOf("jd:1")
        host.leaveAndReturn()
        assertEquals(0, host.api.count(PENDING_TRACKS))
    }

    @Test fun aPlatformUnderMaintenanceIsExplainedInTheDetail() {
        list()
        host.api.open = { fail(50301, """{"reason":"maintenance"}""") }
        host.buy("jd:2")
        rule.settle()
        openedDetailOf("jd:2")
        assertTrue("${rule.pageTexts()}", host.shows("稍后再试") && host.shows("000001"))
        assertEquals("不外跳", 0, host.ports.jumps.size)
        assertEquals(1, host.opens())
        host.back()
        assertTrue("列表还在，卡没有移走", host.hasCard("jd:2"))
    }

    // ---------------------------------------------------------------- 从平台回来

    private fun pendingCards() = rule.onAllNodes(hasTestTag(PendingTrackTags.CARD), true).fetchSemanticsNodes().size

    /** 详情照常显示「订单同步中」；列表不插，外跳登记与回前台拉取两处一样。 */
    @Test fun comingBackNeverPutsACardOnTheList() {
        list()
        host.openDetail(first)
        host.buyInDetail()
        rule.settle()
        host.leaveAndReturn()
        assertEquals("详情：回前台拉一次", 1, host.api.count(PENDING_TRACKS))
        assertEquals("详情照常显示", 1, pendingCards())
        host.back()

        host.buy("jd:2")
        rule.settle()
        assertEquals("前提：又外跳了一次", 2, host.ports.jumps.size)
        host.leaveAndReturn()
        assertEquals("列表：同样回前台拉一次", 2, host.api.count(PENDING_TRACKS))
        assertEquals("列表上不插卡", 0, pendingCards())
        assertFalse(host.shows("订单同步中"))
    }

    private companion object {
        const val SIMILAR = "搜相似商品"
        const val OFF_SHELF = "商品已下架"
        const val UNSUPPORTED = "京东这个商品暂不支持返利"
    }
}
