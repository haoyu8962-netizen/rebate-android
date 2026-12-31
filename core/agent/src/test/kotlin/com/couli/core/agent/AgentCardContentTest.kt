package com.couli.core.agent

import com.couli.core.agent.AgentTestKit.Companion.META
import com.couli.core.agent.AgentTestKit.Companion.frameLine
import com.couli.core.agent.AgentTestKit.Companion.ok
import com.couli.core.designsystem.ProductCardMapper
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 第 4 批 AI 卡片的内容（执行层）：商品卡的标记、取价时间、口径与【换一批】，订单、登录、客服卡的标题与正文。 */
class AgentCardContentTest {
    private val kit = AgentTestKit()

    private fun envelope(
        type: String,
        data: JsonObject,
        fallback: String = "请更新后查看。",
    ) = AgentJson.obj(
        "seq" to 2,
        "card_id" to "c1",
        "type" to type,
        "schema_version" to 1,
        "data" to data,
        "fallback_text" to fallback,
    )

    private fun play(
        type: String,
        data: JsonObject,
        fallback: String = "请更新后查看。",
    ): AgentController {
        val c = kit.controller()
        check(c.send(c.snapshot.value.page, "帮我找纯牛奶"))
        kit.port.last.headers()
        kit.port.last.line(META)
        kit.port.last.line(frameLine("card", 2, envelope(type, data, fallback).toString()))
        kit.port.last.line(frameLine("done", 3, """{"finish_reason":"stop","quota_left":20}"""))
        kit.port.last.end()
        return c
    }

    private fun AgentController.card(): AgentCardView =
        snapshot.value.turns
            .last()
            .cards
            .single()

    private fun product(vararg changes: Pair<String, Any?>) = JsonObject(UnknownFieldsSamples.product() + AgentJson.obj(*changes))

    private fun playQuoted(
        agoMs: Long,
        ageSec: Int,
    ): AgentController {
        val quoted = product("quoted_at" to quotedAt(agoMs), "age_sec" to ageSec)
        return play(AgentCardType.PRODUCT_LIST, UnknownFieldsSamples.productList(listOf(quoted)))
    }

    private fun quotedAt(agoMs: Long): String =
        java.time.Instant
            .ofEpochMilli(kit.now - agoMs)
            .atOffset(java.time.ZoneOffset.ofHours(8))
            .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    @Test
    fun cachedPriceSaysWhenItWasQuotedAndTheLineGoesAwayAfterRepricing() {
        val c = playQuoted(agoMs = 300_000, ageSec = 300)
        val shown = c.card().products.single()
        assertEquals("价格更新于 ${quotedAt(300_000).substringAfter('T').take(5)}", shown.quotedNote)
        // 点购买复核换成新报价
        kit.advance(5_000)
        c.buy(shown.buy!!)
        val fresh = quotedAt(0)
        c.updateProduct(kit.buys.single().second) { JsonObject(it + ("quoted_at" to JsonPrimitive(fresh))) }
        assertNull(
            c
                .card()
                .products
                .single()
                .quotedNote,
        )
    }

    @Test
    fun aFreshPriceNeverStartsSayingItIsOldWhileThePageStaysOpen() {
        val c = playQuoted(agoMs = 3_600_000, ageSec = 10)
        assertNull(
            c
                .card()
                .products
                .single()
                .quotedNote,
        )
        kit.advance(600_000)
        kit.mask.value = true
        assertNull(
            c
                .card()
                .products
                .single()
                .quotedNote,
        )
    }

    /** 点购买复核后卡上只换了金额：说明跟着此刻显示的状态走，单卡 ⓘ 和组底同一口径。 */
    @Test
    fun disclaimersFollowTheCardAfterRepricing() {
        val guest =
            product(
                "rebate_basis" to "login_required",
                "rebate_min_fen" to JsonNull,
                "rebate_max_fen" to JsonNull,
                "est_net_price_fen" to JsonNull,
                "disclaimer_keys" to listOf("price_basis"),
            )
        val c = play(AgentCardType.PRODUCT_LIST, UnknownFieldsSamples.productList(listOf(guest)))
        assertEquals(listOf("price_basis", AgentDisclaimers.COMMISSION), c.card().footerKeys)
        c.buy(
            c
                .card()
                .products
                .single()
                .buy!!,
        )
        c.updateProduct(kit.buys.single().second) {
            JsonObject(
                it +
                    AgentJson.obj(
                        "coupon_fen" to JsonNull,
                        "rebate_basis" to JsonNull,
                        "rebate_min_fen" to 120,
                        "rebate_max_fen" to 120,
                        ProductCardMapper.PROVISIONAL_REBATE to true,
                    ),
            )
        }
        val expected = listOf("price_basis.general", "rebate_estimate", AgentDisclaimers.COMMISSION)
        assertEquals(expected, c.card().footerKeys)
        assertEquals(
            expected,
            c
                .card()
                .products
                .single()
                .infoKeys,
        )
    }

