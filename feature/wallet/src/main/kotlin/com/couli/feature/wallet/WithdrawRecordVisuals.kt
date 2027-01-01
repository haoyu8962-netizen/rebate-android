package com.couli.feature.wallet

import androidx.compose.ui.graphics.vector.ImageVector
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliTagTone
import com.couli.core.designsystem.PriceTerms
import com.couli.core.wallet.MoneySlot
import com.couli.core.wallet.TextLine
import com.couli.core.wallet.WalletDraftTexts
import com.couli.core.wallet.WalletTexts
import com.couli.core.wallet.Withdrawal
import com.couli.core.wallet.WithdrawalDisplay
import com.couli.core.wallet.WithdrawalText
import java.time.Instant
import java.time.ZoneId

/*
 * 提现记录视觉（APP-09v-b，W18–W35）的页面层纯函数：只决定「怎么摆」，不改数据、分页、定位与 WithdrawalText 的结论。
 */

/** 状态胶囊色调（W21）：审核中 / 已审核 / 打款中 / 未知 → 中性；已到账 → 成功；未通过 / 打款未成功 → 警告。 */
internal fun withdrawalStatusTone(status: String): CouliTagTone =
    when (status) {
        "PAID_API", "PAID_MANUAL" -> CouliTagTone.SUCCESS
        "REJECTED", "FAILED" -> CouliTagTone.WARNING
        else -> CouliTagTone.NEUTRAL
    }

/** 状态胶囊图标（W21）：状态不只靠颜色——中性钟表、成功对勾、警告三角。 */
internal fun withdrawalStatusIcon(status: String): ImageVector =
    when (withdrawalStatusTone(status)) {
        CouliTagTone.SUCCESS -> CouliIcons.check
        CouliTagTone.WARNING -> CouliIcons.alert
        else -> CouliIcons.clock
    }

/**
 * 记录里实际画出来的说明（G-W08）：收起只取第一行，保留其内部标点（含分号）；展开在 `；` 处切开，一句一行，文本一字不改。
 * 完整内容另进该行读屏描述；不修改输入、不补兜底句。
 */
@JvmOverloads
internal fun recordVisibleSubLines(
    lines: List<String>,
    expanded: Boolean,
    join: String = defaultJoin(),
): List<String> =
    when {
        !expanded -> lines.take(1)
        join.isEmpty() -> lines
        else -> lines.flatMap { it.split(join) }.filter { it.isNotEmpty() }
    }

/** 说明句里两段之间的分号（字典 `withdrawal.draft.join`）；页面传当前字典的值。 */
private fun defaultJoin(): String = WalletDraftTexts.text(JOIN_KEY)

/** 列表里的一段（一个 Lazy 项）：定位置顶区单独一段；其余按原顺序把相邻同月的记录合成一段（W20）。 */
internal data class RecordSection(
    val key: String,
    val year: Int,
    val month: Int,
    /** 月份标题：定位单之后紧跟的同月一段不再重复标题。 */
    val showMonth: Boolean,
    val items: List<Withdrawal>,
)

/**
 * 分段（W20，G-W08）：列表顺序沿用控制器给的 [items]（定位单已在最前），这里只切段、不重排——定位单（[focusId] 且排在第一）
 * 单独成段；余下记录按原序把「相邻且同月」的合成一段，不跨段归组（九月的其他单不会被提到十月之前）。
 */
internal fun recordSections(
    items: List<Withdrawal>,
    focusId: String?,
): List<RecordSection> {
    val pinned = items.firstOrNull()?.takeIf { focusId != null && it.withdrawalId == focusId }
    val out = mutableListOf<RecordSection>()
    pinned?.let {
        val (year, month) = monthOf(it.createdAtMillis)
        out += RecordSection(FOCUS_KEY_PREFIX + it.withdrawalId, year, month, true, listOf(it))
    }
    var run = mutableListOf<Withdrawal>()
    var runMonth: Pair<Int, Int>? = null

    val seen = HashMap<Pair<Int, Int>, Int>()

    fun close() {
        val month = runMonth ?: return
        val continuesPinned = out.size == 1 && pinned != null && monthOf(pinned.createdAtMillis) == month
        // 月段 key 只由年月（及同月再次出现的序号）决定，不随段首记录变化（评审 r1 S2-1）
        val occurrence = seen.merge(month, 1, Int::plus) ?: 1
        val key = MONTH_KEY_PREFIX + "${month.first}_${month.second}" + if (occurrence > 1) "_$occurrence" else ""
        out += RecordSection(key, month.first, month.second, !continuesPinned, run)
        run = mutableListOf()
    }
    (if (pinned != null) items.drop(1) else items).forEach { item ->
        val month = monthOf(item.createdAtMillis)
        if (month != runMonth) close()
        runMonth = month
        run += item
    }
    close()
    return out
}

