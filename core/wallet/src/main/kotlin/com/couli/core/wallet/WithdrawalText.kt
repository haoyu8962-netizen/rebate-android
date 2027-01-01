package com.couli.core.wallet

import com.couli.core.designsystem.CouliFormat
import com.couli.generated.WithdrawalSubTextBranch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 提现单的显示结论（BR-TEXT-06、BR-WDR-25、BR-TEXT-07 / 08；G08）。 */
data class WithdrawalDisplay(
    val titleKey: String,
    val subLines: List<TextLine>,
    val showChangeAccount: Boolean,
    /** withdraw_detail.net.expected / .actual；REJECTED、FAILED、未知状态为 null（不显示到账行）。 */
    val netKey: String?,
    /** 认识的通道（alipay、bank_card）：才出【修改收款账号】等操作入口。 */
    val knownChannel: Boolean,
)

/**
 * 提现单的状态标题与说明（G08；BR-WDR-25 细则、BR-TEXT-06 / 07 / 08）。说明逐行：
 * - 说明句：服务端给的 sub_text_branch 选 withdraw_detail.sub_text.*，客户端不判断条件；没给或不认识的分支按 processing。
 *   句子要的变量（含金额）取不到时整句不出（BR-TEXT-12），其后各行照旧；
 * - 已到账且 tax_fen>0：「已代扣个税 {tax}」；
 * - 审核中 / 已审核：转人工的单加审核时效（Config withdraw.sla_text，没下发用 BR-TEXT-07 原文；已超时的句子自带说明，不再加），
 *   另起一行「{amount} 已冻结」。
 * 【修改收款账号】只看 fail_action，与说明句的分支无关。未知状态「处理中」，不出说明；不认识的通道只显示通道名与脱敏串，不出任何操作入口；
 * 微信零钱有说明句，仍不出操作入口。
 */
@Suppress("TooManyFunctions") // 状态判断、说明句、原因、时效各一个函数
object WithdrawalText {
    const val MANUAL = "manual"
    const val CHANGE_PAYOUT_ACCOUNT = "change_payout_account"
    const val NET_EXPECTED = "withdraw_detail.net.expected"
    const val NET_ACTUAL = "withdraw_detail.net.actual"

    /** 说明句的键前缀；人工审核时效、已冻结、代扣个税三行的键（页面据此分开摆放）。 */
    const val SENTENCE_PREFIX = "withdraw_detail.sub_text."
    const val TAX_KEY = "withdraw_detail.sub_text.tax_withheld"
    const val SLA_KEY = "withdraw.sla_text"
    const val FROZEN_KEY = "withdrawal.draft.frozen"
    private const val WECHAT = "wechat"
    private const val NO_HOLD_SUFFIX = ".no_hold"
    private val KNOWN_STATUSES = setOf("PENDING_REVIEW", "APPROVED", "PAYING", "PAID_API", "PAID_MANUAL", "REJECTED", "FAILED")

    fun isPaid(status: String): Boolean = status == "PAID_API" || status == "PAID_MANUAL"

    fun isReviewing(status: String): Boolean = status == "PENDING_REVIEW" || status == "APPROVED"

    fun knownChannel(channel: String): Boolean = channel == WalletJson.ALIPAY || channel == WalletJson.BANK_CARD

