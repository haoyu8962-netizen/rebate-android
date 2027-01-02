package com.couli.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.MappedProductCard
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.ProductCardMapper
import com.couli.generated.Sort
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 测试与冒烟用的标记。 */
object SearchTags {
    const val PAGE = "search_page"
    const val INPUT = "search_input"
    const val SUBMIT = "search_submit"
    const val CLEAR = "search_clear"
    const val PASTE_ENTRY = "search_paste_entry"
    const val TAB_PREFIX = "search_tab_"
    const val SORT = "search_sort"

    /** 排序菜单里的各项（菜单打开时才有）。 */
    const val SORT_PREFIX = "search_sort_"
    const val COUPON = "search_filter_coupon"
    const val PRICE = "search_filter_price"
    const val RESULTS = "search_results"
    const val CARD_PREFIX = "search_card_"

    /** 移走买不了的卡后的轻提示。 */
    const val REFUSED = "search_refused"
    const val ERROR = "search_error"
    const val RETRY = "search_retry"
    const val NOTICE = "search_notice"
    const val STALE = "search_stale"
    const val LOAD_MORE = "search_load_more"
    const val LOAD_MORE_ERROR = "search_load_more_error"
    const val END = "search_end"
    const val EMPTY = "search_empty"
    const val UNAVAILABLE = "search_unavailable"
    const val HISTORY_PREFIX = "search_history_"
    const val HISTORY_CLEAR = "search_history_clear"
    const val PRICE_MIN = "search_price_min"
    const val PRICE_MAX = "search_price_max"
    const val PRICE_CONFIRM = "search_price_confirm"
    const val PRICE_RESET = "search_price_reset"

    /** 价格半屏的快捷档位，后接 [PricePreset] 的名字。 */
    const val PRICE_PRESET_PREFIX = "search_price_preset_"
    const val PRICE_ERROR = "search_price_error"

    /** 列表末尾的口径说明（BR-PRICE-03「在列表底部显示一次」）。 */
    const val DISCLAIMER = "search_disclaimer"
}

/** 文案键（草稿表 SearchDraftTexts 三端同名；有契约键的直接用契约键）。 */
internal object SearchKeys {
    const val BACK = "search.back"
    const val PLACEHOLDER = "search.placeholder"
    const val CLEAR = "search.clear"
    const val SUBMIT = "search.submit"
    const val LAYOUT_GRID = "search.layout.grid"
    const val LAYOUT_LIST = "search.layout.list"
    const val LAYOUT_GRID_SHORT = "search.layout.grid.short"
    const val LAYOUT_LIST_SHORT = "search.layout.list.short"
    const val HISTORY_TITLE = "search.history.title"
    const val HISTORY_CLEAR = "search.history.clear"
    const val CLEAR_TITLE = "search.history.clear_confirm.title"
    const val CLEAR_DESCRIPTION = "search.history.clear_confirm.desc"
    const val COUPON = "search.filter.coupon"
    const val PRICE = "search.filter.price"
    const val PRICE_RANGE = "search.filter.price_range"
    const val PRICE_MIN_ONLY = "search.price.at_least"
    const val PRICE_MAX_ONLY = "search.price.at_most"
    const val PRICE_CURRENT = "search.filter.price_current"
    const val SHEET_TITLE = "search.filter.sheet.title"
    const val SHEET_MIN = "search.price.min_label"
    const val SHEET_MAX = "search.price.max_label"

    /** 价格框的读屏名：标签后面带单位。 */
    const val SHEET_FIELD_SPOKEN = "search.price.field_spoken"
    const val SHEET_ANY = "search.filter.sheet.any"
    const val SHEET_NOTE = "search.price.note"
    const val SHEET_RESET = "search.filter.sheet.reset"
    const val SHEET_CONFIRM = "search.filter.sheet.confirm"
    const val EMPTY_TITLE = "search.empty.title"
    const val EMPTY_MESSAGE = "search.empty.desc"
    const val EMPTY_MESSAGE_ONE = "search.empty.desc_one"
    const val EMPTY_FILTERED = "search.empty_filtered.title"
    const val FILTER_CURRENT = "filter.current"
    const val FILTER_SEPARATOR = "filter.separator"
    const val FILTER_CLEAR = "filter.clear"
    const val SEARCH_AGAIN = "product.research"
    const val FALLBACK_TITLE = "search.recommend.title"
    const val FALLBACK_NOTE = "search.recommend.note"
    const val LOADING = "search.loading"
    const val END = "search.end"
    const val STALE = "search.stale_notice"

