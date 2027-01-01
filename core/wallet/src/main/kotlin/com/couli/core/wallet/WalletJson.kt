package com.couli.core.wallet

import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * GET /v1/wallet/summary 的 data（13 个字段；next_credit_period、risk_paused_reason 可空）。金额为 null = 接口没给这一项（字段为 null 或没有这个字段，
 * BR-TEXT-10 细则「金额缺失」），与 0 不同，不补值。
 */
data class WalletSummary(
    val availableFen: Long?,
    val withdrawableFen: Long?,
    val negativeFen: Long?,
    val frozenFen: Long?,
    val estimatedTotalFen: Long?,
    val estimatedFen: Long?,
    val pendingCreditFen: Long?,
    val pendingCreditPausedFen: Long?,
    val nextCreditPeriod: String?,
    val creditOverdue: Boolean,
    val withdrawnFen: Long?,
    val riskPausedReason: String?,
    val withdrawEnabled: Boolean,
) {
    /** 摘要允许点【提现】：开关开着、知道可提现余额、确知没有待抵扣；依据缺一项就不允许。 */
    val allowsWithdraw: Boolean get() = withdrawEnabled && withdrawableFen != null && negativeFen != null && negativeFen <= 0
}

/**
 * GET /v1/withdrawals/rules 的 data（est_* 可空）。[withdrawableFen] 为 null = 接口没给可提现余额（BR-TEXT-10 细则「金额缺失」），与 0 不同，不补值，
 * 这时不能提交（见 [WithdrawRulesView]）；其余字段缺一个都按坏数据。
 */
data class WithdrawRules(
    val canWithdraw: Boolean,
    val blockCode: Int?,
    val blockReason: String?,
    val maxWithdrawableFen: Long,
    val withdrawableFen: Long?,
    val dailyRemaining: Long,
    val monthlyRemaining: Long,
    val estFeeFen: Long?,
    val estTaxFen: Long?,
    val estNetFen: Long?,
    val quickAmountsFen: List<Long>,
)

/** 打款失败核实期间有没有冻结（契约 hold_days）：正整数是冻结的天数，明确的 null 是没有冻结；没给或不合法是不知道，不当成没有冻结。 */
sealed interface HoldDays {
    data object None : HoldDays

    data object Unknown : HoldDays

    data class Days(
        val count: Long,
    ) : HoldDays
}

/**
 * 一张提现单（WithdrawalSummary；详情 Withdrawal 只多 [channelOrderId]）。[status]、[payoutChannel] 原样保存：不认识的状态显示「处理中」，
 * 不认识的通道（含 wechat）只显示 payout_channel_name 与脱敏串、不出操作入口（BR-TEXT-06，brief §2.1）。
 * 四个金额各自独立：没给、为 null 或不是整数为 null（取不到），记录照留；不当 0，也不用别的金额推算（BR-TEXT-10 细则「金额缺失」）。
 */
data class Withdrawal(
    val withdrawalId: String,
    val status: String,
    val reviewMode: String?,
    val amountFen: Long?,
    val feeFen: Long?,
    val taxFen: Long?,
    val netFen: Long?,
    val payoutChannel: String,
    val payoutChannelName: String,
    val maskedAccount: String,
    val reasonCode: String?,
    val failAction: String?,
    val createdAt: String,
    val createdAtMillis: Long,
    /** 只有详情（GET /v1/withdrawals/{id}）有；列表项为 null 且 [isDetail] = false。 */
    val channelOrderId: String? = null,
    val isDetail: Boolean = false,
    /** 说明句的分支（WithdrawalSubTextBranch），原样保存；没给、类型不对为 null，按 processing 显示。以下各项同样只影响说明，不丢记录。 */
    val subTextBranch: String? = null,
    /** 人工审核的预计完成时间。 */
    val reviewDeadlineMillis: Long? = null,
    /** 微信确认收款的截止时间。 */
    val confirmDeadlineMillis: Long? = null,
    /** 服务端给的到账时间；没给就是没有，不用别的时间代替。 */
    val paidAtMillis: Long? = null,
    /** 打款失败核实期间暂不可提现的天数。 */
    val holdDays: HoldDays = HoldDays.Unknown,
) {
    /** 四个金额一个都取不到：这一笔的金额换成加载失败加【重试】。 */
    val amountsMissing: Boolean get() = amountFen == null && feeFen == null && taxFen == null && netFen == null
}

