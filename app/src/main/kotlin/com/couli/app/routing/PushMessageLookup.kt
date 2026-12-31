package com.couli.app.routing

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.router.PushLookupResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 点推送后按消息编号查落点（契约 getMessage；BR-ID-10 细则「推送点击的落点」）。请求固定发起时的账号与登录世代，换号、退出后不再写出；
 * 等待上限、失败兜底与换号后丢弃结果由 PushLanding 和 Router 处理。
 */
class PushMessageLookup(
    private val api: PageApi,
    private val account: () -> String?,
    private val loginEpoch: () -> Long,
) {
    suspend fun find(messageId: String): PushLookupResult {
        // 先取登录世代、再读账号：中间换了号，请求在写出前就被拦下
        val epoch = loginEpoch()
        val owner = account() ?: return PushLookupResult.Failed
        val ownership = CallOwnership(api.epochs()) { loginEpoch() == epoch }
        val call = ApiCall(OPERATION, pathParams = mapOf("message_id" to messageId), ownership = ownership, expectedAccount = owner)
        val result =
            try {
                api.send(call)
            } catch (cancelled: CancellationException) {
                // 等满时限被取消：不让请求在后台继续重试
                api.cancelOwned(ownership)
                throw cancelled
            }
        return when {
            result is ApiResult.Success -> landing(result.data)
            result is ApiResult.Failure && result.code == NOT_FOUND -> PushLookupResult.NotFound
            else -> PushLookupResult.Failed
        }
    }

    /** data.route 是 {route, params} 或 null；形状不对按没有落点处理。 */
    private fun landing(data: JsonElement?): PushLookupResult {
        val target = (data as? JsonObject)?.get("route") as? JsonObject
        val route = (target?.get("route") as? JsonPrimitive)?.takeIf { it.isString }?.content
        return PushLookupResult.Found(route, target?.get("params") as? JsonObject ?: JsonObject(emptyMap()))
    }

    private companion object {
        const val OPERATION = "getMessage"
        const val NOT_FOUND = 30701
    }
}
