package com.couli.feature.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.agent.AgentClipAction
import com.couli.core.agent.AgentClipItemView
import com.couli.core.agent.AgentClipView
import com.couli.core.agent.AgentController
import com.couli.core.agent.AgentDraftTexts
import com.couli.core.agent.AgentJson
import com.couli.core.agent.AgentSnapshot
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.DisclaimerFooter
import com.couli.core.designsystem.DisclaimerLine
import com.couli.core.designsystem.ProductCardVariant
import com.couli.core.designsystem.SkeletonProductCard
import com.couli.core.designsystem.couliCard

/**
 * 本机查返利的一块（BR-ID-16、BR-AI-15 细则）：来源行「你复制的商品」，下面是加载、商品卡或一句话加按钮。不是 Agent 消息：没有 AI 标识、
 * 佣金披露和【赞】【踩】。一次复制几件时在同一块里按顺序各出一条。
 */
@Composable
internal fun ClipBlock(
    clip: AgentClipView,
    s: AgentSnapshot,
    controller: AgentController,
    ui: AgentPageUi,
    modifier: Modifier = Modifier,
) {
    val pasteReady by ui.pasteReady.collectAsStateWithLifecycle()
    val canRetry = pasteReady && s.acceptsClip
    Column(modifier = modifier.fillMaxWidth().testTag(AgentTags.CLIP), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        Text(text = clip.title, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        if (clip.loading) SkeletonProductCard(description = ui.texts.text("state.loading"))
        clip.items.forEachIndexed { i, item ->
            val product = item.product
            if (product == null) {
                ClipNotice(item, controller, ui, canRetry, modifier = Modifier.testTag(AgentTags.clipNotice(clip.key, i)))
            } else {
                ProductItem(
                    clip.key,
                    product,
                    s,
                    controller,
                    ui,
                    onOpen = item.open?.let { tap -> { controller.openClip(tap) } },
                    variant = ProductCardVariant.SEARCH,
                )
            }
        }
        if (clip.footerKeys.isNotEmpty()) {
            DisclaimerFooter(
                lines = disclaimerTexts(clip.footerKeys, ui).map { DisclaimerLine(it) },
                modifier = Modifier.testTag(AgentTags.disclaimer(clip.key)),
            )
        }
    }
}

/** 不出卡的那一条：几件一起查时先写商品名，再说这一件怎么了；按钮在句子下面靠右，大字号下不挤文字。 */
@Composable
private fun ClipNotice(
    item: AgentClipItemView,
    controller: AgentController,
    ui: AgentPageUi,
    canRetry: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space3),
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
                item.title?.let {
                    Text(
                        text = it,
                        style = CouliTextStyles.bodySemibold,
                        color = CouliColors.textPrimary,
                        maxLines = TITLE_LINES,
                    )
                }
                Text(text = item.text, style = CouliTypography.body, color = CouliColors.textPrimary)
                item.detail?.let { Text(text = it, style = CouliTypography.footnote, color = CouliColors.textSecondary) }
            }
        }
        val action = item.action
        val tap = item.act
        if (action != null && tap != null) {
            CouliButton(
                text = ui.texts.text(action.textKey),
                onClick = { controller.clipAction(tap) },
                enabled = action != AgentClipAction.RETRY || canRetry,
                variant = CouliButtonVariant.SECONDARY,
                size = CouliButtonSize.COMPACT,
                modifier = Modifier.align(Alignment.End),
            )
        }
    }
}

/** 读屏播报：来源行、商品名与那一句话，不读卡片金额。 */
internal fun clipAnnouncement(clip: AgentClipView): String =
    (
        listOf(clip.title) +
            clip.items.flatMap { item ->
                listOfNotNull(
                    item.product?.let { AgentJson.stringOf(it.json["title"]) } ?: item.title,
                    item.text.takeIf(String::isNotEmpty),
                    item.detail,
                )
            }
    ).joinToString(AgentDraftTexts.SPOKEN_SEPARATOR)

private const val TITLE_LINES = 2