data class WithdrawalListData(
    val items: List<Withdrawal>,
    val nextCursor: String?,
    /** 必填字段缺失或类型不符被丢弃的条数（只记日志用，不显示）。 */
    val dropped: Int = 0,
)

/** GET /v1/me/payout-account 的 data：空对象 = 未绑定。 */
sealed interface PayoutAccount {
    data object Unbound : PayoutAccount

    data class Bound(
        val method: String,
        val maskedAccount: String,
        val maskedPayeeName: String,
        val changeRemainingThisMonth: Long,
        /** 银行卡才有。 */
        val bankName: String?,
    ) : PayoutAccount {
        /** 契约里认识的两种（alipay、bank_card）；其余（含 wechat）只显示脱敏串、不出操作入口。 */
        val known: Boolean get() = method == WalletJson.ALIPAY || method == WalletJson.BANK_CARD
    }
}

data class StepUpData(
    val token: String,
    val expireAt: String,
    val expireAtMillis: Long,
)

data class SendSmsCodeData(
    val resendAfterSec: Long,
    val expiresInSec: Long,
)

/** 作废接口的 data：abandoned（original 为 null）或 completed（original 为原外壳，code 为 0 或 3xxxx）。 */
data class AbandonData(
    val outcome: String,
    val originalCode: Int?,
    val originalData: JsonObject?,
)

/**
 * 钱包类接口的手写解析（照 APP-08 OrderJson 的先例）：必填字段缺失或类型不符 → 整条按坏数据（null），不补默认值，不把缺失当 0。
 * 钱包摘要的金额、提现规则的可提现余额例外：缺失只是这一项没有值（[WalletSummary]、[WithdrawRules]），类型不符仍整条作废。
 * 列表项坏一条只丢弃这一条（[WithdrawalListData.dropped]）。提现单的金额取不到不算坏数据，见 [Withdrawal]。
 */
@Suppress("TooManyFunctions", "ReturnCount") // 每种数据一个解析入口；坏数据逐项提前返回
object WalletJson {
    const val ALIPAY = "alipay"
    const val BANK_CARD = "bank_card"

    /** 摘要里金额以外的字段，一个都不能少。 */
    private val SUMMARY_FIELDS = setOf("next_credit_period", "credit_overdue", "risk_paused_reason", "withdraw_enabled")

    /** 提现规则里可提现余额以外的字段，一个都不能少。 */
    private val RULES_FIELDS =
        setOf(
            "can_withdraw",
            "block_code",
            "block_reason",
            "max_withdrawable_fen",
            "daily_remaining",
            "monthly_remaining",
            "est_fee_fen",
            "est_tax_fen",
            "est_net_fen",
            "quick_amounts_fen",
        )

    private val WITHDRAWAL_FIELDS =
        setOf(
            "withdrawal_id",
            "status",
            "review_mode",
            "payout_channel",
            "payout_channel_name",
            "masked_account",
            "reason_code",
            "fail_action",
            "created_at",
        )

    private val PERIOD = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")

    fun summary(element: JsonElement?): WalletSummary? {
        val o = element as? JsonObject ?: return null
        if (!o.keys.containsAll(SUMMARY_FIELDS)) return null
        return parse {
            WalletSummary(
                availableFen = o.amount("available_fen"),
                withdrawableFen = o.amount("withdrawable_fen"),
                negativeFen = o.amount("negative_fen"),
                frozenFen = o.amount("frozen_fen"),
                estimatedTotalFen = o.amount("estimated_total_fen"),
                estimatedFen = o.amount("estimated_fen"),
                pendingCreditFen = o.amount("pending_credit_fen"),
                pendingCreditPausedFen = o.amount("pending_credit_paused_fen"),
                nextCreditPeriod = o.nullableString("next_credit_period")?.also { require(PERIOD.matches(it)) },
                creditOverdue = o.bool("credit_overdue"),
                withdrawnFen = o.amount("withdrawn_fen"),
                riskPausedReason = o.nullableString("risk_paused_reason"),
                withdrawEnabled = o.bool("withdraw_enabled"),
            )
        }
    }

