package com.couli.core.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 点购买时买不了（BR-PRICE-14、BR-PRICE-08）：历史里的卡不改，在对话末尾追加一条提示；它只在本机，随对话清掉。 */
class AgentGoneTest {
    private val kit = AgentTestKit()

    private fun answered(): AgentController = kit.controller().also(::answer)

    private fun answer(
        c: AgentController,
        text: String = "帮我找纯牛奶",
    ) {
        check(c.send(c.snapshot.value.page, text))
        kit.port.last.headers()
        kit.port.last.fixture("normal")
        kit.port.last.end()
    }

    private fun AgentController.product(
        card: Int,
        turn: Int = 0,
    ): AgentProductView =
        snapshot.value.turns[turn]
            .cards[card]
            .products
            .first()

    private fun AgentController.refuse(
        view: AgentProductView,
        code: Int = OFF_SHELF,
        json: JsonObject = view.json,
    ): Boolean = cannotBuy(checkNotNull(view.buy).ref, json, code)

    /** 粘贴查返利得到的一张卡。 */
    private fun AgentController.paste(
        product: JsonObject = PASTED,
        prefill: String? = null,
    ): AgentProductView {
        showClip(checkNotNull(beginClip()), listOf(AgentClipItem(product = product, prefill = prefill)), count = 1, manual = true)
        return checkNotNull(
            snapshot.value.clips
                .last()
                .items
                .single()
                .product,
        )
    }

    private fun AgentController.gone(): List<AgentGoneView> = snapshot.value.gone

    private fun AgentController.cards(): List<JsonObject> =
        snapshot.value.turns
            .flatMap { it.cards }
            .flatMap { it.products }
            .map { it.json }

    private fun AgentController.order(): List<String> =
        snapshot.value.feed.map { item ->
            when (item) {
                is AgentFeedItem.Turn -> item.turn.userText
                is AgentFeedItem.Clip -> "clip"
                is AgentFeedItem.Gone -> "gone"
            }
        }

    @Test
    fun theCardInTheHistoryKeepsEveryFieldAndGetsNoNewButton() {
        val c = answered()
        val before = c.cards()
        val ref = checkNotNull(c.product(RECOMMENDED).buy).ref
        c.updateProduct(ref) { JsonObject(it + ("availability" to JsonPrimitive("off_shelf")) + ("price_fen" to JsonPrimitive(1))) }
        assertTrue(c.refuse(c.product(RECOMMENDED)))
        assertEquals(before, c.cards())
        assertNull("历史卡上不因此出【换一批】", c.product(RECOMMENDED).refresh)
        assertEquals("还能再点购买", ref, c.product(RECOMMENDED).buy?.ref)
    }

    @Test
    fun aPastedCardKeepsEveryFieldToo() {
        val c = kit.controller()
        c.showClip(checkNotNull(c.beginClip()), listOf(AgentClipItem(product = PASTED)), count = 1, manual = true)

        fun shown() =
            checkNotNull(
                c.snapshot.value.clips
                    .single()
                    .items
                    .single()
                    .product,
            )
        val before = shown().json
        c.updateProduct(checkNotNull(shown().buy).ref) { JsonObject(it + ("availability" to JsonPrimitive("off_shelf"))) }
        assertTrue(c.refuse(shown()))
        assertEquals(before, shown().json)
        assertNull("用户自己粘贴的不给【换一批】", c.gone().single().refresh)
    }

    @Test
    fun theLineSaysWhyAndWhichProduct() {
        val c = answered()
        c.refuse(c.product(RECOMMENDED))
        val gone = c.gone().single()
        assertEquals("商品已下架", gone.text)
        assertEquals("jd" to "演示纯牛奶 250ml×24 盒（样例 1）", gone.platformCode to gone.title)
        assertEquals(AgentClipAction.SEARCH_SIMILAR, gone.action)
        assertEquals("换一批", gone.refresh?.sendText)
        assertEquals(listOf("帮我找纯牛奶", "gone"), c.order())
    }

    @Test
    fun eachReasonHasItsOwnSentence() {
        val c = answered()
        val said =
            listOf(OFF_SHELF, NOT_LINKABLE, NOT_PROMOTED).map { code ->
                c.newChat(c.snapshot.value.page)
                answer(c)
                c.refuse(c.product(RECOMMENDED), code)
                c.gone().single().text
            }
        assertEquals(listOf("商品已下架", "京东这个商品暂不支持返利", "这件商品暂无返利"), said)
    }

    /** 同一条回复里，查返利的那张是用户问的商品，不是 AI 推荐的。 */
    @Test
    fun onlyRecommendedProductsOfferAnotherBatch() {
        val c = answered()
        c.refuse(c.product(QUOTED))
        assertNull(c.gone().single().refresh)
        c.refuse(c.product(RECOMMENDED))
        assertEquals(
            "换一批",
            c
                .gone()
                .last()
                .refresh
                ?.text,
        )
    }