    /** [nowMillis]：句子里的时间按 BR-TEXT-11 决定要不要写年份；不给时一律写完整年份。 */
    fun of(
        item: Withdrawal,
        slaText: String?,
        texts: WalletTexts = WalletDraftTexts,
        nowMillis: Long = 0L,
    ): WithdrawalDisplay {
        val status = item.status
        val known = knownChannel(item.payoutChannel)
        if (status !in KNOWN_STATUSES) return WithdrawalDisplay("withdrawal_status.UNKNOWN.title", emptyList(), false, null, known)
        val lines =
            if (known || item.payoutChannel == WECHAT) {
                listOfNotNull(
                    sentence(item, texts, nowMillis),
                    amountLine(TAX_KEY, "tax", item.taxFen?.takeIf { it > 0 }).takeIf { isPaid(status) },
                    sla(slaText, texts).takeIf { isReviewing(status) && item.reviewMode == MANUAL && branch(item) != OVERDUE },
                    amountLine(FROZEN_KEY, "amount", item.amountFen).takeIf { isReviewing(status) },
                )
            } else {
                listOf(
                    TextLine(
                        "withdrawal.draft.channel",
                        strings = mapOf("payout_channel_name" to item.payoutChannelName, "masked_account" to item.maskedAccount),
                    ),
                )
            }
        val netKey =
            when {
                isPaid(status) -> NET_ACTUAL
                isReviewing(status) || status == "PAYING" -> NET_EXPECTED
                else -> null
            }
        val change = known && status == "FAILED" && item.failAction == CHANGE_PAYOUT_ACCOUNT
        return WithdrawalDisplay("withdrawal_status.$status.title", lines, change, netKey, known)
    }

    /** 只带一个金额的一行；金额取不到时整行不出。 */
    private fun amountLine(
        key: String,
        name: String,
        fen: Long?,
    ): TextLine? = fen?.let { TextLine(key, amounts = mapOf(name to it)) }

    private val OVERDUE = WithdrawalSubTextBranch.MANUAL_REVIEW_OVERDUE

    private fun branch(item: Withdrawal): WithdrawalSubTextBranch =
        WithdrawalSubTextBranch.known.firstOrNull { it.raw == item.subTextBranch } ?: WithdrawalSubTextBranch.PROCESSING

    /** 说明句；它要的变量有一个取不到（null 或空串）就整句不出。 */
    @Suppress("CyclomaticComplexMethod") // 服务端分支逐个对应一句
    private fun sentence(
        item: Withdrawal,
        texts: WalletTexts,
        nowMillis: Long,
    ): TextLine? {
        val branch = branch(item)
        val channel = "payout_channel_name" to item.payoutChannelName
        val amount = mapOf("amount" to item.amountFen)

        fun line(
            vararg strings: Pair<String, String?>,
            amounts: Map<String, Long?> = emptyMap(),
            suffix: String = "",
        ): TextLine? {
            val given = strings.mapNotNull { (name, value) -> value?.takeIf(String::isNotEmpty)?.let { name to it } }.toMap()
            val money = amounts.mapNotNull { (name, fen) -> fen?.let { name to it } }.toMap()
            return TextLine(SENTENCE_PREFIX + branch.raw + suffix, money, given)
                .takeIf { given.size == strings.size && money.size == amounts.size }
        }

        fun time(millis: Long?): String? = millis?.let { CouliFormat.timeListFuture(it, nowMillis) }
        return when (branch) {
            WithdrawalSubTextBranch.MANUAL_REVIEW_PENDING -> {
                line("review_deadline" to time(item.reviewDeadlineMillis))
            }

            WithdrawalSubTextBranch.WECHAT_WAIT_CONFIRM -> {
                line("confirm_deadline" to time(item.confirmDeadlineMillis))
            }

            WithdrawalSubTextBranch.CHANNEL_PROCESSING -> {
                line(channel)
            }

            WithdrawalSubTextBranch.PAID_API, WithdrawalSubTextBranch.PAID_MANUAL -> {
                line(channel, "masked_account" to item.maskedAccount, amounts = mapOf("net" to item.netFen))
            }

            WithdrawalSubTextBranch.REJECTED_OFFSET -> {
                line("reason" to rejectReason(item, texts))
            }

            WithdrawalSubTextBranch.REJECTED -> {
                line("reason" to rejectReason(item, texts), amounts = amount)
            }

            WithdrawalSubTextBranch.FAILED_ACCOUNT, WithdrawalSubTextBranch.FAILED_OTHER -> {
                line("reason" to failReason(item, texts), amounts = amount)
            }

            WithdrawalSubTextBranch.FAILED_MANUAL -> {
                when (val hold = item.holdDays) {
                    is HoldDays.Days -> line(channel, "hold_days" to hold.count.toString(), amounts = amount)
                    HoldDays.None -> line(channel, amounts = amount, suffix = NO_HOLD_SUFFIX)
                    HoldDays.Unknown -> null
                }
            }

            else -> {
                line()
            }
        }
    }

