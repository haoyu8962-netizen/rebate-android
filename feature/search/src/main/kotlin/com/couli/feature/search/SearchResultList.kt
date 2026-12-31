package com.couli.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.couli.core.designsystem.BuyButtonModel
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.DisclaimerFooter
import com.couli.core.designsystem.DisclaimerKeys
import com.couli.core.designsystem.DisclaimerLine
import com.couli.core.designsystem.MappedProductCard
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.ProductCardList
import com.couli.core.designsystem.RestoreLanding
import com.couli.core.designsystem.SkeletonProductCard
import com.couli.core.designsystem.awaitLanding
import com.couli.core.designsystem.offersQuoteButton
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

@Composable
internal fun ResultList(
    model: SearchViewModel,
    state: SearchSnapshot,
    texts: SearchTexts,
    infoFocus: MutableMap<String, FocusRequester>,
    results: SearchResults,
) {
    // F-X-20 / F-X-18（FU-AND-0717，模拟器实走发现）：进程重建后有待执行的一次性恢复时，列表自己不再按系统保存的旧位置恢复（rememberSaveable 的位置
    // 在第一页只够几张卡时会被截到末尾，恢复任务把这次截断当成别人的移动而让位，锚点在第一页末尾时停在上一张卡）：从顶部开始，由恢复任务按锚点定位。
    // 没有待恢复（配置重建、返回本页）照旧沿用保存的位置
    val restoring = remember { model.pendingScroll != null }
    val listState = if (restoring) remember { LazyListState() } else rememberLazyListState()
    val rows = results.rows
    val currentRows by rememberUpdatedState(rows)
    val keyedCards = remember(results.cards) { results.cards.map { cardKey(it.first) to it.second } }
    KeepVisibleItem(listState, rows, state.round, keyedCards, restoring)
    // 只有开始了新一轮查询才回到顶部；返回本页、配置重建、系统回收后恢复（轮次没变）保留滚动位置（03 §10.4，A-R1-06、A-R2-03）
    LaunchedEffect(state.round) {
        if (model.scrolledRound != state.round) {
            model.scrolledRound = state.round
            model.scrollRestored()
            listState.scrollToItem(0)
        }
    }
    LaunchedEffect(listState) {
        // 临时没有可见项（重排、被盖住前后的空帧）时不记：保留最后有效的锚点，只在新一轮查询或真正出栈时重置（APP-06a 共性第 29 条）
        snapshotFlow { viewportAnchor(listState, currentRows) }.filterNotNull().collect(model::onScrolled)
    }
    // 被覆盖 / 进入后台（ON_STOP）：同步写入此刻视口的锚点后冻结记录；回到前台解冻（共性第 32、33 条）
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model, listState) {
        // 页面已出栈（退出动画期间组合与生命周期还在）：持久化入口自己拒绝写入（SearchViewModel.persist，A-R2-04）
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> model.onPageStopped(viewportAnchor(listState, currentRows))
                    Lifecycle.Event.ON_START -> model.onPageStarted()
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    AutoLoadMore(listState, state) { model.controller.loadMore() }
    RestoreScroll(model, listState, rows)
    Column(modifier = Modifier.fillMaxSize()) {
        ResultItems(model, state, texts, infoFocus, listState, results)
        ScreenDisclaimer(listState, keyedCards, rows.columns)
    }
}

/** [ResultItems] 里的项数：提示 +（空态 + 推荐标题）+ 卡片 + 底部。 */
private fun listItemCount(
    state: SearchSnapshot,
    cards: Int,
    hasFallback: Boolean,
): Int {
    val emptyItems = if (state.phase == SearchPhase.EMPTY) 1 + (if (hasFallback) 1 else 0) else 0
    return 1 + emptyItems + cards + 1
}

/** 此刻视口的锚点：顶部可见项与偏移、最后一个可见项；临时没有可见项时为 null。 */
private fun viewportAnchor(
    listState: LazyListState,
    rows: SearchResultRows,
): ScrollAnchor? {
    val last =
        listState.layoutInfo.visibleItemsInfo
            .lastOrNull()
            ?.index ?: return null
    return ScrollAnchor(
        rows.itemIndex(listState.firstVisibleItemIndex),
        listState.firstVisibleItemScrollOffset,
        rows.itemIndex(last, last = true),
    )
}

