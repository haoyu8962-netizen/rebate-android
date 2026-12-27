package com.couli.app.search.visual

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.search.SearchDraftTexts
import com.couli.core.network.CallOwnership
import com.couli.core.network.percentEncode
import com.couli.feature.search.SearchHistory
import com.couli.feature.search.SearchLinkOutcome
import com.couli.feature.search.SearchLinkPort
import com.couli.feature.search.SearchLinkStart
import com.couli.feature.search.SearchPageConfig
import com.couli.feature.search.SearchSubmit
import com.couli.feature.search.SearchTags
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
class SearchInputExperienceTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { SearchVisualHost(rule) }
    private val history = SearchHistory()

    @After fun close() = host.close()

    private fun show(withHotWords: Boolean = true) {
        history.add("抽纸")
        history.add("牛奶糖")
        history.add("牛奶")
        host.api.answer = { call ->
            val words = """{"hot_words":[{"text":"牛奶糖"},{"text":"牛肉干"},{"text":"纯牛奶"},{"text":"苹果"}]}"""
            SearchVisualApi.success(
                if (call.operationId == "getSearchHotWords") Json.parseToJsonElement(words).jsonObject else SearchVisualFixtures.page(),
            )
        }
        host.show(SearchPageConfig(host.api, host.port, SearchDraftTexts, history, showSuggestions = withHotWords))
    }

    @Test fun prefixMatchesAreLocalUniqueAndKeepSourceOrder() {
        show()
        val input = rule.onNodeWithTag(SearchTags.INPUT)
        input.performTextInput("牛")
        val recent = rule.onNodeWithText("牛奶").fetchSemanticsNode().boundsInRoot
        val next = rule.onNodeWithText("牛奶糖").fetchSemanticsNode().boundsInRoot
        val hot = rule.onNodeWithText("牛肉干").fetchSemanticsNode().boundsInRoot
        assertTrue(recent.top < next.top && next.top < hot.top)
        rule.onAllNodesWithText("牛奶糖").assertCountEquals(1)
        rule.onNodeWithText("纯牛奶").assertDoesNotExist()
        rule.onNodeWithText("抽纸").assertDoesNotExist()
        input.performTextReplacement("没有匹配")
        rule.onNodeWithText("牛肉干").assertDoesNotExist()
        rule.onNodeWithText("苹果").assertDoesNotExist()
        input.performTextClearance()
        rule.onNodeWithText("抽纸").assertExists()
        rule.onNodeWithText("苹果").assertExists()
        assertEquals(listOf("getSearchHotWords"), host.api.calls.map { it.operationId })
        assertEquals(listOf("牛奶", "牛奶糖", "抽纸"), history.items)
    }

    @Test fun oneTapOnMatchingHotWordRunsOneKeywordSearch() {
        show()
        rule.onNodeWithTag(SearchTags.INPUT).performTextInput("牛")
        rule.onNodeWithText("牛肉干").performClick()
        rule.waitForIdle()
        assertEquals(listOf("getSearchHotWords", "searchProducts"), host.api.calls.map { it.operationId })
        val call = host.api.calls.last()
        assertTrue(call.query.orEmpty().startsWith("q=" + percentEncode("牛肉干")))
    }

    @Test fun localHistoryWorksWithoutTheHotWordEndpoint() {
        show(withHotWords = false)
        rule.onNodeWithTag(SearchTags.INPUT).performTextInput("牛")
        rule.onNodeWithText("抽纸").assertDoesNotExist()
        rule.onNodeWithText("牛肉干").assertDoesNotExist()
        rule.onNodeWithText("牛奶糖").performClick()
        rule.waitForIdle()
        assertEquals(listOf("searchProducts"), host.api.calls.map { it.operationId })
        val call = host.api.calls.single()
        assertTrue(call.query.orEmpty().startsWith("q=" + percentEncode("牛奶糖")))
    }

    @Test fun clearIsConfirmedAndCancellationIsLossless() {
        show(withHotWords = false)
        rule.onNodeWithTag(SearchTags.HISTORY_CLEAR).performClick()
        rule.onNodeWithText("清空搜索历史？").assertExists()
        rule.onNodeWithText("清空后不能恢复").assertExists()
        val confirm = rule.onNode(hasText("清空") and hasAnyAncestor(isDialog()))
        val oldClick = checkNotNull(confirm.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val cancel = ApplicationProvider.getApplicationContext<Application>().getString(android.R.string.cancel)
        rule.onNode(hasText(cancel) and hasAnyAncestor(isDialog())).performClick()
        rule.onNodeWithText("清空搜索历史？").assertDoesNotExist()
        assertEquals(listOf("牛奶", "牛奶糖", "抽纸"), history.items)
        rule.onNodeWithTag(SearchTags.HISTORY_CLEAR).performClick()
        rule.runOnIdle { oldClick() }
        assertEquals(listOf("牛奶", "牛奶糖", "抽纸"), history.items)
        confirm.performClick()
        rule.onNodeWithText("抽纸").assertDoesNotExist()
        rule.onNodeWithTag(SearchTags.HISTORY_CLEAR).assertDoesNotExist()
        assertTrue(history.items.isEmpty())
        assertTrue(host.api.calls.isEmpty())
    }

    private fun showEmpty(linkSubmit: SearchLinkPort? = null) {
        host.api.answer = { SearchVisualApi.success(SearchVisualFixtures.page(items = emptyList())) }
        host.show(SearchPageConfig(host.api, host.port, SearchDraftTexts, history, query = "牛奶", platform = "jd", linkSubmit = linkSubmit))
    }

    @Test fun recognitionPrefillDoesNotCloseTheEditorOrQueryTheTitleAutomatically() {
        showEmpty(SearchLinkPort { if (it == "待识别") SearchLinkStart.Recognize { PrefillSubmit() } else null })
        val input = rule.onNodeWithTag(SearchTags.INPUT)
        input.performClick()
        input.performTextReplacement("待识别")
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        input.assertTextEquals("回填标题")
        rule.onNodeWithTag(SearchTags.COUPON).assertDoesNotExist()
        assertEquals(1, host.api.calls.size)
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.onNodeWithTag(SearchTags.COUPON).assertExists()
        assertEquals(2, host.api.calls.size)
        val request = host.api.calls.last()
        assertTrue(request.query.orEmpty().startsWith("q=" + percentEncode("回填标题")))
    }

    @Test fun blockedHistoryItemKeepsEditingAndBackRestoresTheLastKeyword() {
        history.add("待识别")
        showEmpty(SearchLinkPort { if (it == "待识别") SearchLinkStart.Blocked else null })
        rule.onNodeWithTag(SearchTags.CLEAR).performClick()
        rule.onNodeWithText("待识别").performClick()
        rule.onNodeWithTag(SearchTags.INPUT).assertTextEquals("待识别")
        rule.onNodeWithTag(SearchTags.COUPON).assertDoesNotExist()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithTag(SearchTags.INPUT).assertTextEquals("牛奶")
        rule.onNodeWithTag(SearchTags.COUPON).assertExists()
        assertEquals(1, host.api.calls.size)
    }

    @Test fun emptyResultsLetTheUserEditWithoutAnotherRequest() {
        showEmpty()
        rule.onNodeWithText("没有找到相关商品").assertExists()
        rule.onNodeWithText("重新搜索").performClick()
        rule.onNodeWithTag(SearchTags.INPUT).assertIsFocused()
        assertEquals(1, host.api.calls.size)
    }

    private class PrefillSubmit : SearchSubmit {
        private var active = true

        override fun owned() = active

        override fun sameIdentity() = true

        override fun drop() {
            active = false
        }

        override suspend fun recognize() = SearchLinkOutcome.Prefill("回填标题")

        override fun ownership(
            live: () -> Boolean,
            onWritten: ((Boolean) -> Unit)?,
        ): CallOwnership = error("标题预填不得同时发出关键词请求")
    }

    @Test fun backCancelsEditingAndPreservesTheCurrentResultsAndFilters() {
        host.launch()
        rule.onNodeWithTag(SearchTags.TAB_PREFIX + "pdd").performClick()
        rule.onNodeWithTag(SearchTags.SORT_PREFIX + "sales_desc").performClick()
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        val before = host.controller.state.value
        val input = rule.onNodeWithTag(SearchTags.INPUT)
        input.performClick()
        input.performTextReplacement("抽纸")
        rule.onNodeWithTag(SearchTags.COUPON).assertDoesNotExist()
        host.back()
        input.assertTextEquals(before.keyword)
        rule.onNodeWithTag(SearchTags.COUPON).assertExists()
        rule.onNodeWithTag(SearchTags.CLEAR).performClick()
        input.assertTextEquals("")
        rule.onNodeWithContentDescription("返回").performClick()
        input.assertTextEquals(before.keyword)
        assertEquals(before, host.controller.state.value)
        assertEquals(4, host.api.calls.size)
        assertEquals(0, host.backs)
    }

    @Test fun cancelKeepsTheResultListAtTheSameProductAndOffset() {
        val sample = SearchVisualFixtures.card("tb_single")
        val items =
            List(15) { index ->
                JsonObject(sample + mapOf("product_key" to JsonPrimitive("taobao:$index"), "item_ref" to JsonPrimitive("ref-$index")))
            }
        host.api.answer = { SearchVisualApi.success(SearchVisualFixtures.page(items)) }
        host.show(SearchPageConfig(host.api, host.port, SearchDraftTexts, history, query = "牛奶"))
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToIndex(7)
        val anchor = rule.onNodeWithTag(SearchTags.CARD_PREFIX + "taobao:6")
        anchor.assertIsDisplayed()
        val before = anchor.fetchSemanticsNode().boundsInRoot
        rule.onNodeWithTag(SearchTags.INPUT).performClick()
        rule.onNodeWithTag(SearchTags.RESULTS).assertDoesNotExist()
        host.back()
        anchor.assertIsDisplayed()
        assertEquals(before, anchor.fetchSemanticsNode().boundsInRoot)
        assertEquals(1, host.api.calls.size)
    }

    @Test fun newWordKeepsThePlatformAndResetsSortingAndFiltersInOneRequest() {
        host.launch()
        rule.onNodeWithTag(SearchTags.TAB_PREFIX + "jd").performClick()
        rule.onNodeWithTag(SearchTags.SORT_PREFIX + "sales_desc").performClick()
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        host.openPrice("10", "20")
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        val input = rule.onNodeWithTag(SearchTags.INPUT)
        input.performClick()
        input.performTextReplacement("抽纸")
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SearchTags.COUPON).assertExists()
        assertEquals(6, host.api.calls.size)
        val last = host.api.calls.last()
        assertEquals("q=" + percentEncode("抽纸") + "&platform=jd&sort=relevance", last.query)
    }

    @Test fun editCanUseHistoryWithoutFetchingAnyNewHotWords() {
        history.add("抽纸")
        host.api.answer = { SearchVisualApi.success(SearchVisualFixtures.page(items = emptyList())) }
        host.show(SearchPageConfig(host.api, host.port, SearchDraftTexts, history, query = "牛奶", showSuggestions = true))
        rule.onNodeWithTag(SearchTags.CLEAR).performClick()
        rule.onNodeWithTag(SearchTags.INPUT).performTextInput("抽")
        rule.onNodeWithText("抽纸").performClick()
        rule.waitForIdle()
        assertEquals(listOf("searchProducts", "searchProducts"), host.api.calls.map { it.operationId })
        rule.onNodeWithTag(SearchTags.INPUT).assertTextEquals("抽纸")
    }

    @Test fun historyRetainsTheLastTwentyDistinctKeywordsInRecencyOrder() {
        (1..24).forEach { history.add("item$it") }
        history.add("item5")
        assertEquals(listOf("item5") + (24 downTo 6).map { "item$it" }, history.items)
    }

    @Test fun clearFiltersKeepsTheQueryAndPlatformAndSearchesOnlyOnce() {
        showEmpty()
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        rule.onNodeWithText("当前筛选：只看有券").assertExists()
        host.openPrice("10", "20")
        rule.onNodeWithTag(SearchTags.PRICE_CONFIRM).performClick()
        rule.onNodeWithText("当前筛选：只看有券、券后", substring = true).assertExists()
        rule.onNodeWithText("清除筛选条件").performClick()
        rule.onNodeWithText("没有找到相关商品").assertExists()
        assertEquals(4, host.api.calls.size)
        val calls = host.api.calls
        assertEquals(calls.first().query, calls.last().query)
    }
}
