package com.couli.app.shell

import com.couli.app.privacy.ConsentRenewalDocument
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.core.network.RequestSigner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** 补同意验收用例共用：线上隐私政策与同意上报的替身，以及协议正文的拼法。 */
internal class ConsentRenewalServer : PageApi {
    var version = 3
    var body = articleJson(paragraphJson("第一段"), paragraphJson(LAST_PARAGRAPH))

    /** 非 null 时这个接口按它回答；挂起可以停在途中。 */
    var override: suspend (ApiCall) -> ApiResult? = { null }
    val calls = mutableListOf<ApiCall>()

    val reports get() = calls.filter { it.operationId == REPORT }

    override suspend fun send(call: ApiCall): ApiResult {
        calls += call
        return override(call) ?: ApiResult.Success(answer(call), "trace", null)
    }

    override fun cancelOwned(owner: CallOwnership) = Unit

    override fun epochs(): CallEpochs = CallEpochs(0, 0)

    private fun answer(call: ApiCall): JsonObject =
        when (call.operationId) {
            "getAgreementVersion" -> pointer()
            "getArticle" -> article()
            else -> JsonObject(emptyMap())
        }

    private fun pointer() =
        JsonObject(
            mapOf(
                "type" to JsonPrimitive("privacy"),
                "version" to JsonPrimitive(version),
                "min_version" to JsonPrimitive(version),
                "article_id" to JsonPrimitive("article-$version"),
                "article_version" to JsonPrimitive(version + 10),
                "text_sha256" to JsonPrimitive(RequestSigner.sha256Hex(body.encodeToByteArray())),
            ),
        )

    private fun article() =
        JsonObject(
            mapOf(
                "article_id" to JsonPrimitive("article-$version"),
                "category" to JsonPrimitive("agreement"),
                "title" to JsonPrimitive(RENEWAL_TITLE),
                "version" to JsonPrimitive(version + 10),
                "body" to JsonPrimitive(body),
            ),
        )

    companion object {
        const val REPORT = "recordConsent"
        const val LAST_PARAGRAPH = "最后一段"
        val OFFLINE = ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false)

        fun rateLimited(millis: Long): ApiResult {
            val effect =
                ErrorEffect(RATE_LIMITED, ErrorEffectKind.DISABLE_BUTTON, ReplayMode.NONE, registerPending = false, disableMillis = millis)
            return ApiResult.Failure(RATE_LIMITED, "", JsonObject(emptyMap()), null, effect, null)
        }

        private const val RATE_LIMITED = 42901
    }
}

internal const val RENEWAL_TITLE = "隐私政策（新版）"

internal fun textJson(
    text: String,
    marks: String = "",
) = """{"type":"text","text":"$text"${if (marks.isEmpty()) "" else ""","marks":[$marks]"""}}"""

internal fun paragraphJson(text: String) = """{"type":"paragraph","content":[${textJson(text)}]}"""

internal fun headingJson(
    level: String,
    text: String,
) = """{"type":"heading","attrs":{"level":$level},"content":[${textJson(text)}]}"""

internal fun articleJson(vararg blocks: String) = """{"type":"doc","content":[${blocks.joinToString(",")}]}"""

internal fun renewalDocument(vararg blocks: String) =
    ConsentRenewalDocument(RENEWAL_TITLE, version = 3, body = Json.parseToJsonElement(articleJson(*blocks)).jsonObject)
