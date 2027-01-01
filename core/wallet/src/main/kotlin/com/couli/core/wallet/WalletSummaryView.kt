package com.couli.core.wallet

import com.couli.core.designsystem.CouliFormat
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.orders.CreditPeriodText
import com.couli.generated.RiskState
import com.couli.generated.WithdrawConditionReason
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 一个可隐藏的金额（[fen] 始终是服务端值，null 为接口没给；[masked] 时显示 [MASK]，不带 ¥、位数、正负号，也看不出缺没缺）。 */
data class MaskableAmount(
    val fen: Long?,
    val masked: Boolean,
) {
    val maskedText: String? get() = if (masked) MASK else null

    companion object {
        /** BR-TEXT-10 细则「金额隐藏」的遮罩（与 APP-08 amount_mask.mask 同文）。 */
        const val MASK = "****"
    }
}

/**
 * 「提现已暂停」提示条（BR-TEXT-01、BR-TEXT-23 细则）：[textKey] 为只写「提现已暂停」、带 [reasonText]、或再带 [untilText] 的那一句。
 * 有没有这一条只看摘要的 risk_paused_reason；原因、到期时间与能不能点只看账号的风控状态 [AccountRisk]。
 */
data class RiskBanner(
    val show: Boolean,
    val textKey: String? = null,
    val reasonText: String? = null,
    /** 到期时间的显示文字；没有到期时间为 null。 */
    val untilText: String? = null,
    /** 提示条可点（进账号状态页）并带第二行。 */
    val opensNotice: Boolean = false,
) {
    /** 提示条首行的完整一句。 */
    fun line(texts: WalletTexts): String =
        texts.format(textKey.orEmpty(), mapOf("reason" to reasonText.orEmpty(), "frozen_until" to untilText.orEmpty()))
}

/** 账号的风控状态（getMe 的 risk：state、reason_category、frozen_until 原样）。 */
data class AccountRisk(
    val state: String,
    val reasonCategory: String? = null,
    val frozenUntil: String? = null,
) {
    /** 只认服务端给的 frozen；申诉中、封禁、不认识的取值都不当成冻结。 */
    val frozen: Boolean get() = state == RiskState.FROZEN.raw
}

/** 点【提现】先读 getWithdrawRules 之后的去向：[opensWithdraw] 进提现页，否则留在本页提示 [noticeKey]（为 null 时不提示）。 */
data class WithdrawTap(
    val opensWithdraw: Boolean,
    val noticeKey: String? = null,
) {
    companion object {
        private const val CONDITION_CODE = 30_303
        private const val FROZEN_KEY = "error.30303.account_frozen"

        /** 账号状态自己的页面：封禁说明（BR-ID-31）、注销进度（BR-ID-27）。错误表里其余的跳转目标不算，照读取失败处理。 */
        private val ACCOUNT_STATE_ROUTES = setOf(WalletRoutes.RISK_NOTICE, "DeleteAccount")

        /**
         * 按 getWithdrawRules 的答复定（BR-WDR-05 细则）：不能提现、码是 30303、原因是 account_frozen 三个都满足才留在本页；
         * 会话已结束、账号已封禁或在注销冷静期的（[landsElsewhere]）不归本页管，不跳转也不提示；
         * 其他答复、坏数据与读取失败都进提现页，由那一页引导或显示自己的错误。
         */
        fun of(rules: ApiResult): WithdrawTap {
            if (rules is ApiResult.Failure && landsElsewhere(rules.effect)) return WithdrawTap(opensWithdraw = false)
            val answer = (rules as? ApiResult.Success)?.let { WalletJson.rules(it.data) }
            val frozen =
                answer != null &&
                    !answer.canWithdraw &&
                    answer.blockCode == CONDITION_CODE &&
                    answer.blockReason == WithdrawConditionReason.ACCOUNT_FROZEN.raw
            return if (frozen) WithdrawTap(opensWithdraw = false, noticeKey = FROZEN_KEY) else WithdrawTap(opensWithdraw = true)
        }

        /** 按错误表给的效果分类，不按码：同一个码在刷新失败后的效果会变成清会话。 */
        private fun landsElsewhere(effect: ErrorEffect): Boolean =
            when (effect.kind) {
                ErrorEffectKind.CLEAR_SESSION_LOGIN,
                ErrorEffectKind.CLEAR_SESSION_STAY_FORCE_UPDATE,
                ErrorEffectKind.FORCE_UPDATE,
                -> true

                ErrorEffectKind.NAVIGATE -> effect.route in ACCOUNT_STATE_ROUTES

                else -> false
            }
    }
}

