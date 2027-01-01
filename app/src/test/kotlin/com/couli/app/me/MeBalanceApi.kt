package com.couli.app.me

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.PageApi
import kotlinx.coroutines.CompletableDeferred

/** 余额卡用到的三个读取各给各的回答；[hold] 过的接口每次读取登记一个待回答，由用例按发出的先后放行（作废、取消之后也照样能送到）。 */
internal class MeBalanceApi : PageApi {
    var me: ApiResult = MeBalanceFixtures.ok(MeBalanceFixtures.me())
    var summary: ApiResult = MeBalanceFixtures.ok(MeBalanceFixtures.summary())
    var rules: ApiResult = MeBalanceFixtures.rules()

    /** 真正写出的请求（发送前被限流拦下的不算）。 */
    val calls = mutableListOf<ApiCall>()
    val cancelled = mutableListOf<CallOwnership>()
    private val holding = mutableSetOf<String>()
    private val waiting = mutableMapOf<String, MutableList<CompletableDeferred<ApiResult>>>()

    fun hold(operation: String) {
        holding += operation
    }

    /** 之后发出的照常立即回答；已经扣住的仍等 [answer]。 */
    fun letGo(operation: String) {
        holding -= operation
    }

    fun answer(
        operation: String,
        index: Int,
        result: ApiResult,
    ) {
        waiting.getValue(operation)[index].complete(result)
    }

    fun sent(operation: String): List<ApiCall> = calls.filter { it.operationId == operation }

    fun count(operation: String): Int = sent(operation).size

    override suspend fun send(call: ApiCall): ApiResult {
        if (call.ownership?.sendAllowed?.invoke() == false) return ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED)
        calls += call
        return if (call.operationId in holding) heldAnswer(call.operationId) else readyAnswer(call.operationId)
    }

    private suspend fun heldAnswer(operation: String): ApiResult {
        val answer = CompletableDeferred<ApiResult>()
        waiting.getOrPut(operation) { mutableListOf() } += answer
        return answer.await()
    }

    private fun readyAnswer(operation: String): ApiResult =
        when (operation) {
            ME -> me
            SUMMARY -> summary
            RULES -> rules
            UNREAD_OPERATION -> unreadCount(0)
            else -> MeVisualFixtures.failure()
        }

    override fun cancelOwned(owner: CallOwnership) {
        cancelled += owner
    }

    override fun epochs() = CallEpochs(0, 0)

    companion object {
        const val ME = "getMe"
        const val SUMMARY = "getWalletSummary"
        const val RULES = "getWithdrawRules"
    }
}
