package com.couli.feature.home

import com.couli.core.home.HomeCard
import com.couli.core.home.HomeDropReason
import com.couli.core.home.HomeDropped
import com.couli.core.home.HomePage
import com.couli.core.router.PlacementTargets
import com.couli.core.router.RouteAvailability
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 搜索结果顶部运营位（B4-07）：只认一个独立位置、只放本端能打开的站内目标、按投放时间自动撤下；配错就不显示，不拿首页内容兜底。 */
class SearchTopPageTest {
    private fun page(
        sections: String,
        pageKey: String = "search",
    ): HomePage =
        searchTopPage(
            Json.parseToJsonElement("""{"page_key":"$pageKey","version":1,"sections":[$sections]}""").jsonObject,
            "android",
            VERSION,
        ) { target ->
            PlacementTargets.opens(target.route, target.routeParams, RouteAvailability.all(VERSION)) {
                it["url"].toString().startsWith("\"https://h5.example.test/")
            }
        }

    private fun read(
        sections: String,
        pageKey: String = "search",
    ): HomeCard? = page(sections, pageKey).kept.singleOrNull()

    private fun banner(
        vararg actions: String,
        id: String = "search_top",
    ): String {
        val items = actions.joinToString(",") { """{"image":"https://img.example.test/a.jpg","action":$it}""" }
        return """{"id":"$id","type":"banner","version":1,"props":{"height_ratio":0.4},"data_source":{"kind":"static","items":[$items]}}"""
    }

    private fun scroll(
        kind: String = "product_pool",
        pool: String = "\"p1\"",
        more: String = """{"route":"Search","params":{"q":"牛奶"}}""",
    ) = """{"id":"search_top","type":"product_scroll","version":1,"props":{"title":"精选","more_action":$more},
        "data_source":{"kind":"$kind","pool_id":$pool}}"""

    @Test fun bannersOnlyLeadToContentInsideTheApp() {
        val allowed = listOf("""{"route":"Search","params":{"q":"牛奶"}}""", """{"route":"Help"}""")
        val refused =
            listOf(
                "ExternalPage",
                "Wallet",
                "Withdraw",
                "FindOrder",
                "InviteShare",
                "Settings",
                "AuthManage",
                "NoSuchPage",
            ).map { """{"route":"$it"}""" } + """{"route":"ProductDetail"}"""
        val card = read(banner(*(refused + allowed).toTypedArray())) as HomeCard.Banner
        assertEquals(listOf("Search", "Help"), card.items.map { it.action.route })
        assertNull("一个能用的都没有就不显示", read(banner(*refused.toTypedArray())))
    }

    private fun web(url: String) = """{"route":"WebPage","params":{"url":"$url"}}"""

    /** 站内网页只认名单里的来源；没放行的路由去掉；同一块里别的条目不受影响（BR-TEXT-30）。 */
    @Test fun listedWebPagesStayAndUnreleasedOnesGo() {
        val topic = "https://h5.example.test/topic"
        val card =
            read(
                banner(
                    web(topic),
                    web("https://other.example.test/topic"),
                    web("http://h5.example.test/topic"),
                    """{"route":"HotRankList"}""",
                    """{"route":"Messages"}""",
                ),
            ) as HomeCard.Banner
        assertEquals(listOf("WebPage", "Messages"), card.items.map { it.action.route })
        assertEquals(
            "\"$topic\"",
            card.items
                .first()
                .action.routeParams["url"]
                .toString(),
        )
        assertNotNull((read(scroll(more = web(topic))) as HomeCard.ProductScroll).moreAction)
        assertNull((read(scroll(more = web("https://other.example.test/"))) as HomeCard.ProductScroll).moreAction)
    }

