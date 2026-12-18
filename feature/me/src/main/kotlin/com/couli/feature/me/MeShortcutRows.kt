package com.couli.feature.me

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusRing
import com.couli.core.designsystem.focusRingVisible

/** 收藏夹一行：没有数量、缩略图和足迹接口，不构造占位数据。 */
@Composable
internal fun FavoritesShortcut(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier.shortcutCard(onClick).padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Text(label, Modifier.weight(1f), style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
        Icon(
            CouliIcons.star,
            contentDescription = null,
            tint = CouliColors.brandEmphasis,
            modifier =
                Modifier
                    .background(CouliColors.brandSubtle, CircleShape)
                    .padding(CouliSpacing.space2)
                    .size(CouliSizes.iconLarge),
        )
    }
}

/** 补填提示条（me.backfill.hint / .go）：整行可点，不显示截止时刻。 */
@Composable
internal fun BackfillShortcut(
    hint: String,
    go: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier.shortcutCard(onClick).padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Text(hint, Modifier.weight(1f), style = CouliTextStyles.footnoteMedium, color = CouliColors.textPrimary)
        Text(go, style = CouliTextStyles.footnoteMedium, color = CouliColors.textLink)
        Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconSmall), tint = CouliColors.textLink)
    }
}

@Composable
private fun Modifier.shortcutCard(onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    return this
        .fillMaxWidth()
        .heightIn(min = CouliSizes.touchTarget)
        .couliCard()
        .couliFocusRing(focusRingVisible(interaction), CouliRadius.card)
        .clip(RoundedCornerShape(CouliRadius.card))
        .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button, onClick = onClick)
}
