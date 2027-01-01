package com.couli.app.me

import com.couli.app.wallet.WalletVisualFixtures
import com.couli.core.network.ApiResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 「我的」余额卡用例的数据。资料（getMe）与钱包摘要（getWalletSummary）的金额各不相同、都不是 0，页面用了哪一份、哪一格变了一眼可查：
 * 资料是可提现 12.34、预估 56.78；摘要是可提现 21、预估 47、已收货 34。改动里值为 null 表示没有这个字段，JsonNull 表示字段为 null。
 */
internal object MeBalanceFixtures {
    const val ACCOUNT = "me-visual-a"
    const val OTHER = "me-visual-b"

    fun me(
        vararg balance: Pair<String, JsonElement?>,
        risk: JsonObject = risk("normal"),
    ): JsonObject {
        val base = MeVisualFixtures.profile()
        return JsonObject(base + mapOf("balance" to base.getValue("balance").jsonObject.changed(*balance), "risk" to risk))
    }

    fun risk(
        state: String,
        previous: String? = null,
    ): JsonObject =
        JsonObject(
            mapOf(
                "state" to JsonPrimitive(state),
                "reason_category" to if (state == "normal") JsonNull else JsonPrimitive("account_security"),
                "frozen_until" to JsonNull,
                "prev_risk_state" to JsonPrimitive(previous),
            ),
        )

    private val base: JsonObject =
        JsonObject(
            mapOf(
                "available_fen" to fen(2_100),
                "withdrawable_fen" to fen(2_100),
                "negative_fen" to fen(0),
                "frozen_fen" to fen(1_000),
                "estimated_total_fen" to fen(4_700),
                "estimated_fen" to fen(1_300),
                "pending_credit_fen" to fen(3_400),
                "pending_credit_paused_fen" to fen(0),
                "next_credit_period" to JsonPrimitive("2026-11"),
                "credit_overdue" to JsonPrimitive(false),
                "withdrawn_fen" to fen(500),
                "risk_paused_reason" to JsonNull,
                "withdraw_enabled" to JsonPrimitive(true),
            ),
        )

    fun summary(vararg changes: Pair<String, JsonElement?>): JsonObject = base.changed(*changes)

    /** 欠款 3 元。 */
    val debt: Array<Pair<String, JsonElement?>> =
        arrayOf("available_fen" to fen(-300), "withdrawable_fen" to fen(0), "negative_fen" to fen(300))

    /** 与一份资料是同一组余额的摘要（外观用例的缺省回答）；资料读不出时摘要也读不出。 */
    fun matching(me: ApiResult?): ApiResult {
        val balance = ((me as? ApiResult.Success)?.data as? JsonObject)?.get("balance") as? JsonObject
        val available = balance?.long("available_fen")
        val withdrawable = balance?.long("withdrawable_fen")
        val estimated = balance?.long("estimated_total_fen")
        if (available == null || withdrawable == null || estimated == null) return MeVisualFixtures.failure()
        val received = minOf(RECEIVED, estimated)
        return ok(
            summary(
                "available_fen" to fen(available),
                "withdrawable_fen" to fen(withdrawable),
                "negative_fen" to fen(maxOf(-available, 0)),
                "frozen_fen" to fen(0),
                "estimated_total_fen" to fen(estimated),
                "estimated_fen" to fen(estimated - received),
                "pending_credit_fen" to fen(received),
            ),
        )
    }

    fun ok(data: JsonObject): ApiResult = MeVisualFixtures.ok(data)

    fun rules(): ApiResult = WalletVisualFixtures.rules()

    fun fen(value: Long): JsonPrimitive = JsonPrimitive(value)

    private fun JsonObject.long(key: String): Long? = get(key)?.takeIf { it is JsonPrimitive }?.jsonPrimitive?.longOrNull

    private fun JsonObject.changed(vararg changes: Pair<String, JsonElement?>): JsonObject {
        val removed = changes.filter { it.second == null }.map { it.first }.toSet()
        return JsonObject((this - removed) + changes.mapNotNull { (key, value) -> value?.let { key to it } })
    }

    private const val RECEIVED = 3_456L
}
