package com.couli.app.me

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.feature.me.NicknameBackend
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 改昵称的真实实现（契约 updateMe：PATCH /v1/me，只带 nickname；F-ACC-13）。账号固定为表单打开时的那一个（expectedAccount），[save] 的
 * allowed 是每次写出前的闸门（42901 禁用期、身份核对）；写接口不自动重发。错误原样交回，由 NicknameOutcome 映射成表单文案；保存中防重复提交在
 * NicknameController。已写出的请求不因离开页面取消，结果由控制器按身份决定用不用。
 */
class ContractNicknameBackend(
    private val api: PageApi,
) : NicknameBackend {
    override suspend fun save(
        account: String,
        nickname: String,
        allowed: () -> Boolean,
    ): ApiResult =
        api.send(
            ApiCall(
                UPDATE_ME,
                body = JsonObject(mapOf(NICKNAME to JsonPrimitive(nickname))).toString(),
                ownership = CallOwnership(api.epochs(), sendAllowed = allowed) { true },
                expectedAccount = account,
            ),
        )

    private companion object {
        const val UPDATE_ME = "updateMe"
        const val NICKNAME = "nickname"
    }
}
