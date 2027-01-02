package com.couli.feature.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.couli.core.agent.AgentChipTap
import com.couli.core.agent.AgentController
import com.couli.core.agent.AgentSnapshot
import com.couli.core.agent.AgentTexts
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliLogo
import com.couli.core.designsystem.CouliLogoVariant
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.couliCard
import kotlinx.coroutines.flow.collectLatest

/** 空对话：固定欢迎语和后台配置的示例一起滚动，公示和输入区留在屏幕上。 */
@Composable
internal fun Welcome(
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
) {
    val scroll = rememberScrollState()
    LaunchedEffect(scroll, ui.scrollToTop) { ui.scrollToTop.collectLatest { scroll.animateScrollTo(0) } }
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        WelcomeBanner(ui.texts)
        if (s.examples.isNotEmpty()) {
            ExampleCard(
                title = ui.texts.text("agent.examples_title"),
                examples = s.examples,
                enabled = s.canCompose,
                onChip = controller::chip,
            )
        }
    }
}

@Composable
private fun WelcomeBanner(texts: AgentTexts) {
    val color = CouliColors.brandSecondary
    val background = color.copy(alpha = BANNER_TINT_ALPHA).compositeOver(CouliColors.backgroundSurface)
    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(background, RoundedCornerShape(CouliRadius.card))
                .testTag(AgentTags.BANNER),
    ) {
        val showLogo = maxWidth >= LOGO_MIN_WIDTH.dp && LocalDensity.current.fontScale < LOGO_FONT_SCALE_LIMIT
        Row(
            modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space5),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space5),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                Text(
                    text = texts.text("agent.hero_title"),
                    style = CouliTextStyles.sheetTitle,
                    color = color,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = texts.text("agent.welcome"),
                    style = CouliTypography.footnote,
                    color = color,
                    modifier = Modifier.testTag(AgentTags.WELCOME),
                )
            }
            if (showLogo) {
                CouliLogo(
                    variant = CouliLogoVariant.MARK,
                    contentDescription = null,
                    modifier = Modifier.size(CouliSpacing.space12 + CouliSpacing.space6),
                )
            }
        }
    }
}

@Composable
private fun ExampleCard(
    title: String,
    examples: List<AgentChipTap>,
    enabled: Boolean,
    onChip: (AgentChipTap) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .clip(RoundedCornerShape(CouliRadius.card))
                .testTag(AgentTags.EXAMPLES)
                .padding(top = CouliSpacing.space4, bottom = CouliSpacing.space1),
    ) {
        Text(
            text = title,
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textPrimary,
            modifier = Modifier.padding(horizontal = CouliSpacing.space4),
        )
        examples.forEachIndexed { i, chip ->
            if (i > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = CouliSpacing.space4),
                    thickness = CouliSizes.hairline,
                    color = CouliColors.borderSubtle,
                )
            }
            ExampleRow(
                text = chip.text,
                enabled = enabled,
                onClick = { onChip(chip) },
                modifier = Modifier.testTag(AgentTags.chip("example", i)),
            )
        }
    }
}

/** 与组件库的列表行同样用 M3 `ListItem`；这里多一个行首图标。 */
@Composable
private fun ExampleRow(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ListItem(
        headlineContent = { Text(text = text, style = CouliTypography.body) },
        modifier = modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        leadingContent = { Icon(CouliIcons.chat, contentDescription = null, modifier = Modifier.size(CouliSizes.iconMedium)) },
        trailingContent = { Icon(CouliIcons.chevron, contentDescription = null, modifier = Modifier.size(CouliSizes.iconMedium)) },
        colors =
            ListItemDefaults.colors(
                containerColor = CouliColors.backgroundSurface,
                headlineColor = if (enabled) CouliColors.textPrimary else CouliColors.textSecondary,
                leadingIconColor = if (enabled) CouliColors.brandEmphasis else CouliColors.textSecondary,
                trailingIconColor = CouliColors.textSecondary,
            ),
    )
}

// 品牌辅色叠在表面色上，文字对比度浅色 4.83、深色 6.08，均超过 4.5。
private const val BANNER_TINT_ALPHA = 0.12f
private const val LOGO_MIN_WIDTH = 340
private const val LOGO_FONT_SCALE_LIMIT = 1.5f