    @Test fun removedItemsLeaveAReason() {
        val help = """{"route":"Help"}"""
        assertEquals(emptyList<HomeDropped>(), page(banner(help)).dropped)
        val expected = listOf(HomeDropped("search_top", "banner", 1, HomeDropReason.BAD_ACTION))
        assertEquals("少了一条", expected, page(banner(help, """{"route":"Wallet"}""")).dropped)
        assertEquals("一条不剩也要记", expected, page(banner("""{"route":"Wallet"}""")).dropped)
        assertEquals(
            "【更多】去不了也要记",
            listOf(HomeDropped("search_top", "product_scroll", 1, HomeDropReason.BAD_ACTION)),
            page(scroll(more = """{"route":"Wallet"}""")).dropped,
        )
    }

    @Test fun onlyTheNamedSlotOfTheSearchPageCounts() {
        val help = banner("""{"route":"Help"}""")
        assertNotNull(read(help))
        assertNull("首页的内容不能串到搜索页", read(help, pageKey = "home"))
        assertNull(read(banner("""{"route":"Help"}""", id = "other")))
        assertNull("配了两个位置视为配错", read("$help,$help"))
        assertNull(read(""))
    }

    @Test fun productsComeOnlyFromAConfiguredPool() {
        assertNotNull(read(scroll()))
        assertNull(read(scroll(kind = "union_material")))
        assertNull(read(scroll(pool = "\"\"")))
        assertNull(read(scroll(pool = "7")))
        assertNull("「更多」不能通往别处", (read(scroll(more = """{"route":"Wallet"}""")) as HomeCard.ProductScroll).moreAction)
    }

    @Test fun itemsOutsideTheirTimeAreRemovedAndTheSlotEndsAtTheFirstDeadline() {
        val placement = checkNotNull(active("""{},{"end_at":"$PAST"},{"start_at":"$SOON"},{"end_at":"$SOON"}"""))
        val items =
            placement.raw
                .getValue("sections")
                .jsonArray
                .single()
                .jsonObject
                .getValue("data_source")
                .jsonObject
                .getValue("items")
                .jsonArray
        assertEquals(2, items.size)
        assertEquals("第一张到期时整块撤下", NOW + 5_000, placement.end)
        assertEquals("没写截止就按页面有效期", NOW + 60_000, checkNotNull(active("{}")).end)
    }

    /** 后台下发的排期按北京时间写（带 +08:00），要和 Z 结尾的写法算出同一个时刻。旧系统上的差别构建机复现不了，这里只锁结果。 */
    @Test fun timesWrittenWithABeijingOffsetAreRead() {
        val placement = checkNotNull(active("""{"start_at":"1970-01-01T08:00:01+08:00","end_at":"1970-01-01T08:16:45+08:00"}"""))
        assertEquals(NOW + 5_000, placement.end)
        assertEquals(0, itemCount("""{"end_at":"1970-01-01T08:00:01+08:00"}"""))
        assertEquals(0, itemCount("""{"start_at":"1970-01-01T08:16:45+08:00"}"""))
    }

    @Test fun unreadableTimesNeverShow() {
        assertNull(active("{}", ttl = "0"))
        assertNull(active("{}", ttl = "\"60\""))
        assertNull(active("{}", section = ""","end_at":"$PAST""""))
        assertNull(active("{}", section = ""","start_at":"明天""""))
        assertEquals(0, itemCount("""{"end_at":"随时"}"""))
    }

    private fun active(
        items: String,
        ttl: String = "60",
        section: String = "",
    ) = activePlacement(
        Json.parseToJsonElement("""{"ttl_sec":$ttl,"sections":[{"data_source":{"items":[$items]}$section}]}""").jsonObject,
        NOW,
    )

    private fun itemCount(items: String) =
        checkNotNull(active(items))
            .raw
            .getValue("sections")
            .jsonArray
            .single()
            .jsonObject
            .getValue("data_source")
            .jsonObject
            .getValue("items")
            .jsonArray
            .size

    private companion object {
        const val VERSION = "1.10.0"
        const val NOW = 1_000_000L
        const val PAST = "1970-01-01T00:00:01Z"
        const val SOON = "1970-01-01T00:16:45Z"
    }
}
