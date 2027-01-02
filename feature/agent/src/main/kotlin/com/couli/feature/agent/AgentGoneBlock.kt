package com.couli.feature.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.couli.core.agent.AgentController
import com.couli.core.agent.AgentDraftTexts
import com.couli.core.agent.AgentGoneView
import com.couli.core.agent.AgentSnapshot
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.couliCard

/**
 * 点购买时买不了、追加在对话末尾的一条（BR-PRICE-14、app-agent-chat §2）：先说怎么了，下面一行是哪一件，再下面是按钮。不是 Agent 消息：没有 AI 标识与
 * 【赞】【踩】。【换一批】等于发一条消息，不能发的时候置灰。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GoneBlock(
    gone: AgentGoneView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(AgentTags.GONE)
                .couliCard()
                .padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            Icon(
                CouliIcons.info,
                contentDescription = null,
                tint = CouliColors.textSecondary,
                modifier = Modifier.size(CouliSizes.iconMedium),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                Text(text = gone.text, style = CouliTypography.body, color = CouliColors.textPrimary)
                if (gone.title.isNotEmpty() || gone.platformName.isNotEmpty()) {
                    BadgedTitle(
                        platformName = gone.platformName,
                        title = gone.title,
                        platformCode = gone.platformCode,
                        color = CouliColors.textSecondary,
                    )
                }
            }
        }
        FlowRow(
            modifier = Modifier.align(Alignment.End),
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        ) {
            gone.refresh?.let { chip ->
                GoneButton(chip.text, AgentTags.GONE_REFRESH, enabled = s.canCompose) { controller.chip(chip) }
            }
            GoneButton(ui.texts.text(gone.action.textKey), AgentTags.GONE_SEARCH) { controller.goneSearch(gone.search) }
        }
    }
}

@Composable
private fun GoneButton(
    text: String,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    CouliButton(
        text = text,
        onClick = onClick,
        enabled = enabled,
        variant = CouliButtonVariant.SECONDARY,
        size = CouliButtonSize.COMPACT,
        modifier = Modifier.testTag(tag),
    )
}

/** 读屏播报：那一句、来源与商品名。 */
internal fun goneAnnouncement(gone: AgentGoneView): String =
    listOf(gone.text, gone.platformName, gone.title).filter(String::isNotEmpty).joinToString(AgentDraftTexts.SPOKEN_SEPARATOR)