/**
 * 列表此刻的位置（恢复任务比对用）：顶部可见项与偏移、已布局的项数、是否有滚动在进行；[leading] 是卡片之前的非卡片项数（提示行，空态
 * 时加空态与推荐标题），这些项可能是零高度，列表在顶部时顶部可见项可以是其中任一项之后的第一项。
 * [key] 是顶部可见项的稳定 key（LazyColumn item key；前插 / 前删时同一项按 key 留在原处，位移的证据）；[atEnd] 是列表已到真实底部
 * （不能再向后滚，底部截断的证据）。[zeroLeading] 是此刻能证明为零高度的前置项数（从第 0 项起连续；提示行没有内容时为 1，空态与推荐标题
 * 总有高度），「仍在顶部」只在顶部可见项不越过它们时成立（F2-03）。
 */
internal data class ListPosition(
    val index: Int,
    val offset: Int,
    val count: Int,
    val scrolling: Boolean,
    val leading: Int = 1,
    val key: Any? = null,
    val atEnd: Boolean = false,
    val zeroLeading: Int = 0,
)

/**
 * 恢复任务预期的列表位置（A-R2-03，APP-06a 共性第 38 条）：任务每次自己移动列表后记下实际落点；还没移动过 = 任务开始时的位置。
 * 列表的项数变了（首屏到达、补页、提示行增减）时，只放行能证明是布局造成的位置变化（F-AND-18、FU-AND-0607 F1-06），按当前位置重取基准：
 * - 位置不变（在后面追加 / 删除）；
 * - 前插 / 前删：顶部可见项的稳定 key 不变、偏移不变，只是序号位移（项数差本身不是证据：尾部追加量恰等于一次瞬时滚动的距离时，
 *   序号差与项数差相同，但顶部已是另一项）；
 * - 底部截断：项数变少、列表此刻已在真实底部（不能再向后滚），且位置只向前收；没到底部的向前移动不算截断；
 * - 原来在顶部、现在仍在顶部（偏移为 0，顶部可见项不超过前置非卡片项数）：还要证明顶部可见项之前的前置项此刻都是零高度（[ListPosition.zeroLeading]），
 *   或顶部可见项的 key 没变；只比较序号与前置项数不够（有高度的提示条之后的第一张卡不是顶部，F2-03）。
 * 其余（如项数变化与瞬时语义滚动 ScrollToIndex 合并在同一帧，观测时滚动已结束）算被别人移动了，恢复让位，不把用户的新位置当基准抢回。
 */
internal class RestoreExpectation(
    private var expected: ListPosition,
) {
    /** 任务自己正在移动列表（这期间的滚动与位置变化是任务的）。 */
    var moving: Boolean = false
        private set

    /**
     * [now] 是否说明列表被别人移动了：有不属于任务的滚动在进行（触摸拖动、惯性、读屏的滚动动作、键盘 / 焦点移动带来的滚动都经过列表的
     * scroll，都算），或项数没变而位置偏离预期（超出 [TOLERANCE_PX]）。
     */
    fun drifted(now: ListPosition): Boolean =
        when {
            moving -> {
                false
            }

            now.scrolling -> {
                true
            }

            now.count != expected.count -> {
                val explained = layoutShift(expected, now)
                if (explained) expected = now
                !explained
            }

            else -> {
                now.index != expected.index || kotlin.math.abs(now.offset - expected.offset) > TOLERANCE_PX
            }
        }

    private fun layoutShift(
        before: ListPosition,
        now: ListPosition,
    ): Boolean {
        val sameOffset = kotlin.math.abs(now.offset - before.offset) <= TOLERANCE_PX
        val unchanged = now.index == before.index && sameOffset
        val sameItemShifted = before.key != null && now.key == before.key && sameOffset
        val clamped =
            now.count < before.count &&
                now.atEnd &&
                (now.index < before.index || (now.index == before.index && now.offset <= before.offset))
        return unchanged || sameItemShifted || clamped || stillAtTop(before, now)
    }

    /** 原来在顶部、现在仍在顶部：序号、偏移之外还要有证明（F2-03）。 */
    private fun stillAtTop(
        before: ListPosition,
        now: ListPosition,
    ): Boolean {
        val bothAtTopIndex = before.index <= before.leading && before.offset == 0 && now.index <= now.leading && now.offset == 0
        // 前置项零高度的证据（两次观测各自证明顶部可见项之前都是零高度），或顶部可见项还是同一个 key
        val provedTop =
            (before.index <= before.zeroLeading && now.index <= now.zeroLeading) || (before.key != null && now.key == before.key)
        return bothAtTopIndex && provedTop
    }

    /** 任务自己移动列表：[move] 期间不判偏离，之后按实际落点记预期。 */
    suspend fun move(
        move: suspend () -> Unit,
        landed: () -> ListPosition,
    ) {
        moving = true
        try {
            move()
        } finally {
            moving = false
            expected = landed()
        }
    }

    companion object {
        /** 位置比较的容差（像素）：取整误差。 */
        const val TOLERANCE_PX = 1
    }
}

