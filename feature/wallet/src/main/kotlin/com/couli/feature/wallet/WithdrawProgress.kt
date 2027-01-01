@file:Suppress("MatchingDeclarationName") // 步骤状态与三步进度放在一起

package com.couli.feature.wallet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.PriceTerms
import com.couli.core.wallet.WalletTexts
import com.couli.core.wallet.WithdrawalText

/** 三步进度里一步的状态；[key] 是步名下的小字，进度不只靠颜色和图形。 */
internal enum class ProgressState(
    val key: String,
) {
    DONE("withdraw_detail.step.done"),
    CURRENT("withdraw_detail.step.current"),
    TODO("withdraw_detail.step.todo"),

    /** 停在这一步没成功：小字用状态标题（「未通过」「打款未成功」）。 */
    FAILED("withdraw_detail.step.stopped"),
    STOPPED("withdraw_detail.step.stopped"),
}

/**
 * 「审核、打款、到账」各在什么状态（提现记录规格 §2）：只按提现单状态分组，不代替状态名，也不推断到账。
 * 审核中（含已审核等待打款）停在审核；打款中停在打款；已到账走完；未通过在审核打叉、打款未成功在打款打叉。不认识的状态返回 null，不出进度。
 */
internal fun withdrawProgress(status: String): List<ProgressState>? =
    when {
        WithdrawalText.isReviewing(status) -> listOf(ProgressState.CURRENT, ProgressState.TODO, ProgressState.TODO)
        status == "PAYING" -> listOf(ProgressState.DONE, ProgressState.CURRENT, ProgressState.TODO)
        WithdrawalText.isPaid(status) -> List(STEPS.size) { ProgressState.DONE }
        status == "REJECTED" -> listOf(ProgressState.FAILED, ProgressState.STOPPED, ProgressState.STOPPED)
        status == "FAILED" -> listOf(ProgressState.DONE, ProgressState.FAILED, ProgressState.STOPPED)
        else -> null
    }

/**
 * 三步进度：圆点（走完打勾、没成功打叉、其余写第几步）+ 步名 + 小字，圆点之间连线。三列等宽，字放大时各自在列内折行。
 * 整块一个读屏元素：「审核已完成，打款进行中，到账未开始」。[statusTitle] 是这张单的状态标题，写在没成功的那一步下面。
 */
@Composable
internal fun WithdrawProgress(
    steps: List<ProgressState>,
    statusTitle: String,
    texts: WalletTexts,
    modifier: Modifier = Modifier,
) {
    val rows =
        STEPS.zip(steps) { key, state ->
            Triple(texts.text(key), state, if (state == ProgressState.FAILED) statusTitle else texts.text(state.key))
        }
    // 小字已经以步名开头（「打款未成功」）就不把步名再读一遍
    val spoken = rows.joinToString(PriceTerms.SPOKEN_PAUSE) { (label, _, hint) -> if (hint.startsWith(label)) hint else label + hint }
    Row(
        modifier = modifier.fillMaxWidth().testTag(RECORD_PROGRESS_TAG).clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.Top,
    ) {
        rows.forEachIndexed { index, (label, state, hint) -> Step(index, label, state, hint) }
    }
}

@Composable
private fun RowScope.Step(
    index: Int,
    label: String,
    state: ProgressState,
    hint: String,
) {
    val (fill, ink) = dotColors(state)
    val text = if (state == ProgressState.FAILED) CouliColors.statusWarningText else stepText(state)
    // 圆点里的数字随字号放大，圆点跟着放大，不裁字
    val dot = with(LocalDensity.current) { maxOf(CouliSpacing.space6, CouliTypography.caption.lineHeight.toDp()) }
    val line = CouliColors.borderSubtle
    Column(
        modifier =
            Modifier.weight(1f).drawBehind {
                // 连线只画在圆点两侧，与相邻一步的圆点之间各留 4
                val y = dot.toPx() / 2
                val near = size.width / 2 + dot.toPx() / 2 + CouliSpacing.space1.toPx()
                val stroke = CouliSizes.hairline.toPx()
                if (index > 0) drawLine(line, Offset(0f, y), Offset(size.width - near, y), stroke)
                if (index < STEPS.lastIndex) drawLine(line, Offset(near, y), Offset(size.width, y), stroke)
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Box(modifier = Modifier.size(dot).background(fill, CircleShape), contentAlignment = Alignment.Center) {
            val icon =
                when (state) {
                    ProgressState.DONE -> CouliIcons.check
                    ProgressState.FAILED -> CouliIcons.close
                    else -> null
                }
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(CouliSizes.iconTiny))
            } else {
                Text(text = (index + 1).toString(), style = CouliTextStyles.captionAmount, color = ink)
            }
        }
        Text(text = label, style = CouliTextStyles.footnoteMedium, color = text, textAlign = TextAlign.Center)
        Text(text = hint, style = CouliTypography.caption, color = text, textAlign = TextAlign.Center)
    }
}

/** 圆点的底色与字色：当前一步实心，其余浅底。绿色只给已完成的步骤，进行中用正文色，不让人以为已经成功。 */
@Composable
private fun dotColors(state: ProgressState): Pair<Color, Color> =
    when (state) {
        ProgressState.DONE -> CouliColors.statusSuccessBackground to CouliColors.statusSuccessText
        ProgressState.CURRENT -> CouliColors.textPrimary to CouliColors.backgroundSurface
        ProgressState.FAILED -> CouliColors.statusWarningBackground to CouliColors.statusWarningText
        ProgressState.TODO, ProgressState.STOPPED -> CouliColors.backgroundMuted to CouliColors.textSecondary
    }

@Composable
private fun stepText(state: ProgressState): Color =
    when (state) {
        ProgressState.DONE -> CouliColors.statusSuccessText
        ProgressState.CURRENT -> CouliColors.textPrimary
        else -> CouliColors.textSecondary
    }

private val STEPS = listOf("withdraw_detail.step.review", "withdraw_detail.step.pay", "withdraw_detail.step.arrive")

internal const val RECORD_PROGRESS_TAG = "record_progress"
