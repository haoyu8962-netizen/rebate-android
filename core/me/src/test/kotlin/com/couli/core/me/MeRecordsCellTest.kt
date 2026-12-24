package com.couli.core.me

import org.junit.Assert.assertEquals
import org.junit.Test

/** 提现记录格（app-me D-21）：排在我的订单之后，原有格子一个不少、顺序不变；格名走已登记的键。 */
class MeRecordsCellTest {
    @Test fun recordsFollowOrdersAndNothingElseMoves() {
        val grid = MeRecordsCell.withRecords(MeView.MEMBER_GRID)
        assertEquals(MeView.MEMBER_GRID, grid - MeRecordsCell.cell)
        assertEquals(0, grid.count { it.route == "FindOrder" })
        assertEquals(listOf("我的订单", "钱包", "提现记录", "余额流水"), grid.filter { it.group == MeView.GROUP_ORDERS }.map { it.item })
    }

    /** 余额卡出来以后钱包格由页面收起，留下我的订单、提现记录、余额流水三格。 */
    @Test fun withoutTheWalletCellTheGroupIsTheThreeInTheSpec() {
        val grid = MeRecordsCell.withRecords(MeView.MEMBER_GRID).filter { it.group == MeView.GROUP_ORDERS && it.route != MeView.WALLET }
        assertEquals(listOf("我的订单", "提现记录", "余额流水"), grid.map { it.item })
        assertEquals(listOf("OrderList", "WithdrawRecords", "Ledger"), grid.map { it.route })
    }

    @Test fun theCellUsesTheRegisteredWording() {
        assertEquals("me.grid.withdraw_records", MeDraftTexts.gridKey(MeRecordsCell.cell.item))
        assertEquals("提现记录", MeDraftTexts.text("me.grid.withdraw_records"))
        assertEquals("钱包", MeDraftTexts.text("me.balance.wallet_entry"))
    }
}
