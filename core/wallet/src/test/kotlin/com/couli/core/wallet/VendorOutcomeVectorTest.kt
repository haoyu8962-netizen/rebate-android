package com.couli.core.wallet

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 核验服务不可用的判定向量（specs/wallet-vectors.json 的 visualVendorOutcome，期望值取 BR-TEXT-14）：
 * - 表 B 50301.bank_vendor：收款账号保存得到 50301 用银行卡核验服务那一句；其余 5xxxx 按表 A；键的去留不变；
 * - 表 C pending_confirm.retry_later：确认、放弃上一笔得到 5xxxx 都保持待确认，键不结束。
 */
class VendorOutcomeVectorTest {
    private val vectors: JsonObject by lazy {
        val root =
            generateSequence(File(checkNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
                .first { File(it, "contract.lock").isFile }
        Json.parseToJsonElement(File(root, "specs/wallet-vectors.json").readText()).jsonObject
    }

    @Test fun payoutSubmitNamesTheBankVendorOnlyFor50301() = run("submit")

    @Test fun confirmingThePreviousPayoutStaysPendingOn50301() = run("confirm")

    @Test fun abandoningThePreviousPayoutStaysPendingOn50301() = run("abandon")

    /** 银行卡核验那一句只属于收款账号保存：提现提交得到 50301 不说银行卡核验服务。 */
    @Test fun withdrawSubmitDoesNotBlameTheBankVendor() {
        val result = Json.parseToJsonElement("""{"kind":"error","code":50301,"traceId":"fixture-trace-ABC123"}""").jsonObject
        val out = SensitiveOutcome.of("withdraw", "submit", false, result)
        assertTrue("提现不用 bank_vendor：$out", out["textKey"]?.jsonPrimitive?.content != "error.50301.bank_vendor")
    }

    private fun run(phase: String) {
        val rows =
            vectors
                .getValue("visualVendorOutcome")
                .jsonArray
                .map { it.jsonObject }
                .filter { it.text("phase") == phase }
        assertTrue("$phase 有用例", rows.isNotEmpty())
        rows.forEach { row ->
            val out =
                SensitiveOutcome.of(
                    row.text("op"),
                    phase,
                    row.getValue("keyEverUnknown").jsonPrimitive.boolean,
                    row.getValue("result").jsonObject,
                )
            row.getValue("expect").jsonObject.forEach { (field, expected) ->
                assertEquals("${row.text("name")}.$field", expected as JsonPrimitive, out[field])
            }
        }
    }

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
}
