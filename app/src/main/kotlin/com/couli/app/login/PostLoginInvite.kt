package com.couli.app.login

import com.couli.app.routing.AppRouting
import com.couli.app.routing.NavTickets
import com.couli.app.routing.RouteDestination
import com.couli.app.share.BACKFILL
import com.couli.core.me.Me
import com.couli.core.me.MeJson
import com.couli.core.me.canBackfill
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.SessionTokens
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SessionState
import com.couli.feature.login.MeReadLimit
import com.couli.feature.trade.PurchasePending
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 登录成功后打开的那一页「填写邀请码」另外要显示的（BR-INV-03 细则「登录成功后的新号步骤」）。[rejected]：随登录带上的码没生效的说明，没带码为 null；
 * [limited]：那个码是被限流的，【确认绑定】先不能点；[profile]：决定打开这一页时读到的本人资料，页面直接用，不再取一次。
 */
internal class AfterLoginFill(
    val rejected: String? = null,
    private var limited: Boolean = false,
) {
    /** 要不要先停一会儿【确认绑定】；只在页面第一次出现时算一次。 */
    fun takeLimit(): Boolean = limited.also { limited = false }

    private var profile: Me? = null

    fun put(read: Me) {
        profile = read
    }

    /** 只给第一次：之后资料以共享的那一份为准，这一份会旧。 */
    fun takeProfile(): Me? = profile.also { profile = null }
}

/**
 * 新号登录成功后的「填写邀请码」一步（BR-INV-03 细则「登录成功后的新号步骤」「购买触发的登录」）：服务端说是新号、不是由购买触发、入口已放行，并且本人资料
 * 明确说还能补填时，打开一次选填页，盖在登录前要去的页面上；离开后就是那个页面。
 * - 不能补填、资料取不到，取资料期间用户已去了别处，或者要打开的那一刻用户正在购买（有待恢复的购买，或购买、授权的弹层在屏上）：不出页面，随登录带的码
 *   没生效的原因改用轻提示；
 * - 取资料期间退出、换了账号：什么都不出；
 * - 每个账号只出一次。
 * 只打开页面，不提交绑定。只在主线程使用。
 */
internal class PostLoginInvite(
    private val login: AppLogin,
    private val client: ApiClient,
    private val tokens: SessionTokens,
    private val routing: AppRouting,
    private val meRead: MeReadLimit,
    private val scope: CoroutineScope,
) {
    /** 已经出过这一步的账号（本次进程）。 */
    private val offered = mutableSetOf<String>()

    /** 由购买触发的那次登录的登录世代。 */
    private var purchaseEpoch: Long? = null

    /** 守卫的会话状态每次要变之前调：购买页一看到已登录就会取走待办接着买，晚了就看不出这次登录是购买触发的。 */
    fun beforeSessionPublished() {
        if (routing.router.pendingAction(PurchasePending.ACTION) != null) purchaseEpoch = tokens.loginEpoch
    }

    /** 登录刚完成。返回 false：这次登录没有这一步，随登录带的码的结果由调用方照常提示；返回 true 之后由这里提示，可能在返回之前就提示了。 */
    fun offer(
        isNewUser: Boolean,
        fill: AfterLoginFill,
    ): Boolean {
        val epoch = tokens.loginEpoch
        val wanted =
            isNewUser && purchaseEpoch != epoch && login.sessionState() == SessionState.PHONE_BOUND && BACKFILL in routing.availableRoutes()
        val account = client.activeUserId()?.takeIf { wanted && it !in offered } ?: return false
        val generation = routing.router.generation
        val ticket = routing.navTickets.ticket()
        scope.launch {
            val reply = MeReadLimit.sendGetMe(client, meRead) { tokens.loginEpoch == epoch }
            if (tokens.loginEpoch != epoch || routing.router.generation != generation) return@launch
            val me = MeJson.me((reply as? ApiResult.Success)?.data)?.takeIf { it.canBackfill() }
            if (me != null && uninterrupted(ticket) && open(fill.apply { put(me) }, epoch)) {
                offered += account
            } else {
                fill.rejected?.let(login::showMessage)
            }
        }
        return true
    }

    /** 用户还停在 [since] 那一处，此刻也没有待恢复的购买、没有正在进行的购买或授权（弹层在屏上）。 */
    private fun uninterrupted(since: NavTickets.Ticket?): Boolean =
        routing.navTickets.stayed(since) && routing.router.pendingAction(PurchasePending.ACTION) == null && !login.purchaseShowing()

    private fun open(
        fill: AfterLoginFill,
        epoch: Long,
    ): Boolean {
        routing.loginFill.put(fill, epoch)
        return routing.router.open(RouteRequest(BACKFILL, PARAMS, RouteSource.IN_APP)).opensPage
    }

    companion object {
        private const val SOURCE = "source"
        private const val LOGIN = "login"
        private val PARAMS = JsonObject(mapOf(SOURCE to JsonPrimitive(LOGIN)))

        /** 这一页是不是登录成功后打开的（契约 routes.json InviteBackfill.source）。 */
        fun opened(page: RouteDestination): Boolean {
            val params = runCatching { Json.parseToJsonElement(page.paramsJson) as? JsonObject }.getOrNull()
            return params?.get(SOURCE) == JsonPrimitive(LOGIN)
        }
    }
}
