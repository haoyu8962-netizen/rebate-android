package com.couli.app.me

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.feature.me.NotifyBackend
import com.couli.feature.me.NotifySwitches
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 通知设置的真实实现（契约 getNotificationSettings / updateNotificationSettings：GET / PUT /v1/me/notification-settings；F-MSG-04、BR-WATCH-19 ③）。
 * 账号固定为页面打开时的那一个（expectedAccount），allowed 是每次写出前的闸门（42901 禁用期、身份核对）；PUT 整体替换，写接口不自动重发。错误原样交回，
 * 由 NotifySettingsController 处理。已写出的请求不因离开页面取消，所以读写逐个进行：切换后马上离开再进来，新页面的读取等这次写入结束再发，不会显示保存之前的旧值。
 */
class ContractNotifyBackend(
    private val api: PageApi,
) : NotifyBackend {
    private val turn = Mutex()

    override suspend fun get(
        account: String,
        allowed: () -> Boolean,
    ): ApiResult = send(GET, account, null, allowed)

    override suspend fun put(
        account: String,
        switches: NotifySwitches,
        allowed: () -> Boolean,
    ): ApiResult = send(UPDATE, account, switches.toJson().toString(), allowed)

    private suspend fun send(
        operationId: String,
        account: String,
        body: String?,
        allowed: () -> Boolean,
    ): ApiResult {
        // 归属绑定发起时的隐私 / 环境世代，排队之后不再取：等待期间撤回同意或切了环境，这次就不发
        val ownership = CallOwnership(api.epochs(), sendAllowed = allowed) { true }
        return turn.withLock { api.send(ApiCall(operationId, body = body, ownership = ownership, expectedAccount = account)) }
    }

    private companion object {
        const val GET = "getNotificationSettings"
        const val UPDATE = "updateNotificationSettings"
    }
}
