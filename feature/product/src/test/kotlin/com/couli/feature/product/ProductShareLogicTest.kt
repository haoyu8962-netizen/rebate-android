package com.couli.feature.product

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * APP-13s F3 / F5 的纯规则：选择与分享序号（勾选先后、取消后前移、全选按网格顺序补）、物料解析、文案拼接（口令 / 链接与口径句固定在末尾）、
 * 编辑与「会重新生成文案」确认（取消保留原编辑与勾选）。
 */
class ProductShareLogicTest {
    @Test
    fun selectionOrderFollowsTickOrderAndShiftsForwardWhenOneIsUnticked() {
        var order = emptyList<Int>()
        order = ShareSelection.toggle(order, 2, 4)
        order = ShareSelection.toggle(order, 0, 4)
        order = ShareSelection.toggle(order, 3, 4)
        assertEquals(listOf(2, 0, 3), order)
        assertEquals(1, ShareSelection.ordinal(order, 2))
        assertEquals(2, ShareSelection.ordinal(order, 0))
        assertEquals(3, ShareSelection.ordinal(order, 3))
        // 取消第 1 个选的：后面的序号前移
        order = ShareSelection.toggle(order, 2, 4)
        assertEquals(listOf(0, 3), order)
        assertEquals(1, ShareSelection.ordinal(order, 0))
        assertEquals(2, ShareSelection.ordinal(order, 3))
        assertNull(ShareSelection.ordinal(order, 2))
        // 越界不改
        assertEquals(order, ShareSelection.toggle(order, 9, 4))
    }

    @Test
    fun selectAllAppendsTheUnselectedInGridOrderAndClearsWhenAllAreSelected() {
        val order = ShareSelection.selectAll(listOf(3, 1), 5)
        assertEquals(listOf(3, 1, 0, 2, 4), order)
        assertTrue(ShareSelection.allSelected(order, 5))
        assertEquals(emptyList<Int>(), ShareSelection.selectAll(order, 5))
        assertEquals(emptyList<Int>(), ShareSelection.selectAll(emptyList(), 0))
    }

    @Test
    fun initialSelectionIsTheFirstTileOrPosterPlusFirstImage() {
        assertEquals(listOf(0), ShareSelection.initial(2, hasPoster = false))
        assertEquals(listOf(0, 1), ShareSelection.initial(3, hasPoster = true))
        assertEquals(emptyList<Int>(), ShareSelection.initial(0, hasPoster = false))
    }

    @Test
    fun parseKeepsOnlyReturnedPartsTilesPutThePosterFirstAndBasisIsTheLastDefaultLine() {
        val m = checkNotNull(ShareMaterialsModel.parse(materials(poster = "https://img.example.test/poster.png")))
        assertEquals("link-1", m.linkId)
        assertEquals(
            listOf(SharePart.TITLE, SharePart.PRICE_LINE, SharePart.PRE_COUPON_LINE, SharePart.COUPON_LINE, SharePart.TPWD_LINE),
            m.parts.keys.toList(),
        )
        assertEquals(m.parts.keys, m.includeDefault)
        assertEquals(BASIS, m.basisLine)
        assertTrue(m.hasCoupon)
        assertEquals(listOf(true, false, false), m.tiles.map { it.poster })
        assertEquals(listOf("https://img.example.test/poster.png", IMG1, IMG2), m.tiles.map { it.url })
        assertEquals(ShareEstPromo(180, 180, "normal"), m.estPromo)
        assertNull(ShareMaterialsModel.parse(Json.parseToJsonElement("""{"link_id":"x"}""").jsonObject))
    }

    @Test
    fun fullTextJoinsTickedBodyThenLockedTokenAndTheFixedBasisLine() {
        val m = model()
        val s = ShareCopy.initial(m)
        assertEquals(m.defaultText, ShareCopy.fullText(m, s, "unused"))
        val untitled = ShareCopy.toggle(m, s, SharePart.TITLE)
        assertEquals(listOf(PRICE, PRE, COUPON, TPWD, BASIS).joinToString("\n"), ShareCopy.fullText(m, untitled, "unused"))
    }

    @Test
    fun lastTickedTokenOrLinkIsRequiredAndCannotBeUnticked() {
        val m = model(link = true)
        var s = ShareCopy.initial(m)
        // 淘宝样例默认不勾链接：口令是唯一勾着的，必选
        assertTrue(ShareCopy.required(m, s, SharePart.TPWD_LINE))
        assertEquals(s, ShareCopy.toggle(m, s, SharePart.TPWD_LINE))
        // 勾上链接后两者都能取消一个
        s = ShareCopy.toggle(m, s, SharePart.LINK_LINE)
        assertFalse(ShareCopy.required(m, s, SharePart.TPWD_LINE))
        s = ShareCopy.toggle(m, s, SharePart.TPWD_LINE)
        assertEquals(setOf(SharePart.LINK_LINE), s.ticked.filter { it.lock }.toSet())
        assertTrue(ShareCopy.required(m, s, SharePart.LINK_LINE))
        assertTrue(ShareCopy.canUse(m, s))
        assertTrue(ShareCopy.fullText(m, s, "").endsWith("$LINK\n$BASIS"))
    }

