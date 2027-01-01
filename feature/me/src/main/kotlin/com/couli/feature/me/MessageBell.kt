package com.couli.feature.me

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIconButton
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.me.MeDraftTexts
import com.couli.core.me.MeTexts
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 铃铛：有未读时右上角一个红点，读屏名同时带「未读」。「我的」和首页共用。 */
@Composable
fun MessageBell(
    unread: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    texts: MeTexts = MeDraftTexts,
) {
    val name = texts.text("me.bell")
    Box {
        CouliIconButton(
            icon = CouliIcons.bell,
            label = if (unread) name + " " + texts.text("messages.unread") else name,
            onClick = onClick,
            modifier = modifier,
        )
        if (unread) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = CouliSpacing.space3, end = CouliSpacing.space3)
                    .size(CouliSpacing.space2)
                    .background(CouliColors.statusErrorText, CircleShape),
            )
        }
    }
}

/**
 * 首页铃铛的未读：和「我的」共用同一份结果与同一套请求规则（[MessageBadgeFeed]），不另存一份。[identity] 是这次进入首页时的账号，
 * 换账号要重建；[unreadFor] 等于 [identity] 才算这个账号有未读。取不到时保留上次的结果。
 */
class HomeMessageBadge(
    private val deps: MeDeps,
    private val identity: MeIdentity,
) {
    private val feed = MessageBadgeFeed(deps, identity)
    val unreadFor: StateFlow<MeIdentity?> = deps.repo.unreadFor.asStateFlow()

    /** 首页可见、下拉时取一次。本人资料还没归到这个账号时先归过来：晚一步归，会把刚取到的未读一起清掉。 */
    fun refresh() {
        if (identity.member && identity.current(deps.env) && deps.repo.state.value.identity != identity) deps.repo.reset(identity)
        feed.load()
    }

    /** 首页被盖住、切走或退到后台：撤销在途的读取。 */
    fun leave() = feed.cancel()
}