    fun encode(summary: WalletSummary): JsonObject =
        JsonObject(
            mapOf(
                "available_fen" to JsonPrimitive(summary.availableFen),
                "withdrawable_fen" to JsonPrimitive(summary.withdrawableFen),
                "negative_fen" to JsonPrimitive(summary.negativeFen),
                "frozen_fen" to JsonPrimitive(summary.frozenFen),
                "estimated_total_fen" to JsonPrimitive(summary.estimatedTotalFen),
                "estimated_fen" to JsonPrimitive(summary.estimatedFen),
                "pending_credit_fen" to JsonPrimitive(summary.pendingCreditFen),
                "pending_credit_paused_fen" to JsonPrimitive(summary.pendingCreditPausedFen),
                "next_credit_period" to (summary.nextCreditPeriod?.let(::JsonPrimitive) ?: JsonNull),
                "credit_overdue" to JsonPrimitive(summary.creditOverdue),
                "withdrawn_fen" to JsonPrimitive(summary.withdrawnFen),
                "risk_paused_reason" to (summary.riskPausedReason?.let(::JsonPrimitive) ?: JsonNull),
                "withdraw_enabled" to JsonPrimitive(summary.withdrawEnabled),
            ),
        )

    fun rules(element: JsonElement?): WithdrawRules? {
        val o = element as? JsonObject ?: return null
        if (!o.keys.containsAll(RULES_FIELDS)) return null
        return parse {
            WithdrawRules(
                canWithdraw = o.bool("can_withdraw"),
                blockCode = o.nullableLong("block_code")?.let(Math::toIntExact),
                blockReason = o.nullableString("block_reason"),
                maxWithdrawableFen = o.long("max_withdrawable_fen"),
                withdrawableFen = o.amount("withdrawable_fen"),
                dailyRemaining = o.long("daily_remaining"),
                monthlyRemaining = o.long("monthly_remaining"),
                estFeeFen = o.nullableLong("est_fee_fen"),
                estTaxFen = o.nullableLong("est_tax_fen"),
                estNetFen = o.nullableLong("est_net_fen"),
                quickAmountsFen = (o["quick_amounts_fen"] as JsonArray).map { (it as JsonPrimitive).strictLong() },
            )
        }
    }

    /** 列表项（WithdrawalSummary）。 */
    fun withdrawal(element: JsonElement?): Withdrawal? = withdrawal(element, detail = false)

    /** 详情（Withdrawal，多一个必填可空的 channel_order_id）。 */
    fun withdrawalDetail(element: JsonElement?): Withdrawal? = withdrawal(element, detail = true)

    private fun withdrawal(
        element: JsonElement?,
        detail: Boolean,
    ): Withdrawal? {
        val o = element as? JsonObject ?: return null
        if (!o.keys.containsAll(WITHDRAWAL_FIELDS)) return null
        if (detail && "channel_order_id" !in o) return null
        return parse {
            val created = o.string("created_at")
            Withdrawal(
                withdrawalId = o.string("withdrawal_id").also { require(it.isNotEmpty()) },
                status = o.string("status"),
                reviewMode = o.nullableString("review_mode"),
                amountFen = o.optionalLong("amount_fen"),
                feeFen = o.optionalLong("fee_fen"),
                taxFen = o.optionalLong("tax_fen"),
                netFen = o.optionalLong("net_fen"),
                payoutChannel = o.string("payout_channel"),
                payoutChannelName = o.string("payout_channel_name"),
                maskedAccount = o.string("masked_account"),
                reasonCode = o.nullableString("reason_code"),
                failAction = o.nullableString("fail_action"),
                createdAt = created,
                createdAtMillis = millis(created),
                channelOrderId = if (detail) o.nullableString("channel_order_id") else null,
                isDetail = detail,
                subTextBranch = o.optionalString("sub_text_branch"),
                reviewDeadlineMillis = o.optionalMillis("review_deadline"),
                confirmDeadlineMillis = o.optionalMillis("confirm_deadline"),
                paidAtMillis = o.optionalMillis("paid_at"),
                holdDays = o.holdDays(),
            )
        }
    }

    fun withdrawalList(element: JsonElement?): WithdrawalListData? {
        val o = element as? JsonObject ?: return null
        val items = o["items"] as? JsonArray ?: return null
        val cursor =
            when (val raw = o["next_cursor"]) {
                JsonNull -> null
                is JsonPrimitive -> raw.takeIf { it.isString }?.content ?: return null
                else -> return null
            }
        val parsed = items.map(::withdrawal)
        return WithdrawalListData(parsed.filterNotNull(), cursor, dropped = parsed.count { it == null })
    }

