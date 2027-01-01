package com.couli.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对话里的本机查返利结果块（BR-ID-16、BR-AI-15 细则）：位置、清空、重试、旧按钮失效、购买结果回写，以及和 AI 请求互不相干。 */
class AgentClipsTest {
    private val kit = AgentTestKit()

    private fun card(
        link: String = LINK,
        price: Int = 2990,
    ) = JsonObject(
        mapOf(
            "card_id" to JsonPrimitive("server-card"),
            "title" to JsonPrimitive(TITLE),
            "link_id" to JsonPrimitive(link),
            "price_fen" to JsonPrimitive(price),
            "quoted_at" to JsonPrimitive("2026-12-31T10:00:00+08:00"),
            "age_sec" to JsonPrimitive(600),
        ),
    )

    private fun AgentController.show(
        vararg items: AgentClipItem,
        count: Int = items.size,
    ): Long = checkNotNull(beginClip()).also { showClip(it, items.toList(), count, manual = true) }

    private fun AgentController.order(): List<String> =
        snapshot.value.feed.map { if (it is AgentFeedItem.Turn) it.turn.userText.orEmpty() else "clip" }

    @Test
    fun theBlockShowsLoadingFirstAndThenTheResultInPlace() {
        val c = kit.controller()
        val id = checkNotNull(c.beginClip())
        val loading =
            c.snapshot.value.clips
                .single()
        assertTrue(loading.loading && loading.items.isEmpty())
        assertEquals("你复制的商品", loading.title)
        c.showClip(id, listOf(AgentClipItem(product = card())), count = 1, manual = true)
        val shown =
            c.snapshot.value.clips
                .single()
        assertEquals(id, shown.id)
        assertFalse(shown.loading)
        assertEquals("你复制的商品", shown.title)
        assertEquals("没有可以查的内容时不留空块", 1, c.snapshot.value.feed.size)
    }

    @Test
    fun severalProductsUseTheCountAndNameEachLine() {
        val c = kit.controller()
        c.show(AgentClipItem(product = card()), AgentClipItem(title = TITLE, text = "商品已下架"), count = 3)
        val clip =
            c.snapshot.value.clips
                .single()
        assertEquals("你复制的 3 件商品", clip.title)
        assertEquals(TITLE, clip.items[1].title)
        c.show(AgentClipItem(title = TITLE, text = "商品已下架"))
        assertNull(
            "只有一件时来源行已经说清，不重复商品名",
            c.snapshot.value.clips
                .last()
                .items
                .single()
                .title,
        )
    }

    @Test
    fun blocksKeepTheirPlaceBetweenMessages() {
        val c = kit.controller()
        c.show(AgentClipItem(text = "一"))
        assertTrue(c.send(c.snapshot.value.page, FIRST))
        c.show(AgentClipItem(text = "二"))
        assertEquals(listOf("clip", FIRST, "clip"), c.order())
    }

    @Test
    fun aNewConversationAndDisposalClearTheBlocks() {
        val c = kit.controller()
        val loading = checkNotNull(c.beginClip())
        c.newChat(c.snapshot.value.page)
        assertTrue(
            c.snapshot.value.feed
                .isEmpty(),
        )
        c.showClip(loading, listOf(AgentClipItem(product = card())), count = 1, manual = true)
        assertTrue(
            "上一段对话的结果不进新对话",
            c.snapshot.value.feed
                .isEmpty(),
        )
        c.show(AgentClipItem(product = card()))
        c.dispose()
        assertTrue(
            c.snapshot.value.clips
                .isEmpty(),
        )
        assertNull(c.beginClip())
    }

    @Test
    fun cancellingRemovesAFirstLookupButRestoresTheLineOnARetry() {
        val c = kit.controller()
        c.cancelClip(checkNotNull(c.beginClip()))
        assertTrue(
            c.snapshot.value.clips
                .isEmpty(),
        )
        val id = c.show(AgentClipItem(text = "网络不可用", action = AgentClipAction.RETRY))
        assertTrue(c.resumeClip(id))
        assertFalse("在途时不再开始第二次", c.resumeClip(id))
        assertTrue(
            c.snapshot.value.clips
                .single()
                .loading,
        )
        c.cancelClip(id)
        assertEquals(
            "网络不可用",
            c.snapshot.value.clips
                .single()
                .items
                .single()
                .text,
        )
    }