/** 渲染一张记录要的共用上下文（回调只捕获渲染时的 [RecordsSnapshot.version]，共性第 63 条）。 */
internal class RecordRenderContext(
    val controller: WithdrawRecordsController,
    val state: RecordsSnapshot,
    val texts: WalletTexts,
    val slaText: String?,
    val now: Long,
    /** 记录级位置（锚点与翻页，评审 r1 S1 / S2-1）。 */
    val keeper: RecordListKeeper,
)

/** 一张记录的展示值（与改版前同一套取值：金额取列表单，副文案与明细取详情或列表单）。 */
internal class RecordRowView(
    val item: Withdrawal,
    ctx: RecordRenderContext,
) {
    private val texts = ctx.texts
    val expanded: Boolean = item.withdrawalId in ctx.state.expanded
    val shown: Withdrawal = ctx.state.details[item.withdrawalId] ?: item
    val display: WithdrawalDisplay = WithdrawalText.of(shown, ctx.slaText, texts, ctx.now)

    /** 卡片底部的小字：审核时效与「已冻结」；其余（说明句、代扣个税）放在进度下面的说明块。 */
    val notes: List<String>
    val sentences: List<String>
    private val amount = MoneySlot.of(item.amountFen, texts)
    val title: String = texts.format("withdraw_records.item", mapOf("amount" to amount.shown))

    /** 卡头金额的读法：取不到时不念「—」。 */
    private val spokenTitle: String =
        if (item.amountFen == null) texts.format("withdraw_records.item", mapOf("amount" to amount.spoken)) else title
    val status: String = texts.text(display.titleKey)
    val channel: String =
        texts.format(
            "withdraw_records.channel_line",
            mapOf(
                "date" to CouliFormat.timeListPast(item.createdAtMillis, ctx.now),
                "account" to "${item.payoutChannelName} ${item.maskedAccount}",
            ),
        )
    val toggleLabel: String = texts.text(if (expanded) "withdraw_records.collapse" else "withdraw_records.expand")

    /** 收起行画的一句：已到账只说实际到账多少（取不到就不说），「已转入…」留到展开后；其余状态画说明的第一行。 */
    val summary: String?

    /** 收起时整行的读屏描述：标题、状态、时间与账号、完整说明（画面只画一句，读屏仍读全文，G-W08）。 */
    val description: String

    /**
     * 展开卡头读屏描述（评审 r1 S2-2）：只读金额、状态、时间与账号；说明由其下各块逐句读一次，卡头不再重复。
     * 收起动作由卡头的点击名 / 状态描述给出。
     */
    val headerDescription: String = listOf(spokenTitle, status, spokenMask(texts, channel)).joinToString(PriceTerms.SPOKEN_PAUSE)

    init {
        val (foot, main) = display.subLines.partition { it.key == WithdrawalText.SLA_KEY || it.key == WithdrawalText.FROZEN_KEY }
        val render = { part: List<TextLine> -> WithdrawalText.render(display.copy(subLines = part), texts) }
        notes = render(foot)
        sentences = render(main)
        val lines = sentences + notes
        val spoken =
            if (WithdrawalText.isPaid(shown.status)) {
                val arrived = shown.netFen?.let { texts.format(WithdrawalText.NET_ACTUAL, mapOf("net" to CouliFormat.money(it))) }
                listOfNotNull(arrived) + render(main.filter { it.key == WithdrawalText.TAX_KEY })
            } else {
                lines
            }
        summary = recordVisibleSubLines(spoken, expanded = false).firstOrNull()
        description = listOf(spokenTitle, status, spokenMask(texts, channel)).plus(spoken).joinToString(PriceTerms.SPOKEN_PAUSE)
    }

    /** 渲染时的快照版本：回调只捕获它（共性第 63 条）。 */
    val version: Long = ctx.state.version

    /** 【联系客服】上方的说明键：认识的通道且状态认识才有；其余 null，也不出【联系客服】。 */
    val serviceHintKey: String? =
        when {
            !display.knownChannel -> null
            WithdrawalText.isReviewing(item.status) -> "withdraw.irrevocable"
            item.status == "PAYING" || item.status == "FAILED" || item.status == "REJECTED" -> "withdraw_detail.doubt"
            WithdrawalText.isPaid(item.status) -> "withdraw_detail.doubt"
            else -> null
        }
}

private val SHANGHAI: ZoneId = ZoneId.of("Asia/Shanghai")

/** created_at 在 +08:00 下的（年, 月）。 */
internal fun monthOf(millis: Long): Pair<Int, Int> = Instant.ofEpochMilli(millis).atZone(SHANGHAI).let { it.year to it.monthValue }

/** 说明句里原因与退回两段之间的分号；只在展示时切开，不改文本。 */
internal const val JOIN_KEY = "withdrawal.draft.join"
private const val FOCUS_KEY_PREFIX = "focus_"
private const val MONTH_KEY_PREFIX = "month_"
