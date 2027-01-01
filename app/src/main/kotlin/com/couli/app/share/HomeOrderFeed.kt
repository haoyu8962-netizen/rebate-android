package com.couli.app.share

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ResultSignals
import com.couli.core.network.SessionScopeRaw
import com.couli.core.orders.OrderJson
import com.couli.core.orders.OrderQuery
import com.couli.core.orders.OrderSummary
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeIdentity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 首页「我的返利」里那一行订单。 */
internal sealed interface HomeOrder {
    /** 还没取到结果。 */
    data object Loading : HomeOrder

    /** 服务端确认没有要跟进的自购订单。 */
    data object Empty : HomeOrder

    /** 取不到：这一行不出，不说成「没有订单」。 */
    data object Missing : HomeOrder

    data class Following(
        val item: OrderSummary,
    ) : HomeOrder
}

/** 一份结果只属于取它的那个账号。 */
internal data class HomeOrderState(
    val identity: MeIdentity? = null,
    val order: HomeOrder = HomeOrder.Loading,
) {
    fun of(user: MeIdentity): HomeOrder = if (identity == user) order else HomeOrder.Loading
}

/**
 * 首页要跟进的那一笔：自购单「预估中」分组里最近付款的第一条。哪些状态算预估中、按什么先后排都由服务端定（BR-TEXT-02 细则「订单列表的状态分组」），
 * 本机只取第一条，不自己挑、不推算。会话级保存，从详情或别的 Tab 回来先显示上次的结果，再静默更新。只在主线程使用。
 */
internal class HomeOrderFeed(
    private val deps: MeDeps,
) {
    private val mutable = MutableStateFlow(HomeOrderState())
    val state: StateFlow<HomeOrderState> = mutable.asStateFlow()

    @Volatile private var owner: CallOwnership? = null
    private var job: Job? = null

    private fun allowed(user: MeIdentity): Boolean =
        user.member &&
            user.current(deps.env) &&
            deps.api.epochs() == user.epochs &&
            !deps.env.forceUpdateContext() &&
            deps.env.sessionScope() == SessionScopeRaw.FULL

    /** 首页可见、下拉时取一次；已有一次在途时不重复发。 */
    fun load(user: MeIdentity) {
        if (!allowed(user)) return clear()
        if (mutable.value.identity != user) {
            leave()
            mutable.value = HomeOrderState(user)
        }
        when {
            owner != null -> Unit
            deps.gates.read.active -> missing()
            else -> start(user)
        }
    }

    private fun start(user: MeIdentity) {
        // 网络线程只核对本次请求与已发布的身份；自动重试和刷新后的重放也要过读取闸门
        val identities = deps.env.identityFlow
        val probe = deps.gates.read.probe()
        lateinit var request: CallOwnership
        request = CallOwnership(user.epochs, sendAllowed = probe::allowed) { owner === request && identities.value == user }
        owner = request
        job =
            deps.service.launch {
                try {
                    val call = ApiCall(OPERATION, query = QUERY, ownership = request, expectedAccount = user.account)
                    val result = deps.api.send(call)
                    if (owner === request && allowed(user)) settle(result)
                } finally {
                    if (owner === request) owner = null
                }
            }
    }

    private fun settle(result: ApiResult) {
        deps.gates.read.start(ResultSignals.disableMillis(result))
        val page = (result as? ApiResult.Success)?.let { OrderJson.listData(it.data) }
        val first = page?.items?.firstOrNull()
        when {
            first != null -> mutable.value = mutable.value.copy(order = HomeOrder.Following(first))

            // 有行但都是坏数据时不能说「没有订单」
            page != null && page.dropped == 0 -> mutable.value = mutable.value.copy(order = HomeOrder.Empty)

            else -> missing()
        }
    }

    /** 取不到：有上次的结果就保留。 */
    private fun missing() {
        if (mutable.value.order == HomeOrder.Loading) mutable.value = mutable.value.copy(order = HomeOrder.Missing)
    }

    /** 首页被盖住、切走或退到后台：撤销在途的读取，已有的结果留着。 */
    fun leave() {
        val request = owner ?: return
        owner = null
        deps.api.cancelOwned(request)
        job?.cancel()
        job = null
    }

    /** 换账号、退出、撤回同意、切换环境：连同结果一起清掉。 */
    fun clear() {
        leave()
        mutable.value = HomeOrderState()
    }

    private companion object {
        const val OPERATION = "listOrders"
        val QUERY = OrderQuery.initial(OrderQuery.SELF).apply { setGroup("estimating") }.queryString() + "&limit=1"
    }
}
