package com.couli.feature.search

/**
 * LazyColumn 用行号，已有的持久化锚点用单列下标，埋点用原始商品序号。
 * 提示、空态和推荐标题始终各占一行，底部状态也独占一行。
 */
internal data class SearchResultRows(
    val cardCount: Int,
    val leading: Int,
    val columns: Int,
) {
    val rowCount = (cardCount + columns - 1) / columns
    val footer = leading + rowCount

    /** 只给商品行使用，传入的行号不含前置项。末行缺少右卡时不生成虚拟商品。 */
    fun slots(row: Int): IntRange {
        val first = row * columns
        return first until minOf(first + columns, cardCount)
    }

    /** 持久化的单列下标（包含前置项）到可滚动的物理行号。 */
    fun rowIndex(item: Int): Int =
        when {
            item < leading -> item
            item >= leading + cardCount -> footer
            else -> leading + (item - leading) / columns
        }

    /** 顶部保存本行第一件，底部保存最后一件，避免恢复时少加载右侧的商品。 */
    fun itemIndex(
        row: Int,
        last: Boolean = false,
    ): Int =
        when {
            row < leading -> row
            row >= footer -> leading + cardCount
            last -> leading + slots(row - leading).last
            else -> leading + slots(row - leading).first
        }
}
