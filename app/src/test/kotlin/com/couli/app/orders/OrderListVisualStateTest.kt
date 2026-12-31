package com.couli.app.orders

import android.app.Application
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.assertNoTextOverflow
import com.couli.app.product.textLayout
import com.couli.feature.orders.OrderTags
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

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderListVisualStateTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { OrderListVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun emptySelfHas96IconCompactHomeActionAndHeading() = empty("self", "还没有自购订单")

    @Test fun emptyShareHas96IconCompactHomeActionAndHeading() = empty("share", "暂无分享订单")

    @Test fun searchSubmitAndClearUseExistingQueryAndCountIs12SpCentered() {
        host.launch(OrderListVisualFixtures.page("search_self"))
        rule.searchInput().performTextInput("纯牛奶")
        assertEquals(1, host.api.calls.size)
        rule.searchInput().performImeAction()
        val count = rule.onNodeWithTag(OrderTags.SEARCH_FOUND).assertIsDisplayed()
        assertEquals(
            12f,
            count
                .textLayout()
                .layoutInput.style.fontSize.value,
            .01f,
        )
        assertEquals(LiveRegionMode.Polite, count.fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
        val page = rule.onNodeWithTag(OrderTags.LIST_PAGE).fetchSemanticsNode()
        assertEquals(
            page.boundsInRoot.center.x,
            count
                .fetchSemanticsNode()
                .boundsInRoot.center.x,
            2f,
        )
        assertEquals("纯牛奶", host.model.controller.state.value.conditions.q)
        rule.onNodeWithTag(OrderTags.SEARCH_CLEAR).performClick()
        assertEquals(null, host.model.controller.state.value.conditions.q)
        assertEquals(3, host.api.calls.size)
    }

    @Test fun shareSearchEmptyShowsScopeNoteAndNoHomeAction() {
        host.launch(OrderListVisualFixtures.page("search_share_empty"), scope = "share")
        rule.searchInput().performTextInput("不存在")
        rule.searchInput().performImeAction()
        rule.onNodeWithTag(OrderTags.SEARCH_EMPTY).assertIsDisplayed()
        rule.onNodeWithText("分享订单只按商品名搜索", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("去首页逛逛").assertDoesNotExist()
        assertEquals(2, host.api.calls.size)
    }

    /** 三种「没有结果」：只有筛选、只有搜索、两者都有；各清各的，都不给【去首页逛逛】。 */
    @Test fun filteredEmptyNamesTheConditionsAndEachButtonClearsOnlyItsOwn() {
        host.launch(OrderListVisualFixtures.one())
        host.api.success(OrderListVisualFixtures.page("list_self_empty"))
        rule.chooseStatus("credited")
        rule.onNodeWithText("没有找到符合条件的订单").assertIsDisplayed()
        rule.onNodeWithText("当前筛选：已结算").assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.CLEAR_SEARCH).assertDoesNotExist()
        rule.searchInput().performTextInput("不存在")
        rule.searchInput().performImeAction()
        rule.runOnIdle { host.model.controller.selectPlatform("jd") }
        rule.waitForIdle()
        rule.onNodeWithText("当前筛选：已结算、京东").assertIsDisplayed()
        rule.onNodeWithText("去首页逛逛").assertDoesNotExist()
        val before = host.api.calls.size
        rule.onNodeWithTag(OrderTags.CLEAR_FILTERS).performClick()
        rule.waitForIdle()
        assertEquals("清除筛选只查一次", before + 1, host.api.calls.size)
        val kept = host.model.controller.state.value.conditions
        assertEquals(listOf("all", null, null, "不存在"), listOf(kept.group, kept.platform, kept.month, kept.q))
        rule.onNodeWithText("没有找到相关订单").assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.CLEAR_FILTERS).assertDoesNotExist()
        rule.onNodeWithTag(OrderTags.CLEAR_SEARCH).performClick()
        rule.waitForIdle()
        assertEquals(null, host.model.controller.state.value.conditions.q)
        assertEquals("", host.model.input.value)
        rule.onNodeWithTag(OrderTags.EMPTY).assertIsDisplayed()
        assertEquals(before + 2, host.api.calls.size)
    }

    /** 【联系客服】在有订单、空态、筛选为空三种情况都有，来源写订单列表。 */
    @Test fun contactRowIsAtTheEndOfEveryListWithTheListAsItsSource() {
        host.launch(OrderListVisualFixtures.one())
        rule.onNodeWithTag(OrderTags.CONTACT_CS).performScrollTo().performClick()
        host.refresh(OrderListVisualFixtures.page("list_self_empty"))
        rule.onNodeWithTag(OrderTags.CONTACT_CS).performScrollTo().performClick()
        rule.chooseStatus("credited")
        rule.onNodeWithTag(OrderTags.CONTACT_CS).performScrollTo().performClick()
        assertEquals(List(3) { "OrderList" }, host.contacts)
        assertTrue(host.opened.isEmpty())
    }

    /** 同步说明：没有筛选且有订单时才说；筛选、空态、出错都不说。 */
    @Test fun syncNoteOnlyAboveAnUnfilteredListWithOrders() {
        host.launch(OrderListVisualFixtures.one())
        rule.onNodeWithTag(OrderTags.SYNC_NOTE).assertIsDisplayed()
        rule.chooseStatus("estimating")
        rule.onNodeWithTag(OrderTags.CARD_PREFIX + "A").assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.SYNC_NOTE).assertDoesNotExist()
        rule.chooseStatus("all")
        rule.onNodeWithTag(OrderTags.SYNC_NOTE).assertIsDisplayed()
        host.refresh(OrderListVisualFixtures.page("list_self_empty"))
        rule.onNodeWithTag(OrderTags.SYNC_NOTE).assertDoesNotExist()
    }

    /** 列表末尾：到底写「没有更多了」；带搜索词时换成笔数；还有下一页时两句都不写。 */
    @Test fun endLineOnlyAfterTheLastPageAndIsReplacedByTheCountWhenSearching() {
        host.launch(OrderListVisualFixtures.page())
        rule.onNodeWithTag(OrderTags.LIST).performScrollToIndex(6)
        rule.onNodeWithTag(OrderTags.LOAD_MORE).assertExists()
        rule.onNodeWithTag(OrderTags.END).assertDoesNotExist()
        host.api.nextHold?.complete(Unit)
        rule.waitForIdle()
        rule.onNodeWithTag(OrderTags.LIST).performScrollToIndex(7)
        rule.onNodeWithTag(OrderTags.END).assertIsDisplayed()
        rule.onNodeWithText("没有更多了").assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.LOAD_MORE).assertDoesNotExist()
        host.api.success(OrderListVisualFixtures.page("search_self"))
        rule.runOnIdle { host.model.controller.submitQuery("纯牛奶") }
        rule.waitForIdle()
        rule.onNodeWithText("找到 1 笔订单").assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.END).assertDoesNotExist()
    }

    /** 42901 禁用期内：清除、筛选、搜索都不可点；分享说明不受影响。 */
    @Test fun rateLimitDisablesClearButtonsButNotTheShareHelp() {
        host.launch(OrderListVisualFixtures.one("E"), scope = "share")
        host.api.success(OrderListVisualFixtures.page("list_share_empty"))
        rule.runOnIdle { host.model.controller.submitQuery("不存在") }
        rule.chooseStatus("credited")
        // 禁用期与详情、待跟单共用一份：别处触发后，已显示的空态原样留着，只是按钮不可点
        rule.runOnIdle { host.rateGate.start(60_000) }
        rule.waitForIdle()
        rule.onNodeWithTag(OrderTags.CLEAR_FILTERS).assertIsNotEnabled()
        rule.onNodeWithTag(OrderTags.CLEAR_SEARCH).assertIsNotEnabled()
        rule.onNodeWithTag(OrderTags.FILTER_STATUS).assertIsNotEnabled()
        rule.onNodeWithTag(OrderTags.SHARE_HELP).performClick()
        rule.onNodeWithTag(OrderTags.SHARE_HELP_SHEET).assertIsDisplayed()
    }

    @Test fun firstPageErrorKeepsTraceAndRetryFetchesOnceWithoutFakeEmptyState() {
        host.api.fail()
        host.launch()
        rule.onNodeWithTag(OrderTags.ERROR).assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.EMPTY).assertDoesNotExist()
        rule.onNodeWithText("abc123", substring = true, useUnmergedTree = true).assertIsDisplayed()
        host.api.success(OrderListVisualFixtures.one())
        rule.onNode(hasText("重试") and hasClickAction()).performClick()
        rule.onNodeWithTag(OrderTags.CARD_PREFIX + "A").assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.ERROR).assertDoesNotExist()
        assertEquals(2, host.api.calls.size)
    }

    @Test fun paginationFailureKeepsExistingCardsAndRetriesExactCursorOnce() {
        host.api.nextAnswer = OrderListVisualApi.failure()
        host.api.nextHold = null
        host.launch()
        rule.onNodeWithTag(OrderTags.LIST).performScrollToIndex(4)
        rule.onNodeWithTag(OrderTags.RETRY).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag(OrderTags.LOAD_MORE_ERROR).assertIsDisplayed()
        assertEquals(
            listOf("A", "B", "M", "C", "J"),
            host.model.controller.state.value.items
                .map { it.orderId },
        )
        val failedQuery =
            host.api.calls
                .last()
                .query
        host.api.nextAnswer =
            com.couli.core.network.ApiResult
                .Success(OrderListVisualFixtures.page("next_page"), null, null)
        val before = host.api.calls.size
        rule.onNodeWithTag(OrderTags.RETRY).performClick()
        assertEquals(before + 1, host.api.calls.size)
        assertEquals(
            failedQuery,
            host.api.calls
                .last()
                .query,
        )
        assertEquals(
            listOf("A", "B", "M", "C", "J", "C_PAGE_2"),
            host.model.controller.state.value.items
                .map { it.orderId },
        )
        assertTrue(host.model.controller.state.value.endReached)
        assertTrue(host.opened.isEmpty())
    }

    @Test fun staleBannerReadsCachedTimePolitelyAndRefreshClearsIt() {
        host.stale(OrderListVisualFixtures.one())
        host.launch(OrderListVisualFixtures.one())
        val banner = rule.onNodeWithTag(OrderTags.STALE).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, banner.config[SemanticsProperties.LiveRegion])
        rule.onNodeWithText("09:30", substring = true, useUnmergedTree = true).assertIsDisplayed()
        host.api.success(OrderListVisualFixtures.one())
        rule.onNode(hasText("重试") and hasClickAction() and hasAnyAncestor(hasTestTag(OrderTags.STALE))).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(OrderTags.STALE).assertDoesNotExist()
        rule.onNodeWithTag(OrderTags.CARD_PREFIX + "A").assertIsDisplayed()
        assertEquals(2, host.api.calls.size)
    }

    @Test fun historyHintStaysReadableAtEndAndDoesNotGenerateAnotherPage() {
        host.launch(OrderListVisualFixtures.page("history"))
        rule.onNodeWithTag(OrderTags.LIST).performScrollToIndex(6)
        val hint = rule.onNodeWithTag(OrderTags.HISTORY_HINT).assertIsDisplayed()
        hint.assertNoTextOverflow()
        assertEquals(
            12f,
            hint
                .textLayout()
                .layoutInput.style.fontSize.value,
            .01f,
        )
        assertEquals(1, host.api.calls.size)
    }

    @Test
    @Config(qualifiers = "w320dp-h1000dp-xhdpi")
    fun selfEmptyMessageWrapsAtDoubleFontSize() {
        host.launch(OrderListVisualFixtures.page("list_self_empty"), dark = true, fontScale = 2f)
        val message = rule.onNodeWithText("通过凑狸下单后，订单会显示在这里。看不到订单？点「订单帮助」查看原因。", useUnmergedTree = true)
        message.performScrollTo().assertNoTextOverflow()
        rule
            .onNodeWithText("去首页逛逛")
            .performScrollTo()
            .fetchSemanticsNode()
            .assertTouch48()
    }

    private fun empty(
        scope: String,
        title: String,
    ) {
        host.launch(OrderListVisualFixtures.page("list_${scope}_empty"), scope = scope)
        rule.onNodeWithTag(OrderTags.EMPTY).assertIsDisplayed()
        if (scope == "self") {
            rule.onNodeWithText("通过凑狸下单后，订单会显示在这里。看不到订单？点「订单帮助」查看原因。").assertExists()
            rule.onNodeWithText("找回", substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
        val heading = rule.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        assertTrue(heading.config.contains(SemanticsProperties.Heading))
        val action = rule.onNodeWithText("去首页逛逛").fetchSemanticsNode()
        action.assertTouch48()
        val empty = rule.onNodeWithTag(OrderTags.EMPTY).fetchSemanticsNode()
        assertTrue("空态按钮不是通栏", action.boundsInRoot.width < empty.boundsInRoot.width * .8f)
        rule.withOrderPixels(empty) { bitmap ->
            val d = empty.layoutInfo.density.density
            val blocks = orderSkeletonBlocks(bitmap, empty.boundsInRoot, host.muted.toArgb(), d.toInt())
            assertTrue("96dp 图标底块", blocks.any { kotlin.math.abs(it.width / d - 96) < 2 && kotlin.math.abs(it.height / d - 96) < 2 })
        }
        rule.onNodeWithText("去首页逛逛").performClick()
        assertEquals(listOf("Home" to JsonObject(emptyMap())), host.opened)
        assertFalse(host.copies.isNotEmpty())
        assertEquals(1, host.api.calls.size)
    }
}
