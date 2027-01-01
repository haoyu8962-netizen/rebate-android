package com.couli.core.wallet

import com.couli.core.network.ApiResult
import java.io.File
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 金额缺失的共用向量（specs/wallet-vectors.json 的 visualAmountMissing）。依据：BR-TEXT-10 细则「金额缺失」（null 与没有这个字段是缺失，0 不是；
 * 缺的是这一块操作的依据时整块加载失败、依赖它的操作置灰）；规格 app-withdraw「局部取不到」、app-wallet「金额取不到」。
 */
class WalletAmountMissingVectorTest {
    private val group: JsonObject by lazy {
        val root =
            generateSequence(File(System.getProperty("user.dir")).canonicalFile) { it.parentFile }
                .first { File(it, "contract.lock").isFile }
        Json
            .parseToJsonElement(File(root, "specs/wallet-vectors.json").readText())
            .jsonObject
            .getValue("visualAmountMissing")
            .jsonObject
    }

    private fun rows(name: String) = group.getValue(name).jsonArray.map { it.jsonObject }

    private fun JsonObject.obj(key: String) = getValue(key).jsonObject

    private fun JsonObject.failed(key: String) = obj("expect").getValue(key).jsonPrimitive.boolean

    /** 缺可提现余额：没有余额可画，也不给上限、快捷金额，金额框、【全部提现】、【提交】都不可用；读得出，不算整份坏数据。 */
    @Test fun aMissingBalanceLeavesNothingToWithdrawWith() = runRules(balanceFailed = true)

    /** 对照：有余额、余额为 0 时照原来的规则。 */
    @Test fun aKnownBalanceIncludingZeroIsUnchanged() = runRules(balanceFailed = false)

    private fun runRules(balanceFailed: Boolean) {
        val picked = rows("withdrawRules").filter { it.failed("balanceFailed") == balanceFailed }
        assertTrue(picked.isNotEmpty())
        val wrong = mutableListOf<String>()
        picked.forEach { row ->
            val name = row.getValue("name").jsonPrimitive.content
            val rules = row.obj("rules")
            val parsed = WalletJson.rules(rules)
            if (parsed == null) {
                wrong += "$name：整份答复被当成坏数据"
                return@forEach
            }
            val view = WithdrawRulesView.of(rules, row.getValue("inputFen").jsonPrimitive.longOrNull, null)
            val missing = WithdrawRulesView.of(parsed, null, null, WalletDraftTexts).balanceMissing
            val expect = row.obj("expect")
            val actual =
                mapOf(
                    "balanceFailed" to JsonPrimitive(missing),
                    // 两句时效说明：能提、又有余额才出（页面的写法由 WithdrawBalanceMissingTest 守着）
                    "timingShown" to JsonPrimitive(parsed.canWithdraw && !missing),
                    "balanceFen" to fen(view["balanceLine"]),
                    "maxLineFen" to fen(view["maxLine"]),
                    "allEnabled" to view.obj("allButton").getValue("enabled"),
                    "quickFen" to view.getValue("quick"),
                    "amountEditable" to view.getValue("amountEditable"),
                    "submitEnabled" to view.getValue("submitEnabled"),
                )
            actual.forEach { (key, value) ->
                if (value != expect.getValue(key)) wrong += "$name $key：应为 ${expect.getValue(key)}，实际 $value"
            }
            if (balanceFailed && fen(view["allButton"]) != JsonNull) wrong += "$name：【全部提现】仍有可填的金额"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    private fun fen(node: JsonElement?): JsonElement = (node as? JsonObject)?.get("fen") ?: JsonNull

    /** 只有金额可以缺：能不能提、次数这些字段没有时，整份仍不能用。 */
    @Test fun otherMissingFieldsStillRejectTheRules() {
        val full =
            rows("withdrawRules")
                .first { !it.failed("balanceFailed") }
                .obj("rules")
        listOf("can_withdraw", "block_code", "block_reason", "daily_remaining", "monthly_remaining").forEach { key ->
            assertNull("没有 $key", WalletJson.rules(JsonObject(full - key)))
        }
        listOf("can_withdraw", "daily_remaining", "monthly_remaining").forEach { key ->
            assertNull("$key 为 null", WalletJson.rules(JsonObject(full + (key to JsonNull))))
        }
        assertNull(WalletJson.rules(JsonObject(emptyMap())))
    }

    /** 钱包首页：单项缺失只影响那一项；可提现余额、待抵扣缺失时余额卡整块失败且不能提现；预估金额都没有时只有预估一块失败。 */
    @Test fun walletSummary() {
        val now = OffsetDateTime.parse("2026-10-22T10:32:00+08:00").toInstant().toEpochMilli()
        rows("walletSummary").forEach { row ->
            val name = row.getValue("name").jsonPrimitive.content
            val summary = WalletJson.summary(row.obj("summary"))
            assertTrue("$name：读得出", summary != null)
            listOf(false, true).forEach { masked ->
                val view = WalletSummaryView.of(summary!!, masked, now)
                val actual =
                    mapOf(
                        "withdrawableFen" to JsonPrimitive(view.hero.fen),
                        "frozenFen" to JsonPrimitive(view.frozen.fen),
                        "withdrawnFen" to JsonPrimitive(view.withdrawn.fen),
                        "estimatedFen" to JsonPrimitive(view.estimated.fen),
                        "receivedFen" to JsonPrimitive(view.receivedLine.fen),
                        "pausedFen" to JsonPrimitive(view.pausedLine?.fen),
                        "balanceFailed" to JsonPrimitive(view.balanceFailed),
                        "estimateFailed" to JsonPrimitive(view.estimateFailed),
                        "withdrawEnabled" to JsonPrimitive(view.withdrawEnabled),
                    )
                assertEquals("$name 隐藏=$masked", row.obj("expect").toMap(), actual)
                val shown = listOf(view.hero, view.frozen, view.withdrawn, view.estimated, view.receivedLine).map { it.maskedText }
                assertEquals("$name：隐藏时缺没缺都是遮罩", List(shown.size) { if (masked) "****" else null }, shown)
            }
        }
    }

    /** 钱包点【提现】的去向只看能不能提、码与原因（BR-WDR-05 细则）：答复里缺余额不改变去向。 */
    @Test fun aMissingBalanceDoesNotChangeWhereWithdrawGoes() {
        val rules =
            rows("withdrawRules")
                .first { it.failed("balanceFailed") }
                .obj("rules")
        val frozen =
            JsonObject(
                rules +
                    mapOf(
                        "can_withdraw" to JsonPrimitive(false),
                        "block_code" to JsonPrimitive(30303),
                        "block_reason" to JsonPrimitive("account_frozen"),
                    ),
            )
        assertEquals(WithdrawTap(opensWithdraw = true), WithdrawTap.of(ApiResult.Success(rules, "", null)))
        assertEquals(
            "提现冻结仍留在本页提示",
            WithdrawTap(opensWithdraw = false, noticeKey = "error.30303.account_frozen"),
            WithdrawTap.of(ApiResult.Success(frozen, "", null)),
        )
    }
}