private fun listPosition(
    listState: LazyListState,
    state: SearchSnapshot,
): ListPosition {
    // 提示行此刻没有内容（与 Notices、DisabledPasteSlot 一致）即零高度；空态与推荐标题总有内容
    val staleShown = state.stale && (state.phase == SearchPhase.CONTENT || state.phase == SearchPhase.EMPTY)
    val noticesEmpty = state.notice == null && !staleShown
    return ListPosition(
        listState.firstVisibleItemIndex,
        listState.firstVisibleItemScrollOffset,
        listState.layoutInfo.totalItemsCount,
        listState.isScrollInProgress,
        leadingItems(state),
        key =
            listState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index == listState.firstVisibleItemIndex }
                ?.key,
        atEnd = !listState.canScrollForward,
        zeroLeading = if (noticesEmpty) 1 else 0,
    )
}

/** 卡片之前的非卡片项数（与 [ResultItems] 一致）：提示行 +（空态 + 推荐标题）。 */
internal fun leadingItems(state: SearchSnapshot): Int =
    1 + if (state.phase == SearchPhase.EMPTY) 1 + (if (state.fallbackItems.isNotEmpty()) 1 else 0) else 0

/**
 * 系统回收后恢复（A-R2-03）：结果重新加载到保存时最后一个可见项之后，再滚到锚点；锚点还没加载到就继续翻页（翻到第二页的位置也能回去），到底、翻页
 * 失败或被限流时停在已有的最后一项。按执行器的实时状态判断（不用组合时的快照，免得和自动翻页抢着发请求时误判为「翻不动」）。
 *
 * 恢复任务绑定查询轮次与页面实例（A-R1-17、A-R2-03 / 04，APP-06a 共性第 33、38、39 条）：
 * - 让位用通用判定（[RestoreExpectation]）：持续比对列表实际位置与任务预期，任何不是任务造成的移动（触摸、惯性、读屏滚动、键盘 / 焦点移动）
 *   都取消恢复，并按用户此刻的位置记录；每一步（翻页、滚动）之前再核对一次；
 * - 锚点被放弃（让位、新一轮查询）或页面实例已出栈（[SearchViewModel.alive]）即结束，滚动、翻页前都复核；
 * - 页面不在前台（被覆盖、在后台）时暂停等待，回到前台再继续；等待目标内容按加载状态（项数、翻页中、到底、失败），不用固定超时。
 * 每个等待分支的结束条件见 NATIVE/APP-06b/compare-android.md「滚动恢复的等待与结束」。
 */