    /** 平台关闭搜索（BR-TEXT-14 表 B）：能粘贴时用第一句；不能粘贴、三家都关时只说前半句，后半句与按钮另放。 */
    const val SEARCH_DISABLED = "error.50304.search_disabled"
    const val SEARCH_DISABLED_ONLY = "basic.search.disabled"
    const val PASTE_NOTE = "search.unavailable"
    const val PASTE_LINK = "search.paste_link"

    /** 整页出错的标题（断网另有标题，见 [SearchResultView.titleKey]）。 */
    const val LOAD_FAILED = "state.load_failed.title"

    /** 半屏右上关闭的读屏名（契约字典 external_page.close「关闭」）。 */
    const val CLOSE = "external_page.close"
    const val RETRY = "external_page.retry"
    const val GENERIC_ERROR = "error.50001"
    const val PLATFORM_NAME = "platform_name"
    const val TRACE6 = "trace6"

    /** 移走买不了的卡后的轻提示（契约字典 error.<code> 与按钮）。 */
    const val SIMILAR = "btn.search_similar"

    fun refused(code: Int): String = "error.$code"

    fun sort(raw: String): String = if (raw == Sort.RELEVANCE.raw) "search.sort.default" else "search.sort.$raw"
}

/**
 * 搜索页（设计稿 Search、SearchTyping、SearchEmpty、SearchFilterPrice、SearchDisclaimerNote、AdaptNarrowSearch）。
 * ViewModel 取导航回退栈项的 SavedStateHandle（进程被系统回收后按保存的页面状态恢复，A-R2-03）。
 */
@Composable
fun SearchScreen(config: SearchPageConfig) {
    val model: SearchViewModel = viewModel { SearchViewModel(config, createSavedStateHandle()) }
    SearchScreen(model, config)
}

/** 给定 ViewModel 的搜索页（测试里用来模拟「销毁旧 ViewModel、用同一份保存状态新建」）。 */
@Composable
internal fun SearchScreen(
    model: SearchViewModel,
    config: SearchPageConfig,
) {
    Box(Modifier.fillMaxSize()) {
        SearchPage(model, config)
        RefusedNotice(model, config.texts)
    }
}

