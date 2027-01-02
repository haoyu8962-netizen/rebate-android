package com.couli.feature.product

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

    /** 【全选】只管能选的：没加载好的不选，能选的都选上了就变成【取消全选】。 */
    @Test
    fun selectAllSkipsWhatCannotBeSelected() {
        val ready = setOf(0, 2)
        assertEquals(listOf(2, 0), ShareSelection.selectAll(listOf(2), 3) { it in ready })
        assertTrue(ShareSelection.allSelected(listOf(2, 0), 3) { it in ready })
        assertEquals(emptyList<Int>(), ShareSelection.selectAll(listOf(2, 0), 3) { it in ready })
        assertFalse("一张都不能选就不算全选", ShareSelection.allSelected(emptyList(), 3) { false })
    }

    /** 收起编辑窗口：改过的草稿留着，再打开接着改；没改过就当没有编辑。 */
    @Test
    fun collapsingTheEditorKeepsOnlyAChangedDraft() {
        val materials = model()
        val start = ShareCopy.startEdit(materials, ShareCopy.initial(materials))
        assertTrue(start.editorShown)
        val untouched = ShareCopy.collapseEditor(materials, start)
        assertFalse(untouched.editing)
        assertFalse(untouched.editorShown)
        val kept = ShareCopy.collapseEditor(materials, ShareCopy.updateDraft(start, "改了一半"))
        assertEquals("改了一半", kept.draft)
        assertFalse(kept.editorShown)
        val again = ShareCopy.startEdit(materials, kept)
        assertEquals("改了一半", again.draft)
        assertTrue(again.editorShown)
        assertFalse(ShareCopy.cancelEdit(again).editing)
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

    /** 淘宝的口令固定勾选，和链接勾没勾无关；链接随时可以勾、可以取消（BR-TEXT-14 表 C share.include.*）。 */
    @Test
    fun theTaobaoTokenIsRequiredWhetherOrNotTheLinkIsTicked() {
        val m = model(link = true, platform = "taobao")
        var s = ShareCopy.initial(m)
        assertTrue(ShareCopy.required(m, s, SharePart.TPWD_LINE))
        assertEquals(s, ShareCopy.toggle(m, s, SharePart.TPWD_LINE))
        s = ShareCopy.toggle(m, s, SharePart.LINK_LINE)
        assertTrue("勾上链接后口令仍是必选", ShareCopy.required(m, s, SharePart.TPWD_LINE))
        assertEquals(s, ShareCopy.toggle(m, s, SharePart.TPWD_LINE))
        assertFalse(ShareCopy.required(m, s, SharePart.LINK_LINE))
        assertTrue(ShareCopy.canUse(m, s))
        assertTrue(ShareCopy.fullText(m, s, "").endsWith("$TPWD\n$LINK\n$BASIS"))
        s = ShareCopy.toggle(m, s, SharePart.LINK_LINE)
        assertEquals(setOf(SharePart.TPWD_LINE), s.ticked.filter { it.lock }.toSet())
    }

    /** 服务端的默认勾选漏了必选项也照样勾上，并且取消不了。 */
    @Test
    fun theRequiredPartIsTickedEvenWhenTheDefaultsLeaveItOut() {
        mapOf("taobao" to SharePart.TPWD_LINE, "jd" to SharePart.LINK_LINE, "pdd" to SharePart.LINK_LINE).forEach { (platform, part) ->
            val other = if (part == SharePart.TPWD_LINE) SharePart.LINK_LINE else SharePart.TPWD_LINE
            val m = model(link = true, platform = platform).copy(includeDefault = setOf(SharePart.TITLE, other))
            val s = ShareCopy.initial(m)
            assertTrue(platform, part in s.ticked)
            assertTrue(platform, ShareCopy.required(m, s, part))
            assertTrue(platform, part in ShareCopy.toggle(m, s, part).ticked)
        }
    }

    /** 必选的那一段没有返回：整份不用，不拿剩下的口令或链接代替（BR-TEXT-20 细则「分享页文案」）。 */
    @Test
    fun aMissingRequiredPartIsNotInvented() {
        assertNull(ShareMaterialsModel.parse(materials(), "jd"))
        assertNull(ShareMaterialsModel.parse(materials(), "pdd"))
    }

    // ---------------------------------------------------------------- 按平台要有的下单信息（BR-TEXT-20、BR-TEXT-14 表 C share.include.*、BR-ATTR-10）

    /** 淘宝的口令：没有、为空、只有空白、不是文字都不收；有链接行也不能代替。 */
    @Test
    fun taobaoWithoutATokenIsNotAccepted() {
        assertEquals(emptyList<String>(), accepted("taobao", "tpwd"))
        assertEquals("有链接行也不行", emptyList<String>(), accepted("taobao", "tpwd", "link_line" to JsonPrimitive(LINK)))
    }

    @Test
    fun taobaoWithoutATokenLineIsNotAccepted() {
        assertEquals(emptyList<String>(), accepted("taobao", "tpwd_line"))
        assertEquals("有链接行也不行", emptyList<String>(), accepted("taobao", "tpwd_line", "link_line" to JsonPrimitive(LINK)))
    }

    /** 京东、拼多多的链接行同样；带着淘宝口令也不能代替。 */
    @Test
    fun jdWithoutALinkLineIsNotAccepted() = needsItsLinkLine("jd")

    @Test
    fun pinduoduoWithoutALinkLineIsNotAccepted() = needsItsLinkLine("pdd")

    private fun needsItsLinkLine(platform: String) {
        assertEquals(emptyList<String>(), accepted(platform, "link_line"))
        val token = arrayOf<Pair<String, JsonElement>>("tpwd" to JsonPrimitive("￥ABC￥"), "tpwd_line" to JsonPrimitive(TPWD))
        assertEquals("有淘宝口令也不行", emptyList<String>(), accepted(platform, "link_line", *token))
    }

    /** 推广链接三个平台都要有（契约 share_url 必填；BR-ATTR-10「取不到推广链接或口令时不生成」）。 */
    @Test
    fun noPlatformIsAcceptedWithoutAShareUrl() {
        assertEquals(emptyList<String>(), PLATFORMS.flatMap { accepted(it, "share_url") })
    }

    /** 其余的段、收益可以没有，收益也可以是 0：照收，写出去的文案里有下单要用的那一行。 */
    @Test
    fun everythingElseMayBeMissing() {
        PLATFORMS.forEach { platform ->
            val order = if (platform == "taobao") TPWD else LINK
            val whole = checkNotNull(ShareMaterialsModel.parse(reply(platform), platform)) { platform }
            assertTrue(platform, order in ShareCopy.fullText(whole, ShareCopy.initial(whole), BASIS).lines())
            val optional = listOf("title", "price_line", "pre_coupon_line", "coupon_line", "est_promo", "poster_url")
            val bare = optional.fold(reply(platform)) { json, field -> json.with(field, JsonNull) }
            val m = checkNotNull(ShareMaterialsModel.parse(bare, platform)) { platform }
            assertEquals(platform, "$order\n$BASIS", ShareCopy.fullText(m, ShareCopy.initial(m), BASIS))
            assertNull("没给的收益不当成 0", m.estPromo)
            val zero = Json.parseToJsonElement("""{"rebate_min_fen":0,"rebate_max_fen":0,"rebate_basis":"normal"}""")
            assertEquals(
                ShareEstPromo(0, 0, "normal"),
                ShareMaterialsModel.parse(reply(platform).with("est_promo", zero), platform)?.estPromo,
            )
        }
    }

    /** [field] 缺失或没有内容时仍被收下的写法；[others] 是同时换掉的别的项。 */
    private fun accepted(
        platform: String,
        field: String,
        vararg others: Pair<String, JsonElement>,
    ): List<String> {
        val whole = others.fold(reply(platform)) { json, (key, value) -> json.with(key, value) }
        val blanks = listOf(JsonNull, JsonPrimitive(""), JsonPrimitive("  "), JsonPrimitive("\u3000\n"), JsonPrimitive(1))
        val tries = blanks.map { it.toString() to whole.with(field, it) } + ("没有这一项" to whole.with(field, null))
        return tries.filter { ShareMaterialsModel.parse(it.second, platform) != null }.map { "$platform $field = ${it.first}" }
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

        val PLATFORMS = listOf("taobao", "jd", "pdd")

        /** 这个平台的完整回包（契约 createShare）：淘宝有口令、没有链接行；京东、拼多多有链接行、没有口令。 */
        fun reply(platform: String): JsonObject =
            if (platform == "taobao") {
                materials()
            } else {
                materials(link = true).with("tpwd", JsonNull).with("tpwd_line", JsonNull)
            }

        /** 换掉一项（null 为去掉）；文案段在 copy.parts 里。 */
        fun JsonObject.with(
            field: String,
            value: JsonElement?,
        ): JsonObject {
            fun JsonObject.put() = JsonObject(if (value == null) this - field else this + (field to value))
            if (SharePart.ofWire(field) == null) return put()
            val copy = getValue("copy").jsonObject
            return JsonObject(this + ("copy" to JsonObject(copy + ("parts" to copy.getValue("parts").jsonObject.put()))))
        }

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

        fun model(
            link: Boolean = false,
            platform: String = "taobao",
        ): ShareMaterialsModel = checkNotNull(ShareMaterialsModel.parse(materials(link = link), platform))
    }
}
