package com.couli.app.debugfake

import com.couli.app.DebugFakeLoginServer
import com.couli.app.FAKE_ME_STATE_FILE
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 走查用的假服务接口：都经假登录服务的真实入口请求，字段照契约。 */
class DebugFakeWalkthroughTest {
    @get:Rule val dir = TemporaryFolder()

    private val images = mutableListOf<String>()

    private val client by lazy {
        val shareImages = { path: String -> path.toByteArray().takeIf { path.startsWith("/share-test/") } }
        val draw = { path: String -> path.toByteArray().also { images += path } }
        OkHttpClient
            .Builder()
            .addInterceptor(DebugFakeLoginServer(dir.root, null, { true }, draw, shareImages))
            .build()
    }

    private fun body(
        url: String,
        post: String? = null,
    ): String {
        val request =
            Request
                .Builder()
                .url(url)
                .apply { if (post != null) post(post.toRequestBody(null)) }
                .build()
        return client.newCall(request).execute().use { it.body.string() }
    }

    private fun data(
        path: String,
        post: String? = null,
    ): JsonObject {
        val envelope = Json.parseToJsonElement(body("https://api.example.test$path", post)).jsonObject
        assertEquals(JsonPrimitive(0), envelope["code"])
        return envelope.getValue("data").jsonObject
    }

    private fun unread(state: String?): JsonObject {
        val file = File(dir.root, FAKE_ME_STATE_FILE)
        if (state == null) file.delete() else file.writeText(state)
        return data("/v1/messages/unread-count")
    }

    private fun count(value: Int) = JsonObject(mapOf("unread_count" to JsonPrimitive(value)))

    @Test
    fun unreadCountFollowsTheStateFileAndDefaultsToZero() {
        assertEquals(count(0), unread(null))
        assertEquals(count(3), unread("me=normal\nunread=3\n"))
        assertEquals("改状态文件后下一次请求就生效", count(0), unread("unread=0"))
        assertEquals("不是数字按 0", count(0), unread("unread=x"))
        assertEquals("契约下限 0", count(0), unread("unread=-1"))
    }

    @Test
    fun productFeedbackAnswersTheContractResult() {
        val request =
            """{"platform":"taobao","link_id":"fakelink.tb.milk","shown_final_price_fen":1345,"shown_rebate_fen":56,""" +
                """"quoted_at":"2026-10-07T10:00:00+08:00","reason":"price"}"""
        val answer = data("/v1/products/tb%3Amilk/feedback", request)
        assertEquals(setOf("feedback_id"), answer.keys)
        assertEquals(true, answer.getValue("feedback_id").jsonPrimitive.isString)
    }

    @Test
    fun productDetailHasSeveralLocalImagesMainFirstAndOtherCardsHaveNone() {
        val card = data("/v1/products/tb%3Amilk")
        val urls =
            card.getValue("images").jsonArray.map {
                assertEquals(setOf("url"), it.jsonObject.keys)
                it.jsonObject
                    .getValue("url")
                    .jsonPrimitive.content
            }
        assertEquals("主图在前", card.getValue("image").jsonPrimitive.content, urls.first())
        assertEquals("多张且不重复", 3, urls.toSet().size)
        assertEquals("每张都由本机回答", urls.map { it.removePrefix("https://img.example.test") }, urls.map(::body))
        assertEquals("只有主图是现画的，其余是样例资源", listOf("/p/milk.png"), images)
        val listed =
            data("/v1/products/search?q=a&platform=taobao").getValue("items").jsonArray +
                data("/v1/me/favorites").getValue("items").jsonArray.map { it.jsonObject.getValue("product_card") }
        assertEquals("images 只在详情里", emptyList<Any>(), listed.filter { "images" in it.jsonObject })
    }
}
