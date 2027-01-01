package com.couli.app.wallet.visual

import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * 只读取新增 visual 组；不改既有判定向量。样例缺的 8 个契约必填字段（sub_text_branch、各时间点、hold_days、channel_state）
 * 按单号取自 visualWithdrawSubText.contractFields，读出来的每张单都与契约 WithdrawalSummary / Withdrawal 同形。
 */
internal object WithdrawRecordsVisualFixtures {
    val root: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").canonicalFile) { it.parentFile }
            .first { File(it, "contract.lock").isFile }
    private val vectors = Json.parseToJsonElement(File(root, "specs/wallet-vectors.json").readText()).jsonObject
    val group = vectors.getValue("visualWithdrawRecords").jsonObject
    private val contractFields =
        vectors
            .getValue("visualWithdrawSubText")
            .jsonObject
            .getValue("contractFields")
            .jsonObject
    val now =
        group
            .getValue("clock")
            .jsonObject
            .getValue("nowMillis")
            .jsonPrimitive.long
    val details = JsonObject(group.getValue("details").jsonObject.mapValues { (_, raw) -> complete(raw.jsonObject) })
    val pages =
        JsonObject(
            group.getValue("pages").jsonObject.mapValues { (_, raw) ->
                val page = raw.jsonObject
                JsonObject(page + ("items" to JsonArray(page.getValue("items").jsonArray.map { complete(it.jsonObject) })))
            },
        )

    private fun complete(item: JsonObject): JsonObject =
        JsonObject(item + contractFields.getValue(item.getValue("withdrawal_id").jsonPrimitive.content).jsonObject)

    fun page(name: String = "list") = pages.getValue(name).jsonObject

    fun detail(name: String) = details.getValue(name).jsonObject

    fun id(name: String) = detail(name).getValue("withdrawal_id").jsonPrimitive.content

    /** 样例报文里的金额（分）。 */
    fun fen(
        name: String,
        field: String,
    ): Long =
        detail(name)
            .getValue(field)
            .jsonPrimitive.long

    fun list(item: JsonObject): JsonObject = JsonObject(mapOf("items" to JsonArray(listOf(item)), "next_cursor" to JsonNull))

    fun ok(data: JsonObject): ApiResult = ApiResult.Success(data, "records-visual-abc123", null)

    fun failure(code: Int = 50401): ApiResult =
        ApiResult.Failure(
            code,
            "",
            JsonObject(emptyMap()),
            "records-visual-abc123",
            ErrorEffect(code, ErrorEffectKind.GENERIC_ERROR, ReplayMode.NONE, false, null),
            null,
        )
}