    @Test
    fun onlyRecommendedCardsOfferAnotherBatchAndDiscloseCommission() {
        val gone = product("availability" to "coupon_gone")
        val recommended = play(AgentCardType.PRODUCT_LIST, UnknownFieldsSamples.productList(listOf(gone))).card()
        assertNotNull(recommended.products.single().refresh)
        assertEquals(AgentDisclaimers.COMMISSION, recommended.footerKeys.last())

        val quote = JsonObject(UnknownFieldsSamples.rebateQuote() + ("product" to gone))
        val pasted = play(AgentCardType.REBATE_QUOTE, quote).card()
        assertNull("用户自己粘贴的商品不能换一批", pasted.products.single().refresh)
        assertEquals("券领完的说明照常", true, pasted.products.single().couponGone)
        assertEquals(listOf("price_basis", "rebate_estimate"), pasted.footerKeys)
    }

    @Test
    fun historyKeepsAllItemsOfAnOldGridCardAndNeverGuessesThePriceAge() {
        val quoted = product("quoted_at" to quotedAt(86_400_000), "age_sec" to 300)
        val items = (1..4).map { JsonObject(quoted + ("card_id" to JsonPrimitive("c1$it"))) }
        val data = JsonObject(UnknownFieldsSamples.productList(items) + ("layout" to JsonPrimitive("grid")))
        kit.port.currentReply = { ok(AgentJson.obj("session" to AgentJson.obj("session_id" to "s1"))) }
        val message =
            AgentJson.obj(
                "message_id" to "0199a3b4-5c6d-7e8f-9a0b-000000000201",
                "role" to "assistant",
                "created_at" to "2026-10-05T10:00:00+08:00",
                "text" to "",
                "cards" to JsonArray(listOf(JsonObject(envelope(AgentCardType.PRODUCT_LIST, data) - "seq"))),
                "finish_reason" to "stop",
            )
        kit.port.historyReply = { ok(AgentJson.obj("items" to JsonArray(listOf(message)), "next_cursor" to JsonNull, "expired" to false)) }
        val card = kit.controller().card()
        assertEquals(listOf("c11", "c12", "c13", "c14"), card.products.map { it.itemCardId })
        assertEquals(listOf(null, null, null, null), card.products.map { it.quotedNote })
        assertEquals("历史里的推荐卡同样披露佣金", AgentDisclaimers.COMMISSION, card.footerKeys.last())
    }

    @Test
    fun orderCardNamesThePlatformAndTheOrderButton() {
        val card = play(AgentCardType.ORDER_STATUS, UnknownFieldsSamples.orderStatus()).card()
        assertEquals("jd", card.platformCode)
        assertEquals("演示纯牛奶", card.title)
        assertEquals("平台不再另占一行", false, card.lines.contains(card.platformName))
        assertEquals("查看订单", card.order!!.text)
        assertEquals("查看订单，演示纯牛奶", card.order!!.label)
        assertEquals("OrderDetail", card.order!!.route)
    }

    @Test
    fun ordersOfOtherGoodsSaySoInsteadOfLeavingTheTitleBlank() {
        val data = JsonObject(UnknownFieldsSamples.orderStatus() + AgentJson.obj("is_other_product" to true, "title" to null))
        assertEquals("好友购买的其他商品", play(AgentCardType.ORDER_STATUS, data).card().title)
    }

    @Test
    fun loginCardForEarningsTalksAboutEarnings() {
        val earnings = AgentDraftTexts.text("agent.earnings.need_login")
        val card = play(AgentCardType.AUTH_REQUIRED, UnknownFieldsSamples.authRequired(), earnings).card()
        assertEquals(listOf(earnings), card.lines)
        assertEquals("问收益没有起草标题", "", card.title)
        assertNotNull(card.auth)

        val orders = AgentDraftTexts.text("agent.need_login")
        assertEquals("登录后查订单", play(AgentCardType.AUTH_REQUIRED, UnknownFieldsSamples.authRequired(), orders).card().title)
    }

    @Test
    fun handoffCardHasATitleAndNeverShowsAKeyName() {
        val card = play(AgentCardType.HANDOFF, AgentJson.obj("entry" to "wecom", "summary" to "agent.card.handoff.desc")).card()
        assertEquals("联系客服", card.title)
        assertEquals(listOf("打开企业微信客服"), card.lines)
    }
}
