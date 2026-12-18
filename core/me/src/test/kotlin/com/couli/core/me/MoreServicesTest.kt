package com.couli.core.me

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「更多服务」的下发内容（BR-TEXT-28 / 29 / 30）：只认约定的位置、四种只读目标、排期内的条目；配错的一条丢一条，整块配错就不显示。 */
class MoreServicesTest {
    private val hash = "a".repeat(64)
    private val icon = """"icon":{"url":"https://img.example.test/$hash.png","sha256":"$hash"}"""

    private fun item(
        title: String = "买前必读",
        route: String = "Help",
        extra: String = "",
        image: String = icon,
    ) = """{"title":"$title",$image,"action":{"route":"$route"}$extra}"""

    private fun page(
        vararg items: String,
        head: String = """"page_key":"me","version":3,"ttl_sec":60""",
        section: String = """"id":"more_services","type":"icon_grid","version":1""",
        kind: String = "static",
    ) = """{$head,"sections":[{$section,"data_source":{"kind":"$kind","items":[${items.joinToString(",")}]}}]}"""

    private fun read(
        json: String,
        routes: Set<String> = setOf("Search", "Help", "Rules", "Notice", "Wallet"),
        version: String = "1.10.0",
    ) = MoreServices.read(Json.parseToJsonElement(json), routes, version, NOW)

    private fun titles(vararg items: String) = read(page(*items)).map { it.title }

    @Test fun aValidEntryExpiresWithThePage() {
        val only = read(page(item())).single()
        assertEquals(listOf("买前必读", "Help"), listOf(only.title, only.route))
        assertEquals(NOW + 60_000, only.expiresAt)
    }

    @Test fun onlyReadOnlyPagesThisAppCanOpen() {
        val refused = listOf("Wallet", "Withdraw", "ExternalPage", "InviteShare", "FindOrder", "Settings", "Nowhere")
        assertEquals(emptyList<String>(), titles(*refused.map { item(route = it) }.toTypedArray()))
        assertTrue("这个版本打不开的也不给", read(page(item(route = "Rules")), routes = setOf("Help")).isEmpty())
    }

    @Test fun parametersAreLimitedToAnArticle() {
        val action = { route: String, params: String -> """{"title":"公告",$icon,"action":{"route":"$route","params":$params}}""" }
        assertEquals(1, read(page(action("Notice", """{"article_id":"n-1"}"""))).size)
        listOf(
            action("Notice", """{"article_id":"../x"}"""),
            action("Notice", """{"article_id":"n-1","url":"https://example.test"}"""),
            action("Search", """{"q":"牛奶"}"""),
            """{"title":"公告",$icon,"action":{"route":"Help","url":"https://example.test"}}""",
        ).forEach { assertTrue(it, read(page(it)).isEmpty()) }
    }

    @Test fun iconsMustBeBoundToTheirDigest() {
        listOf(
            """"icon":{"url":"http://img.example.test/$hash.png","sha256":"$hash"}""",
            """"icon":{"url":"https://img.example.test/other.png","sha256":"$hash"}""",
            """"icon":{"url":"https://img.example.test/$hash.png?u=1","sha256":"$hash"}""",
            """"icon":{"url":"https://a:b@img.example.test/$hash.png","sha256":"$hash"}""",
            """"icon":"builtin:guide"""",
        ).forEach { assertEquals(it, emptyList<String>(), titles(item(image = it))) }
    }

    @Test fun titlesAndUnknownFields() {
        assertEquals(listOf("一二三四五六"), titles(item("一二三四五六"), item("一二三四五六七"), item(" "), item("新", extra = ""","price":1""")))
        assertEquals("同名或同一去处只留第一条", listOf("帮助"), titles(item("帮助"), item("帮助", "Rules"), item("另一个", "Help")))
    }

    @Test fun schedulesAreCheckedOnThePhone() {
        val shown = item("在排期", "Help", ""","start_at":"$PAST","end_at":"$SOON"""")
        assertEquals(SOON_MS, read(page(shown)).single().expiresAt)
        assertEquals(
            emptyList<String>(),
            titles(
                item(extra = ""","end_at":"$PAST""""),
                item(extra = ""","start_at":"$SOON""""),
                item(extra = ""","start_at":"明天""""),
            ),
        )
    }

    /** 后台按北京时间写排期（带 +08:00），要和 Z 结尾的写法算出同一个时刻。旧系统上的差别构建机复现不了，这里只锁结果。 */
    @Test fun schedulesWrittenWithABeijingOffsetAreRead() {
        val shown = item("在排期", "Help", ""","start_at":"1970-01-01T08:00:01+08:00","end_at":"1970-01-01T08:16:45+08:00"""")
        assertEquals(SOON_MS, read(page(shown)).single().expiresAt)
        assertEquals(emptyList<String>(), titles(item(extra = ""","end_at":"1970-01-01T08:00:01+08:00"""")))
    }

    @Test fun aWrongPlacementShowsNothing() {
        val ok = item()
        listOf(
            page(ok, head = """"page_key":"home","version":3,"ttl_sec":60"""),
            page(ok, head = """"page_key":"me","version":0,"ttl_sec":60"""),
            page(ok, head = """"page_key":"me","version":3,"ttl_sec":0"""),
            page(ok, section = """"id":"other","type":"icon_grid","version":1"""),
            page(ok, section = """"id":"more_services","type":"banner","version":1"""),
            page(ok, section = """"id":"more_services","type":"icon_grid","version":1,"min_app_version":{"android":"9.0.0"}"""),
            page(ok, kind = "union_material"),
            page(),
            page(*Array(13) { item("服务$it") }),
            """{"page_key":"me","version":3,"ttl_sec":60,"sections":[]}""",
            "[]",
        ).forEach { assertTrue(it, read(it).isEmpty()) }
    }

    private companion object {
        const val NOW = 1_000_000L
        const val SOON_MS = 1_005_000L
        const val PAST = "1970-01-01T00:00:01Z"
        const val SOON = "1970-01-01T00:16:45Z"
    }
}
