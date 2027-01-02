package com.couli.core.bridge

import com.couli.core.clientcore.BundledConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 包里自带的链接规则（BR-ATTR-29 细则「平台链接形态表」、规划/03 §5.1）：没有下发的表可用时，第三方页里去哪儿全靠它。
 * 网址取各平台公开的页面形态；期望只按规则写，不从规则表反推。
 */
class BundledLinkRulesTest {
    private val policy = ExternalNavPolicy(Json.parseToJsonElement(BundledConfig.dataJson).jsonObject.child("link_patterns"))

    private fun action(
        url: String,
        frame: Frame = Frame.MAIN,
        delivered: JsonObject? = null,
    ): String = policy.decide(url, frame != Frame.SUBFRAME, frame == Frame.NEW_WINDOW, delivered).actionRaw

    private fun assertAll(
        expected: String,
        urls: Collection<String>,
        frame: Frame = Frame.MAIN,
        delivered: JsonObject? = null,
    ) = assertEquals(urls.associateWith { expected }, urls.associateWith { action(it, frame, delivered) })

    @Test
    fun ordinaryWebPagesOpenInEveryKindOfFrame() = Frame.entries.forEach { assertAll(ExternalNavAction.LOAD, ORDINARY, it) }

    @Test
    fun productLinksOfEveryPlatformGoToTheNativeProductPage() {
        listOf(Frame.MAIN, Frame.NEW_WINDOW).forEach { assertAll(ExternalNavAction.TO_NATIVE_PRODUCT, PRODUCTS.keys, it) }
        val platforms = PRODUCTS.keys.associateWith { policy.decide(it, true, false, null).match?.platform }
        assertEquals("认出的平台", PRODUCTS, platforms)
    }

    @Test
    fun productPagesInsideAFrameAreOnlyBlocked() = assertAll(ExternalNavAction.BLOCK, PRODUCTS.keys, Frame.SUBFRAME)

    @Test
    fun otherPlatformPagesAndUnionRedirectsAreBlockedInEveryKindOfFrame() =
        Frame.entries.forEach { assertAll(ExternalNavAction.BLOCK, PLATFORM_PAGES + UNION_REDIRECTS, it) }

    @Test
    fun anythingThatIsNotHttpsIsCancelledInEveryKindOfFrame() =
        Frame.entries.forEach { assertAll(ExternalNavAction.CANCEL_REPORT, NOT_HTTPS, it) }

    /** promo 一类不参与容器里的判定，只管能不能交给系统浏览器。 */
    @Test
    fun onlyAddressesOutsideEveryCategoryMayGoToTheSystemBrowser() {
        assertAll(ExternalNavAction.LOAD, SHARE_SHORT_LINKS)
        val platform = PRODUCTS.keys + PLATFORM_PAGES + UNION_REDIRECTS + SHARE_SHORT_LINKS
        val expected = ORDINARY.associateWith { true } + platform.associateWith { false }
        assertEquals(expected, expected.mapValues { policy.canOpenInBrowser(it.key, null) })
    }

    @Test
    fun aBrokenOrEmptyDeliveredTableLeavesTheBundledOneInCharge() {
        for (delivered in listOf(EMPTY, BROKEN)) {
            assertAll(ExternalNavAction.LOAD, ORDINARY + DELIVERED_ONLY, delivered = delivered)
            assertAll(ExternalNavAction.TO_NATIVE_PRODUCT, PRODUCTS.keys, delivered = delivered)
            assertAll(ExternalNavAction.BLOCK, PLATFORM_PAGES, delivered = delivered)
        }
    }

    /** 下发的表有效时包内表完全不起作用，不逐条合并。 */
    @Test
    fun aValidDeliveredTableReplacesTheBundledOneEntirely() {
        assertAll(ExternalNavAction.BLOCK, listOf(DELIVERED_ONLY), delivered = VALID)
        assertAll(ExternalNavAction.LOAD, PRODUCTS.keys + PLATFORM_PAGES, delivered = VALID)
        assertEquals(true, policy.canOpenInBrowser(PLATFORM_PAGES.first(), VALID))
        assertEquals("只有下发的那一条", 1, policy.ruleCount(VALID))
    }

    private enum class Frame { MAIN, NEW_WINDOW, SUBFRAME }

    private companion object {
        /** 后几个只是长得像平台域名。 */
        val ORDINARY =
            listOf(
                "https://www.example.com/",
                "https://news.example.com/2027/01/a.html?from=app#top",
                "https://taobao.com.example.com/item.htm?id=1",
                "https://nottaobao.example/item.htm",
                "https://www.example.com/item.jd.com/1.html",
            )

        val PRODUCTS =
            mapOf(
                "https://item.taobao.com/item.htm?id=1" to "taobao",
                "https://h5.m.taobao.com/awp/core/detail.htm?id=1" to "taobao",
                "https://detail.tmall.com/item.htm?id=1" to "taobao",
                "https://detail.m.tmall.com/item.htm?id=1" to "taobao",
                "https://item.jd.com/100012043978.html" to "jd",
                "https://item.m.jd.com/product/100012043978.html" to "jd",
                "https://mobile.yangkeduo.com/goods.html?goods_id=1" to "pdd",
                "https://ITEM.taobao.com.:443/a/../item.htm?id=1" to "taobao",
            )

        val PLATFORM_PAGES =
            listOf(
                "https://www.taobao.com/",
                "https://s.taobao.com/search?q=1",
                "https://cart.tmall.com/cart.htm",
                "https://www.jd.com/",
                "https://cart.jd.com/",
                "https://www.pinduoduo.com/",
                "https://mobile.yangkeduo.com/",
                "https://item.jd.com/",
            )

        val UNION_REDIRECTS =
            listOf(
                "https://s.click.taobao.com/t?e=1",
                "https://uland.taobao.com/coupon/edetail?e=1",
                "https://u.jd.com/abc123",
                "https://union-click.jd.com/jdc?e=1",
                "https://p.pinduoduo.com/abc123",
            )

        val SHARE_SHORT_LINKS = listOf("https://m.tb.cn/h.abc123", "https://e.tb.cn/h.abc123", "https://3.cn/abc123")

        val NOT_HTTPS =
            listOf(
                "http://www.example.com/",
                "http://item.taobao.com/item.htm?id=1",
                "taobao://item.taobao.com/item.htm?id=1",
                "openapp.jdmobile://virtual",
                "intent://item.taobao.com/#Intent;scheme=taobao;end",
                "market://details?id=com.example",
                "https://item.taobao.com@www.example.com/",
            )

        const val DELIVERED_ONLY = "https://www.delivered.test/page"

        fun table(rules: String): JsonObject = Json.parseToJsonElement("""{"version":"delivered","rules":[$rules]}""").jsonObject

        const val GOOD_RULE = """{"platform":"jd","category":"union_host","hosts":["delivered.test"],"path_patterns":[]}"""

        val EMPTY = table("")
        val VALID = table(GOOD_RULE)
        val BROKEN =
            table("""$GOOD_RULE,{"platform":"jd","category":"product","hosts":["https://item.delivered.test"],"path_patterns":["/*"]}""")
    }
}