    @Test
    fun aButtonRenderedBeforeTheRetryNoLongerActs() {
        val c = kit.controller()
        var acts = 0
        var opened: JsonObject? = null
        val id = c.show(AgentClipItem(text = "网络不可用", action = AgentClipAction.RETRY, act = { acts += 1 }))
        val old =
            checkNotNull(
                c.snapshot.value.clips
                    .single()
                    .items
                    .single()
                    .act,
            )
        c.clipAction(old)
        assertEquals(1, acts)
        c.resumeClip(id)
        c.clipAction(old)
        c.showClip(id, listOf(AgentClipItem(product = card(), open = { opened = it })), count = 1, manual = true)
        c.clipAction(old)
        assertEquals("换了内容的块不认旧按钮", 1, acts)
        val tap =
            checkNotNull(
                c.snapshot.value.clips
                    .single()
                    .items
                    .single()
                    .open,
            )
        c.setVisible(false)
        c.openClip(tap)
        assertNull("离开页面后不打开", opened)
        c.setVisible(true)
        c.openClip(tap)
        assertEquals("交出去的是原卡，不带本机编号", card(), opened)
    }

    @Test
    fun aCardThatCannotBeOpenedHasNoTicket() {
        val c = kit.controller()
        c.show(AgentClipItem(product = card()))
        assertNull(
            c.snapshot.value.clips
                .single()
                .items
                .single()
                .open,
        )
    }

    @Test
    fun identicalServerCardIdsStayApartWhenBuyingAndUpdating() {
        val c = kit.controller()
        c.show(AgentClipItem(product = card()))
        c.show(AgentClipItem(product = card()))

        fun product(index: Int) =
            checkNotNull(
                c.snapshot.value.clips[index]
                    .items
                    .single()
                    .product,
            )
        val buy = checkNotNull(product(1).buy)
        c.buy(buy)
        val ref = kit.buys.single().second
        assertEquals(LINK, ref.linkId)
        assertNotEquals(product(0).buy?.ref, ref)
        c.updateProduct(ref) {
            JsonObject(it + mapOf("price_fen" to JsonPrimitive(1990), "quoted_at" to JsonPrimitive("2026-12-31T10:05:00+08:00")))
        }
        assertEquals(JsonPrimitive(2990), product(0).json["price_fen"])
        assertEquals(JsonPrimitive(1990), product(1).json["price_fen"])
        assertNull("换了新报价，旧的取价时间不留着", product(1).json["age_sec"])
        c.newChat(c.snapshot.value.page)
        c.buy(buy)
        assertEquals("旧对话的购买按钮失效", 1, kit.buys.size)
    }

    private fun AgentController.only(index: Int = 0): AgentProductView =
        checkNotNull(
            snapshot.value.clips
                .single()
                .items[index]
                .product,
        )

    /** 重试换掉整块之后，之前那次购买的结果（改价、下架）不写进来；同一个 link_id 重新查出来的也算换过。 */
    @Test
    fun aPurchaseFromBeforeTheRetryDoesNotTouchTheNewCards() {
        for (link in listOf(LINK, OTHER_LINK)) {
            val c = kit.controller()
            val id = c.show(AgentClipItem(product = card()), AgentClipItem(text = "网络不可用", action = AgentClipAction.RETRY))
            val old = checkNotNull(c.only().buy)
            assertTrue(c.resumeClip(id))
            c.updateProduct(old.ref) { it + ("price_fen" to JsonPrimitive(1)) }
            c.showClip(id, listOf(AgentClipItem(product = card(link, price = 3190))), count = 2, manual = true)
            val shown = c.only().json
            c.updateProduct(old.ref) { it + ("price_fen" to JsonPrimitive(1990)) }
            c.updateProduct(old.ref) { it + ("availability" to JsonPrimitive("off_shelf")) }
            assertEquals(link, shown, c.only().json)
            val before = kit.buys.size
            c.buy(old)
            assertEquals("换掉之前的购买按钮失效", before, kit.buys.size)
            c.buy(checkNotNull(c.only().buy))
            assertEquals(before + 1, kit.buys.size)
        }
    }

