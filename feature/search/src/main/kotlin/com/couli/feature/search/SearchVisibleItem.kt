package com.couli.feature.search

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import com.couli.core.designsystem.MappedProductCard

private typealias KeyedCards = List<Pair<String, MappedProductCard>>

/** 双列右卡也可以是原来的顶部商品。该商品消失时，先找同排的另一张卡。 */
private data class VisibleProduct(
    val key: String,
    val neighbour: String?,
)

/**
 * 上次布局用的商品列表与页底说明共享，滚动时不扫描。仅当配置保存、切换或数据变化时取原第一行。
 * 原位置的商品没变（例如追加分页或只更新报价）时不查找其他行，不打断滚动。
 */
private class SearchItemPosition(
    var columns: Int,
    private var preferred: VisibleProduct? = null,
) {
    private var previous: KeyedCards? = null
    private var leading = 0

    fun visible(first: Int): VisibleProduct? {
        val cards = previous ?: return preferred
        val index = (first - leading) * columns
        val left = cards.getOrNull(index)?.first
        val right = if (columns > 1) cards.getOrNull(index + 1)?.first else null
        return when {
            left == null -> null
            right != null && right == preferred?.key -> VisibleProduct(right, left)
            else -> VisibleProduct(left, right)
        }
    }

    fun update(
        state: LazyListState,
        rows: SearchResultRows,
        cards: KeyedCards,
    ) {
        if (previous === cards && columns == rows.columns && leading == rows.leading) return
        val first = state.firstVisibleItemIndex
        val anchor = visible(first)
        val oldHead = previous?.getOrNull((first - leading) * columns)?.first
        val newHead = (first - rows.leading) * rows.columns
        val switched = columns != rows.columns
        if (anchor != null && (switched || !state.isScrollInProgress)) {
            val slot = cards.findSlot(anchor, newHead, rows.columns)
            if (slot >= 0) {
                val target = rows.rowIndex(rows.leading + slot)
                if (switched || target != first || oldHead != cards.getOrNull(newHead)?.first) {
                    state.requestScrollToItem(target, if (switched) 0 else state.firstVisibleItemScrollOffset)
                }
                preferred = VisibleProduct(cards[slot].first, null)
            }
        }
        previous = cards
        leading = rows.leading
        columns = rows.columns
    }
}

private fun KeyedCards.findSlot(
    anchor: VisibleProduct,
    first: Int,
    columns: Int,
): Int {
    for (slot in first until first + columns) {
        if (getOrNull(slot)?.first == anchor.key) return slot
    }
    val match = indexOfFirst { it.first == anchor.key }
    return if (match >= 0 || anchor.neighbour == null) match else indexOfFirst { it.first == anchor.neighbour }
}

/** 普通返回按商品标识定位。进程回收后需先补页，由原有恢复任务独占滚动。 */
@Composable
internal fun KeepVisibleItem(
    listState: LazyListState,
    rows: SearchResultRows,
    round: Long,
    cards: List<Pair<String, MappedProductCard>>,
    restoring: Boolean,
) {
    val saver =
        mapSaver(
            save = { position: SearchItemPosition ->
                val visible = position.visible(listState.firstVisibleItemIndex)
                mapOf("round" to round, "columns" to position.columns, "key" to visible?.key, "neighbour" to visible?.neighbour)
            },
            restore = { saved ->
                val key = saved["key"] as? String
                if (restoring || saved["round"] != round || key == null) {
                    null
                } else {
                    SearchItemPosition(saved["columns"] as Int, VisibleProduct(key, saved["neighbour"] as? String))
                }
            },
        )
    val position = rememberSaveable(round, saver = saver) { SearchItemPosition(rows.columns) }
    SideEffect { position.update(listState, rows, cards) }
}