    @Test
    fun theSameProductAtTheEndIsNotRepeatedButIsToldAgain() {
        val c = answered()
        c.refuse(c.product(RECOMMENDED))
        val first = c.gone().single()
        c.refuse(c.product(RECOMMENDED))
        assertEquals("还是同一条", first.id, c.gone().single().id)
        assertTrue("要再带到眼前", c.gone().single().told > first.told)
        c.refuse(c.product(QUOTED))
        c.refuse(c.product(RECOMMENDED))
        assertEquals("末尾已经是别的商品：再加一条", 3, c.gone().size)
    }

    /** 同一件商品既是 AI 找的又粘贴过：末尾还是一条，说的是刚点的那一张。 */
    @Test
    fun aPastedCardTappedAfterTheRecommendedOneTakesOverTheLine() {
        val c = answered()
        val recommended = c.product(RECOMMENDED)
        val pasted = c.paste(JsonObject(PASTED + SAME_AS_RECOMMENDED - "title"), prefill = "保温杯")
        c.refuse(recommended)
        val first = c.gone().single()
        c.refuse(pasted)
        val line = c.gone().single()
        assertEquals("还是同一条", first.id, line.id)
        assertTrue("再播报一次", line.told > first.told)
        assertNull("用户自己粘贴的不给【换一批】", line.refresh)
        assertEquals("" to AgentClipAction.SEARCH_BY_NAME, line.title to line.action)
        c.goneSearch(line.search)
        assertEquals("保温杯", kit.searches.single().second)
    }

    @Test
    fun aRecommendedCardTappedAfterThePastedOneTakesOverTheLine() {
        val c = answered()
        val recommended = c.product(RECOMMENDED)
        val pasted = c.paste(JsonObject(PASTED + SAME_AS_RECOMMENDED), prefill = "保温杯")
        c.refuse(pasted, NOT_PROMOTED)
        val first = c.gone().single()
        assertNull(first.refresh)
        c.refuse(recommended)
        val line = c.gone().single()
        assertEquals("还是同一条", first.id, line.id)
        assertTrue("再播报一次", line.told > first.told)
        assertEquals("换一批", line.refresh?.text)
        assertEquals("商品已下架" to "演示纯牛奶 250ml×24 盒（样例 1）", line.text to line.title)
        c.goneSearch(line.search)
        assertEquals(recommended.json to null, kit.searches.single())
    }

    /** 拼多多直链的卡没有商品键：同一个链接就是同一件。 */
    @Test
    fun withoutAProductKeyTheSameLinkIsTheSameProduct() {
        val c = kit.controller()
        val keyless = JsonObject(PASTED + ("product_key" to JsonNull) + ("platform" to JsonPrimitive("pdd")))
        val first = c.paste(keyless)
        val other = c.paste(JsonObject(keyless + ("link_id" to JsonPrimitive("link-2"))))
        c.refuse(first)
        c.refuse(first)
        assertEquals("不重复加", 1, c.gone().size)
        c.refuse(other)
        assertEquals("另一个链接是另一件", 2, c.gone().size)
    }

    @Test
    fun aLaterMessageMovesTheEndSoTheLineIsAddedAgain() {
        val c = answered()
        c.refuse(c.product(RECOMMENDED))
        answer(c, "再便宜点")
        c.refuse(c.product(RECOMMENDED))
        assertEquals(listOf("帮我找纯牛奶", "gone", "再便宜点", "gone"), c.order())
    }

    @Test
    fun linesAndPastedResultsStayInTheOrderTheyAppeared() {
        val c = answered()
        c.refuse(c.product(RECOMMENDED))
        c.showClip(checkNotNull(c.beginClip()), listOf(AgentClipItem(product = PASTED)), count = 1, manual = true)
        c.refuse(c.product(RECOMMENDED))
        assertEquals(listOf("帮我找纯牛奶", "gone", "clip", "gone"), c.order())
    }

    @Test
    fun withoutATitleTheSearchUsesTheWordFromTheSameSource() {
        val c = kit.controller()
        val untitled = JsonObject(PASTED - "title")
        c.showClip(checkNotNull(c.beginClip()), listOf(AgentClipItem(product = untitled, prefill = "保温杯")), count = 1, manual = true)
        val view =
            checkNotNull(
                c.snapshot.value.clips
                    .single()
                    .items
                    .single()
                    .product,
            )
        c.refuse(view, NOT_PROMOTED)
        assertEquals(AgentClipAction.SEARCH_BY_NAME, c.gone().single().action)
        c.goneSearch(c.gone().single().search)
        assertEquals("保温杯", kit.searches.single().second)
    }