    /** 同一次购买会写几次：第一次换了 link_id，后面的照常写到这张卡上。 */
    @Test
    fun aPurchaseKeepsWritingToItsOwnCardAfterTheLinkWasReplaced() {
        val c = kit.controller()
        c.show(AgentClipItem(product = card()))
        val ref = checkNotNull(c.only().buy).ref
        c.updateProduct(ref) { it + ("link_id" to JsonPrimitive(OTHER_LINK)) }
        c.updateProduct(ref) { it + ("price_fen" to JsonPrimitive(1990)) }
        assertEquals(JsonPrimitive(1990), c.only().json["price_fen"])
        assertEquals(OTHER_LINK, c.only().buy?.linkId)
    }

    /** 重试没有结果就取消：还是原来那张卡，在途的购买结果照常写上去。 */
    @Test
    fun aCancelledRetryBringsBackTheSameCard() {
        val c = kit.controller()
        val id = c.show(AgentClipItem(product = card()))
        val buy = checkNotNull(c.only().buy)
        c.resumeClip(id)
        c.cancelClip(id)
        assertEquals(buy.ref, c.only().buy?.ref)
        c.updateProduct(buy.ref) { it + ("price_fen" to JsonPrimitive(1990)) }
        assertEquals(JsonPrimitive(1990), c.only().json["price_fen"])
    }

    private operator fun JsonObject.plus(field: Pair<String, JsonPrimitive>) = JsonObject(toMap() + field)

    @Test
    fun theCardsCarryNoCommissionNotice() {
        val c = kit.controller()
        c.show(AgentClipItem(product = card()))
        val clip =
            c.snapshot.value.clips
                .single()
        assertFalse(AgentDisclaimers.COMMISSION in clip.footerKeys)
        assertFalse(AgentDisclaimers.COMMISSION in checkNotNull(clip.items.single().product).infoKeys)
    }

    @Test
    fun nothingFromTheBlockIsSentToTheAi() {
        val c = kit.controller()
        c.show(AgentClipItem(product = card()))
        assertTrue(c.send(c.snapshot.value.page, FIRST))
        val body =
            kit.port.streams
                .single()
                .bodyJson
                .toString()
        assertTrue(FIRST in body)
        assertFalse(TITLE in body || LINK in body)
    }

    @Test
    fun pasteStopsOnlyForTheReasonsThatAreNotTheDailyQuota() {
        val c = kit.controller()
        val s = c.snapshot.value
        assertTrue(s.canPaste)
        assertTrue(s.copy(quotaExhausted = true).let { it.canPaste && !it.canCompose })
        val stopped =
            listOf(
                s.copy(sending = true),
                s.copy(limited = true),
                s.copy(readOnly = true),
                s.copy(consentGate = AgentConsentGate.AWAITING),
                s.copy(phase = AgentPhase.UNAVAILABLE),
            )
        assertEquals(stopped.map { false to false }, stopped.map { it.canPaste to it.canCompose })
    }

    @Test
    fun aPageThatCannotShowResultsDoesNotAcceptThem() {
        assertFalse(kit.controller(contract = null).acceptsClip())
        assertFalse("还没取到会话", kit.controller(visible = false).acceptsClip())
        val c = kit.controller()
        assertTrue(c.acceptsClip())
        assertNotNull(c.beginClip())
        c.dispose()
        assertFalse(c.acceptsClip())
    }

    private companion object {
        const val TITLE = "儿童保温杯"
        const val LINK = "0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a70"
        const val OTHER_LINK = "0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a71"
        const val FIRST = "帮我找纯牛奶"
    }
}