    /** 驳回原因：字典没有这个码时没有可用的说法，返回 null（不显示原因码）。 */
    private fun rejectReason(
        item: Withdrawal,
        texts: WalletTexts,
    ): String? = reason("withdraw_reject_reason", item.reasonCode, texts)

    /** 打款失败原因：没给或字典没有这个码时用字典的 default 一句。 */
    private fun failReason(
        item: Withdrawal,
        texts: WalletTexts,
    ): String? = reason("withdraw_fail_reason", item.reasonCode, texts) ?: reason("withdraw_fail_reason", "default", texts)

    private fun reason(
        dictionary: String,
        code: String?,
        texts: WalletTexts,
    ): String? =
        code
            ?.takeIf(String::isNotEmpty)
            ?.let { "$dictionary.$it.title" }
            ?.takeIf(texts::has)
            ?.let(texts::text)

    private fun sla(
        slaText: String?,
        texts: WalletTexts,
    ): TextLine =
        TextLine(
            SLA_KEY,
            strings = mapOf("text" to (slaText?.takeIf { it.isNotBlank() } ?: texts.text(WithdrawRulesView.SLA_DEFAULT_KEY))),
        )

    /** 逐行渲染，一行一句。 */
    fun render(
        display: WithdrawalDisplay,
        texts: WalletTexts,
    ): List<String> = display.subLines.map { it.render(texts) }

    /** 向量接线。 */
    fun of(
        item: JsonObject,
        slaText: String?,
    ): JsonObject {
        val parsed = WalletJson.withdrawal(item) ?: throw IllegalArgumentException("bad withdrawal")
        val view = of(parsed, slaText)
        return jsonObj(
            "titleKey" to JsonPrimitive(view.titleKey),
            "subLines" to JsonArray(view.subLines.map { it.json() }),
            "showChangeAccount" to view.showChangeAccount.json(),
            "netKey" to view.netKey.json(),
        )
    }
}

/** 一个金额位的显示与读屏（BR-TEXT-10 细则「金额缺失」）：取不到写「—」、读「暂时取不到」，不补 0；0 是金额。 */
data class MoneySlot(
    val shown: String,
    val spoken: String,
) {
    companion object {
        private const val MISSING = "—"
        private const val MISSING_SPOKEN_KEY = "state.value_missing.a11y"

        fun of(
            fen: Long?,
            texts: WalletTexts,
        ): MoneySlot =
            if (fen == null) {
                MoneySlot(MISSING, texts.text(MISSING_SPOKEN_KEY))
            } else {
                MoneySlot(CouliFormat.money(fen), CouliFormat.moneySpoken(fen))
            }
    }
}

/** 交易流水号行（BR-WDR-25 细则）：只有 PAID_API / PAID_MANUAL 且 channel_order_id 非 null 时显示，附【复制】，只在详情。 */
object TradeNoRow {
    fun copyText(
        status: String,
        channelOrderId: String?,
    ): String? = channelOrderId?.takeIf { WithdrawalText.isPaid(status) && it.isNotEmpty() }

    fun of(detail: JsonObject): JsonObject {
        val text = copyText(detail.textOrNull("status").orEmpty(), detail.textOrNull("channel_order_id"))
        return if (text != null) jsonObj("show" to true.json(), "copyText" to JsonPrimitive(text)) else jsonObj("show" to false.json())
    }
}
