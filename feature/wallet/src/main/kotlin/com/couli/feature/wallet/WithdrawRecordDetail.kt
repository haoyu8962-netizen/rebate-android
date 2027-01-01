package com.couli.feature.wallet

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTextStyles.tabular
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.KeyValueRow
import com.couli.core.designsystem.NumberLine
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.wallet.MoneySlot
import com.couli.core.wallet.TradeNoRow
import com.couli.core.wallet.WalletTexts
import com.couli.core.wallet.Withdrawal
import com.couli.core.wallet.WithdrawalText

/**
 * 一笔一张卡（提现记录规格 §2）。卡头收起、展开同一套：「提现 ¥x」+ 状态胶囊，右上角箭头，下一行时间 · 账号；整块一个目标（展开 / 收起）。
 * - 收起：卡头里多一句 [RecordRowView.summary]；要用户自己去办的【修改收款账号】露在外面，点它不会展开。
 * - 展开：分隔线 → 三步进度 → 说明块（浅灰底）→ 明细 → 交易流水号 → 底部小字 →【修改收款账号】→【联系客服】，读屏顺序同画面。
 * 四个金额都取不到时，收起、展开都出「加载失败」加【重试】（展开时占明细里金额的位置），其余内容照旧。
 * 回调只捕获渲染时的 version / id（共性第 25、63 条）。
 */
@Composable
internal fun RecordCard(
    view: RecordRowView,
    ctx: RecordRenderContext,
) {
    val id = view.item.withdrawalId
    ForgetRecordOnDispose(ctx.keeper, id)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .trackRecord(ctx.keeper, id)
                .testTag(WalletTags.RECORD_PREFIX + id)
                .couliCard(),
    ) {
        RecordHeader(view, ctx)
        if (view.expanded) {
            RecordBody(view, ctx)
        } else {
            if (view.shown.amountsMissing) {
                Box(modifier = Modifier.padding(horizontal = CouliSpacing.space4)) { AmountsFailed(view, ctx) }
            }
            if (view.display.showChangeAccount) {
                Box(modifier = Modifier.padding(start = CouliSpacing.space4, end = CouliSpacing.space4, bottom = CouliSpacing.space4)) {
                    ChangeAccountButton(view, ctx)
                }
            }
        }
    }
}

/**
 * 卡头：金额在箭头旁放不下时箭头让位，金额先独占整行，仍放不下才横滑（判据 1 / D10-1265）；胶囊放不下时换到金额下一行。
 * 读屏描述收起时含完整说明，展开时只含金额、状态、时间与账号（评审 r1 S2-2），说明由其下各块读一次。
 */
@Composable
private fun RecordHeader(
    view: RecordRowView,
    ctx: RecordRenderContext,
) {
    val id = view.item.withdrawalId
    val version = view.version
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(CouliRadius.card))
                .clickable(role = Role.Button, onClickLabel = view.toggleLabel) { ctx.controller.toggle(version, id) }
                .semantics(mergeDescendants = true) {
                    stateDescription = view.toggleLabel
                    contentDescription = if (view.expanded) view.headerDescription else view.description
                }.padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        NumberLine(
            modifier = Modifier.fillMaxWidth(),
            gap = CouliSpacing.space3,
            fill = true,
            centerVertically = false,
            trailing = { RecordArrow(id, view.expanded) },
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                WholeNumberText(text = view.title, style = CouliTextStyles.bodySemibold.tabular(), color = CouliColors.textPrimary)
                RecordStatusPill(view)
            }
        }
        WholeNumberText(text = view.channel, style = CouliTextStyles.captionAmount, color = CouliColors.textSecondary)
        view.summary?.takeIf { !view.expanded }?.let {
            WholeNumberText(text = it, style = CouliTypography.footnote.tabular(), color = CouliColors.textPrimary)
        }
    }
}

/** 展开后卡头以下的内容。 */
@Composable
private fun RecordBody(
    view: RecordRowView,
    ctx: RecordRenderContext,
) {
    val id = view.item.withdrawalId
    val version = view.version
    val texts = ctx.texts
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = CouliSpacing.space4, end = CouliSpacing.space4, bottom = CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        CouliDivider()
        withdrawProgress(view.shown.status)?.let { WithdrawProgress(it, view.status, texts) }
        val sentences = recordVisibleSubLines(view.sentences, expanded = true, join = texts.text(JOIN_KEY))
        if (sentences.isNotEmpty()) SentenceBlock(sentences)
        if (view.shown.amountsMissing) AmountsFailed(view, ctx)
        DetailRows(view.shown, view.display.netKey, texts, Modifier.testTag(WalletTags.RECORD_DETAIL_PREFIX + id))
        val tradeNo = ctx.state.details[id]?.let { TradeNoRow.copyText(it.status, it.channelOrderId) }
        if (tradeNo != null) TradeNumber(tradeNo, texts) { ctx.controller.copy(version, id) }
        val notes = view.notes + listOfNotNull(view.serviceHintKey?.let(texts::text))
        if (notes.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                notes.forEach { WholeNumberText(text = it, style = CouliTextStyles.captionAmount, color = CouliColors.textSecondary) }
            }
        }
        if (view.display.showChangeAccount) ChangeAccountButton(view, ctx)
        if (view.serviceHintKey != null) {
            CouliButton(
                text = texts.text("withdraw_detail.cs"),
                onClick = ctx.controller::contact,
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                textStyle = CouliTextStyles.footnoteMedium,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(WalletTags.RECORD_CS)
                        .background(CouliColors.brandSubtle, RoundedCornerShape(CouliRadius.button)),
            )
        }
    }
}

