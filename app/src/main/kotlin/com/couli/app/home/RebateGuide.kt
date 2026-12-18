package com.couli.app.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.clipboard.AppClipboard
import com.couli.core.clipboard.ClipboardRules
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.PlatformIcon
import com.couli.core.designsystem.PlatformIconSize
import com.couli.core.designsystem.couliCard

private const val EXPANDED_ANGLE = 180f

@Composable
internal fun RebateGuide(board: AppClipboard) {
    var expanded by rememberSaveable { mutableIntStateOf(-1) }
    var opened by rememberSaveable { mutableIntStateOf(0) }

    fun select(index: Int) {
        expanded = index
        if (index >= 0) opened = opened or (1 shl index)
    }
    GuideCover(opened) { select(0) }
    Column(
        Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        GuideHeading(RebateCopy.CONTENTS)
        RebateCopy.chapters.forEachIndexed { index, (title, body) ->
            GuideRow(index, title, if (expanded == index) body else RebateCopy.lessons[index], expanded == index) {
                select(if (expanded == index) -1 else index)
            }
        }
    }
    Column(Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4)) {
        GuideHeading(RebateCopy.FAQ)
        GuideQuestion(RebateCopy.ORDER_Q, RebateCopy.ORDER_A)
        GuideQuestion(RebateCopy.PRICE_Q, RebateCopy.PRICE_A)
    }
    val version by board.purchaseStatusVersion.collectAsStateWithLifecycle()
    if (remember(board, version) { board.rebateLookup.platforms().isNotEmpty() }) {
        GuideHeading(RebateCopy.TUTORIALS)
        PlatformRail(board)
    }
}

@Composable
private fun GuideCover(
    opened: Int,
    start: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(CouliColors.statusWarningBackground, RoundedCornerShape(CouliRadius.card))
            .padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        GuideHeading(RebateCopy.GUIDE_INTRO)
        Text(RebateCopy.GUIDE_SAMPLE, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        CouliButton(if (opened == 0) RebateCopy.START else RebateCopy.REVIEW, start, size = CouliButtonSize.COMPACT)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            Text(RebateCopy.progress(opened.countOneBits()), style = CouliTextStyles.captionMedium, color = CouliColors.textPrimary)
            repeat(RebateCopy.chapters.size) { index ->
                val fill = if ((opened and (1 shl index)) != 0) CouliColors.brandEmphasis else CouliColors.backgroundSurface
                Box(Modifier.weight(1f).height(CouliSpacing.space1).background(fill, CircleShape))
            }
        }
    }
}

@Composable
private fun GuideHeading(label: String) {
    Text(label, Modifier.semantics { heading() }, color = CouliColors.textPrimary, style = CouliTextStyles.sheetTitle)
}

@Composable
private fun GuideRow(
    index: Int,
    title: String,
    note: String,
    open: Boolean,
    select: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("rebate.chapter.$index")
            .clickable(role = Role.Button, onClickLabel = if (open) RebateCopy.COLLAPSE else RebateCopy.EXPAND, onClick = select)
            .padding(vertical = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        StepNumber(index)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Text(title, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
            Text(note, style = if (open) CouliTypography.body else CouliTypography.caption, color = CouliColors.textSecondary)
        }
        Icon(
            if (open) CouliIcons.chevronDown else CouliIcons.chevron,
            null,
            Modifier.size(CouliSizes.iconSmall),
            tint = CouliColors.textSecondary,
        )
    }
}

@Composable
private fun GuideQuestion(
    title: String,
    answer: String,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = if (open) RebateCopy.COLLAPSE else RebateCopy.EXPAND) {
                open = !open
            }.padding(vertical = CouliSpacing.space3),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = CouliTextStyles.footnoteSemibold, color = CouliColors.textPrimary)
            Icon(
                CouliIcons.chevronDown,
                null,
                Modifier.size(CouliSizes.iconSmall).graphicsLayer { rotationZ = if (open) EXPANDED_ANGLE else 0f },
                tint = CouliColors.textSecondary,
            )
        }
        if (open) Text(answer, Modifier.padding(top = CouliSpacing.space2), style = CouliTypography.body, color = CouliColors.textSecondary)
    }
}

@Composable
internal fun ShoppingSteps(shop: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        PlatformIcon(shop, Modifier.size(54.dp).clip(CircleShape), size = PlatformIconSize.HOME)
        Text(
            ClipboardRules.displayNameOf(shop) + RebateCopy.LESSON_TITLE,
            Modifier.semantics { heading() },
            style = CouliTypography.title,
            color = CouliColors.textPrimary,
        )
    }
    Column(
        Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4),
    ) {
        RebateCopy.steps(shop).forEachIndexed { index, step ->
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                StepNumber(index)
                Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                    Text(RebateCopy.stepTitles[index], style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
                    Text(step, color = CouliColors.textSecondary, style = CouliTypography.body)
                }
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Text(RebateCopy.DISCOUNT, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
        Text(RebateCopy.DISCOUNT_ANSWER, style = CouliTypography.footnote, color = CouliColors.textSecondary)
    }
}

@Composable
private fun StepNumber(index: Int) {
    Box(
        Modifier.background(CouliColors.brandSubtle, CircleShape).padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space1),
    ) {
        Text((index + 1).toString(), style = CouliTextStyles.footnoteSemibold, color = CouliColors.brandEmphasis)
    }
}
