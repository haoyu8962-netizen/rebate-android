package com.couli.app.clipboard

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.json
import com.couli.core.clipboard.ParseNoticeAction
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import com.couli.feature.search.SearchExclusion
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 查返利页的结果说的是提交的哪一条、带哪个标题去搜索（BR-TEXT-14 表 A 30131、30132，BR-PRICE-08 细则「搜相似商品」）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class RebateLookupMatchTest {
    private fun lookup(block: suspend Scene.() -> Unit) =
        runTest {
            Clipboard0724Fixture(this, enabled = false).use { f ->
                f.foreground()
                f.clipboard.rebateLookup.show(RebatePage.LOOKUP)
                Scene(f, f.clipboard.rebateLookup).block()
            }
        }

    private class Scene(
        val f: Clipboard0724Fixture,
        val desk: RebateLookup,
    ) {
        fun ask(text: String) {
            desk.edit(text)
            desk.submit()
            f.settle()
        }

        fun reply(body: String) {
            f.response = ApiResult.Success(json(body), "trace-b4", null)
        }

        fun only(): LookupItem = desk.items().single()

        fun said() = only().notice?.let { it.textKey to it.action }
    }

    private fun hit(raw: String) = """"hit":{"platform":"taobao","kind":"url","raw":"$raw"}"""

    private fun Scene.searched(): Map<String, String> {
        val (route, params) = f.navigations.single()
        assertEquals("Search", route)
        return params.mapValues { (it.value as JsonPrimitive).content }
    }

    private fun untitled(
        key: String,
        state: String,
        title: String = "",
    ) = """"card":{"product_key":"$key","platform":"taobao",$title"price_fen":100,"coupon_fen":0,"final_price_fen":100,$state}"""

    // ---------------------------------------------------------------- 只回来一条时是哪一条

    /** 交了两条、只回来一条：按它带的原链接认出是哪一条，搜索词和条号都用那一条的（BR-TEXT-14 表 A 30131、30132）。 */
    @Test fun oneAnswerForTwoLinksBelongsToTheLinkItNames() =
        lookup {
            for (code in listOf(30132, 30131)) {
                for ((raw, expected) in listOf(OTHER to (2 to "乙商品"), LINK to (1 to "甲商品"))) {
                    reply("""{"results":[{${hit(raw)},"error_code":$code}]}""")
                    ask(TWO)
                    assertEquals("$code $raw", "error.$code" to ParseNoticeAction.SEARCH_BY_NAME, said())
                    assertEquals("$code $raw", expected, only().number to only().prefill)
                }
            }
        }

    /** 已下架、暂无返利也一样：【搜相似商品】搜的是那一条的标题。 */
    @Test fun oneAnswerForTwoLinksLeadsToItsOwnSimilarOnes() =
        lookup {
            for (code in listOf(30141, 30148)) {
                f.navigations.clear()
                reply("""{"results":[{${hit(OTHER)},"error_code":$code}]}""")
                ask(TWO)
                assertEquals("$code", ParseNoticeAction.SEARCH_SIMILAR, only().notice?.action)
                assertTrue("$code", desk.searchSimilar(only()))
                assertEquals("$code", mapOf("q" to "乙商品", "platform" to "taobao"), searched())
            }
        }

    /** 那一条自己没有标题：不拿别的条目的标题顶上。 */
    @Test fun oneAnswerWithoutATitleDoesNotBorrowOne() =
        lookup {
            reply("""{"results":[{${hit(OTHER)},"error_code":30132}]}""")
            ask("$LINK 「甲商品」\n$OTHER")
            assertEquals(2 to null, only().number to only().prefill)
        }

    /** 说的是哪条就照哪条的平台说：拼多多链接抽不出编号时用拼多多那一句。 */
    @Test fun oneAnswerForTwoLinksSpeaksOfItsOwnPlatform() =
        lookup {
            reply("""{"results":[{"hit":{"platform":"pdd","kind":"url","raw":"$PDD"},"error_code":30132}]}""")
            ask("$LINK 「甲商品」\n$PDD 「乙商品」")
            assertEquals("pdd.parse_failed" to ParseNoticeAction.SEARCH_BY_NAME, said())
            assertEquals("乙商品", only().prefill)
        }

    /** 交了两条、只回来一条又对不上是哪条（没带原链接、带的不是交上去的、整次报错）：不猜商品名，只打开空的搜索页。 */
    @Test fun oneAnswerThatCannotBeMatchedIsNotGuessed() =
        lookup {
            val effect = ErrorEffect(30132, ErrorEffectKind.PAGE_ACTION, ReplayMode.NONE, false)
            val answers =
                listOf(30132, 30131, 30141, 30148).flatMap { code ->
                    listOf(
                        success("""{"error_code":$code}"""),
                        success("""{${hit("https://e.tb.cn/h.Unknown")},"error_code":$code}"""),
                    )
                } + ApiResult.Failure(30132, "", JsonObject(emptyMap()), "trace-b4", effect, null)
            for (answer in answers) {
                f.response = answer
                ask(TWO)
                assertEquals("$answer", ParseNoticeAction.SEARCH_BY_NAME, only().notice?.action)
                assertEquals("$answer", Triple(null, null, null), Triple(only().number, only().title, only().prefill))
            }
        }

    private fun success(row: String) = ApiResult.Success(json("""{"results":[$row]}"""), "trace-b4", null)

    /** 真正交上去的只有一条（另一条平台关着、重复或认不出）：没带原链接也就是它。 */
    @Test fun theOnlyLinkThatWasSentNeedsNoMatching() =
        lookup {
            f.config = json(JD_OFF)
            reply("""{"results":[{"error_code":30132}]}""")
            for (text in listOf("$LINK 「甲商品」", "$LINK 「甲商品」\n$JD 「乙商品」", "$LINK 「甲商品」\n$LINK", "$LINK 「甲商品」\nabc123xyz")) {
                ask(text)
                assertEquals(text, "甲商品", only().prefill)
            }
        }

    /** 查的那一条自己没有标题：没轮到的、平台关着的、不支持的那一条写着的名字，不拿来说它。 */
    @Test fun theNameOfALinkThatWasNotSentIsNotBorrowed() =
        lookup {
            f.config = json(JD_OFF)
            val cases =
                listOf(
                    "$LINK\n$JD 「乙商品」",
                    "$LINK\nhttps://shop.example.com/item/1 「乙商品」",
                    "$LINK\n$OTHER\nhttps://e.tb.cn/h.Other2\nhttps://e.tb.cn/h.Other3 「乙商品」",
                )
            for (text in cases) {
                for (row in listOf("""{${hit(LINK)},"error_code":30132}""", """{"error_code":30132}""")) {
                    reply("""{"results":[$row]}""")
                    ask(text)
                    assertEquals("$text $row", "error.30132" to ParseNoticeAction.SEARCH_BY_NAME, said())
                    assertEquals("$text $row", null to null, only().title to only().prefill)
                }
            }
        }

    // ---------------------------------------------------------------- 这个平台的识别关着

    /** 这个平台关着时，分享文案里的「」标题照样能带去搜索；没有标题就留空，聊天文字不算标题（BR-TEXT-14 表 A 30131）。 */
    @Test fun aPlatformSwitchedOffCarriesOnlyTheQuotedTitle() =
        lookup {
            f.config = json(JD_OFF)
            val cases =
                listOf(
                    "「儿童保温杯」\n$JD" to "儿童保温杯",
                    "$JD\n「儿童保温杯」\n点击链接直接打开" to "儿童保温杯",
                    JD to null,
                    "晚上回家吃饭\n$JD" to null,
                )
            for ((text, word) in cases) {
                ask(text)
                assertEquals(text, "error.30131" to ParseNoticeAction.SEARCH_BY_NAME, said())
                assertEquals(text, word, only().prefill)
            }
            assertTrue(f.parseBodies().isEmpty())
        }

    /** 贴进来的几条平台都关着：只说一句，分不清要搜哪一件，不预填，也不发请求。 */
    @Test fun severalClosedLinksAreNotGuessed() =
        lookup {
            f.config = json(JD_OFF)
            ask("$JD 「甲商品」\nhttps://u.jd.com/AbC124 「乙商品」")
            assertEquals("error.30131" to ParseNoticeAction.SEARCH_BY_NAME, said())
            assertNull(only().prefill)
            assertTrue(f.parseBodies().isEmpty())
        }

    /** 一批里有一条的平台关着：只查别的，这一条的链接不上传。 */
    @Test fun aClosedPlatformInABatchIsNotSent() =
        lookup {
            f.config = json(JD_OFF)
            ask("$LINK 「甲商品」\n$JD 「乙商品」")
            val sent = f.parseBodies().single().toString()
            assertTrue(sent, sent.contains("e.tb.cn"))
            assertFalse(sent, sent.contains("jd.com"))
        }

    // ---------------------------------------------------------------- 卡上没有标题

    /** 卡上没有标题、分享文案里有「」标题：按钮和搜索词用同一个标题；搜索页仍知道要去掉原来那件商品（BR-PRICE-08 细则「搜相似商品」）。 */
    @Test fun aCardWithoutATitleSearchesTheTitleOfItsOwnText() =
        lookup {
            for (state in listOf(NO_REBATE, OFF_SHELF)) {
                for (title in listOf("", """"title":"",""", """"title":"  ",""")) {
                    f.navigations.clear()
                    reply("""{"results":[{${untitled("tb:1", state, title)}}]}""")
                    ask("$LINK 「儿童保温杯」")
                    val label = "$state $title"
                    assertEquals(label, ParseNoticeAction.SEARCH_SIMILAR, only().notice?.action)
                    assertTrue(label, desk.searchSimilar(only()))
                    assertEquals(label, mapOf("q" to "儿童保温杯", "platform" to "taobao"), searched())
                    val excluded = f.routing.similarOrigins.claim(label, "儿童保温杯", "taobao")
                    assertEquals(label, SearchExclusion("tb:1"), excluded)
                }
            }
        }

    /** 几条一起查：没有标题的那张卡用自己那一条的标题。 */
    @Test fun anUntitledCardInABatchUsesItsOwnText() =
        lookup {
            reply("""{"results":[{${untitled("tb:1", NO_REBATE)}},{${untitled("tb:2", NO_REBATE)}}]}""")
            ask(TWO)
            assertTrue(desk.searchSimilar(desk.items()[1]))
            assertEquals(mapOf("q" to "乙商品", "platform" to "taobao"), searched())
        }

    /** 交了两条、只回来一张没有标题的卡：标题按原链接取。 */
    @Test fun anUntitledCardAnsweringForTwoLinksUsesTheLinkItNames() =
        lookup {
            reply("""{"results":[{${hit(OTHER)},${untitled("tb:2", NO_REBATE)}}]}""")
            ask(TWO)
            assertEquals(2, only().number)
            assertEquals(ParseNoticeAction.SEARCH_SIMILAR, only().notice?.action)
            assertTrue(desk.searchSimilar(only()))
            assertEquals(mapOf("q" to "乙商品", "platform" to "taobao"), searched())
        }

    /** 卡上有标题就用卡上的，原样不改。 */
    @Test fun theTitleOnTheCardComesFirst() =
        lookup {
            reply("""{"results":[{${untitled("tb:1", NO_REBATE, """"title":"平台给的标题",""")}}]}""")
            ask("$LINK 「儿童保温杯」")
            assertTrue(desk.searchSimilar(only()))
            assertEquals(mapOf("q" to "平台给的标题", "platform" to "taobao"), searched())
        }

    /** 卡上和原文里都没有标题：换成【用商品名搜索】，搜索框留空。 */
    @Test fun withoutAnyTitleTheSearchIsEmpty() =
        lookup {
            for (state in listOf(NO_REBATE, OFF_SHELF)) {
                reply("""{"results":[{${untitled("tb:1", state)}}]}""")
                ask("晚上回家吃饭\n$LINK")
                assertEquals(state, ParseNoticeAction.SEARCH_BY_NAME, only().notice?.action)
                assertNull(state, only().prefill)
            }
        }

    private companion object {
        const val JD = "https://u.jd.com/AbC123"
        const val PDD = "https://p.pinduoduo.com/AbC123"
        const val OTHER = "https://e.tb.cn/h.Other1"
        const val TWO = "$LINK 「甲商品」\n$OTHER 「乙商品」"
        const val JD_OFF = """{"features":{"flags":{"clipboard.enabled.jd":false}}}"""
        const val NO_REBATE = """"rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok""""
        const val OFF_SHELF = """"availability":"off_shelf""""
    }
}