/** 这一笔的金额一个都取不到：「加载失败」加【重试】，只重取这一笔；读取被限流时【重试】置灰，到点恢复。 */
@Composable
private fun AmountsFailed(
    view: RecordRowView,
    ctx: RecordRenderContext,
) {
    val id = view.item.withdrawalId
    val version = view.version
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = ctx.texts.text("state.load_failed.title"),
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        CouliButton(
            text = ctx.texts.text("state.retry"),
            onClick = { ctx.controller.retryAmounts(version, id) },
            enabled =
                !ctx.controller.blocked
                    .collectAsStateWithLifecycle()
                    .value,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
        )
    }
}

/** 【修改收款账号】：收起、展开都用它，只有 fail_action 指明时才出。 */
@Composable
private fun ChangeAccountButton(
    view: RecordRowView,
    ctx: RecordRenderContext,
) {
    val id = view.item.withdrawalId
    val version = view.version
    CouliButton(
        text = ctx.texts.text("withdraw_detail.change_account"),
        onClick = { ctx.controller.changeAccount(version, id) },
        size = CouliButtonSize.COMPACT,
        textStyle = CouliTextStyles.footnoteMedium,
        modifier = Modifier.fillMaxWidth().testTag(WalletTags.RECORD_CHANGE_ACCOUNT),
    )
}

/** 说明块：浅灰圆角底，一句一行、各自一个读屏元素。句中金额、脱敏账号经共用整段数字件，整段不断（判据 1）。 */
@Composable
private fun SentenceBlock(sentences: List<String>) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.button))
                .padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        sentences.forEach { WholeNumberText(text = it, style = CouliTypography.footnote.tabular(), color = CouliColors.textPrimary) }
    }
}

/**
 * 明细（W26，BR-TEXT-11）：手续费、代扣个税（tax_fen>0）、预计 / 实际到账（按状态）、收款账号、申请时间、到账时间（已到账且服务端给了才有）。
 * 申请金额在卡头「提现 ¥x」，这里不重复。取不到的金额那一行写「—」；四个都取不到时金额各行不出，由 [AmountsFailed] 代替。
 * 标签不伸缩 14 次文字；值右对齐等宽、可在空格处折行；行距 8。每行一个读屏元素（金额读「12.34 元」，脱敏号读「星号」）。
 * 判据 1：值经共用整段数字件，金额、脱敏账号不在中间断；右列放不下时整行改上下排（[KeyValueRow]），独占一行仍放不下才框内横滑。
 */