    /** 收款账号：空对象 = 未绑定；字段不全或方式不认识但字段齐 → 按「其他收款方式」只显示脱敏串。 */
    fun payoutAccount(element: JsonElement?): PayoutAccount? {
        val o = element as? JsonObject ?: return null
        if (o.isEmpty()) return PayoutAccount.Unbound
        return parse {
            val method = o.string("payout_method")
            PayoutAccount.Bound(
                method = method,
                maskedAccount = o.string("masked_account"),
                maskedPayeeName = o.string("masked_payee_name"),
                changeRemainingThisMonth = o.long("change_remaining_this_month"),
                bankName = if (method == BANK_CARD) o.string("bank_name") else null,
            )
        }
    }

    fun stepUp(element: JsonElement?): StepUpData? {
        val o = element as? JsonObject ?: return null
        return parse {
            val expire = o.string("expire_at")
            StepUpData(o.string("step_up_token").also { require(it.isNotEmpty()) }, expire, millis(expire))
        }
    }

    fun sendSmsCode(element: JsonElement?): SendSmsCodeData? {
        val o = element as? JsonObject ?: return null
        return parse { SendSmsCodeData(o.long("resend_after_sec"), o.long("expires_in_sec")) }
    }

    fun abandon(element: JsonElement?): AbandonData? {
        val o = element as? JsonObject ?: return null
        return parse {
            val outcome = o.string("outcome")
            val original = o["original"] as? JsonObject
            AbandonData(outcome, original?.long("code")?.let(Math::toIntExact), original?.get("data") as? JsonObject)
        }
    }

    /** ISO 8601 带时区 → 毫秒；格式不对抛错（整条按坏数据）。 */
    fun millis(iso: String): Long =
        try {
            OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        } catch (error: DateTimeParseException) {
            throw IllegalArgumentException("bad time", error)
        }

    private inline fun <T> parse(block: () -> T): T? =
        try {
            block()
        } catch (
            @Suppress("SwallowedException") error: IllegalArgumentException,
        ) {
            null
        } catch (
            @Suppress("SwallowedException") error: ClassCastException,
        ) {
            null
        } catch (
            @Suppress("SwallowedException") error: ArithmeticException,
        ) {
            null
        }

    private fun JsonObject.primitive(key: String): JsonPrimitive = get(key) as? JsonPrimitive ?: throw IllegalArgumentException(key)

    private fun JsonObject.string(key: String): String {
        val p = primitive(key)
        require(p.isString) { key }
        return p.content
    }

    private fun JsonObject.nullableString(key: String): String? {
        val value = get(key) ?: throw IllegalArgumentException(key)
        return if (value == JsonNull) null else string(key)
    }

    /** 取不到就是 null 的整数：没给、为空、字符串、小数都算，不让整条记录作废。 */
    private fun JsonObject.optionalLong(key: String): Long? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

    private fun JsonObject.holdDays(): HoldDays =
        if (get("hold_days") == JsonNull) {
            HoldDays.None
        } else {
            optionalLong("hold_days")?.takeIf { it > 0 }?.let(HoldDays::Days) ?: HoldDays.Unknown
        }

    /** 只影响说明的字段：没给、为空、类型不对都是 null，不让整条记录作废。 */
    private fun JsonObject.optionalString(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.optionalMillis(key: String): Long? = optionalString(key)?.let { parse { millis(it) } }

    private fun JsonObject.long(key: String): Long = primitive(key).strictLong()

    private fun JsonObject.nullableLong(key: String): Long? {
        val value = get(key) ?: throw IllegalArgumentException(key)
        return if (value == JsonNull) null else long(key)
    }

    /** 可以缺的金额：为 null 或没有这个字段都是 null。 */
    private fun JsonObject.amount(key: String): Long? = if (key in this) nullableLong(key) else null

    private fun JsonObject.bool(key: String): Boolean {
        val p = primitive(key)
        require(!p.isString) { key }
        return p.booleanOrNull ?: throw IllegalArgumentException(key)
    }

    /** 整数（不接受字符串、小数）。 */
    private fun JsonPrimitive.strictLong(): Long {
        require(!isString && this != JsonNull)
        return longOrNull ?: throw IllegalArgumentException("not integer")
    }
}