@Suppress("CyclomaticComplexMethod", "LongMethod") // 放弃、暂停、加载中、到位、继续翻页逐项判定
@Composable
private fun RestoreScroll(
    model: SearchViewModel,
    listState: LazyListState,
    rows: SearchResultRows,
) {
    val currentRows by rememberUpdatedState(rows)
    val anchor = model.pendingScrollFlow.collectAsState().value ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(anchor, lifecycle, rows.columns) {
        val expectation = RestoreExpectation(listPosition(listState, model.state.value))

        fun stillMine(): Boolean = model.alive && model.pendingScroll === anchor

        fun takeOverIfDrifted(): Boolean {
            if (!expectation.drifted(listPosition(listState, model.state.value))) return false
            model.restoreTakenOver(viewportAnchor(listState, currentRows))
            return true
        }
        // 持续比对：读屏的滚动动作、键盘 / 焦点移动、惯性滚动都不经过拖动事件，只看实际位置与是否有别人的滚动
        launch {
            snapshotFlow { listPosition(listState, model.state.value) }.collect {
                if (stillMine()) takeOverIfDrifted()
            }
        }
        // 列表已布局的项数要追上执行器的状态再判断（状态先变、列表下一帧才有新项；在旧项数上滚动会被截到旧的末尾）
        combine(
            snapshotFlow { listState.layoutInfo.totalItemsCount },
            model.state,
            lifecycle.currentStateFlow,
        ) { laidOut, s, life -> Triple(laidOut, s, life) }
            .first { (laidOut, s, life) ->
                val cards = if (s.phase == SearchPhase.EMPTY) s.fallbackItems.size else s.items.size
                val count = listItemCount(s, cards, s.fallbackItems.isNotEmpty())
                val layout = SearchResultRows(cards, leadingItems(s), rows.columns)
                val shown = s.phase == SearchPhase.CONTENT || s.phase == SearchPhase.EMPTY
                when {
                    // 页面已出栈、锚点已放弃（让位、新查询）或已换了一轮查询：结束，不再滚
                    !stillMine() || s.round != model.pendingScrollRound -> {
                        if (model.pendingScroll === anchor) model.scrollRestored()
                        true
                    }

                    // 被覆盖、在后台：暂停（不滚、不翻页），回到前台再判断
                    !life.isAtLeast(Lifecycle.State.STARTED) -> {
                        false
                    }

                    // 等待期间列表被别人移动过：让位
                    takeOverIfDrifted() -> {
                        true
                    }

                    s.phase == SearchPhase.LOADING || s.phase == SearchPhase.IDLE -> {
                        false
                    }

                    !shown -> {
                        model.scrollRestored()
                        true
                    }

                    laidOut != layout.footer + 1 -> {
                        false
                    }

                    anchor.lastVisible < count - 1 || s.endReached || s.loadMoreError != null || s.blocked -> {
                        val reached = anchor.index < count - 1
                        val index = layout.rowIndex(anchor.index)
                        val offset = if (reached) anchor.offset else 0
                        // F-X-18（FU-AND-0717）：定位之后按真实布局确认落点再结束（布局滞后时等它追上再补发；帧上限内没确认按没确认结束）。确认期间
                        // 接管判定照常（上面的持续比对）：别人的移动立即放弃，之后不再下发定位
                        val step =
                            awaitLanding(RestoreLanding(index, offset), { RestoreLanding.layoutOf(listState) }, ::stillMine) {
                                expectation.move(
                                    move = {
                                        // 滚动前复核页面实例与锚点（等布局期间出栈、被放弃的不滚）
                                        if (stillMine()) listState.scrollToItem(index, offset)
                                    },
                                    landed = { listPosition(listState, model.state.value) },
                                )
                            }
                        val end = if (step == RestoreLanding.Step.CONFIRMED) RESTORE_LANDED else RESTORE_NOT_CONFIRMED
                        if (step != null) model.restoreEnd = end
                        if (model.pendingScroll === anchor) model.scrollRestored()
                        true
                    }

                    else -> {
                        if (!s.loadingMore && stillMine()) model.controller.loadMore()
                        false
                    }
                }
            }
    }
}

