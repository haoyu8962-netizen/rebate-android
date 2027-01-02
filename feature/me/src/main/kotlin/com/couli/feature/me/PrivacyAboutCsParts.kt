package com.couli.feature.me

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.couli.core.clientcore.PermissionTypeRaw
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
import com.couli.core.designsystem.couliFocusRing
import com.couli.core.designsystem.focusRingVisible
import com.couli.core.me.MeTexts

/*
 * 隐私中心 / 关于 / 联系客服半屏的视图件（APP-12w-b，设计稿 PrivacyCenter / PrivacyCenterBasic-v2 / PrivacyCenterForceUpdate / About-v2 /
 * AboutBeforeFiling / CsOpenFailed-v2 / CsWechatMissing-v2）。只管外观：按钮、回调与显隐判定都由页面给，这里不读执行器、不发请求。
 */

/**
 * 隐私中心的动作卡（P6 撤回同意 / P7 开启完整功能）：白卡内边距 16；标题 17/600（读屏标题）→ 4 → 说明 14 次文字（[desc] 为 null 时不画，
 * G-P08）→ 12 → [action]（页面原样给的通栏按钮，回调、可用态、标记都在页面里）。说明是纯文字，不可点（隐私红线 §0.1）。
 */
@Composable
internal fun PrivacyActionCard(
    title: String,
    desc: String?,
    action: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4)) {
        Text(
            text = title,
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        if (desc != null) {
            Spacer(Modifier.height(CouliSpacing.space1))
            Text(text = desc, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        }
        Spacer(Modifier.height(CouliSpacing.space3))
        action()
    }
}

/** 系统权限的图标：通知是铃铛，其余（相册）是图片。 */
internal fun permissionIcon(type: String): ImageVector = if (type == PermissionTypeRaw.PUSH) CouliIcons.bell else CouliIcons.image

/**
 * 系统权限的一行（画板 privacy.main）：图标、权限名与下面一行用途，右边是状态与箭头。用途放不下就折行，状态始终完整；整行一个按钮，读名字、用途、状态。
 */
@Suppress("LongParameterList") // 一行里的五样内容逐项给
@Composable
internal fun PermissionNavRow(
    icon: ImageVector,
    name: String,
    desc: String,
    status: String,
    tag: String,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = CouliSizes.touchTarget)
                .couliFocusRing(focusRingVisible(interaction), CouliRadius.card)
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onClick,
                ).semantics(mergeDescendants = true) {}
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3)
                .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Icon(icon, contentDescription = null, tint = CouliColors.textPrimary, modifier = Modifier.size(CouliSizes.iconMedium))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Text(text = name, style = CouliTypography.body, color = CouliColors.textPrimary)
            if (desc.isNotEmpty()) Text(text = desc, style = CouliTypography.caption, color = CouliColors.textSecondary)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            Text(text = status, style = CouliTypography.footnote, color = CouliColors.textSecondary)
            Icon(
                CouliIcons.chevron,
                contentDescription = null,
                tint = CouliColors.textSecondary,
                modifier = Modifier.size(CouliSizes.iconMedium),
            )
        }
    }
}

private val APP_ICON_SIZE = 80.dp
private val APP_ICON_MARK = 56.dp

/** App 图标（G-P10）：80 品牌色圆角块 + 组件库反白 Logo 图形（不加资源）；装饰，读屏不读。关于页与强制更新页共用。 */
@Composable
fun CouliAppIcon(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(APP_ICON_SIZE).background(CouliColors.brandPrimary, RoundedCornerShape(CouliRadius.card)),
        contentAlignment = Alignment.Center,
    ) {
        CouliLogo(
            variant = CouliLogoVariant.MARK,
            contentDescription = null,
            modifier = Modifier.size(APP_ICON_MARK),
            inverse = true,
        )
    }
}

/**
 * 关于页头部（P13–P15）：上 24 下 8、纵向 8、居中：App 图标 80 →「凑狸」17/600（读屏标题）→ 版本 14 次文字、等宽数字。
 */
@Composable
internal fun AboutHeader(
    name: String,
    version: String,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = CouliSpacing.space6, bottom = CouliSpacing.space2),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        CouliAppIcon()
        Text(
            text = name,
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = version,
            style = CouliTypography.footnote.copy(fontFeatureSettings = "tnum"),
            color = CouliColors.textSecondary,
        )
    }
}

