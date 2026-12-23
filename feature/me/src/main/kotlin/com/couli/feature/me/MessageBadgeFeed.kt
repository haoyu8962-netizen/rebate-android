package com.couli.feature.me

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ResultSignals
import com.couli.core.network.SessionScopeRaw
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun MeEnv.allowsMessageBadge(): Boolean = !forceUpdateContext() && sessionScope() == SessionScopeRaw.FULL

/** 请求只属于这一次进入。上次成功的结果跟随会话，打开消息中心再回来时仍可用。 */
internal class MessageBadgeFeed(
    private val deps: MeDeps,
    private val identity: MeIdentity,
) {
    @Volatile private var owner: CallOwnership? = null
    private var job: Job? = null

    private fun current(): Boolean = identity.member && identity.current(deps.env) && deps.api.epochs() == identity.epochs

    fun load() {
        if (!current()) return
        if (!deps.env.allowsMessageBadge()) {
            deps.repo.clearMessageBadge()
        } else if (owner == null && !deps.gates.read.active) {
            start()
        }
    }

    private fun start() {
        // 网络线程只核对本次请求与已发布的身份。自动重试和刷新后的重放也要过读取闸门。
        val identities = deps.env.identityFlow
        val probe = deps.gates.read.probe()
        lateinit var request: CallOwnership
        request = CallOwnership(identity.epochs, sendAllowed = probe::allowed) { owner === request && identities.value == identity }
        owner = request
        job =
            deps.service.launch {
                try {
                    if (deps.gates.read.active || !request.stillOwned()) return@launch
                    val call = ApiCall("getUnreadMessageCount", ownership = request, expectedAccount = identity.account)
                    val result = deps.api.send(call)
                    if (owner === request && current()) settle(result)
                } finally {
                    if (owner === request) owner = null
                }
            }
    }

    private fun settle(result: ApiResult) {
        if (ResultSignals.forcesUpdate(result) || !deps.env.allowsMessageBadge()) {
            deps.repo.clearMessageBadge()
            return
        }
        deps.gates.read.start(ResultSignals.disableMillis(result))
        val data = (result as? ApiResult.Success)?.data as? JsonObject
        val value = data?.get("unread_count") as? JsonPrimitive
        // 字符串数字和小数都不是契约里的 int32，不能用它们覆盖上一次的结果。
        val count = value?.takeUnless { it.isString }?.content?.toIntOrNull() ?: return
        deps.repo.unreadFor.value = identity.takeIf { count > 0 }
    }

    fun cancel() {
        val request = owner ?: return
        owner = null
        deps.api.cancelOwned(request)
        job?.cancel()
        job = null
    }
}