@Composable
private fun SearchPage(
    model: SearchViewModel,
    config: SearchPageConfig,
) {
    model.update(config)
    val state by model.state.collectAsStateWithLifecycle()
    val input by model.input.collectAsStateWithLifecycle()
    val history by model.history.collectAsStateWithLifecycle()
    val overlay by model.overlay.collectAsStateWithLifecycle()
    val texts = config.texts
    val editor = rememberSearchEditor(state.phase)
    LaunchedEffect(model, editor) {
        model.keywordAccepted.collect { editor.finish() }
    }
    val resultsState = rememberSaveableStateHolder()
    val cancelEdit = {
        model.onInput(state.keyword)
        editor.finish()
    }
    val keyboard = LocalSoftwareKeyboardController.current
    var preferGrid by rememberSaveable { mutableStateOf(false) }
    val cards = rememberSearchCards(model, state, texts)
    // 每张卡 i 的焦点目标（口径说明弹层关闭后把焦点还给它）；不是界面状态，不触发重组
    val infoFocus = remember { HashMap<String, FocusRequester>() }
    // 【价格】按钮的焦点目标（价格半屏关闭后把焦点还给它，SearchFilterPrice-v2）
    val priceFocus = remember { FocusRequester() }
    BackHandler { config.actions.onBack() }
    BackHandler(enabled = editor.active, onBack = cancelEdit)
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(CouliColors.backgroundCanvas)
                .safeDrawingPadding()
                .imePadding()
                .testTag(SearchTags.PAGE),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(modifier = Modifier.widthIn(max = CONTENT_MAX_WIDTH.dp).fillMaxWidth()) {
            val canSwitch = searchGridFits(maxWidth, cards.map { it.second.data }, texts)
            val conditions = if (canSwitch) Modifier.widthIn(max = maxWidth - CouliSizes.touchTarget) else Modifier.fillMaxWidth()
            val grid = canSwitch && preferGrid
            val rows = SearchResultRows(cards.size, leadingItems(state), if (grid) 2 else 1)
            Column(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().background(CouliColors.backgroundSurface)) {
                    // Q10（SearchDisabled）：三家都关时头部只留返回；Q09（SearchTyping-v2）：输入态不画平台 Tab / 排序 / 筛选，进结果态即出现
                    val backOnly = state.phase == SearchPhase.UNAVAILABLE
                    SearchBar(model, input, state, texts, editor, cancelEdit, autoFocus = config.query.isNullOrEmpty())
                    if (!editor.active && state.phase != SearchPhase.IDLE && !backOnly) {
                        if (state.tabs.isNotEmpty()) PlatformTabs(state, texts, model.controller::selectTab)
                        Row {
                            ConditionRow(
                                state,
                                texts,
                                priceFocus,
                                onSort = model.controller::selectSort,
                                onCoupon = model::onCouponToggle,
                                onPrice = model::openPriceFilter,
                                modifier = conditions,
                            )
                            if (canSwitch) SearchLayoutToggle(grid, texts) { preferGrid = !grid }
                        }
                    }
                    SearchDivider()
                }
                SearchPasteResult(config, model)
                val results =
                    SearchResults(cards, rows) {
                        editor.begin(state)
                        editor.focus.requestFocus()
                        keyboard?.show()
                    }
                if (editor.active || state.phase == SearchPhase.IDLE) {
                    SearchInputPage(model, state, history, texts, editor)
                } else {
                    // 改词时保留结果列表的滚动位置，隐藏期间不运行自动翻页。
                    resultsState.SaveableStateProvider("results") {
                        SearchBody(model, state, texts, infoFocus, results)
                    }
                }
            }
        }
    }
    val current = overlay
    if (current is SearchOverlay.Disclaimer) {
        // SearchDisclaimerNote-v2（Q13）：半屏 + 右上关闭 + 通栏描边【知道了】；遮罩、返回、关闭、【知道了】同一个关闭动作，关闭后焦点回该卡 i
        val dismiss = model::dismissOverlay
        CouliSheet(
            title = texts.text(ProductCardKeys.DISCLAIMER_TITLE),
            onDismissRequest = dismiss,
            restoreFocusTo = infoFocus[current.cardKey],
            closeLabel = texts.text(SearchKeys.CLOSE),
            actions = {
                CouliButton(
                    text = texts.text(ProductCardKeys.DISCLAIMER_CLOSE),
                    onClick = dismiss,
                    variant = CouliButtonVariant.SECONDARY,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        ) {
            SearchDisclaimerLines(current.lines)
        }
    }
    if (current == SearchOverlay.PriceFilter) {
        PriceFilterSheet(model, texts, priceFocus)
    }
}

// 粘贴结果（APP-07，30132）：不依赖搜索阶段，粘贴后用户已开始关键词搜索也照样显示（A-R2-02）
@Composable
private fun SearchPasteResult(
    config: SearchPageConfig,
    model: SearchViewModel,
) {
    config.pasteResult?.let { slot ->
        val fill =
            remember(model) {
                { query: String, platform: String? ->
                    model.controller.preferPlatform(platform)
                    model.onInput(query)
                    if (query.isNotEmpty()) model.onSubmit()
                }
            }
        slot(fill)
    }
}

internal data class SearchResults(
    val cards: List<Pair<JsonObject, MappedProductCard>>,
    val rows: SearchResultRows,
    val editQuery: () -> Unit,
)

@Composable
private fun rememberSearchCards(
    model: SearchViewModel,
    state: SearchSnapshot,
    texts: SearchTexts,
): List<Pair<JsonObject, MappedProductCard>> {
    val raw =
        when (state.phase) {
            SearchPhase.CONTENT -> state.items
            SearchPhase.EMPTY -> state.fallbackItems
            else -> return emptyList()
        }
    // 配置变化（platform_status）时重新映射卡片（APP-06a 共性第 27、31 条：订阅配置变化）
    var configTick by remember { mutableIntStateOf(0) }
    DisposableEffect(model) {
        val unsubscribe = model.config.config.subscribe { configTick += 1 }
        onDispose(unsubscribe)
    }
    val port = model.config.config
    // 时间只在结果或配置变化时取一次：这里随整页重组，按当前时间作键会让搜索框每敲一个字都重算全部卡片
    return remember(raw, configTick, texts) {
        val now = model.config.clock()
        raw.map { it to mapCard(it, texts, now, port) }
    }
}

/** 卡片映射：带上此刻的平台购买状态（features.platform_status，APP-06a 共性第 27、31 条）。 */
private fun mapCard(
    card: JsonObject,
    texts: SearchTexts,
    now: Long,
    port: SearchConfigPort,
): MappedProductCard {
    val platform = (card["platform"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    return ProductCardMapper.map(card, texts, now, purchaseStatus = port.platformStatus(platform))
}

/** 大屏（最小宽度 ≥ 600dp）内容限宽并居中（03 §10.4）。 */
private const val CONTENT_MAX_WIDTH = 600