/**
 * 钱包页的显示结论（BR-FUND-18、BR-TEXT-01、03 §10.2 WalletHeroCard / AmountGrid）。金额只取服务端字段：
 * - 主卡「可提现余额」= withdrawable_fen；待抵扣 negative_fen>0 另起一行，冻结中、待抵扣不进大数字；
 * - 「预估收益」= estimated_total_fen（客户端不相加）；其下三项分开：已收货（为 0 照常显示）、「最早预计 {月份} 结算」（next_credit_period
 *   非 null）与「入账核对中」（credit_overdue）、「其中 {x} 暂缓入账」（>0）；不出现「待入账」「累计」；
 * - 金额缺失（BR-TEXT-10 细则）：单项缺失那一格写占位；【提现】的依据（可提现余额、待抵扣）缺失为 [balanceFailed]，预估区的金额全部缺失为
 *   [estimateFailed]，各自整块换成加载失败；
 * - 【提现】（BR-TEXT-01）：withdraw_enabled=false（附 error.30306）与待抵扣置灰；其余（含余额为 0、风控暂停）可点，去向见 [WithdrawTap]。
 */
data class WalletSummaryDisplay(
    val hero: MaskableAmount,
    val negativeLine: MaskableAmount?,
    val frozen: MaskableAmount,
    val withdrawn: MaskableAmount,
    val estimated: MaskableAmount,
    val receivedLine: MaskableAmount,
    val earliestMonth: String?,
    val overdueNote: Boolean,
    val pausedLine: MaskableAmount?,
    val riskBanner: RiskBanner,
    val withdrawEnabled: Boolean,
    val withdrawReasonKey: String?,
    /** 摘要里每一项金额都是 0（预估卡换成新用户说明；接口没有「有没有流水、提现记录」，只能按金额判断）。 */
    val allZero: Boolean = false,
    /** 余额卡取不到：不知道可提现余额，或不知道有没有待抵扣。 */
    val balanceFailed: Boolean = false,
    /** 预估区显示的金额一项都没有。 */
    val estimateFailed: Boolean = false,
)

object WalletSummaryView {
    const val RISK_PAUSED_KEY = "wallet.draft.risk_paused"
    const val RISK_PAUSED_REASON_KEY = "wallet.draft.risk_paused_reason"
    const val RISK_PAUSED_UNTIL_KEY = "wallet.draft.risk_paused_reason_until"
    const val FEATURE_OFF_KEY = "error.30306"

    fun of(
        summary: WalletSummary,
        masked: Boolean,
        nowMs: Long,
        texts: WalletTexts = WalletDraftTexts,
        /** 账号的风控状态；没读到为 null。 */
        risk: AccountRisk? = null,
    ): WalletSummaryDisplay {
        fun amount(fen: Long?) = MaskableAmount(fen, masked)
        val paused = summary.pendingCreditPausedFen?.takeIf { it > 0 }
        // 风控暂停不置灰（BR-WDR-05 细则、BR-TEXT-01）：可点，点了先问 getWithdrawRules，去向见 [WithdrawTap]
        return WalletSummaryDisplay(
            hero = amount(summary.withdrawableFen),
            negativeLine = summary.negativeFen?.takeIf { it > 0 }?.let(::amount),
            frozen = amount(summary.frozenFen),
            withdrawn = amount(summary.withdrawnFen),
            estimated = amount(summary.estimatedTotalFen),
            receivedLine = amount(summary.pendingCreditFen),
            earliestMonth = CreditPeriodText.monthText(summary.nextCreditPeriod, nowMs),
            overdueNote = summary.creditOverdue,
            pausedLine = paused?.let(::amount),
            riskBanner = riskBanner(summary, risk, nowMs, texts),
            withdrawEnabled = summary.allowsWithdraw,
            withdrawReasonKey = if (!summary.withdrawEnabled) FEATURE_OFF_KEY else null,
            allZero = summary.amounts().all { it == 0L },
            balanceFailed = summary.withdrawableFen == null || summary.negativeFen == null,
            estimateFailed = summary.estimatedTotalFen == null && summary.pendingCreditFen == null && paused == null,
        )
    }