@Suppress("LongParameterList") // 列表需要页面状态、文案、焦点表、滚动状态与卡片
@Composable
private fun ColumnScope.ResultItems(
    model: SearchViewModel,
    state: SearchSnapshot,
    texts: SearchTexts,
    infoFocus: MutableMap<String, FocusRequester>,
    listState: LazyListState,
    results: SearchResults,
) {
    val (cards, rows) = results
    val currentRows by rememberUpdatedState(rows)
    LazyColumn(
        state = listState,
        modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag(SearchTags.RESULTS)
                // 第 1 轮修复 R1-06：恢复期间手指按下即算用户接管（未移动也取消），按此刻视口记位置；不消费事件
                .pointerInput(model) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        if (model.pendingScroll != null) model.restoreTakenOver(viewportAnchor(listState, currentRows))
                    }
                },
        contentPadding = PaddingValues(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        item(key = "notices") {
            Column {
                Notices(state, texts)
                DisabledPasteSlot(model, state)
                if (state.phase != SearchPhase.EMPTY) model.header?.Content()
            }
        }
        if (state.phase == SearchPhase.EMPTY) {
            item(key = "empty") {
                EmptySearchResults(state, texts, results.editQuery) {
                    model.controller.setFilters(hasCoupon = false, minFen = null, maxFen = null)
                }
            }
            if (cards.isNotEmpty()) {
                item(key = "fallback_title") { FallbackHeader(state, texts) }
            }
        }
        items(count = rows.rowCount, key = { row -> cardKey(cards[row * rows.columns].first) }) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                val slots = rows.slots(row)
                for (slot in slots) {
                    val (raw, card) = cards[slot]
                    key(cardKey(raw)) {
                        Box(Modifier.weight(1f)) {
                            ResultCard(model, raw, card, infoFocus, slot, grid = rows.columns > 1)
                        }
                    }
                }
                if (slots.count() < rows.columns) Spacer(Modifier.weight(1f))
            }
        }
        item(key = "footer") { ListFooter(model, state, texts) }
    }
}

/**
 * 结果区底部常驻的口径说明（BR-PRICE-03 细则「列表每屏底部一次 + 单卡 i 图标」，A-R1-05）：不放在无限列表的最后一项里，固定在列表
 * 下方，每一屏都能看到；句子按这一屏可见的卡选（[pageDisclaimerLines]），还没有可见卡时按全部卡。内容太长（200% 字号）时自身可滚动。
 *
 * 占用高度不随可见卡片集合变化（A-R2-04，共性第 21 条）：按当前已加载结果可能用到的全部句子（[reservedDisclaimerLines]）预留高度
 * （不可见、不进读屏），可见的句子叠在上面。否则混排边界上「露出一张普通返利卡 → 说明区变高 → 列表变矮把它挤出去 → 说明区变矮 → 它
 * 又露出来」会反复重排。预留只在结果变化（翻页、换条件）时变。
 */
