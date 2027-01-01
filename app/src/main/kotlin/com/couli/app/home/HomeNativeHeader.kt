package com.couli.app.home

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.HomeClipboardTop
import com.couli.app.clipboard.RebatePage
import com.couli.app.me.AppMe
import com.couli.app.share.HomePromotions
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.couliCard
import com.couli.core.home.HomeDraftTexts
import com.couli.feature.home.HomeListKeys

/** 首页原生头部（APP-11v）的测试标记。 */
object HomeNativeHeader {
    /** 游客价值卡容器（没有关闭）。 */
    const val GUEST_VALUE = "home_guest_value"

    /** 去登录的那个点击目标：首页是整行，基本模式是【登录领返利】按钮。 */
    const val GUEST_LOGIN = "home_guest_login"
}

/**
 * 首页列表的原生头部项，自上而下（app-home §2，第 4 批）：剪贴板提示条与内联提示 → 平台返利 → 互动卡组 → 会员「我的返利」/ 游客的登录引导。
 * 键一律走 [HomeListKeys.header]（不进 SDUI 卡片命名空间，共性第 24 条）；每项限宽 600、左右 16，与 SDUI 卡同一宽度。
 * [rebate] 为 false（基本模式、只读首页、只测外壳）时没有平台栏和卡组，游客价值卡用压矮的那一张。首页任何情况都不放粘贴入口（D-29）。
 * [guest] 来自可观察的会话状态：登录后立即撤掉价值卡，不等新首页加载。
 * 有分享提示时带上它的编号（[HomeHeaderItems.reveal]），列表据此回到顶部让提示条露出来。
 */
@Composable
internal fun rememberHomeNativeHeader(
    clipboard: AppClipboard?,
    guest: Boolean,
    onLogin: () -> Unit,
    rebate: Boolean = false,
    member: AppMe? = null,
    deck: DeckMemory = remember { DeckMemory() },
): HomeHeaderItems {
    val login by rememberUpdatedState(onLogin)
    val prompt = clipboard?.let { board -> board.prompt.collectAsStateWithLifecycle().value }
    val reveal = prompt?.takeIf { it.share }?.id
    return remember(clipboard, guest, rebate, member, deck, reveal) {
        HomeHeaderItems(reveal) {
            if (clipboard != null) {
                item(key = HomeListKeys.header("clipboard"), contentType = "home_native") {
                    NativeItem { HomeClipboardTop(clipboard) }
                }
            }
            if (rebate && clipboard != null) {
                val desk = clipboard.rebateLookup
                item(key = HomeListKeys.header("platforms"), contentType = "home_native") {
                    NativeItem { RebatePlatforms(clipboard) }
                }
                item(key = HomeListKeys.header("rebate"), contentType = "home_native") {
                    NativeItem { RebateDeck(homeDeck(desk), memory = deck) }
                }
                // 热销榜只从首页配置卡片或 nav.open 进，不加固定入口（F-PROD-13 ⑦）。
                if (guest) {
                    item(key = HomeListKeys.header("guest_value"), contentType = "home_native") {
                        NativeItem { GuestLoginRow(onLogin = { login() }, modifier = Modifier.padding(vertical = CouliSpacing.space3)) }
                    }
                } else if (member != null) {
                    item(key = HomeListKeys.header("promotions"), contentType = "home_native") {
                        NativeItem { HomePromotions(member) { desk.show(RebatePage.GUIDE) } }
                    }
                }
            } else if (guest) {
                item(key = HomeListKeys.header("guest_value"), contentType = "home_native") {
                    NativeItem { GuestValueCard(onLogin = { login() }, modifier = Modifier.padding(bottom = CouliSpacing.space3)) }
                }
            }
        }
    }
}

@Composable
private fun NativeItem(content: @Composable () -> Unit) {
    Box(
        modifier =
            Modifier
                .widthIn(max = HOME_NATIVE_MAX_WIDTH.dp)
                .fillMaxWidth()
                .padding(horizontal = CouliSpacing.space4),
    ) { content() }
}

/** 游客首页的登录引导：放在登录后「我的返利」的位置，灰底，整行可点。 */
@Composable
internal fun GuestLoginRow(
    onLogin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().testTag(HomeNativeHeader.GUEST_VALUE)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = CouliSizes.touchTarget)
                    .clip(RoundedCornerShape(CouliRadius.card))
                    .background(CouliColors.backgroundMuted)
                    .clickable(role = Role.Button, onClick = onLogin)
                    .testTag(HomeNativeHeader.GUEST_LOGIN)
                    .padding(CouliSpacing.space4),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                Text(
                    HomeDraftTexts.text(HomeDraftTexts.GUEST_VALUE_DESC),
                    style = CouliTextStyles.footnoteSemibold,
                    color = CouliColors.textPrimary,
                )
                Text(
                    HomeDraftTexts.text(HomeDraftTexts.GUEST_VALUE_LOGIN),
                    style = CouliTypography.caption,
                    color = CouliColors.textSecondary,
                )
            }
            Icon(CouliIcons.chevron, null, Modifier.size(CouliSizes.iconMedium), tint = CouliColors.textPrimary)
        }
    }
}

/**
 * 基本模式首页的游客价值卡（HomeGuest-v3）：白卡，左「下单前先在凑狸查返利」17/600，右【登录领返利】浅底次按钮 → Login（经 Router，入口 in_app）。
 * 不做关闭、无金额；放不下时按钮换到下一行（大字号）。
 */
@Composable
internal fun GuestValueCard(
    onLogin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(HomeNativeHeader.GUEST_VALUE)
                .couliCard()
                .padding(start = CouliSpacing.space4, end = CouliSpacing.space3, top = CouliSpacing.space3, bottom = CouliSpacing.space3),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = HomeDraftTexts.text(HomeDraftTexts.GUEST_VALUE_DESC),
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textPrimary,
            modifier = Modifier.weight(1f).widthIn(min = GUEST_TEXT_MIN_WIDTH.dp),
        )
        HomeTonalButton(
            text = HomeDraftTexts.text(HomeDraftTexts.GUEST_VALUE_LOGIN),
            onClick = onLogin,
            modifier = Modifier.testTag(HomeNativeHeader.GUEST_LOGIN),
        )
    }
}

/**
 * 首页的浅底次按钮（HomeGuest-v3【登录领返利】）：brand.subtle 底 + brand.emphasis 字 14/600；最小高 48、圆角 12，
 * 系统水波纹。组件库暂无此变体（DS-02 跟进），先在首页内用令牌组合。
 */
@Composable
internal fun HomeTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(CouliRadius.button)
    Row(
        modifier =
            modifier
                .heightIn(min = CouliSizes.touchTarget)
                .clip(shape)
                .background(CouliColors.brandSubtle, shape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = CouliSpacing.space4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = text, style = CouliTextStyles.footnoteSemibold, color = CouliColors.brandEmphasis)
    }
}

/** 与搜索、详情页同为 600dp（03 §10.4）。 */
private const val HOME_NATIVE_MAX_WIDTH = 600

/** 价值卡文字至少留 160 宽，放不下时按钮换行（HomeGuest-v3 flex 1 1 160px）。 */
private const val GUEST_TEXT_MIN_WIDTH = 160
