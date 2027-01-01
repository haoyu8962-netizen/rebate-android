package com.couli.core.me

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「更多服务」的下发内容（BR-TEXT-28 / 29 / 30）：只认约定的位置、放行的 App 内去处、排期内的条目；配错的一条丢一条，整块配错就不显示。 */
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
            action("Search", """{"q":"牛奶","sort":"price"}"""),
            action("Search", """{"platform":"nowhere"}"""),
            """{"title":"公告",$icon,"action":{"route":"Help","url":"https://example.test"}}""",
        ).forEach { assertTrue(it, read(page(it)).isEmpty()) }
    }

    private fun go(
        title: String,
        route: String,
        params: String = "{}",
    ) = """{"title":"$title",$icon,"action":{"route":"$route","params":$params}}"""

    /** 参数按路由表校验（BR-TEXT-30），不再只认文章编号。 */
    @Test fun parametersFollowTheRouteTable() {
        val shown = read(page(go("搜牛奶", "Search", """{"q":"牛奶"}"""), go("消息", "Messages")), routes = setOf("Search", "Messages"))
        assertEquals(listOf("Search", "Messages"), shown.map { it.route })
        assertEquals(JsonObject(mapOf("q" to JsonPrimitive("牛奶"))), shown.first().params)
    }

    /** 本端放行的路由再多，核心入口、授权入口、外链和只能从链接进的路由也不能由后台放进来。 */
    @Test fun coreEntriesStayOutEvenWhenThisAppCanOpenThem() {
        val refused =
            listOf(
                "OrderList" to "{}",
                "OrderDetail" to """{"order_id":"o1"}""",
                "FindOrder" to "{}",
                "Wallet" to "{}",
                "Earnings" to "{}",
                "Ledger" to "{}",
                "Withdraw" to "{}",
                "WithdrawRecords" to "{}",
                "PayoutAccount" to "{}",
                "RealName" to "{}",
                "Reverify" to "{}",
                "ShareHub" to "{}",
                "InviteShare" to "{}",
                "Settings" to "{}",
                "PrivacyCenter" to "{}",
                "DeleteAccount" to "{}",
                "DataCopy" to "{}",
                "AuthManage" to "{}",
                "Agreement" to "{}",
                "LaborAgreement" to "{}",
                "AuthSheet" to """{"platform":"taobao"}""",
                "ExternalPage" to """{"url":"https://example.test/"}""",
                "InviteLink" to """{"code":"K7M3QX"}""",
            )
        refused.forEach { (route, params) ->
            assertTrue(route, read(page(go("入口", route, params)), routes = refused.map { it.first }.toSet()).isEmpty())
        }
    }

    /** 补填邀请码只由固定推广组按服务端给的资格显示（BR-INV-07、BR-TEXT-28），后台不能另放一个入口。 */
    @Test fun theInviteBackfillPageCannotBeConfigured() {
        val routes = setOf("InviteBackfill", "Help")
        listOf("{}", """{"source":"me"}""").forEach { params ->
            val shown = read(page(go("补填", "InviteBackfill", params), item("帮助")), routes = routes)
            assertEquals(params, listOf("帮助"), shown.map { it.title })
            val target = Json.parseToJsonElement(params).jsonObject
            assertFalse("点击时同样不放行 $params", MoreServices.opens("InviteBackfill", target, routes) { true })
        }
    }

    /** 去处 [route] 配进「更多服务」之后：显示不显示、点了放不放行。本端放行了它和「帮助」。 */
    private fun configured(
        route: String,
        params: String,
    ): Pair<Boolean, Boolean> {
        val routes = setOf(route, "Help")
        val json = Json.parseToJsonElement(page(go("入口", route, params), item("帮助")))
        val shown = MoreServices.read(json, routes, "1.10.0", NOW, webAllowed = { true }).map { it.title }
        val opens = MoreServices.opens(route, Json.parseToJsonElement(params).jsonObject, routes) { true }
        return ("入口" in shown) to opens
    }

    /**
     * BR-TEXT-28「不可配清单」：「推广与邀请」一组由客户端固定，不只入口页，组里的分享商品、邀请的好友、等级也一样；
     * 封禁说明只由系统判断出现，申诉从它和订单里进。本端放行了也不显示，点击同样不放行。
     */
    @Test fun theInvitationGroupAndTheAccountRiskPagesCannotBeConfigured() {
        listOf(
            "ProductShare" to """{"platform":"taobao","product_key":"taobao:1"}""",
            "InvitedFriends" to "{}",
            "LevelUpgrade" to "{}",
            "RiskNotice" to "{}",
            "Appeal" to "{}",
            "Appeal" to """{"order_id":"o1"}""",
        ).map { (route, params) -> "$route $params" to configured(route, params) }
            .filter { (_, result) -> result != (false to false) }
            .let { assertEquals("（显示, 放行）都应为 false", emptyList<Any>(), it) }
    }

    /** 已在清单里的去处，点击时和显示时是同一个判断。 */
    @Test fun aCoreEntryNeitherShowsNorOpens() {
        listOf(
            "OrderList" to "{}",
            "OrderDetail" to """{"order_id":"o1"}""",
            "FindOrder" to "{}",
            "Wallet" to "{}",
            "Earnings" to "{}",
            "Ledger" to "{}",
            "Withdraw" to "{}",
            "WithdrawRecords" to "{}",
            "PayoutAccount" to "{}",
            "RealName" to "{}",
            "Reverify" to "{}",
            "ShareHub" to "{}",
            "InviteShare" to "{}",
            "InviteBackfill" to "{}",
            "Settings" to "{}",
            "PrivacyCenter" to "{}",
            "DeleteAccount" to "{}",
            "DataCopy" to "{}",
            "AuthManage" to "{}",
            "AuthSheet" to """{"platform":"taobao"}""",
            "Agreement" to """{"type":"privacy"}""",
            "LaborAgreement" to "{}",
            "AgentConsent" to "{}",
            "ForceUpdate" to "{}",
            "BasicMode" to "{}",
            "Login" to "{}",
            "BindPhone" to "{}",
            "ExternalPage" to """{"url":"https://example.test/"}""",
        ).forEach { (route, params) -> assertEquals(route, false to false, configured(route, params)) }
    }

    /** 不在清单里的普通去处照旧能配（BR-TEXT-28 的例子就是跳 Help 的一篇文章）。 */
    @Test fun ordinaryPagesCanStillBeConfigured() {
        listOf(
            "Help" to """{"article_id":"h-1"}""",
            "WebPage" to """{"url":"https://h5.example.test/topic"}""",
            "Rules" to "{}",
            "Notice" to "{}",
            "Notice" to """{"article_id":"n-1"}""",
            "About" to "{}",
            "Messages" to "{}",
            "Search" to """{"q":"牛奶"}""",
            "HotRankList" to "{}",
            "ProductDetail" to """{"platform":"taobao","product_key":"taobao:1"}""",
            "Favorites" to "{}",
            "AgentChat" to "{}",
        ).forEach { (route, params) -> assertEquals("$route $params", true to true, configured(route, params)) }
    }

    @Test fun webPagesNeedATrustedAddress() {
        val trusted = go("双十一", "WebPage", """{"url":"https://h5.example.test/topic"}""")
        val other = go("别处", "WebPage", """{"url":"https://other.example.test/topic"}""")
        val plain = go("明文", "WebPage", """{"url":"http://h5.example.test/topic"}""")
        val json = Json.parseToJsonElement(page(trusted, other, plain, go("没地址", "WebPage")))
        val shown =
            MoreServices.read(json, setOf("WebPage"), "1.0.0", NOW, webAllowed = { it["url"].toString().contains("//h5.example.test/") })
        assertEquals(listOf("双十一"), shown.map { it.title })
        assertTrue("没有可信来源时一个也不给", MoreServices.read(json, setOf("WebPage"), "1.0.0", NOW).isEmpty())
    }

    /** 坏的一格只影响自己，并报出页面版本和原因；排期没到的不算坏。 */
    @Test fun aBadEntryIsReportedAndTheRestStay() {
        val dropped = mutableListOf<Pair<Int, String>>()
        val json =
            page(
                item("热销榜", "HotRankList"),
                item("帮助", "Help"),
                item("一二三四五六七"),
                item("以后", "Rules", ""","start_at":"$SOON""""),
            )
        val shown =
            MoreServices.read(Json.parseToJsonElement(json), setOf("Help", "Rules"), "1.0.0", NOW) { version, reason ->
                dropped += version to reason
            }
        assertEquals(listOf("帮助"), shown.map { it.title })
        assertEquals(listOf(3 to "bad_action", 3 to "bad_value"), dropped)
    }

    @Test fun theIconComesWithItsDigest() =
        assertEquals(MoreServiceIcon("https://img.example.test/$hash.png", hash), read(page(item())).single().icon)

    private fun badge(json: String) = read(page(item(extra = ""","badge":$json"""))).single().badge

    @Test fun aBadgeIsADotOrAtMostTwoCharacters() {
        assertEquals(MoreServiceBadge(null, null), badge("""{"kind":"dot"}"""))
        assertEquals(MoreServiceBadge("热卖", SOON_MS), badge("""{"kind":"text","text":"热卖","expire_at":"$SOON"}"""))
        listOf(
            """{"kind":"none"}""",
            """{"kind":"text","text":"限时卖"}""",
            """{"kind":"text"}""",
            """{"kind":"text","text":" "}""",
            """{"kind":"dot","text":"新"}""",
            """{"kind":"number","text":"9"}""",
            """{"kind":"dot","expire_at":"明天"}""",
            """{"kind":"dot","expire_at":"$PAST"}""",
            """"新"""",
        ).forEach { assertEquals("格子还在，只是没有徽标：$it", null, badge(it)) }
    }

    /** 数字只来自业务数据，运营位里不能填（BR-TEXT-29 细则）；带数字的短语不是数字徽标。 */
    @Test fun aBadgeThatIsOnlyANumberIsNotShown() {
        listOf("9", "99", "0", "９", "９９", "9９").forEach { assertNull("格子还在，只是没有徽标：$it", badge("""{"kind":"text","text":"$it"}""")) }
        listOf("新", "5折", "热1").forEach { assertEquals(MoreServiceBadge(it, null), badge("""{"kind":"text","text":"$it"}""")) }
    }

    @Test fun anExpiredBadgeLeavesTheEntry() {
        val service = read(page(item(extra = ""","badge":{"kind":"text","text":"新","expire_at":"$SOON"}"""))).single()
        assertEquals("徽标先到期", SOON_MS, service.nextChangeAt)
        assertEquals(listOf(service), MoreServices.active(listOf(service), SOON_MS - 1))
        assertEquals(listOf(service.copy(badge = null)), MoreServices.active(listOf(service), SOON_MS))
        assertEquals(emptyList<MoreService>(), MoreServices.active(listOf(service), service.expiresAt))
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
