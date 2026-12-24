package com.couli.app.clientcore

import android.os.SystemClock
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.clientcore.TrackerSink
import com.couli.core.clientcore.UploadTicket
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ResultSignals
import com.couli.core.network.RetryAfterGate

/**
 * 埋点上报（03 §4.7）：一批事件经 [ApiClient] 发 `POST /v1/events`。只有受理（code=0）返回 true、由队列删批；断网、限流、5xx、
 * 本地拒绝都返回 false，事件连同原 event_id 留在队列里再报（服务端按 event_id 去重）。
 *
 * - **不影响登录**：[ApiCall.singleShot]，令牌过期、设备被拒、会话失效都不刷新、不重新注册、不清会话、不跳登录；只有 10405 照常进强更
 *   （上报同样受版本闸门约束，BR-ID-01）。
 * - **归属**：登录账号的批次固定账号，发送前核对带的就是它的令牌，对不上不发；游客批次不带令牌（此刻已有人登录也一样）。没有设备号不发
 *   （X-Device-Id 必带）。
 * - **撤回 / 切换环境**：ticket 作废后不再写出，在途请求同步取消。
 * - **暂停**：服务端 42901 按 Retry-After 停，不短于 [RATE_LIMIT_PAUSE_MILLIS]（没给也按它）；网关直接回的 429 没有统一外壳，网络层不带出它的
 *   Retry-After，固定停 [RATE_LIMIT_PAUSE_MILLIS]；其他发出去的失败停一个定时周期，免得每来一条事件就试一次。
 *
 * 阻塞调用，只在后台线程用；队列保证同一时刻只有一批在报。
 */
class ApiEventsSink(
    private val client: () -> ApiClient,
    private val deviceId: () -> String?,
    clock: () -> Long = SystemClock::elapsedRealtime,
) : TrackerSink {
    private val pause = RetryAfterGate(clock)

    @Suppress("ReturnCount") // 暂停中、没有设备号、归属已失效逐项不发
    override fun upload(
        events: List<String>,
        ticket: UploadTicket,
    ): Boolean {
        if (pause.active || deviceId().isNullOrEmpty()) return false
        val api = client()
        val ownership = CallOwnership(epochs = api.inFlight.epochs()) { ticket.isValid() }
        ticket.onCancel { api.cancelOwned(ownership) }
        // 世代取定之后再核对：取批到这里之间撤回、切换环境的不发
        if (!ticket.isValid()) return false
        val result =
            api.execute(
                ApiCall(
                    operationId = INGEST_EVENTS,
                    body = events.joinToString(",", prefix = "{\"events\":[", postfix = "]}"),
                    ownership = ownership,
                    expectedAccount = ticket.account,
                    singleShot = true,
                    sendsWhenIdentityUnknown = true,
                    withoutSession = ticket.account == null,
                ),
            )
        pause.start(pauseMillis(result))
        return result is ApiResult.Success
    }

    private fun pauseMillis(result: ApiResult): Long =
        when {
            result is ApiResult.Success || result is ApiResult.LocalReject -> 0L
            rateLimited(result) -> maxOf(retryAfterMillis(result), RATE_LIMIT_PAUSE_MILLIS)
            else -> TrackerQueue.FLUSH_INTERVAL_MILLIS
        }

    /** 单次发送会把动作换成通用错误（ResultSignals 认不出禁用动作），Retry-After 仍在 effect 里。 */
    private fun retryAfterMillis(result: ApiResult): Long = (result as? ApiResult.Failure)?.effect?.disableMillis ?: 0L

    /** 服务端 42901，或网关直接回的 429（没有统一外壳）。 */
    private fun rateLimited(result: ApiResult): Boolean =
        (result as? ApiResult.Failure)?.code == ResultSignals.RATE_LIMITED ||
            gatewayRateLimited(result)

    companion object {
        /** 限流后最短停多久。 */
        const val RATE_LIMIT_PAUSE_MILLIS = 60_000L

        private const val INGEST_EVENTS = "ingestEvents"
    }
}

/** 网关直接回的 429：没有统一外壳，网络层不带出它的 Retry-After。 */
internal fun gatewayRateLimited(result: ApiResult): Boolean = (result as? ApiResult.TransportFailure)?.httpStatus == HTTP_TOO_MANY_REQUESTS

private const val HTTP_TOO_MANY_REQUESTS = 429
