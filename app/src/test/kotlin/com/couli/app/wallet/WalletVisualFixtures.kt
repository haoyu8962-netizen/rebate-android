package com.couli.app.wallet

import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import java.io.File
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 只读新增 visualWallet；不复用/改写原判定组。 */
internal object WalletVisualFixtures {
    val root: File =
        generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .first { File(it, "specs/wallet-vectors.json").isFile }
    private val visual =
        Json
            .parseToJsonElement(File(root, "specs/wallet-vectors.json").readText())
            .jsonObject
            .getValue("visualWallet")
            .jsonObject
    val now: Long = instant("clock")
    val cachedAt: Long = instant("cachedAt")
    const val TRACE = "wallet-visual-000123"

    fun summary(name: String = "normal"): JsonObject =
        visual
            .getValue("summaries")
            .jsonObject
            .getValue(name)
            .jsonObject

    /** 新用户：每一项金额都是 0，没有可排的月份。 */
    fun zero(): JsonObject =
        JsonObject(
            summary().mapValues { (key, value) -> if (key.endsWith("_fen")) JsonPrimitive(0) else value } +
                ("next_credit_period" to JsonNull),
        )

    fun ok(data: JsonObject = summary()): ApiResult = ApiResult.Success(data, TRACE, null)

    fun offline(): ApiResult = ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false)

    fun failure(code: Int = 50001): ApiResult =
        ApiResult.Failure(
            code,
            "",
            JsonObject(emptyMap()),
            TRACE,
            ErrorEffect(code, ErrorEffectKind.GENERIC_ERROR, ReplayMode.NONE, false, null),
            null,
        )

    /** getWithdrawRules 的一份完整答复；[code] 为 null 即可以提现。 */
    fun rules(
        code: Int? = null,
        reason: String? = null,
    ): ApiResult =
        ApiResult.Success(
            Json.parseToJsonElement(
                """{"can_withdraw":${code == null},"block_code":$code,"block_reason":${reason?.let { "\"$it\"" }},""" +
                    """"max_withdrawable_fen":${if (code == null) 1234 else 0},"withdrawable_fen":1234,"daily_remaining":1,""" +
                    """"monthly_remaining":10,"est_fee_fen":null,"est_tax_fen":null,"est_net_fen":null,"quick_amounts_fen":[]}""",
            ),
            TRACE,
            null,
        )

    /** 提现被冻结阻断（风控冻结与提现冻结记录对外都是这一个答复）。 */
    fun frozenRules(): ApiResult = rules(30303, "account_frozen")

    private fun instant(key: String): Long = OffsetDateTime.parse(visual.getValue(key).jsonPrimitive.content).toInstant().toEpochMilli()
}