    /** 账号冻结时写原因类别，有可用的到期时间再写到期时间；类别没有对应文字或账号不是冻结时只写「提现已暂停」，不显示编码。 */
    private fun riskBanner(
        summary: WalletSummary,
        risk: AccountRisk?,
        nowMs: Long,
        texts: WalletTexts,
    ): RiskBanner {
        if (summary.riskPausedReason == null) return RiskBanner(show = false)
        val frozen = risk?.takeIf { it.frozen }
        val reason =
            frozen
                ?.reasonCategory
                ?.let { "risk_reason.$it" }
                ?.takeIf(texts::has)
                ?.let(texts::text)
        val until =
            frozen
                ?.frozenUntil
                ?.takeIf { reason != null }
                ?.let(::millisOrNull)
                ?.let { CouliFormat.timeListFuture(it, nowMs) }
        val key =
            when {
                reason == null -> RISK_PAUSED_KEY
                until == null -> RISK_PAUSED_REASON_KEY
                else -> RISK_PAUSED_UNTIL_KEY
            }
        return RiskBanner(show = true, textKey = key, reasonText = reason, untilText = until, opensNotice = frozen != null)
    }

    private fun millisOrNull(iso: String): Long? = runCatching { WalletJson.millis(iso) }.getOrNull()

    private fun WalletSummary.amounts(): List<Long?> =
        listOf(
            availableFen,
            withdrawableFen,
            negativeFen,
            frozenFen,
            withdrawnFen,
            estimatedTotalFen,
            estimatedFen,
            pendingCreditFen,
            pendingCreditPausedFen,
        )

    /** 向量接线：summary 是接口 data 原样；坏数据抛错（向量不含坏数据）。 */
    fun of(
        summary: JsonObject,
        masked: Boolean,
        nowMs: Long,
    ): JsonObject {
        val parsed = WalletJson.summary(summary) ?: throw IllegalArgumentException("bad summary")
        val view = of(parsed, masked, nowMs)
        return jsonObj(
            "hero" to view.hero.json(),
            "negativeLine" to (view.negativeLine?.json() ?: JsonNull),
            "frozen" to view.frozen.json(),
            "withdrawn" to view.withdrawn.json(),
            "estimated" to view.estimated.json(),
            "receivedLine" to view.receivedLine.json(),
            "earliestMonth" to (view.earliestMonth?.let { jsonObj("monthText" to JsonPrimitive(it)) } ?: JsonNull),
            "overdueNote" to view.overdueNote.json(),
            "pausedLine" to (view.pausedLine?.json() ?: JsonNull),
            "riskBanner" to
                if (view.riskBanner.show) {
                    jsonObj("show" to true.json(), "textKey" to view.riskBanner.textKey.json())
                } else {
                    jsonObj("show" to false.json())
                },
            "withdrawButton" to
                if (view.withdrawReasonKey != null) {
                    jsonObj("enabled" to view.withdrawEnabled.json(), "reasonKey" to JsonPrimitive(view.withdrawReasonKey))
                } else {
                    jsonObj("enabled" to view.withdrawEnabled.json())
                },
        )
    }

    private fun MaskableAmount.json(): JsonObject =
        maskedText?.let { jsonObj("fen" to JsonPrimitive(fen), "maskedText" to JsonPrimitive(it)) } ?: jsonObj("fen" to JsonPrimitive(fen))
}