    @Test
    fun editKeepsTheTailLockedAndCommitOnlyCountsRealChanges() {
        val m = model()
        var s = ShareCopy.startEdit(m, ShareCopy.initial(m))
        assertTrue(s.editing)
        assertEquals(listOf(TITLE, PRICE, PRE, COUPON).joinToString("\n"), s.draft)
        assertFalse(ShareCopy.canUse(m, s))
        // 编辑中勾选不响应
        assertEquals(s, ShareCopy.toggle(m, s, SharePart.TITLE))
        // 原样完成不算编辑过
        assertNull(ShareCopy.commitEdit(m, s).edited)
        s = ShareCopy.commitEdit(m, ShareCopy.updateDraft(s, "早餐常备\n$TITLE"))
        assertEquals("早餐常备\n$TITLE", s.edited)
        assertEquals("早餐常备\n$TITLE\n$TPWD\n$BASIS", ShareCopy.fullText(m, s, ""))
        // 取消编辑保留原编辑结果
        val reopened = ShareCopy.startEdit(m, s)
        assertEquals(s.edited, ShareCopy.cancelEdit(ShareCopy.updateDraft(reopened, "zzz")).edited)
    }

    @Test
    fun tickAfterEditAsksFirstCancelKeepsEditAndTicksConfirmRegenerates() {
        val m = model()
        val edited = ShareCopy.commitEdit(m, ShareCopy.updateDraft(ShareCopy.startEdit(m, ShareCopy.initial(m)), "我的话"))
        val asked = ShareCopy.toggle(m, edited, SharePart.COUPON_LINE)
        assertEquals(SharePart.COUPON_LINE, asked.pendingToggle)
        assertEquals(edited.ticked, asked.ticked)
        val cancelled = ShareCopy.cancelOverwrite(asked)
        assertEquals(edited, cancelled)
        val confirmed = ShareCopy.confirmOverwrite(asked)
        assertNull(confirmed.edited)
        assertNull(confirmed.pendingToggle)
        assertFalse(SharePart.COUPON_LINE in confirmed.ticked)
        assertEquals(listOf(TITLE, PRICE, PRE, TPWD, BASIS).joinToString("\n"), ShareCopy.fullText(m, confirmed, ""))
    }

    @Test
    fun requestBodyBytesAreStableForTheSameKey() {
        val r = ShareRequest("taobao", "tb:milk", itemRef = "v1.ref", sourceLinkId = null)
        assertEquals("""{"platform":"taobao","product_key":"tb:milk","item_ref":"v1.ref"}""", r.body())
        assertEquals(r.body(), r.copy().body())
    }

    /** 分享者本人预估能赚多少只在分享页的横条上给自己看：不管勾哪几段，发给好友的文字里都没有这个数。 */
    @Test
    fun theSharersOwnEstimateNeverEntersTheSharedText() {
        val promo = Json.parseToJsonElement("""{"rebate_min_fen":7654,"rebate_max_fen":9876,"rebate_basis":"normal"}""")
        val m = checkNotNull(ShareMaterialsModel.parse(JsonObject(materials(link = true) + ("est_promo" to promo))))
        assertEquals(ShareEstPromo(7654, 9876, "normal"), m.estPromo)
        var states = listOf(ShareCopy.initial(m))
        ShareCopy.visibleParts(m).forEach { part -> states = states + states.map { ShareCopy.toggle(m, it, part) } }
        assertTrue(states.toSet().size > 2)
        states.forEach { state ->
            val text = ShareCopy.fullText(m, state, "")
            listOf("76.54", "98.76", "7654", "9876").forEach { assertFalse("$it 出现在：$text", it in text) }
        }
    }

    companion object {
        const val TITLE = "全脂纯牛奶 250ml"
        const val PRICE = "券后 ¥46.78 · 12-01 取价"
        const val PRE = "券前价 ¥56.78"
        const val COUPON = "券面额 ¥10"
        const val TPWD = "复制 ￥ABC￥ 打开淘宝"
        const val LINK = "下单链接 https://s.click.example.test/t?e=1"
        const val BASIS = "券后价按单件计算，不含运费及会员价等优惠，以下单页为准"
        const val IMG1 = "https://img.example.test/share-test/share-test-1-red-circle.png"
        const val IMG2 = "https://img.example.test/share-test/share-test-2-blue-triangle.png"

        fun materials(
            poster: String? = null,
            link: Boolean = false,
            linkId: String = "link-1",
        ): JsonObject {
            val parts =
                buildList {
                    add("\"title\":\"$TITLE\"")
                    add("\"price_line\":\"$PRICE\"")
                    add("\"pre_coupon_line\":\"$PRE\"")
                    add("\"coupon_line\":\"$COUPON\"")
                    add("\"tpwd_line\":\"$TPWD\"")
                    add(if (link) "\"link_line\":\"$LINK\"" else "\"link_line\":null")
                }.joinToString(",")
            val include = "\"title\",\"price_line\",\"pre_coupon_line\",\"coupon_line\",\"tpwd_line\""
            val default = listOf(TITLE, PRICE, PRE, COUPON, TPWD, BASIS).joinToString("\\n")
            val posterJson = poster?.let { "\"$it\"" } ?: "null"
            val promo = """{"rebate_min_fen":180,"rebate_max_fen":180,"rebate_basis":"normal"}"""
            return Json
                .parseToJsonElement(
                    """{"link_id":"$linkId","share_url":"https://s.click.example.test/t?e=1",""" +
                        """"tpwd":"￥ABC￥","poster_url":$posterJson,""" +
                        """"images":[{"url":"$IMG1"},{"url":"$IMG2"}],""" +
                        """"copy":{"default_text":"$default","parts":{$parts},"include_default":[$include]},""" +
                        """"est_promo":$promo,"quoted_at":"2026-12-01T09:30:00+08:00"}""",
                ).jsonObject
        }

        fun model(link: Boolean = false): ShareMaterialsModel = checkNotNull(ShareMaterialsModel.parse(materials(link = link)))
    }
}
