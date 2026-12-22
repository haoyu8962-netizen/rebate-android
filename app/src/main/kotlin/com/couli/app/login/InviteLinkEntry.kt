package com.couli.app.login

import com.couli.app.routing.AppRouting
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.SessionTokens
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SessionState
import com.couli.feature.login.InviteLinkDispatcher
import com.couli.feature.login.MeReadLimit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * 邀请链接拉起 App（BR-INV-04 细则「邀请链接拉起 App」）：链接经启动意图排队与统一入口守卫放行后，由 [AppRouting.inviteLink] 交到这里，按
 * [InviteLinkDispatcher] 的判定去 Login、InviteBackfill 或 Home。
 * - 是不是游客按网络层此刻的会话现算，不看 Router 里的会话状态：重新同意隐私政策时 Router 先收到结论、排着的链接随即交出，登录侧随后才同步；
 * - 只有最后一次点击能导航；取本人资料期间退出、换号、切换环境的，或用户自己去了别的页面的，也不再导航；
 * - InviteBackfill 还没放行（AppRouting 的本地发布闸）时改去 Home，放行后自动打开。
 * 只在主线程使用。
 */
internal class InviteLinkEntry(
    private val login: AppLogin,
    private val client: ApiClient,
    private val tokens: SessionTokens,
    private val routing: AppRouting,
    private val meRead: MeReadLimit,
    private val scope: CoroutineScope,
) {
    private var taps = 0L

    fun open(rawCode: String) {
        val tap = ++taps
        val epoch = tokens.loginEpoch
        val generation = routing.router.generation
        val ticket = routing.navTickets.ticket()
        val dispatcher =
            InviteLinkDispatcher(
                pending = login.pendingInvite,
                // 统一入口守卫已经放行才会到这里
                entryAllowed = { true },
                consented = { routing.privacy.value == PrivacyState.CONSENTED },
                guest = { login.sessionState() == SessionState.GUEST },
                getMe = { readMe(epoch) },
                open = { route, params ->
                    val sameUser = tokens.loginEpoch == epoch && routing.router.generation == generation
                    val live = tap == taps && sameUser && routing.navTickets.stayed(ticket)
                    live && navigate(route, params[InviteLinkDispatcher.PARAM_PREFILL], epoch)
                },
            )
        scope.launch { dispatcher.dispatch(rawCode) }
    }

    /**
     * 取一次本人资料，并按其中的 phone_bound 更新守卫的会话状态：冷启动时守卫还不知道手机号已绑，不更新会把已绑手机的账号带去绑手机页。
     */
    private suspend fun readMe(epoch: Long): JsonObject? {
        val generation = login.phoneBinding.generation()
        val result = MeReadLimit.sendGetMe(client, meRead) { tokens.loginEpoch == epoch }
        val me = (result as? ApiResult.Success)?.data as? JsonObject
        if (me == null || tokens.loginEpoch != epoch) return null
        val bound = (me["phone_bound"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
        if (bound != null) login.phoneBinding.applyIfCurrent(epoch, generation, bound)
        login.syncSession()
        return me
    }

    private fun navigate(
        route: String,
        prefill: String?,
        epoch: Long,
    ): Boolean =
        when (route) {
            // 登录页已经在回退栈里：回到那一页（待绑定码是现读的），不叠第二个——登录成功只移除一个
            InviteLinkDispatcher.ROUTE_LOGIN -> login.popTo(route, inclusive = false) || openRoute(route)

            InviteLinkDispatcher.ROUTE_INVITE_BACKFILL -> openBackfill(prefill, epoch)

            else -> openRoute(route)
        }

    /** 「填写邀请码」还没放行时去首页；已经开着一页的换成新的一页，预填这次的码。 */
    private fun openBackfill(
        prefill: String?,
        epoch: Long,
    ): Boolean {
        val route = InviteLinkDispatcher.ROUTE_INVITE_BACKFILL
        if (route !in routing.availableRoutes()) return openRoute(InviteLinkDispatcher.ROUTE_HOME)
        login.popTo(route, inclusive = true)
        prefill?.let { routing.invitePrefill.put(it, epoch) }
        return openRoute(route)
    }

    private fun openRoute(route: String): Boolean =
        routing.router.open(RouteRequest(route, JsonObject(emptyMap()), RouteSource.IN_APP)).opensPage
}
