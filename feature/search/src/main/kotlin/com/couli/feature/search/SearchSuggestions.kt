package com.couli.feature.search

import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 每个搜索页只在进入输入态后请求一次。默认词仅作占位，不代替用户输入，也不写入历史。
 * 请求本身由 [fetch] 给出（SearchViewModel.kt 里的 hotWords）：视图目录里的文件不直接发请求。
 */
internal class SearchSuggestions(
    private val api: PageApi,
    private val scope: CoroutineScope,
    private val fetch: suspend (CallOwnership) -> ApiResult,
) {
    private val state = MutableStateFlow(SearchWords())
    val content = state.asStateFlow()
    private var requested = false
    private var owner: CallOwnership? = null

    @Volatile private var closed = false

    fun load() {
        if (requested || closed) return
        requested = true
        val epochs = api.epochs()
        val ticket = CallOwnership(epochs) { !closed }
        owner = ticket
        scope.launch {
            if (closed) return@launch
            val result = fetch(ticket)
            owner = null
            if (!closed && api.epochs() == epochs && result is ApiResult.Success) {
                state.value = searchWords(result.data)
            }
        }
    }

    fun leave() {
        closed = true
        owner?.let(api::cancelOwned)
        owner = null
        state.value = SearchWords()
    }
}

internal data class SearchWords(
    val placeholder: String? = null,
    val words: List<String> = emptyList(),
)

/** F-PROD-03：匹配只读本机已有的两份词表。保留来源，热词点击只能走关键词检索。 */
internal data class SearchMatch(
    val word: String,
    val fromHistory: Boolean,
)

internal fun prefixMatches(
    input: String,
    history: List<String>,
    hotWords: List<String>,
): List<SearchMatch> {
    val prefix = SearchQuery.normalizeKeyword(input)
    if (prefix.isEmpty()) return emptyList()
    val seen = mutableSetOf<String>()
    return buildList {
        fun appendMatches(
            words: List<String>,
            fromHistory: Boolean,
        ) {
            for (word in words) {
                if (word.startsWith(prefix, ignoreCase = true) && seen.add(word.lowercase())) {
                    add(SearchMatch(word, fromHistory))
                }
            }
        }
        appendMatches(history, fromHistory = true)
        appendMatches(hotWords, fromHistory = false)
    }
}

private const val WORD_LIMIT = 20
private const val CHIP_LIMIT = 10

internal fun searchWords(data: JsonElement?): SearchWords {
    val root = data as? JsonObject ?: return SearchWords()
    val words =
        (root["hot_words"] as? JsonArray)
            .orEmpty()
            .mapNotNull { (it as? JsonObject)?.get("text").word() }
            .distinct()
            .take(CHIP_LIMIT)
    return SearchWords(root["default_word"].word(), words)
}

private fun JsonElement?.word(): String? =
    (this as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?.trim()
        ?.takeIf { it.codePointCount(0, it.length) in 1..WORD_LIMIT && it.none(Char::isISOControl) }