@Composable
private fun ScreenDisclaimer(
    listState: LazyListState,
    cards: List<Pair<String, MappedProductCard>>,
    columns: Int,
) {
    val byKey = remember(cards) { cards.toMap() }
    // 行的 key 是首张卡，两张卡都参与本屏口径说明。
    val byRow = remember(cards, columns) { cards.chunked(columns).associate { row -> row.first().first to row.map { it.second } } }
    val visible by remember(listState, byRow) {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo
                .flatMap { byRow[it.key].orEmpty() }
                .ifEmpty { byKey.values.toList() }
        }
    }
    val reserved = remember(byKey) { reservedDisclaimerLines(byKey.values.map { it.data.disclaimerKeys }) }
    val lines = pageDisclaimerLines(visible.map { it.data.disclaimerKeys })
    if (reserved.isEmpty()) return
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundCanvas)
                .heightIn(max = DISCLAIMER_MAX_HEIGHT.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2)
                .testTag(SearchTags.DISCLAIMER),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // 预留高度：不画、不进读屏
            DisclaimerFooter(
                lines = reserved.mapIndexed { i, text -> DisclaimerLine(text, icon = if (i == 0) CouliIcons.info else null) },
                modifier = Modifier.fillMaxWidth().alpha(0f).clearAndSetSemantics {},
            )
            DisclaimerFooter(
                lines = lines.mapIndexed { i, text -> DisclaimerLine(text, icon = if (i == 0) CouliIcons.info else null) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun FallbackHeader(
    state: SearchSnapshot,
    texts: SearchTexts,
) {
    val name = state.platform?.let { texts.text(ProductCardKeys.platform(it)) }.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        Text(
            text = texts.format(SearchKeys.FALLBACK_TITLE, mapOf(SearchKeys.PLATFORM_NAME to name)),
            style = CouliTextStyles.footnoteSemibold,
            color = CouliColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = texts.format(SearchKeys.FALLBACK_NOTE, mapOf(SearchKeys.PLATFORM_NAME to name)),
            style = CouliTypography.caption,
            color = CouliColors.textSecondary,
        )
    }
}

@Composable
private fun ResultCard(
    model: SearchViewModel,
    raw: JsonObject,
    card: MappedProductCard,
    infoFocus: MutableMap<String, FocusRequester>,
    slot: Int,
    grid: Boolean,
) {
    val key = cardKey(raw)
    val focus = remember(key) { FocusRequester() }
    SideEffect { infoFocus[key] = focus }
    val productKey = raw.string("product_key")
    val platform = raw.string("platform")
    // 金额未知卡（product_key 为空，BR-PRICE-08）进不了详情路由（routes.json 要求非空 product_key，rule-gaps）
    val open: (() -> Unit)? =
        if (productKey != null && platform != null) {
            { model.config.actions.onOpenProduct(platform, productKey, raw.string("item_ref")) }
        } else {
            null
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(if (open != null) Modifier.clickable(role = Role.Button, onClick = open) else Modifier)
                .testTag(SearchTags.CARD_PREFIX + key),
    ) {
        // 购买流程的覆盖（加载、限流、点击结果禁用、未安装提示）只对正在购买的这张卡、且卡片本来可买时生效
        val override =
            model.config.purchase
                .button(raw)
                ?.takeIf { card.buyState == BuyButtonState.NORMAL }
        val buyState = override?.state ?: card.buyState
        val data = override?.text?.takeIf { buyState == BuyButtonState.NORMAL }?.let { card.data.copy(buyBase = it) } ?: card.data
        ProductCardList(
            data = data,
            onBuy = { model.config.actions.onBuyIntent(raw, "$SPM_PREFIX${slot + 1}") },
            buyState = buyState,
            retryLaterText = override?.text?.takeIf { buyState == BuyButtonState.RETRY_LATER } ?: card.retryLaterText,
            context = BuyButtonModel.CONTEXT_LIST,
            searchRebateOnly = card.offersQuoteButton,
            grid = grid,
            onInfo = { model.showDisclaimer(key, card.data.disclaimer) },
            infoFocus = focus,
            // 下架（open 返回 availability=off_shelf 或 30141，执行器写进这张卡）：按钮由映射置灰，卡顶「商品已下架」胶囊 polite 播报，
            // 不出轻提示（G-D07；与详情原位置灰一致）
            statusLabel =
                model.config.texts
                    .text(OFF_SHELF_KEY)
                    .takeIf { raw.string("availability") == OFF_SHELF },
        )
        // 比价无返利（open 复核后卡片的 no_rebate_cause=price_compare，或接口直接给出）：原因行 +【看看相似商品】，绑定这张卡（BR-PRICE-08，A-R1-16）
        if (raw.string("no_rebate_cause") == PRICE_COMPARE) {
            CompareReasonRow(texts = model.config.texts, tag = SearchTags.COMPARE_PREFIX + key) {
                model.config.actions.onSimilar(raw)
            }
        }
    }
}

/** 比价无返利的原因行（no_rebate.price_compare +【看看相似商品】，ProductPriceCompareCancelled）。 */
@Composable
private fun CompareReasonRow(
    texts: SearchTexts,
    tag: String,
    onSimilar: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = CouliSpacing.space2).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Text(
            text = texts.text(COMPARE_REASON_KEY),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        CouliButton(
            text = texts.text(COMPARE_SIMILAR_KEY),
            onClick = onSimilar,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            modifier = Modifier.testTag(tag + SIMILAR_SUFFIX),
        )
    }
}

/** 列表底部：加载更多 / 翻页失败（错误文案 + trace6，再【重试】，H-R2-03）/ 到底；最后是页底口径说明（BR-PRICE-03）。 */
@Composable
private fun ListFooter(
    model: SearchViewModel,
    state: SearchSnapshot,
    texts: SearchTexts,
) {
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            state.loadMoreError != null -> {
                ErrorBlock(
                    message = errorText(state.loadMoreError, state.platform, texts),
                    retryLabel = texts.text(SearchKeys.RETRY),
                    enabled = !state.blocked,
                    onRetry = { model.controller.retry() },
                    tag = SearchTags.LOAD_MORE_ERROR,
                )
            }

            state.loadingMore -> {
                // SearchLoading（Q14）：翻页中在列表底部多一张卡片骨架，画在原 footer 项里（不新增列表项）；读屏仍为「加载中」
                SkeletonProductCard(description = texts.text(SearchKeys.LOADING), modifier = Modifier.testTag(SearchTags.LOAD_MORE))
            }

            !state.endReached -> {
                CouliButton(
                    text = texts.text(SearchKeys.LOAD_MORE),
                    onClick = { model.controller.loadMore() },
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                    enabled = !state.blocked,
                    modifier = Modifier.testTag(SearchTags.LOAD_MORE),
                )
            }

            state.phase == SearchPhase.CONTENT -> {
                Text(
                    text = texts.text(SearchKeys.END),
                    style = CouliTypography.caption,
                    color = CouliColors.textSecondary,
                    modifier = Modifier.padding(CouliSpacing.space3).testTag(SearchTags.END),
                )
            }
        }
    }
}