    @Test
    fun theSearchButtonWorksOnlyOnTheVisiblePageOfThatConversation() {
        val c = answered()
        c.refuse(c.product(RECOMMENDED))
        val tap = c.gone().single().search
        c.setVisible(false)
        c.goneSearch(tap)
        assertTrue(kit.searches.isEmpty())
        c.setVisible(true)
        c.goneSearch(tap)
        assertEquals(c.product(RECOMMENDED).json, kit.searches.single().first)
        c.newChat(c.snapshot.value.page)
        c.goneSearch(tap)
        assertEquals(1, kit.searches.size)
    }

    @Test
    fun nothingIsSentUntilAnotherBatchIsAskedFor() {
        val c = answered()
        c.refuse(c.product(RECOMMENDED))
        assertEquals("提示本身不发消息，不占次数", 1, kit.port.streams.size)
        c.chip(checkNotNull(c.gone().single().refresh))
        assertEquals(2, kit.port.streams.size)
        val body =
            kit.port.last.bodyJson
                .toString()
        assertTrue(body, "换一批" in body)
        assertFalse("提示的内容不发给 AI：$body", "商品已下架" in body || "演示纯牛奶" in body)
    }

    @Test
    fun aNewConversationAndDisposalClearTheLine() {
        val c = answered()
        c.refuse(c.product(RECOMMENDED))
        c.newChat(c.snapshot.value.page)
        assertTrue(c.gone().isEmpty())
        answer(c)
        c.refuse(c.product(RECOMMENDED))
        c.dispose()
        assertTrue(c.gone().isEmpty())
    }

    @Test
    fun aCardFromAnEarlierConversationIsNotTalkedAboutInTheNewOne() {
        val c = answered()
        val old = c.product(RECOMMENDED)
        c.newChat(c.snapshot.value.page)
        assertFalse(c.refuse(old))
        assertTrue(c.gone().isEmpty())
    }

    /** 认不出是哪张卡点的（登录后续买，原来那段对话已经不在）：不当成这段对话里的商品。 */
    @Test
    fun aCardThatCannotBePlacedIsLeftToTheCaller() {
        val c = answered()
        assertFalse(c.cannotBuy(null, PASTED, OFF_SHELF))
        assertEquals(listOf("帮我找纯牛奶"), c.order())
    }

    @Test
    fun aPageThatIsNotShowingTheConversationLeavesItToTheCaller() {
        kit.port.currentReply = { AgentTestKit.fail(50001, http = 500) }
        val c = kit.controller()
        assertNotEquals(AgentPhase.READY, c.currentPhase)
        val page = c.snapshot.value.page
        val here = AgentProductRef(page.controller, page.conversation, "run", "c1", "c2", "link-1", c.cardActionEpoch)
        assertFalse(c.cannotBuy(here, PASTED, OFF_SHELF))
        assertTrue(c.gone().isEmpty())
    }

    /** 会话过期只能看：还能去搜相似的，不能再发消息。 */
    @Test
    fun aReadOnlyConversationHasNoAnotherBatch() {
        kit.port.currentReply = { AgentTestKit.ok(AgentJson.obj("session" to AgentJson.obj("session_id" to "s1"))) }
        // 历史里的卡外壳没有 seq
        val card = JsonObject(UnknownFieldsSamples.envelope(AgentCardType.PRODUCT_LIST, UnknownFieldsSamples.productList()) - "seq")
        val answer =
            AgentJson.obj(
                "message_id" to "0199a3b4-5c6d-7e8f-9a0b-000000000201",
                "role" to "assistant",
                "created_at" to "2026-10-05T10:00:00+08:00",
                "text" to "",
                "cards" to JsonArray(listOf(card)),
                "finish_reason" to "stop",
            )
        kit.port.historyReply = {
            AgentTestKit.ok(AgentJson.obj("items" to JsonArray(listOf(answer)), "next_cursor" to JsonNull, "expired" to true))
        }
        val c = kit.controller()
        assertTrue(c.snapshot.value.readOnly)
        assertTrue(c.refuse(c.product(0)))
        assertNull(c.gone().single().refresh)
        assertEquals(AgentClipAction.SEARCH_SIMILAR, c.gone().single().action)
    }

    private companion object {
        const val RECOMMENDED = 0
        const val QUOTED = 1
        const val OFF_SHELF = 30141
        const val NOT_LINKABLE = 30121
        const val NOT_PROMOTED = 30148
        val SAME_AS_RECOMMENDED = AgentJson.obj("product_key" to "jd:demo-0001", "platform" to "jd")
        val PASTED =
            JsonObject(
                mapOf(
                    "product_key" to JsonPrimitive("tb:1"),
                    "platform" to JsonPrimitive("taobao"),
                    "title" to JsonPrimitive("儿童保温杯"),
                    "link_id" to JsonPrimitive("link-1"),
                    "availability" to JsonPrimitive("ok"),
                ),
            )
    }
}
