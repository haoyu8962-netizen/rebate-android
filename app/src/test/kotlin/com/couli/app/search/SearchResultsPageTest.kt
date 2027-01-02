package com.couli.app.search

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag as tagMatcher
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.search.visual.SearchVisualApi
import com.couli.app.search.visual.SearchVisualFixtures
import com.couli.app.search.visual.SearchVisualHost
import com.couli.core.network.ApiResult
import com.couli.core.network.percentEncode
import com.couli.feature.search.PricePreset
import com.couli.feature.search.SearchPhase
import com.couli.feature.search.SearchTags
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 搜索结果页的排序与筛选、价格半屏、断网与出错、翻页与骨架（app-search 规格 §1、§2，BR-TEXT-14 表 B / 表 C）。
 * 真实 SearchScreen / ViewModel / Controller，只替换网络、配置和外部出口。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@Suppress("TooManyFunctions") // 规格逐条
class SearchResultsPageTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { SearchVisualHost(rule) }
    private val word = "q=" + percentEncode(SearchVisualFixtures.query("normal"))

    @After fun close() = host.close()

    private fun queries() = host.api.calls.map { it.query }

    // ---------------------------------------------------------------- 换平台

    @Test fun switchingPlatformKeepsTheWordAndResetsSortAndFilters() {
        host.launch()
        host.sortBy("sales_desc")
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        host.openPrice()
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        rule.onNodeWithTag(SearchTags.TAB_PREFIX + "jd").performClick()
        rule.waitForIdle()
        assertEquals("$word&platform=jd&sort=relevance", queries().last())
        rule.onNodeWithTag(SearchTags.SORT).assertTextEquals("综合排序")
        rule.onNodeWithTag(SearchTags.COUPON).assertIsNotSelected()
        rule.onNodeWithTag(SearchTags.PRICE).assertTextEquals("价格")
    }

    @Test fun anAutomaticPlatformSwitchAlsoResetsSortAndFilters() {
        host.launch()
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        host.api.answer = { call ->
            if (call.query.orEmpty().contains("platform=taobao")) {
                SearchVisualApi.failure("disabled")
            } else {
                SearchVisualApi.success(SearchVisualFixtures.page())
            }
        }
        host.sortBy("sales_desc")
        assertEquals("$word&platform=jd&sort=relevance", queries().last())
        rule.onNodeWithTag(SearchTags.COUPON).assertIsNotSelected()
        rule.onNodeWithTag(SearchTags.NOTICE).assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 价格

    /** 一个字一个字输入时，不该有的字不上屏，其余照常。 */
    @Test fun priceTypingOnlyTakesDigitsAndOneDotWithTwoDecimals() {
        host.launch()
        host.openPrice("", "")
        "1a2..3.45".forEach { rule.onNodeWithTag(SearchTags.PRICE_MIN).performTextInput(it.toString()) }
        "-20元".forEach { rule.onNodeWithTag(SearchTags.PRICE_MAX).performTextInput(it.toString()) }
        assertEquals("12.34", typed(SearchTags.PRICE_MIN))
        assertEquals("20", typed(SearchTags.PRICE_MAX))
    }

    /** 整段粘贴的不是一个金额：不拼凑成别的数，框里保持原样。 */
    @Test fun pastingSomethingThatIsNotAnAmountLeavesTheBoxAsItWas() {
        host.launch()
        host.openPrice("5", "")
        listOf("-20元", "1a2..3.45", "1.2.3", "20-50", "12,34", "约20", "20 30").forEach { pasted ->
            rule.onNodeWithTag(SearchTags.PRICE_MIN).performTextReplacement(pasted)
            assertEquals("整段换成「$pasted」", "5", typed(SearchTags.PRICE_MIN))
            rule.onNodeWithTag(SearchTags.PRICE_MAX).performTextInput(pasted)
            assertEquals("空框里粘贴「$pasted」", "", typed(SearchTags.PRICE_MAX))
        }
        rule.onNodeWithTag(SearchTags.PRICE_MIN).performTextInput("-2")
        assertEquals("接在已有数字后面", "5", typed(SearchTags.PRICE_MIN))
        listOf("5 30", "5¥30", "5²").forEach { pasted ->
            rule.onNodeWithTag(SearchTags.PRICE_MIN).performTextReplacement(pasted)
            assertEquals("开头和原来一样的「$pasted」", "5", typed(SearchTags.PRICE_MIN))
        }
    }

    @Test fun pastingAnAmountDropsOnlyItsWrapping() {
        host.launch()
        host.openPrice("5", "")
        listOf(
            " 20 " to "20",
            "20元" to "20",
            "¥1,299.50" to "1299.50",
            "￥8 元" to "8",
            "３０" to "30",
            "1,234,567" to "1234567",
            "12.345" to "12.34",
        ).forEach { (pasted, kept) ->
            rule.onNodeWithTag(SearchTags.PRICE_MIN).performTextReplacement(pasted)
            assertEquals("粘贴「$pasted」", kept, typed(SearchTags.PRICE_MIN))
        }
    }

    /** 读屏直接落到输入框上时也要听得到单位。 */
    @Test fun thePriceBoxesAreReadWithTheirUnit() {
        host.launch()
        host.openPrice()
        listOf(SearchTags.PRICE_MIN to "价格下限，单位元", SearchTags.PRICE_MAX to "价格上限，单位元").forEach { (tag, name) ->
            rule.onNodeWithTag(tag).assertContentDescriptionEquals(name)
        }
    }

    /** 半屏开着时收到 42901：【确定】置灰、不说金额不对，填好的留着；到期后能提交。 */
    @Test fun aLimitWhileThePriceSheetIsOpenOnlyDisablesConfirm() {
        host.launch()
        openPriceDuringRequest { SearchVisualApi.failure("limited") }
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).assertIsNotEnabled().performClick()
        rule.onNodeWithTag(SearchTags.PRICE_ERROR).assertDoesNotExist()
        assertEquals("10" to "20", typed(SearchTags.PRICE_MIN) to typed(SearchTags.PRICE_MAX))
        assertEquals(2, host.api.calls.size)
        host.api.answer = { SearchVisualApi.success(SearchVisualFixtures.page()) }
        rule.runOnUiThread {
            host.now += LIMIT_MILLIS
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(LIMIT_MILLIS))
        }
        rule.waitForIdle()
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).assertIsEnabled().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SearchTags.PRICE_MIN).assertDoesNotExist()
        assertEquals("$word&platform=taobao&sort=relevance&has_coupon=true&price_min_fen=1000&price_max_fen=2000", queries().last())
    }

    /** 半屏开着时平台被自动换掉：关掉半屏，没提交的价格不带到新平台。 */
    @Test fun anAutomaticPlatformSwitchClosesThePriceSheetAndDropsTheDraft() {
        host.launch()
        openPriceDuringRequest { query ->
            if ("platform=taobao" in query) SearchVisualApi.failure("disabled") else SearchVisualApi.success(SearchVisualFixtures.page())
        }
        rule.onNodeWithTag(SearchTags.PRICE_MIN).assertDoesNotExist()
        assertEquals("$word&platform=jd&sort=relevance", queries().last())
        rule.onNodeWithTag(SearchTags.PRICE).performClick()
        assertEquals("" to "", typed(SearchTags.PRICE_MIN) to typed(SearchTags.PRICE_MAX))
    }

    @Test fun theLastPlatformClosingAlsoClosesThePriceSheet() {
        host.port.platforms = listOf("taobao")
        host.launch()
        openPriceDuringRequest { SearchVisualApi.failure("disabled") }
        assertEquals(SearchPhase.UNAVAILABLE, host.controller.state.value.phase)
        rule.onNodeWithTag(SearchTags.PRICE_MIN).assertDoesNotExist()
        rule.onNodeWithText("暂不提供搜索").assertIsDisplayed()
    }

    @Test fun outOfRangePriceMarksOnlyTheWrongBoxAndKeepsWhatWasTyped() {
        host.launch()
        host.openPrice("0", "20")
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        rule.onNodeWithText("请输入 0.01 到 100000 之间的金额").assertIsDisplayed()
        assertTrue("下限标错", wrong(SearchTags.PRICE_MIN))
        assertFalse("上限没有错", wrong(SearchTags.PRICE_MAX))
        assertEquals("0" to "20", typed(SearchTags.PRICE_MIN) to typed(SearchTags.PRICE_MAX))
        rule.onNodeWithTag(SearchTags.PRICE_MIN).performTextReplacement("1")
        rule.onNodeWithTag(SearchTags.PRICE_MAX).performTextReplacement("100000.01")
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        assertFalse(wrong(SearchTags.PRICE_MIN))
        assertTrue("上限超出", wrong(SearchTags.PRICE_MAX))
        assertEquals("填错不发请求", 1, host.api.calls.size)
    }

    @Test fun reversedPriceMarksBothBoxesAndOneSideIsEnough() {
        host.launch()
        host.openPrice("30", "20")
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        rule.onNodeWithText("价格下限不能高于价格上限").assertIsDisplayed()
        assertTrue(wrong(SearchTags.PRICE_MIN) && wrong(SearchTags.PRICE_MAX))
        rule.onNodeWithTag(SearchTags.PRICE_MAX).performTextReplacement("")
        rule.onNodeWithText("价格下限不能高于价格上限").assertDoesNotExist()
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SearchTags.PRICE_MIN).assertDoesNotExist()
        assertEquals("$word&platform=taobao&sort=relevance&price_min_fen=3000", queries().last())
        rule.onNodeWithTag(SearchTags.PRICE).assertTextEquals("¥30 以上").assertIsSelected()
    }

    @Test fun aPresetOnlyFillsTheBoxesUntilConfirmed() {
        host.launch()
        rule.onNodeWithTag(SearchTags.PRICE).performClick()
        rule.onNodeWithTag(preset(PricePreset.FROM_20_TO_50)).performClick().assertIsSelected()
        rule.onNodeWithTag(preset(PricePreset.UNDER_20)).assertIsNotSelected()
        assertEquals("20" to "50", typed(SearchTags.PRICE_MIN) to typed(SearchTags.PRICE_MAX))
        assertEquals("点档位不请求", 1, host.api.calls.size)
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        rule.waitForIdle()
        assertEquals("$word&platform=taobao&sort=relevance&price_min_fen=2000&price_max_fen=5000", queries().last())
        rule.onNodeWithTag(SearchTags.PRICE).assertTextEquals("¥20–¥50")
    }

    @Test fun closingThePriceSheetKeepsTheAppliedPrice() {
        host.launch()
        host.openPrice("10", "20")
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        rule.onNodeWithTag(SearchTags.PRICE).performClick()
        rule.onNodeWithTag(SearchTags.PRICE_MIN).performTextReplacement("15")
        rule.onNodeWithContentDescription("关闭").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SearchTags.PRICE).assertTextEquals("¥10–¥20")
        rule.onNodeWithTag(SearchTags.PRICE).performClick()
        assertEquals("没提交的改动不留", "10", typed(SearchTags.PRICE_MIN))
        assertEquals(2, host.api.calls.size)
    }

    // ---------------------------------------------------------------- 断网与出错

    @Test fun offlineSaysSoAndRetryKeepsEveryCondition() {
        host.launch()
        host.sortBy("rebate_desc")
        host.api.answer = { SearchVisualApi.noReply("disconnect") }
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        rule.onNodeWithText("网络不可用").assertIsDisplayed()
        rule.onNodeWithText("请检查网络后重试").assertIsDisplayed()
        host.api.answer = { SearchVisualApi.success(SearchVisualFixtures.page()) }
        rule.onNodeWithTag(SearchTags.RETRY).performClick()
        rule.waitForIdle()
        assertEquals("$word&platform=taobao&sort=rebate_desc&has_coupon=true", queries().last())
        assertEquals("重试发的就是刚才那一次", queries()[2], queries()[3])
        assertEquals(SearchPhase.CONTENT, host.controller.state.value.phase)
    }

    @Test fun timeoutAndUnreadableRepliesHaveTheirOwnReason() {
        host.launch("timeout")
        rule.onNodeWithText("加载失败").assertIsDisplayed()
        rule.onNodeWithText("网络不稳定，请重试").assertIsDisplayed()
        host.api.answer = { SearchVisualApi.noReply("malformed_response") }
        rule.onNodeWithTag(SearchTags.RETRY).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("内容没有加载出来，请重试").assertIsDisplayed()
        rule.onNodeWithText("网络不可用").assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 平台关闭搜索

    @Test fun theNoticeCarriesThePasteActionAndNoTraceNumber() {
        host.launch("notice")
        rule.onNodeWithText("淘宝暂不提供搜索，可以粘贴商品链接查返利").assertIsDisplayed()
        rule.onAllNodesWithText("（", substring = true).fetchSemanticsNodes().forEach {
            assertFalse("不是出错，不带追踪号", it.config.toString().contains("000123"))
        }
        rule.onNode(textMatcher("粘贴链接查返利") and hasClickAction()).assertIsEnabled().performClick()
        assertEquals(1, host.pastes)
        assertEquals("粘贴不重搜", 2, host.api.calls.size)
    }

    @Test fun theNoticePasteActionFollowsTheSharedDisablePeriod() {
        host.pasteEnabled = false
        host.launch("notice")
        rule.onNode(textMatcher("粘贴链接查返利") and hasClickAction()).assertIsNotEnabled().performClick()
        assertEquals(0, host.pastes)
    }

    @Test fun withoutConsentNothingMentionsPasting() {
        host.paste = false
        host.launch("notice")
        rule.onNodeWithText("淘宝暂不提供搜索").assertIsDisplayed()
        rule.onAllNodesWithText("粘贴", substring = true).fetchSemanticsNodes().let { assertTrue("$it", it.isEmpty()) }
    }

    @Test fun withoutConsentTheUnavailablePageDoesNotMentionPasting() {
        host.paste = false
        host.launch("disabled")
        rule.onNodeWithText("暂不提供搜索").assertIsDisplayed()
        rule.onAllNodesWithText("粘贴", substring = true).fetchSemanticsNodes().let { assertTrue("$it", it.isEmpty()) }
        rule.onNodeWithTag(SearchTags.RETRY).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 空结果

    @Test fun theEmptyHintDoesNotSuggestAnotherPlatformWhenThereIsOnlyOne() {
        host.port.platforms = listOf("taobao")
        host.launch("empty_plain")
        rule.onNodeWithText("换个关键词试试").assertIsDisplayed()
    }

    @Test fun theEmptyHintSuggestsAnotherPlatformWhenThereAreMore() {
        host.launch("empty_plain")
        rule.onNodeWithText("换个关键词，或换个平台试试").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 翻页

    /** 前面几页一张能显示的都没有、联盟又说还有：接着取，不说「没有找到」。 */
    @Test fun pagesWithNothingToShowAreSkipped() {
        host.api.answer = { call ->
            val n = host.api.calls.size
            SearchVisualApi.success(if (n < 3) page(emptyList(), "c$n") else page(listOf(SearchVisualFixtures.card("tb_single")), null))
        }
        launchAnswered()
        assertEquals(listOf(null, "c1", "c2"), queries().map { cursorOf(it) })
        assertEquals(SearchPhase.CONTENT, host.controller.state.value.phase)
        rule.onNodeWithTag(SearchTags.RETRY).assertDoesNotExist()
    }

    @Test fun fiveEmptyPagesStopAndRetryContinuesFromTheSamePlace() {
        host.api.answer = { SearchVisualApi.success(page(emptyList(), "c${host.api.calls.size}")) }
        launchAnswered()
        assertEquals("连着五页空就停", 5, host.api.calls.size)
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToNode(tagMatcher(SearchTags.LOAD_MORE_ERROR))
        rule.onNodeWithTag(SearchTags.LOAD_MORE_ERROR).assertIsDisplayed()
        rule.onNodeWithTag(SearchTags.END).assertDoesNotExist()
        rule.onNodeWithTag(SearchTags.RETRY).performClick()
        rule.waitForIdle()
        assertEquals("接着原来的位置", "c5", cursorOf(queries()[5]))
        assertEquals("又最多取五页", 10, host.api.calls.size)
    }

    /** 已经有卡，后面几页一张能显示的都没有：不用再动手指，接着取到有卡的那一页。 */
    @Test fun aPageWithNothingToShowAfterSomeCardsIsSkippedToo() {
        answerPages { n ->
            when (n) {
                1 -> page(cards(1), "c1")
                2 -> page(listOf(offShelf("gone")), "c2")
                3 -> page(emptyList(), "c3")
                else -> page(cards(4), null)
            }
        }
        launchAnswered()
        assertEquals(listOf(null, "c1", "c2", "c3"), queries().map { cursorOf(it) })
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToNode(tagMatcher(SearchTags.END))
        rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:page-4").assertExists()
        rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:gone").assertDoesNotExist()
    }

    @Test fun fiveEmptyPagesAfterSomeCardsStopWithRetry() {
        answerPages { n -> page(if (n == 1) cards(1) else emptyList(), "c$n") }
        launchAnswered()
        assertEquals("一页有卡、连着五页空", 6, host.api.calls.size)
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToNode(tagMatcher(SearchTags.LOAD_MORE_ERROR))
        rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:page-1").assertExists()
        rule.onNodeWithTag(SearchTags.END).assertDoesNotExist()
    }

    /** 空页是连着数的：中间有一页出了卡就重新数，翻多少页都不会说加载失败。 */
    @Test fun manyPagesWithCardsNeverCountAsFailing() {
        answerPages { n -> page(if (n % 2 == 1) cards(n) else emptyList(), if (n < 15) "c$n" else null) }
        launchAnswered()
        repeat(15) {
            val last = host.controller.state.value.items.size
            rule.onNodeWithTag(SearchTags.RESULTS).performScrollToIndex(last)
            rule.waitForIdle()
        }
        assertEquals(15, host.api.calls.size)
        assertEquals(8, host.controller.state.value.items.size)
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToNode(tagMatcher(SearchTags.END))
        rule.onNodeWithTag(SearchTags.LOAD_MORE_ERROR).assertDoesNotExist()
    }

    @Test fun aFailedPageKeepsTheCardsAndOnlyOffersRetry() {
        host.launch("paging_error")
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToNode(tagMatcher(SearchTags.LOAD_MORE_ERROR))
        rule.onNodeWithText("加载失败").assertIsDisplayed()
        rule.onNodeWithTag(SearchTags.RETRY).assertIsEnabled()
        rule.onNodeWithText("加载更多").assertDoesNotExist()
        rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:sample-tb_single").assertExists()
    }

    /** 标题和主图都缺的不出卡；只缺一个的照常出。 */
    @Test fun aCardWithoutTitleAndImageIsNotShown() {
        val card = SearchVisualFixtures.card("tb_single")

        fun variant(
            id: String,
            title: String,
            image: String?,
        ) = JsonObject(
            card +
                mapOf(
                    "product_key" to JsonPrimitive("taobao:$id"),
                    "title" to JsonPrimitive(title),
                    "image" to (image?.let(::JsonPrimitive) ?: JsonNull),
                ),
        )
        val items =
            listOf(
                variant("broken", " ", null),
                variant("no-image", "只有标题", null),
                variant("no-title", "", "https://img.example.com/a.jpg"),
            )
        host.api.answer = { SearchVisualApi.success(page(items, null)) }
        launchAnswered()
        rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:broken").assertDoesNotExist()
        rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:no-image").assertExists()
        rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:no-title").assertExists()
    }

    @Test fun aRecommendationWithoutTitleAndImageIsNotShown() {
        val blank = mapOf("product_key" to JsonPrimitive("taobao:broken"), "title" to JsonPrimitive(""), "image" to JsonNull)
        val broken = JsonObject(SearchVisualFixtures.card("tb_single") + blank)
        host.api.answer = { SearchVisualApi.success(SearchVisualFixtures.page(emptyList(), cards(1) + broken)) }
        launchAnswered()
        assertEquals(SearchPhase.EMPTY, host.controller.state.value.phase)
        rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:page-1").assertExists()
        rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:broken").assertDoesNotExist()
    }

    /** 口径说明在列表末尾出一次，翻页失败时也在。 */
    @Test fun theDisclaimerStaysAtTheEndInEveryFooterState() {
        host.launch("paging_error")
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToNode(tagMatcher(SearchTags.DISCLAIMER))
        assertEquals(1, rule.onAllNodesWithTag(SearchTags.DISCLAIMER).fetchSemanticsNodes().size)
        val error = rule.onNodeWithTag(SearchTags.LOAD_MORE_ERROR).fetchSemanticsNode().boundsInRoot
        val note = rule.onNodeWithTag(SearchTags.DISCLAIMER).fetchSemanticsNode().boundsInRoot
        assertTrue("在末行下面", note.top >= error.bottom)
    }

    // ---------------------------------------------------------------- 骨架

    @Test fun aFastReplyNeverFlashesTheSkeleton() {
        rule.mainClock.autoAdvance = false
        host.launch("loading")
        rule.mainClock.advanceTimeBy(SHORT_WAIT)
        rule.onAllNodesWithContentDescription("加载中").fetchSemanticsNodes().let { assertTrue("还没到出骨架的时候", it.isEmpty()) }
        rule.runOnIdle { host.api.hold?.complete(Unit) }
        rule.mainClock.advanceTimeBy(SHORT_WAIT)
        rule.onNodeWithTag(SearchTags.RESULTS).assertExists()
        rule.onAllNodesWithContentDescription("加载中").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test fun aSlowReplyShowsThreeSkeletonsThenTheResults() {
        rule.mainClock.autoAdvance = false
        host.launch("loading")
        rule.mainClock.advanceTimeBy(LONG_WAIT)
        assertEquals(3, rule.onAllNodesWithContentDescription("加载中").fetchSemanticsNodes().size)
        rule.runOnIdle { host.api.hold?.complete(Unit) }
        rule.mainClock.advanceTimeBy(LONG_WAIT)
        rule.onNodeWithTag(SearchTags.RESULTS).assertExists()
    }

    // ---------------------------------------------------------------- 辅助

    /** 用已经设好的回答打开页面（[SearchVisualHost.launch] 会换掉回答，所以先挂住第一次请求）。 */
    private fun launchAnswered() {
        val answer = host.api.answer
        host.launch("loading")
        host.api.answer = answer
        rule.runOnIdle { (host.api.hold as CompletableDeferred<Unit>).complete(Unit) }
        host.api.hold = null
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(LONG_WAIT)
        rule.waitForIdle()
    }

    /** 换条件的请求还没回来时打开价格半屏、填好 10–20，再放行这次请求。 */
    private fun openPriceDuringRequest(answer: (query: String) -> ApiResult) {
        val hold = CompletableDeferred<Unit>()
        host.api.hold = hold
        host.api.answer = { answer(it.query.orEmpty()) }
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        host.openPrice("10", "20")
        host.api.hold = null
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
    }

    /** 第 n 次请求回答第 n 页。 */
    private fun answerPages(nth: (Int) -> JsonObject) {
        host.api.answer = { SearchVisualApi.success(nth(host.api.calls.size)) }
    }

    /** 第 [n] 页的一张普通卡。 */
    private fun cards(n: Int) =
        listOf(
            JsonObject(SearchVisualFixtures.card("tb_single") + ("product_key" to JsonPrimitive("taobao:page-$n"))),
        )

    private fun offShelf(id: String) =
        JsonObject(
            SearchVisualFixtures.card("tb_single") +
                mapOf("product_key" to JsonPrimitive("taobao:$id"), "availability" to JsonPrimitive("off_shelf")),
        )

    private fun page(
        items: List<JsonObject>,
        cursor: String?,
    ) = JsonObject(
        SearchVisualFixtures.page(items) +
            mapOf("has_more" to JsonPrimitive(cursor != null), "next_cursor" to (cursor?.let(::JsonPrimitive) ?: JsonNull)),
    )

    private fun cursorOf(query: String?): String? =
        query
            .orEmpty()
            .substringAfter("cursor=", "")
            .substringBefore("&")
            .ifEmpty { null }

    private fun preset(value: PricePreset) = SearchTags.PRICE_PRESET_PREFIX + value.name

    private fun typed(tag: String): String? =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.EditableText)
            ?.text

    private fun wrong(tag: String): Boolean =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Error) != null

    private companion object {
        const val SHORT_WAIT = 100L
        const val LONG_WAIT = 1_500L

        /** 样例 42901 的禁用时长。 */
        const val LIMIT_MILLIS = 5_000L
    }
}
