package com.couli.feature.search

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 热门搜索词（B4-07）：每页只取一次、取不到就不显示、不替用户发起搜索。 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchSuggestionsTest {
    private val api = FakeApi()

    private fun operations() = api.calls.map { it.call.operationId }

    @Test fun onePageAsksOnceAndCleansTheWords() =
        runTest {
            val suggestions = hotWords(api, backgroundScope)
            repeat(3) { suggestions.load() }
            runCurrent()
            assertEquals(listOf("getSearchHotWords"), operations())
            api.complete(0, """{"hot_words":[{"text":" 纸巾 "},{"text":"纸巾"},{"text":""},{"text":"牛奶"}],"default_word":" 早餐 "}""")
            runCurrent()
            assertEquals(SearchWords("早餐", listOf("纸巾", "牛奶")), suggestions.content.value)
        }

    @Test fun nothingIsShownForBrokenOrMissingData() {
        listOf(
            "{}",
            "[]",
            """{"hot_words":"纸巾","default_word":3}""",
            """{"hot_words":[1,null,{"text":1},{"text":"一二三四五六七八九十一二三四五六七八九十多"}],"default_word":null}""",
        ).forEach { assertEquals(it, SearchWords(), searchWords(Json.parseToJsonElement(it))) }
        assertEquals(SearchWords(), searchWords(null))
    }

    @Test fun atMostTenWords() {
        val many = (1..15).joinToString(",") { """{"text":"词$it"}""" }
        assertEquals(10, searchWords(Json.parseToJsonElement("""{"hot_words":[$many]}""")).words.size)
    }

    @Test fun aReplyAfterLeavingIsDropped() =
        runTest {
            val suggestions = hotWords(api, backgroundScope)
            suggestions.load()
            runCurrent()
            suggestions.leave()
            assertFalse(
                api.calls
                    .single()
                    .owner
                    .stillOwned(),
            )
            api.complete(0, """{"hot_words":[{"text":"迟到"}]}""")
            runCurrent()
            assertEquals(SearchWords(), suggestions.content.value)
            suggestions.load()
            runCurrent()
            assertEquals("离开后不再请求", 1, api.calls.size)
        }

    @Test fun tappingAWordSearchesItOnce() =
        runTest {
            val history = SearchHistory()
            val controller = SearchController(api, OnlyTaobao, backgroundScope) { testScheduler.currentTime }
            controller.open(null, null)
            runCurrent()
            assertTrue("进页不自动搜", api.calls.isEmpty())
            assertTrue(controller.searchWord("纸巾", {}, history))
            runCurrent()
            assertEquals(listOf(SearchController.SEARCH_PRODUCTS), operations())
            assertEquals("纸巾", controller.state.value.keyword)
            controller.leave()
        }

    private class Pending(
        val call: ApiCall,
        val owner: CallOwnership,
        val result: CompletableDeferred<ApiResult> = CompletableDeferred(),
    )

    private class FakeApi : PageApi {
        val calls = mutableListOf<Pending>()

        override suspend fun send(call: ApiCall): ApiResult =
            Pending(call, checkNotNull(call.ownership)).also { calls += it }.result.await()

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs(): CallEpochs = CallEpochs(0, 0)

        fun complete(
            index: Int,
            data: String,
        ) {
            calls[index].result.complete(ApiResult.Success(Json.parseToJsonElement(data), "trace", null))
        }
    }

    private object OnlyTaobao : SearchConfigPort {
        override fun statusLayers(): JsonObject = Json.parseToJsonElement("""{"current":{"taobao":"on"}}""").jsonObject

        override fun refresh() = Unit

        override fun issuedMark(): Long = 0

        override fun appliedMark(): Long = 0

        override fun subscribe(listener: () -> Unit): () -> Unit = {}
    }
}
