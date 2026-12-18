package com.couli.core.me

/**
 * 「订单与钱包」组的提现记录格（app-me D-21，2026-12-06）。三端共用的向量 specs/me-vectors.json 还是改之前的顺序，
 * 所以 [MeView.MEMBER_GRID] 不动，页面在拿到向量结果之后用 [withRecords] 补上。item 是稿上的名字，界面经 [MeDraftTexts.gridKey] 取键。
 */
object MeRecordsCell {
    const val ROUTE = "WithdrawRecords"
    val cell = GridCell(MeView.GROUP_ORDERS, "提现记录", ROUTE)

    /** 提现记录排在我的订单（和还没挪到余额卡上的钱包格）之后，其余格子一个不少、顺序不变。 */
    fun withRecords(grid: List<GridCell>): List<GridCell> {
        val (first, rest) = grid.partition { it.route == "OrderList" || it.route == MeView.WALLET }
        return first + cell + rest
    }
}
