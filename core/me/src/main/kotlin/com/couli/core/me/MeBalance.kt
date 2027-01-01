package com.couli.core.me

import com.couli.core.wallet.MaskableAmount
import com.couli.core.wallet.WalletSummary
import com.couli.core.wallet.WalletSummaryView

/**
 * 「我的」余额卡的显示结论（规格 app-me §1、§3；BR-TEXT-01、BR-TEXT-10 细则「金额缺失」）。金额的 fen 为 null 是取不到，不当成 0。
 */
data class MeBalanceDisplay(
    val withdrawable: MaskableAmount,
    val estimated: MaskableAmount,
    /** 「其中已收货」；还没取过摘要时为 null，不画这一行。 */
    val received: MaskableAmount?,
    val earliestMonth: String?,
    val checking: Boolean,
    val withdrawEnabled: Boolean,
    /** 【提现】置灰的原因；取不到依据时没有（余额那一块已经写了加载失败）。 */
    val reasonKey: String?,
    /** 余额那一块取不到：不知道可提现余额，或不知道有没有待抵扣。 */
    val balanceFailed: Boolean,
) {
    /** 预估那一块的金额一项都没有。 */
    val estimateFailed: Boolean get() = estimated.fen == null && received?.fen == null
}

/**
 * 整张卡只取一份数据：有钱包摘要用摘要，与钱包页同一套结论（[WalletSummaryView]）；没有时用资料里的三项，资料没有的（已收货、月份、核对中）不写。
 * 两份不互相补，也不用别的金额推算。
 */
object MeBalance {
    private const val DEBT_KEY = "error.30302"

    /**
     * [answered]：摘要取过并有了结果。[outdated]：[me] 比 [summary] 新；[overruled] 时不等新摘要，整张卡先按资料。
     */
    @Suppress("LongParameterList") // 两份数据与各自的状态逐项给
    fun of(
        me: Me,
        summary: WalletSummary?,
        answered: Boolean,
        outdated: Boolean,
        masked: Boolean,
        nowMs: Long,
    ): MeBalanceDisplay {
        val current = summary?.takeUnless { outdated && overruled(me, it) }
        return if (current == null) fromProfile(me, answered, masked) else fromSummary(current, masked, nowMs)
    }

    /** 新资料取不到余额（缺失不能用上一次的数补），或有了旧摘要里没有的待抵扣：旧摘要不再算数。 */
    private fun overruled(
        me: Me,
        old: WalletSummary,
    ): Boolean = !known(me) || (inDebt(me) && old.negativeFen?.let { it > 0 } != true)

    /** 知道可提现余额，也知道有没有待抵扣。 */
    private fun known(me: Me): Boolean = me.withdrawableFen != null && me.availableFen != null

    private fun inDebt(me: Me): Boolean = me.availableFen?.let { it < 0 } == true

    private fun fromSummary(
        summary: WalletSummary,
        masked: Boolean,
        nowMs: Long,
    ): MeBalanceDisplay {
        val view = WalletSummaryView.of(summary, masked, nowMs)
        return MeBalanceDisplay(
            withdrawable = view.hero,
            estimated = view.estimated,
            received = view.receivedLine,
            earliestMonth = view.earliestMonth,
            checking = view.overdueNote,
            withdrawEnabled = view.withdrawEnabled,
            reasonKey = if (view.negativeLine != null) DEBT_KEY else view.withdrawReasonKey,
            balanceFailed = view.balanceFailed,
        )
    }

    private fun fromProfile(
        me: Me,
        answered: Boolean,
        masked: Boolean,
    ): MeBalanceDisplay {
        val known = known(me)
        val debt = inDebt(me)
        return MeBalanceDisplay(
            withdrawable = MaskableAmount(me.withdrawableFen, masked),
            estimated = MaskableAmount(me.estimatedTotalFen, masked),
            received = if (answered) MaskableAmount(null, masked) else null,
            earliestMonth = null,
            checking = false,
            withdrawEnabled = known && !debt,
            reasonKey = if (debt) DEBT_KEY else null,
            balanceFailed = !known,
        )
    }
}