@Composable
private fun DetailRows(
    item: Withdrawal,
    netKey: String?,
    texts: WalletTexts,
    modifier: Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        detailRowValues(item, netKey, texts).forEach { (label, value, spoken) ->
            KeyValueRow(
                modifier =
                    Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                        contentDescription =
                            label + PriceTerms.SPOKEN_PAUSE + spoken
                    },
            ) {
                Text(text = label, style = DETAIL_TEXT, color = CouliColors.textSecondary)
                WholeNumberText(
                    text = value,
                    style = DETAIL_TEXT.tabular(),
                    color = CouliColors.textPrimary,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

/** (标签, 显示值, 读屏值)；金额取服务端原值，不补 0、不推算。 */
private fun detailRowValues(
    item: Withdrawal,
    netKey: String?,
    texts: WalletTexts,
): List<Triple<String, String, String>> =
    buildList {
        addAll(moneyRowValues(item, netKey, texts))
        val account = "${item.payoutChannelName} ${item.maskedAccount}"
        add(Triple(texts.text("withdraw_detail.payout"), account, spokenMask(texts, account)))
        val paidAt = item.paidAtMillis?.takeIf { WithdrawalText.isPaid(item.status) }
        listOf("withdraw_detail.created" to item.createdAtMillis, "withdraw_detail.paid_at" to paidAt).forEach { (label, at) ->
            at?.let(CouliFormat::timeMinute)?.let { add(Triple(texts.text(label), it, it)) }
        }
    }

/** 明细里的金额各行：手续费、代扣个税为 0 不写；取不到不等于 0，照写一行「—」。四个都取不到时一行不出。 */
private fun moneyRowValues(
    item: Withdrawal,
    netKey: String?,
    texts: WalletTexts,
): List<Triple<String, String, String>> {
    if (item.amountsMissing) return emptyList()

    fun money(
        label: String,
        fen: Long?,
    ) = MoneySlot.of(fen, texts).let { Triple(texts.text(label), it.shown, it.spoken) }
    val netLabel = if (netKey == WithdrawalText.NET_ACTUAL) "withdraw_detail.net_label.actual" else "withdraw_detail.net_label.expected"
    return listOfNotNull(
        item.feeFen.let { fen -> money("withdraw_detail.fee", fen).takeIf { netKey != null && fen != 0L } },
        item.taxFen.let { fen -> money("withdraw_detail.tax", fen).takeIf { fen == null || fen > 0 } },
        money(netLabel, item.netFen).takeIf { netKey != null },
    )
}

/**
 * 交易流水号（W27）：标签 / 号码两行（14，号码等宽），右侧【复制】（16 图标 + 14/500 链接色），与号码末行底对齐；
 * 复制只走统一剪贴板入口（G27，不变）。判据 1：号码在【复制】旁放不下整段时，标签与【复制】同一行、号码整段换到下一行独占整行，
 * 独占整行仍放不下才框内横滑（共用整段数字件），不按字符折行。
 */
@Composable
private fun TradeNumber(
    tradeNo: String,
    texts: WalletTexts,
    onCopy: () -> Unit,
) {
    val label: @Composable () -> Unit = {
        Text(text = texts.text("withdraw_detail.trade_no"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
    }
    val number: @Composable () -> Unit = {
        WholeNumberText(
            text = tradeNo,
            style = CouliTypography.footnote.tabular(),
            color = CouliColors.textPrimary,
            textModifier = Modifier.testTag(WalletTags.RECORD_TRADE_NO),
        )
    }
    val copy: @Composable () -> Unit = {
        CouliButton(
            text = texts.text("withdraw_detail.copy"),
            onClick = onCopy,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            accessibilityLabel = texts.text("withdraw_detail.copy") + texts.text("withdraw_detail.trade_no"),
            leadingIcon = CouliIcons.copy,
            leadingIconSize = CouliSizes.iconSmall,
            textStyle = CouliTextStyles.footnoteMedium,
            modifier = Modifier.hitBeyondVisualRow().testTag(WalletTags.RECORD_COPY),
        )
    }
    Layout(contents = listOf(label, number, copy), modifier = Modifier.fillMaxWidth()) { (labels, numbers, copies), constraints ->
        val width = constraints.maxWidth
        val gap = CouliSpacing.space3.roundToPx()
        val lineGap = CouliSpacing.space1.roundToPx()
        val copyButton = copies.single().measure(Constraints(maxWidth = width))
        val column = (width - gap - copyButton.width).coerceAtLeast(0)
        val title = labels.single().measure(Constraints(maxWidth = column))
        if (numbers.single().minIntrinsicWidth(Constraints.Infinity) <= column) {
            // 号码整段放得下：改前排法——左列标签 / 号码两行（宽 = 剩余宽），【复制】在右、整行底对齐
            val digits = numbers.single().measure(Constraints(maxWidth = column))
            val columnHeight = title.height + lineGap + digits.height
            val height = maxOf(columnHeight, copyButton.height)
            layout(width, height) {
                title.place(0, height - columnHeight)
                digits.place(0, height - columnHeight + title.height + lineGap)
                copyButton.place(width - copyButton.width, height - copyButton.height)
            }
        } else {
            // 号码在【复制】旁放不下：标签与【复制】一行（垂直居中），号码整段换到下一行独占整行
            val top = maxOf(title.height, copyButton.height)
            val digits = numbers.single().measure(Constraints(maxWidth = width))
            layout(width, top + lineGap + digits.height) {
                title.place(0, Alignment.CenterVertically.align(title.height, top))
                copyButton.place(width - copyButton.width, Alignment.CenterVertically.align(copyButton.height, top))
                digits.place(0, top + lineGap)
            }
        }
    }
}

/**
 * 明细行文字 14/21：行高不按字体裁切（画板 line-height 21），中文标签与数字值行高一致，行距才是 8（W26；页面私有样式）。
 */
private val DETAIL_TEXT =
    CouliTypography.footnote.copy(
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )

/**
 * 记录页私有的「视觉尺寸与命中区分开」（评审 r1 S2-3，做法同订单标题行 `hitBeyondTitleRow`）：按钮照常按 ≥48 测量与摆放
 * （命中区、水波纹、Role.Button 不变），向父行只报告「按钮高 −(48−44)」并居中，命中区上下各溢出 2dp。上下相邻的是块间距 12 与分隔线 /
 * 卡片内边距 16，溢出区不与其他目标重叠。字号放大使按钮高于 48 时按同一差值扣，行随字高增长、不截字。不改共用 `CouliButton` 默认。
 */
private fun Modifier.hitBeyondVisualRow(): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = 0))
        val trim = (CouliSizes.touchTarget - CouliSizes.visualTarget).roundToPx().coerceAtLeast(0)
        val height = (placeable.height - trim).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(placeable.width, height) { placeable.place(0, (height - placeable.height) / 2) }
    }
