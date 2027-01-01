package com.couli.feature.wallet

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliFilterChip
import com.couli.core.designsystem.CouliLoading
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.LoadingSize
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusRing
import com.couli.core.designsystem.focusRingVisible
import com.couli.core.wallet.WalletTexts

// 提现页（APP-09v-c W36–W55）的私有视觉件。只画样式、只接调用方给的回调：回调由 WithdrawScreen 在渲染时捕获版本 / 表单身份并 `.tapped(tag)` 登记后传入，
// 这里不读任何可观察状态，不改提交 / 估算 / 引导的可用条件（共性第 4、59、63、64 条）。

/** 提现页白卡（圆角 16、组件库阴影）：余额卡、收款账号行用。 */
internal fun Modifier.withdrawCard(): Modifier = couliCard()

/** 可点的白卡（收款账号行，W51）：同 [withdrawCard]，并按卡片圆角裁切按下水波纹。 */
internal fun Modifier.withdrawClickableCard(): Modifier = couliCard().clip(RoundedCornerShape(CouliRadius.card))

/** 30309（未成年人受限）引导框里的【查看提现规则】（G-W15）：键与页底「提现规则」去向相同，只在下发了 help_links.withdraw_rules 时出现。 */
internal const val GUIDE_RULES_TEXT_KEY = "error.30309"
internal const val GUIDE_RULES_LABEL_KEY = "withdraw.go_rules"
internal const val WITHDRAW_GUIDE_RULES_TAG = "withdraw_guide_rules"

/** 快捷档位：组件库的筛选胶囊，输入框里正好是这一档时是选中的样子（[selected]）；读屏读 [label]。 */
@Suppress("LongParameterList")
@Composable
internal fun QuickChip(
    text: String,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    CouliFilterChip(
        label = text,
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = label }.testTag(tag),
    )
}

/** 估算区上方的 1 分隔线（W42）：只随估算行（计算中 / 结果）一起出现，估算隐藏时一起消失（W44）。 */
@Composable
internal fun EstimateDivider() {
    CouliDivider()
}

/** 「计算中…」（W43）：16 转圈 + 14 次文字；整行一个读屏元素，不加播报（G-W20）。 */
@Composable
internal fun CalculatingRow(
    text: String,
    tag: String,
) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {}.testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        CouliLoading(description = "", size = LoadingSize.SMALL)
        Text(text = text, style = CouliTypography.footnote, color = CouliColors.textSecondary)
    }
}

/**
 * 估算句（W42）：仍是一个文字节点（保 polite 播报与 AWIT 的整句断言）；只把服务端 est_net 的金额片段加粗到 17/600。金额由调用方按服务端值格式化后给出，
 * 这里不做任何加减。找不到该片段时原样返回。
 */
internal fun estimateText(
    text: String,
    net: String?,
): AnnotatedString =
    buildAnnotatedString {
        append(text)
        val start = net?.takeIf { it.isNotEmpty() }?.let { text.indexOf(it) } ?: -1
        if (start >= 0) addStyle(ESTIMATE_AMOUNT_SPAN, start, start + net.orEmpty().length)
    }

/** 估算行的 14 问号（W42）：行内只占 14 × 14，按钮仍按 48 × 48 量、以图标为中心摆放（命中区 ≥48，不撑高估算行）。 */
internal fun Modifier.inlineHelpSlot(): Modifier = size(CouliSizes.iconTiny).wrapContentSize(unbounded = true)

/** 引导框（W46）里文字下方的描边按钮：与文字左缘对齐（让过 20 图标 + 8 间距），14/500。 */
@Composable
internal fun GuideButton(
    text: String,
    tag: String,
    onClick: () -> Unit,
) {
    Box(modifier = Modifier.padding(start = CouliSizes.iconMedium + CouliSpacing.space2)) {
        CouliButton(
            text = text,
            onClick = onClick,
            variant = CouliButtonVariant.SECONDARY,
            size = CouliButtonSize.COMPACT,
            textStyle = CouliTextStyles.footnoteMedium,
            modifier = Modifier.testTag(tag),
        )
    }
}

/** 两句时效说明：时效句（[tag] 挂在它上面）与「不能自行撤销」，同一种小灰字，上下两行，只写文字。 */
@Composable
internal fun TimingNotes(
    sla: String,
    tag: String,
    irrevocable: String,
) {
    Column(
        modifier = Modifier.padding(start = CouliSpacing.space1),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Text(text = sla, style = CouliTypography.caption, color = CouliColors.textSecondary, modifier = Modifier.testTag(tag))
        Text(text = irrevocable, style = CouliTypography.caption, color = CouliColors.textSecondary)
    }
}