/** 协议入口卡：「用户协议」「隐私政策」两行，各打开自己的正文页；不需要登录，游客与基本模式都能看。 */
@Composable
internal fun AboutAgreements(
    texts: MeTexts,
    onOpen: (type: String) -> Unit,
) {
    SettingsGroup(
        label = null,
        first = true,
        rows =
            listOf(
                {
                    SettingsNavRow(
                        title = texts.text("settings.agreement.user"),
                        tag = MeTags.ABOUT_AGREEMENT,
                        value = null,
                        onClick = { onOpen(PrivacyCenterController.TYPE_AGREEMENT) },
                        chevron = true,
                    )
                },
                {
                    SettingsNavRow(
                        title = texts.text("app_update.privacy_policy"),
                        tag = MeTags.ABOUT_PRIVACY,
                        value = null,
                        onClick = { onOpen(PrivacyCenterController.TYPE_PRIVACY) },
                        chevron = true,
                    )
                },
            ),
    )
}

/**
 * 生成式 AI 服务公示（P16，G-P11）：卡外分组名（12 次文字、左缩进 4、读屏标题）→ 8 → 白卡（内边距 12 / 16）正文 14 主文字，[text] 原样显示。
 * 显示与否由页面判定（未配置整节不显示）。
 */
@Composable
internal fun AboutFiling(
    label: String,
    text: String,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        GroupLabel(label, top = CouliSpacing.space0)
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .couliCard()
                    .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3)
                    .testTag(MeTags.ABOUT_FILING),
        ) {
            Text(text = text, style = CouliTypography.footnote, color = CouliColors.textPrimary)
        }
    }
}

/** 客服半屏图标块 56 圆角 16、图形 32（P21，G-P06）。 */
private val CS_BADGE_SIZE = 56.dp
private val CS_BADGE_ICON = 32.dp

/**
 * 客服半屏头部的图标块（P21 / P26）：[warning] 为 true（打不开）警告底 + 警告色三角；否则（未装微信）muted 底 + 次文字色消息气泡。
 * 装饰，读屏不读（读屏只读标题）。
 */
@Composable
internal fun CsBadge(warning: Boolean) {
    Box(
        modifier =
            Modifier
                .size(CS_BADGE_SIZE)
                .background(
                    if (warning) CouliColors.statusWarningBackground else CouliColors.backgroundMuted,
                    RoundedCornerShape(CouliRadius.card),
                ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (warning) CouliIcons.alert else CouliIcons.chat,
            contentDescription = null,
            tint = if (warning) CouliColors.statusWarningText else CouliColors.textSecondary,
            modifier = Modifier.size(CS_BADGE_ICON),
        )
    }
}

/**
 * 打不开半屏的「去帮助中心」文字链接（P24，G-P06）：14、链接色、下划线、居中；布局 = 文字（不撑高按钮列），命中与读屏盒 ≥ 48（[CompactTextLink]）。
 * 上方多留 2：按钮列间距 12 + 2 = 14，使链接 48 命中区（14 字号行高 21，向上外扩 13.5）不压到上方按钮。回调与标记由页面原样给。
 */
@Composable
internal fun CsHelpLink(
    text: String,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    CompactTextLink(
        text = text,
        color = CouliColors.textLink,
        tag = tag,
        modifier = modifier.padding(top = CS_LINK_EXTRA_TOP),
        style = CouliTypography.footnote,
        onClick = onClick,
    )
}

private val CS_LINK_EXTRA_TOP = 2.dp

/**
 * 复制失败后留在半屏里的链接原文（设计稿 service.fail）：失败句（polite 播报）+ 可长按选中的链接，很长时折行。
 * 每次失败（[failures] 变大）都滚到看得见的位置：大字号、矮屏时它可能在正文可视区之外。
 */
@Composable
internal fun CsManualLink(
    message: String,
    link: String,
    failures: Int,
) {
    val bring = remember { BringIntoViewRequester() }
    LaunchedEffect(failures) {
        // 等这一块排好版再滚
        withFrameNanos { }
        bring.bringIntoView()
    }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .bringIntoViewRequester(bring)
                .background(CouliColors.backgroundMuted, RoundedCornerShape(CouliRadius.button))
                .padding(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Text(
            text = message,
            style = CouliTypography.footnote,
            color = CouliColors.statusErrorText,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(MeTags.CS_COPY_FAILED),
        )
        SelectionContainer {
            Text(
                text = link,
                style = CouliTypography.footnote,
                color = CouliColors.textPrimary,
                modifier = Modifier.testTag(MeTags.CS_LINK),
            )
        }
    }
}
