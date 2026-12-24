package com.couli.app.web

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** H5 路由地址（APP-08 共性第 22 条）：h5_base_url + routes.json 的 h5_path，参数走查询串；拼不出的不加载。 */
class H5RouteUrlTest {
    private fun params(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })

    @Test
    fun joinsBaseAndPathWithOneSlash() {
        assertEquals("https://h5.example.test/find-order", H5RouteUrl.of("https://h5.example.test/", "/find-order", params()))
        assertEquals("https://h5.example.test/app/ledger", H5RouteUrl.of("https://h5.example.test/app", "/ledger", params()))
    }

    @Test
    fun paramsBecomeAnEncodedSortedQuery() {
        assertEquals(
            "https://h5.example.test/help?a=x%20y&article_id=price-compare",
            H5RouteUrl.of("https://h5.example.test/", "/help", params("article_id" to "price-compare", "a" to "x y")),
        )
    }

    /** 契约里 Agreement 的 version 是整数，要带进地址；null、布尔、对象、数组不带。 */
    @Test
    fun numbersAreKeptAndOtherTypesAreDropped() {
        fun url(json: String) = H5RouteUrl.of("https://h5.example.test/", "/agreement", Json.parseToJsonElement(json).jsonObject)
        assertEquals("https://h5.example.test/agreement?type=privacy&version=3", url("""{"type":"privacy","version":3}"""))
        assertEquals("https://h5.example.test/agreement?type=privacy", url("""{"type":"privacy","a":null,"b":true,"c":{"d":1},"e":[1]}"""))
    }

    @Test
    fun unusableBaseOrPathLoadsNothing() {
        assertNull("没有下发", H5RouteUrl.of(null, "/help", params()))
        assertNull("不是 https", H5RouteUrl.of("http://h5.example.test/", "/help", params()))
        assertNull("带查询串", H5RouteUrl.of("https://h5.example.test/?x=1", "/help", params()))
        assertNull("没有 h5_path", H5RouteUrl.of("https://h5.example.test/", null, params()))
    }
}