/** 收款账号还在读：与读到时同高的一格。 */
@Composable
internal fun PayoutCellSkeleton(texts: WalletTexts) {
    val spoken = texts.text("withdraw.payout_label") + PriceTerms.SPOKEN_PAUSE + texts.text("state.loading")
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = CouliSizes.touchTarget)
                .withdrawCard()
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3)
                .clearAndSetSemantics { contentDescription = spoken },
        contentAlignment = Alignment.CenterStart,
    ) {
        Skeleton(Modifier.fillMaxWidth(WITHDRAW_BAR_HALF).height(CouliSpacing.space5))
    }
}

/** 收款账号没取到（BR-WDR-02 细则）：原位置写加载失败（断网写网络不可用）加【重试】，标题与说明的取法同整页读取失败（[loadFailedText]）。 */
@Composable
internal fun PayoutCellFailed(
    error: Notice?,
    texts: WalletTexts,
    retryEnabled: Boolean,
    onRetry: () -> Unit,
) {
    val failed = loadFailedText(error, texts)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .withdrawCard()
                .padding(start = CouliSpacing.space4, top = CouliSpacing.space2, bottom = CouliSpacing.space2, end = CouliSpacing.space1)
                .testTag(WalletTags.WITHDRAW_PAYOUT_ERROR),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            // 大字号放不下时标题整块换到标签下面，不拆字
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = texts.text("withdraw.payout_label"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
                Text(text = failed.title, style = CouliTypography.footnote, color = CouliColors.textPrimary)
            }
            Text(text = failed.message, style = CouliTypography.caption, color = CouliColors.textSecondary)
        }
        CouliButton(
            text = texts.text("state.retry"),
            onClick = onRetry,
            enabled = retryEnabled,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            modifier = Modifier.testTag(WalletTags.WITHDRAW_PAYOUT_ERROR + RETRY_SUFFIX),
        )
    }
}

/**
 * 没取到可提现余额（BR-TEXT-10 细则「金额缺失」、规格 app-withdraw「局部取不到」）：余额卡原位置写加载失败加【重试】，不写金额和剩余次数；说明的取法同整页
 * 读取失败（[loadFailedText]）。[reading] 为等待结果，按钮写「加载中」、不能再点，与钱包页一致。
 */
@Composable
internal fun BalanceCardFailed(
    error: Notice?,
    texts: WalletTexts,
    reading: Boolean,
    blocked: Boolean,
    onRetry: () -> Unit,
) {
    val failed = loadFailedText(error, texts)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .withdrawCard()
                .padding(CouliSpacing.space4)
                .testTag(WITHDRAW_BALANCE_ERROR_TAG),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            Text(text = texts.text("wallet.withdrawable"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
            Text(text = failed.title, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
            Text(text = failed.message, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        }
        CouliButton(
            text = texts.text(if (reading) "state.loading" else "state.retry"),
            onClick = onRetry,
            enabled = !blocked && !reading,
            variant = CouliButtonVariant.SECONDARY,
            size = CouliButtonSize.COMPACT,
            modifier = Modifier.testTag(WITHDRAW_BALANCE_ERROR_TAG + RETRY_SUFFIX),
        )
    }
}

internal const val WITHDRAW_LOADING_TAG = "withdraw_loading"
internal const val WITHDRAW_BALANCE_ERROR_TAG = "withdraw_balance_error"

/** 骨架条占整行的比例：标签、金额、一整句。 */
internal const val WITHDRAW_BAR_SHORT = 0.25f
internal const val WITHDRAW_BAR_HALF = 0.5f
internal const val WITHDRAW_BAR_LONG = 0.7f

private val ESTIMATE_AMOUNT_SPAN =
    SpanStyle(fontSize = CouliTypography.body.fontSize, fontWeight = FontWeight.SemiBold)

/**
 * 页底「提现规则」（W53，r1 S2-2）：视觉一行 14/21 链接色、左右 12（Withdraw.dc.html:60），布局高 = 21，不被 48 命中撑高；
 * 可点区由 Compose 最小触控尺寸上下各扩到 48。外层留白（上 12、下 4，加上底栏行距 4 与底边距 12）保证扩展区不压到【提交】、不越出页面。
 * 页面私有，不改 [CouliButton] 的共用 48 最小高。回调由调用方传入（同页 `controller::openRules`）。
 */
@Composable
internal fun WithdrawRulesLink(
    text: String,
    tag: String,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(modifier = Modifier.padding(top = CouliSpacing.space3, bottom = CouliSpacing.space1)) {
        Text(
            text = text,
            style = CouliTypography.footnote,
            color = CouliColors.textLink,
            modifier =
                Modifier
                    .couliFocusRing(focusRingVisible(interaction), CouliRadius.button)
                    .clip(RoundedCornerShape(CouliRadius.button))
                    .clickable(
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                        role = Role.Button,
                        onClick = onClick,
                    ).testTag(tag)
                    .padding(horizontal = CouliSpacing.space3),
        )
    }
}
