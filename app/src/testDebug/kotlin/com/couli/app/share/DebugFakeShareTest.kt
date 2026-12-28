package com.couli.app.share

import com.couli.app.DebugFakeShare
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * APP-13s F7 的调试夹具：createShare 同键重放原 link、新键新建；「服务端已建好、回包丢掉」只丢那一次，同键重试拿回同一条；物料是两张测试图（红圈 1、蓝三角 2
 * 的顺序）、poster_url 为 null、copy.parts 全返回；记录文件里 created 行数 = 服务端记录数。
 */
class DebugFakeShareTest {
    private val dir: File = Files.createTempDirectory("fake-share").toFile()
    private val state = File(dir, "state.txt")
    private val log = File(dir, "log.txt")
    private val share = DebugFakeShare(state, log)
    private val body = Json.parseToJsonElement("""{"platform":"taobao","product_key":"tb:milk"}""").jsonObject

    @After fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun call(key: String): Triple<Int, String, Map<String, String>>? =
        share.answer("POST", "/v1/shares", body, mapOf("Idempotency-Key" to key), loggedIn = true) { false }

    private fun data(key: String): JsonObject = Json.parseToJsonElement(checkNotNull(call(key)).second).jsonObject

    @Test
    fun sameKeyReplaysTheSameLinkAndANewKeyCreatesANewOne() {
        val first = data("k1")
        assertEquals(first, data("k1"))
        val second = data("k2")
        assertNotEquals(first.text("link_id"), second.text("link_id"))
        assertEquals(2, log.readLines().count { " created " in it })
        assertEquals(1, log.readLines().count { " replayed " in it })
    }

    @Test
    fun materialsAreTheTwoTestImagesInOrderWithoutPosterAndAllParts() {
        val m = data("k1")
        assertEquals(
            listOf(
                "https://img.example.test/share-test/share-test-1-red-circle.png",
                "https://img.example.test/share-test/share-test-2-blue-triangle.png",
            ),
            m.getValue("images").jsonArray.map { it.jsonObject.text("url") },
        )
        assertTrue(m["poster_url"] is JsonNull)
        val copy = m.getValue("copy").jsonObject
        assertEquals(
            setOf("title", "price_line", "pre_coupon_line", "coupon_line", "tpwd_line", "link_line"),
            copy.getValue("parts").jsonObject.keys,
        )
        assertTrue(copy.text("default_text")!!.endsWith("以下单页为准"))
        assertTrue(m.text("tpwd")!!.isNotEmpty())
    }

    @Test
    fun dropOnceLosesOnlyThatResponseAndTheSameKeyRetryGetsTheStoredLink() {
        state.writeText("drop_first_response=once\n")
        try {
            call("k1")
            fail("回包应被丢掉")
        } catch (_: IOException) {
            // 服务端已建好
        }
        val retried = data("k1")
        assertEquals(1, log.readLines().count { " created " in it })
        assertEquals(retried, data("k1"))
        // once 只丢一次：新键正常回答
        assertTrue(data("k2").text("link_id") != retried.text("link_id"))
    }

    @Test
    fun injectedErrorAndGuestAndOtherPathsAnswerAsTheContract() {
        state.writeText("error=30101\n")
        assertEquals(30101, call("k1")?.first)
        assertEquals(10001, share.answer("POST", "/v1/shares", body, mapOf("Idempotency-Key" to "k"), loggedIn = false) { false }?.first)
        assertNull(share.answer("GET", "/v1/me", body, emptyMap(), loggedIn = true) { false })
    }

    @Test
    fun favoriteChangesPersistAcrossReadsInThisFixtureOnly() {
        val path = "/v1/me/favorites"
        val endpoint = "$path/batch-delete"
        val headers = mapOf("Idempotency-Key" to "fixture-batch")
        val empty = JsonObject(emptyMap())

        fun rows(): JsonArray {
            val result = checkNotNull(share.answer("GET", path, empty, emptyMap(), true) { false })
            val data = Json.parseToJsonElement(result.second).jsonObject
            return data.getValue("items").jsonArray
        }

        val before = rows()
        assertEquals(3, before.size)
        val ref = JsonObject(before.first().jsonObject.filterKeys { it in setOf("platform", "product_key") })
        val request = JsonObject(mapOf("items" to JsonArray(listOf(ref))))
        assertEquals(10001, share.answer("POST", endpoint, request, headers, false) { false }?.first)
        assertEquals(20001, share.answer("POST", endpoint, request, emptyMap(), true) { false }?.first)
        assertEquals(20001, share.answer("POST", endpoint, empty, headers, true) { false }?.first)
        assertEquals(before, rows())
        repeat(2) { assertEquals(0, share.answer("POST", endpoint, request, headers, true) { false }?.first) }
        assertEquals(before.drop(1), rows().toList())
    }

    @Test
    fun addingTwiceAndSwitchingUsersKeepTheSameReferenceInExactlyOneAccount() {
        var user = "first"
        val server = DebugFakeShare(state, log) { user }
        val path = "/v1/me/favorites/taobao/tb%3Amilk2"
        val empty = JsonObject(emptyMap())
        val headers = mapOf("Idempotency-Key" to "fixture-one")

        fun send(method: String) = checkNotNull(server.answer(method, path, empty, headers, true) { false })
        assertEquals(10001, server.answer("PUT", path, empty, headers, false) { false }?.first)
        assertEquals(20001, server.answer("PUT", path, empty, emptyMap(), true) { false }?.first)
        val added = send("PUT")
        assertEquals(0, added.first)
        assertEquals(added.second, send("PUT").second)
        assertTrue(server.favorites.contains("taobao", "tb:milk2"))
        val rows =
            Json
                .parseToJsonElement(server.favorites.page())
                .jsonObject
                .getValue("items")
                .jsonArray
        assertEquals(1, rows.count { it.jsonObject.text("product_key") == "tb:milk2" })
        assertEquals("tb:milk2", rows.first().jsonObject.text("product_key"))
        user = "other"
        assertFalse(server.favorites.contains("taobao", "tb:milk2"))
        user = "first"
        assertTrue(server.favorites.contains("taobao", "tb:milk2"))
        repeat(2) { assertEquals(0, send("DELETE").first) }
        assertFalse(server.favorites.contains("taobao", "tb:milk2"))
    }

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.content
}