/**
 * 列表底部口径说明的句子（BR-PRICE-03 细则「无券商品与混排列表的口径说明」、BR-PRICE-09、BR-PRICE-17，A-R1-04）：按各卡下发的
 * disclaimer_keys 选，不自己判断。价格句混排时合并为一句（[DisclaimerKeys.listFooterPriceKey]）；返利句不合并、不丢：有卡带
 * rebate_estimate 就放「预估返利以平台结算为准…」，有卡带 rebate_compare 就放「以结算为准」。顺序同 BR-PRICE-17（价格句在前）。
 */
internal fun pageDisclaimerLines(cardKeys: List<List<String>>): List<String> {
    if (cardKeys.isEmpty()) return emptyList()
    val rebateKeys = listOf(DisclaimerKeys.REBATE_ESTIMATE, DisclaimerKeys.REBATE_COMPARE).filter { key -> cardKeys.any { key in it } }
    return (listOfNotNull(DisclaimerKeys.listFooterPriceKey(cardKeys)) + rebateKeys).mapNotNull(DisclaimerKeys::text)
}

/**
 * 说明区预留高度用的句子（A-R2-04）：已加载结果里任意一组可见卡可能用到的句子的并集——全部卡一起时的句子，加上每张卡单独可见时的句子
 * （混排时合并的价格句与单一价格句都算）。可见句子总是它的子集，所以叠在上面不会超出预留高度。
 */
internal fun reservedDisclaimerLines(cardKeys: List<List<String>>): List<String> =
    (pageDisclaimerLines(cardKeys) + cardKeys.flatMap { pageDisclaimerLines(listOf(it)) }).distinct()

/** 滚到接近底部时自动加载下一页（还有更多、没在加载、没有翻页错误时）。 */
@Composable
private fun AutoLoadMore(
    listState: LazyListState,
    state: SearchSnapshot,
    load: () -> Unit,
) {
    val canLoad = !state.endReached && !state.loadingMore && state.loadMoreError == null && !state.blocked
    // 用商品数去重；只切换列数会改变布局行数，不代表又加载了一页。
    val cardCount by rememberUpdatedState(state.items.size)
    var lastTotal by remember(state.round) { mutableIntStateOf(-1) }
    LaunchedEffect(listState, canLoad) {
        if (!canLoad) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            last >= info.totalItemsCount - 2 && info.totalItemsCount > 0
        }.distinctUntilChanged().collect { nearEnd ->
            if (nearEnd && lastTotal != cardCount) {
                lastTotal = cardCount
                load()
            }
        }
    }
}

/** 卡片的稳定键：product_key，金额未知卡用 link_id。 */
internal fun cardKey(raw: JsonObject): String = raw.string("product_key") ?: raw.string("link_id") ?: raw.hashCode().toString()

private const val DISCLAIMER_MAX_HEIGHT = 160

private const val PRICE_COMPARE = "price_compare"
private const val OFF_SHELF = "off_shelf"

/** 下架状态句（契约字典 error.30141「商品已下架」，与详情原位置灰的胶囊同键）。 */
private const val OFF_SHELF_KEY = "error.30141"
private const val COMPARE_REASON_KEY = "no_rebate.price_compare"
private const val COMPARE_SIMILAR_KEY = "no_rebate.price_compare.similar"
private const val SIMILAR_SUFFIX = "_similar"

/** 搜索结果卡购买按钮的 spm（页面.模块.坑位，03 §4.7）。 */
private const val SPM_PREFIX = "search.result_list."
