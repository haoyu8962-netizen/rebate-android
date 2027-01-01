package com.couli.app.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.me.AppMe
import com.couli.feature.me.HomeMessageBadge
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * 会员首页自己的两样数据：铃铛的未读、要跟进的那笔订单。首页可见时（进入、回前台、从子页返回）和下拉刷新时各取一次，离开就撤销在途的请求；
 * 放在列表外面，卡片滚出屏幕再滚回来不重取。返回当前账号有没有未读。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberHomeUnread(
    me: AppMe,
    home: AppHome?,
): Boolean {
    val user by me.identity.collectAsStateWithLifecycle()
    val badge = remember(me, user) { HomeMessageBadge(me.deps, user) }
    val unreadFor by badge.unreadFor.collectAsStateWithLifecycle()
    LifecycleResumeEffect(me, badge) {
        me.homeOrder.load(user)
        badge.refresh()
        onPauseOrDispose {
            me.homeOrder.leave()
            badge.leave()
        }
    }
    if (home != null) {
        LaunchedEffect(home, badge) {
            home.controller
                .flatMapLatest { page -> page?.state?.map { it.refreshing } ?: flowOf(false) }
                .distinctUntilChanged()
                .filter { it }
                .collect {
                    me.homeOrder.load(user)
                    badge.refresh()
                }
        }
    }
    return user.member && unreadFor == user
}
