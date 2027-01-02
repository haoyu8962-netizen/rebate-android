package com.couli.app.clipboard

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.json
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.clipboard.ParseNoticeAction
import com.couli.core.network.ApiResult
import com.couli.core.router.PrivacyState
import com.couli.feature.search.SearchExclusion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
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

/**
 * 查返利页（B4-04）的验收：只在用户点按时读剪贴板、只上传识别出的链接、旧结果不复用、无返利不出卡（BR-PRICE-08）、
 * 离开首页、撤回同意、换号后不留输入；切到别的 App 再回来只作废结果（BR-CLIP 的最小读取与不留存）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@Suppress("LargeClass") // 查返利页一页的用例放在一起，共用同一套装配
class RebateLookupTest {
    private fun lookup(
        autoImport: Boolean = false,
        block: suspend Scene.() -> Unit,
    ) = runTest {
        Clipboard0724Fixture(this, enabled = autoImport).use { f ->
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

        /** 限流计时按夹具时钟走、不随虚拟时间前进，等到空闲会一直等下去；这里只跑完已经排上的任务。 */
        fun askNow(text: String) {
            desk.edit(text)
            desk.submit()
            f.test.runCurrent()
        }

        fun reply(body: String) {
            f.response = ApiResult.Success(json(body), "trace-b4", null)
        }

        fun onlyCard(): JsonObject = checkNotNull(desk.rows().single().card)
    }

    // ---------------------------------------------------------------- 读取与上传

    @Test fun typingAndSubmittingNeverReadTheClipboard() =
        lookup {
            ask(LINK)
            assertEquals(0, f.system.reads)
            assertEquals(1, f.parseBodies().size)
        }

    @Test fun pasteOnlyFillsAndOnlyOnTheLookupPage() =
        lookup {
            assertEquals(LINK, f.clipboard.pasteForRebate())
            assertEquals(1, f.system.reads)
            f.settle()
            assertTrue("粘贴不等于查询", f.parseBodies().isEmpty())
            desk.show(RebatePage.GUIDE)
            assertNull(f.clipboard.pasteForRebate())
            desk.reset()
            assertNull(f.clipboard.pasteForRebate())
            assertEquals("不在查返利页不读", 1, f.system.reads)
        }

    @Test fun onlyTheRecognizedLinkLeavesThePhone() =
        lookup {
            ask("晚上回家吃饭，密码是 8848 $LINK 记得买牛奶")
            val body = f.parseBodies().single()
            assertEquals(LINK, (body["text"] as JsonPrimitive).content)
            assertFalse(body.toString().contains("密码"))
            assertFalse(body.toString().contains("牛奶"))
        }

    @Test fun textWithoutALinkIsNotSent() =
        lookup {
            ask("只是一句话")
            assertEquals("error.30132", desk.messageKey)
            assertTrue(f.parseBodies().isEmpty())
        }

    /** 超过一次能查的条数：和别处一样按出现顺序查前几条，并告诉用户（08 AI parse_input 的口径），不是整批不查。 */
    @Test fun moreLinksThanTheLimitQueryTheFirstOnesAndSaySo() =
        lookup {
            val four = (1..4).joinToString("\n") { "https://e.tb.cn/h.Other$it" }
            ask(four)
            assertNull(desk.messageKey)
            assertTrue("要提示只查了前几条", desk.truncated)
            assertEquals(3, desk.submittedCount)
            val sent = f.parseBodies().single().toString()
            (1..3).forEach { assertTrue("第 $it 条要发出去", sent.contains("h.Other$it")) }
            assertFalse("第 4 条不发", sent.contains("h.Other4"))
            ask("$LINK\n$LINK\nhttps://e.tb.cn/h.Other1\nhttps://e.tb.cn/h.Other2")
            assertFalse("重复的先合并再数", desk.truncated)
            assertEquals(1, desk.duplicateCount)
            assertEquals(3, desk.submittedCount)
            assertEquals(2, f.parseBodies().size)
        }

    @Test fun aDoubleTapSendsOneRequest() =
        lookup {
            f.held += CompletableDeferred()
            desk.edit(LINK)
            desk.submit()
            f.settle()
            desk.submit()
            f.settle()
            assertTrue(desk.loading)
            assertEquals(1, f.parseBodies().size)
        }

    @Test fun withoutConsentThePageDoesNotOpenReadOrSend() =
        lookup {
            f.privacy = PrivacyState.BASIC_MODE
            assertNull(f.clipboard.pasteForRebate())
            ask(LINK)
            assertEquals(0, f.system.reads)
            assertTrue(f.parseBodies().isEmpty())
        }

    // ---------------------------------------------------------------- 结果

    @Test fun aCardOpensItsOwnDetailWithTheServerIdentity() =
        lookup {
            ask(LINK)
            assertTrue(desk.viewCard(onlyCard()))
            val (route, params) = f.navigations.single()
            assertEquals("ProductDetail", route)
            assertEquals(
                mapOf("platform" to "taobao", "product_key" to "tb:0724", "item_ref" to "v1.ref.sig"),
                params.mapValues { (it.value as JsonPrimitive).content },
            )
        }

    @Test fun editingDropsTheOldQuote() =
        lookup {
            ask(LINK)
            val card = onlyCard()
            desk.edit("$LINK ")
            assertTrue("改了输入，旧结果立刻撤下", desk.rows().isEmpty())
            assertFalse(desk.viewCard(card))
            assertFalse(desk.searchSimilar(card))
            assertTrue(f.navigations.isEmpty())
        }

    @Test fun aReplyForTheOldInputIsDropped() =
        lookup {
            val late = CompletableDeferred<ApiResult>()
            f.held += late
            desk.edit(LINK)
            desk.submit()
            f.settle()
            desk.edit("https://e.tb.cn/h.Other")
            late.complete(Clipboard0724Fixture.success())
            f.settle()
            assertFalse(desk.loading)
            assertTrue(desk.rows().isEmpty())
        }

    @Test fun anotherAccountCannotUseTheQuote() =
        lookup {
            ask(LINK)
            val card = onlyCard()
            f.sessionEpoch += 1
            assertFalse(desk.viewCard(card))
            assertFalse(desk.searchSimilar(card))
        }

    /** 无返利不出卡（BR-PRICE-08 细则）：同平台、原样标题去搜相似。 */
    @Test fun aProductWithoutRebateLeadsToSimilarOnes() =
        lookup {
            reply(
                """{"results":[{"card":{"product_key":"jd:1","platform":"jd","title":"无返利的商品","final_price_fen":2990,
                "rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}}]}""",
            )
            ask(LINK)
            assertTrue(desk.searchSimilar(onlyCard()))
            val (route, params) = f.navigations.single()
            assertEquals("Search", route)
            assertEquals(mapOf("q" to "无返利的商品", "platform" to "jd"), params.mapValues { (it.value as JsonPrimitive).content })
        }

    /** 搜相似的结果里要去掉这件商品（BR-PRICE-08 例）：交给打开的那一页，换了词也算。 */
    @Test fun theSimilarPageIsToldWhichProductToLeaveOut() =
        lookup {
            reply(
                """{"results":[{"card":{"product_key":"jd:1","platform":"jd","title":"无返利的商品","final_price_fen":2990,
                "rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}}]}""",
            )
            ask(LINK)
            assertTrue(desk.searchSimilar(onlyCard()))
            assertEquals(SearchExclusion("jd:1"), f.routing.similarOrigins.claim("page", "无返利的商品", "jd"))
        }

    @Test fun mixedResultsKeepTheirOwnOutcome() =
        lookup {
            reply(
                """{"results":[{"card":{"product_key":"tb:9","platform":"taobao","title":"下架","availability":"off_shelf"}},
                {"error_code":30141}]}""",
            )
            ask("$LINK\nhttps://e.tb.cn/h.Other")
            assertEquals(listOf(null, 30141), desk.rows().map { it.errorCode })
            assertFalse("下架的不能点进详情", desk.viewCard(checkNotNull(desk.rows().first().card)))
        }

    /** 一条被限流不连累同一次查到的别的商品：看详情、搜相似不发识别请求。 */
    @Test fun aRateLimitedRowLeavesTheOtherCardsUsable() =
        lookup {
            reply(
                """{"results":[{"card":{"product_key":"tb:1","platform":"taobao","title":"能看的商品","price_fen":3990,
                "final_price_fen":2990,"rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}},
                {"error_code":42901}]}""",
            )
            askNow("$LINK\nhttps://e.tb.cn/h.Other")
            assertTrue(f.clipboard.blocked.value)
            assertTrue("限流期间仍可搜相似", desk.searchSimilar(checkNotNull(desk.rows().first().card)))
        }

    // ---------------------------------------------------------------- 不出卡时说什么、给什么按钮

    private fun Scene.only(): LookupItem = desk.items().single()

    private fun Scene.said() = only().notice?.let { it.textKey to it.action }

    /** 下架、无返利：有标题搜相似，没有标题换成用商品名搜索（BR-PRICE-08 细则「搜相似商品」）。 */
    @Test fun similarNeedsATitle() =
        lookup {
            reply("""{"results":[{"error_code":30141}]}""")
            ask(LINK)
            assertEquals("error.30141" to ParseNoticeAction.SEARCH_BY_NAME, said())
            assertFalse(desk.searchSimilar(only().copy(title = "别的商品")))
            ask("$LINK 「儿童保温杯」")
            assertEquals("error.30141" to ParseNoticeAction.SEARCH_SIMILAR, said())
            assertTrue(desk.searchSimilar(only()))
            val (route, params) = f.navigations.single()
            assertEquals("Search", route)
            assertEquals(mapOf("q" to "儿童保温杯", "platform" to "taobao"), params.mapValues { (it.value as JsonPrimitive).content })
        }

    @Test fun aCardWithoutRebateIsNotShownAsACard() =
        lookup {
            for ((title, action) in listOf("有名字" to ParseNoticeAction.SEARCH_SIMILAR, "" to ParseNoticeAction.SEARCH_BY_NAME)) {
                reply(
                    """{"results":[{"card":{"product_key":"tb:1","platform":"taobao","title":"$title","price_fen":100,"coupon_fen":0,
                    "final_price_fen":100,"rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}}]}""",
                )
                ask(LINK)
                assertEquals("no_rebate.notice" to action, said())
            }
        }

    @Test fun aSystemErrorCarriesTheLastSixOfTheTrace() =
        lookup {
            reply("""{"results":[{"error_code":50001}]}""")
            ask(LINK)
            assertEquals("error.50001" to ParseNoticeAction.RETRY, said())
            assertTrue(only().notice!!.text, only().notice!!.text.contains("ace-b4"))
        }

    /** 平台「暂不支持返利」：查到了也不出卡、不带按钮；「维护中」不是这一种。 */
    @Test fun aPlatformWithoutRebateSaysSo() =
        lookup {
            f.clipboard.purchaseStatus = { "not_launched" }
            ask(LINK)
            assertEquals("platform_no_rebate" to null, said())
            assertEquals("淘宝暂不支持返利", only().notice!!.text)
            assertFalse(desk.viewCard(onlyCard()))
            f.clipboard.purchaseStatus = { "maintenance" }
            assertNull(only().notice)
        }

    /** 后台关掉这个平台的识别：不上传，说不支持（BR-ID-16 细则「服务端开关」）。 */
    @Test fun aPlatformSwitchedOffIsNotSent() =
        lookup {
            f.config = json("""{"features":{"flags":{"clipboard.enabled.jd":false}}}""")
            ask("https://u.jd.com/AbC123 「儿童保温杯」")
            assertTrue(f.parseBodies().isEmpty())
            assertEquals("error.30131" to ParseNoticeAction.SEARCH_BY_NAME, said())
            assertEquals("儿童保温杯", only().prefill)
        }

    @Test fun offlineAndTimeoutAreToldApart() =
        lookup {
            f.response = ApiResult.TransportFailure("disconnect", null, null, false)
            ask(LINK)
            assertEquals("net.unavailable" to ParseNoticeAction.RETRY, said())
            f.response = ApiResult.TransportFailure("timeout", null, null, false)
            ask(LINK)
            assertEquals("state.timeout" to ParseNoticeAction.RETRY, said())
            assertEquals("查不成也留着输入", LINK, desk.input)
        }

    /** 每条结果对得上是原文的第几条；认不出的那条只算在提交数里，不上传。 */
    @Test fun rowsKeepTheirPlaceInTheOriginalText() =
        lookup {
            reply(
                """{"results":[{"hit":{"platform":"taobao","kind":"url","raw":"$LINK"},"error_code":30132},
                {"hit":{"platform":"taobao","kind":"url","raw":"https://e.tb.cn/h.Other1"},"error_code":30141}]}""",
            )
            ask("$LINK\n$LINK\nabc123xyz\nhttps://e.tb.cn/h.Other1")
            assertEquals(4, desk.entries.size)
            assertEquals(listOf(1, 4), desk.items().map { it.number })
            assertFalse(
                f
                    .parseBodies()
                    .single()
                    .toString()
                    .contains("abc123xyz"),
            )
        }

    /** 交了三条、回来两条、都没带原链接：不猜是哪两条——没有条号、没有标题，也不带词去搜索。 */
    @Test fun rowsThatCannotBeMatchedAreNotGuessed() =
        lookup {
            reply("""{"results":[{"error_code":30141},{"error_code":30132}]}""")
            ask(THREE)
            assertEquals(3, desk.submittedCount)
            val items = desk.items()
            assertEquals(listOf<Int?>(null, null), items.map { it.number })
            assertEquals(listOf<String?>(null, null), items.map { it.title })
            assertEquals(listOf<String?>(null, null), items.map { it.prefill })
            assertEquals(List(2) { ParseNoticeAction.SEARCH_BY_NAME }, items.map { it.notice?.action })
        }

    /** 条数对不上时，带了原链接的那一条仍按链接对上，没带的不猜。 */
    @Test fun aRowWithItsLinkIsMatchedEvenWhenTheCountDiffers() =
        lookup {
            reply(
                """{"results":[{"hit":{"platform":"taobao","kind":"url","raw":"https://e.tb.cn/h.Other2"},"error_code":30141},
                {"error_code":30141}]}""",
            )
            ask(THREE)
            assertEquals(listOf(3 to "丙商品", null to null), desk.items().map { it.number to it.title })
        }

    /** 条数一样、都没带原链接：结果按提交的顺序返回，照顺序对。 */
    @Test fun rowsWithoutLinksFollowTheOrderWhenTheCountMatches() =
        lookup {
            reply("""{"results":[{"error_code":30141},{"error_code":30141},{"error_code":30141}]}""")
            ask(THREE)
            assertEquals(listOf(1 to "甲商品", 2 to "乙商品", 3 to "丙商品"), desk.items().map { it.number to it.title })
        }

    /** 京东这个商品暂不支持返利：给【搜相似商品】，同平台、按标题搜；拿不到标题时按钮不变、搜索框留空（BR-PRICE-08 细则「搜相似商品」第 4 种）。 */
    @Test fun aJdProductWithoutRebateLinkLeadsToSimilarOnes() =
        lookup {
            reply("""{"results":[{"error_code":30121}]}""")
            val cases =
                listOf(
                    "$JD 「儿童保温杯」" to mapOf("q" to "儿童保温杯", "platform" to "jd"),
                    JD to mapOf("platform" to "jd"),
                )
            for ((text, expected) in cases) {
                f.navigations.clear()
                ask(text)
                assertEquals(text, "error.30121" to ParseNoticeAction.SEARCH_SIMILAR, said())
                assertTrue(text, desk.searchSimilar(only()))
                val (route, params) = f.navigations.single()
                assertEquals("Search", route)
                assertEquals(expected, params.mapValues { (it.value as JsonPrimitive).content })
            }
        }

    /** 链接前后的聊天文字不是商品名：取不到标题就不预填，不管是认不出、已下架还是暂无返利（BR-TEXT-14 表 A 30132）。 */
    @Test fun chatAroundALinkIsNotCarriedToTheSearch() =
        lookup {
            for (code in listOf(30132, 30131, 30141, 30148)) {
                reply("""{"results":[{"error_code":$code}]}""")
                for (text in listOf("晚上回家吃饭\n$LINK", "帮我看看这个多少钱\n$LINK\n点击链接直接打开", "$LINK\n晚上回家吃饭")) {
                    ask(text)
                    assertEquals("$code $text", ParseNoticeAction.SEARCH_BY_NAME, only().notice?.action)
                    assertNull("$code $text", only().prefill)
                }
            }
        }

    /** 有「」标题就用标题，前面的聊天文字不算。 */
    @Test fun theQuotedTitleIsCarriedEvenAfterChat() =
        lookup {
            reply("""{"results":[{"error_code":30132}]}""")
            ask("晚上回家吃饭\n$LINK\n「儿童保温杯」")
            assertEquals("儿童保温杯", only().prefill)
        }

    /** 口令文本的首行是商品名：照表 A 30132 预填首行。 */
    @Test fun theFirstLineOfATokenTextIsCarriedAsTheName() =
        lookup {
            reply("""{"results":[{"error_code":30132}]}""")
            ask("全脂纯牛奶 250ml 整箱\n￥Zx8Cv7Bn6Mq￥")
            assertEquals("全脂纯牛奶 250ml 整箱", only().prefill)
        }

    /** 点了粘贴、剪贴板里没有文字：刚查到的结果、输入和能做的事都不变，不再发请求。 */
    @Test fun nothingToPasteLeavesTheResultUsable() =
        lookup {
            ask(LINK)
            val card = onlyCard()
            desk.nothingToPaste()
            assertEquals(LINK, desk.input)
            assertEquals(listOf(card), desk.rows().map { it.card })
            assertNull("这一件照常出卡", only().notice)
            assertTrue(desk.viewCard(card))
            assertEquals(1, f.parseBodies().size)
        }

    /** 商品已有明确的说法（已下架、暂无返利、京东暂不支持返利）也是查到了结果：那一句和【搜相似商品】都留着（BR-ID-16 细则、BR-TEXT-14 表 A 30132）。 */
    @Test fun nothingToPasteLeavesWhatWasSaidAboutTheProduct() =
        lookup {
            val cases = listOf(30141 to "error.30141", 30148 to "no_rebate.notice", 30121 to "error.30121")
            for ((code, key) in cases) {
                f.navigations.clear()
                reply("""{"results":[{"error_code":$code}]}""")
                val text = "${if (code == 30121) JD else LINK} 「儿童保温杯」"
                ask(text)
                desk.nothingToPaste()
                assertEquals("$code", key to ParseNoticeAction.SEARCH_SIMILAR, said())
                assertTrue("$code", desk.pastedNothing)
                assertEquals("$code", text, desk.input)
                assertTrue("$code", desk.searchSimilar(only()))
                assertEquals("儿童保温杯", (f.navigations.single().second["q"] as JsonPrimitive).content)
            }
            assertEquals(cases.size, f.parseBodies().size)
        }

    /** 一批里一件能出卡的都没有：每一条的说法都留着。 */
    @Test fun nothingToPasteLeavesABatchWithoutAnyCard() =
        lookup {
            reply("""{"results":[{"error_code":30141},{"error_code":30148},{"error_code":50001}]}""")
            ask(THREE)
            val before = desk.items()
            desk.nothingToPaste()
            assertEquals(3, before.size)
            assertEquals(before, desk.items())
            assertTrue(desk.pastedNothing)
            assertEquals(THREE, desk.input)
            assertEquals(1, f.parseBodies().size)
        }

    /** 买不了的商品和别处共用一份记录（BR-PRICE-14、BR-PRICE-08）：这里查出来的别处知道，别处知道的这里也不出卡。 */
    @Test fun whatIsKnownAboutAProductIsSharedWithTheOtherPages() =
        lookup {
            f.unbuyable.record("taobao", "tb:0724", 30141)
            ask(LINK)
            assertEquals("error.30141" to ParseNoticeAction.SEARCH_SIMILAR, said())
            assertFalse(desk.viewCard(onlyCard()))
            reply(
                """{"results":[{"card":{"product_key":"jd:1","platform":"jd","title":"无返利的商品","final_price_fen":2990,
                "rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}}]}""",
            )
            ask(LINK)
            assertEquals(30148, f.unbuyable.code("jd", "jd:1"))
        }

    /** 去搜了相似（中途还去了购物 App）再返回：查返利页、输入和结果都还在，不重新识别（BR-PRICE-08 细则「不动原卡」）。 */
    @Test fun theResultIsStillThereAfterSearchingForSimilarOnes() =
        lookup {
            noRebate("无返利的商品")
            assertTrue(desk.searchSimilar(only()))
            f.clipboard.onBackStack("Search", "s", setOf("s"))
            f.background()
            f.foreground()
            f.clipboard.onSensitiveOverlay()
            f.clipboard.onBackStack(null, null, emptySet())
            assertEquals(RebatePage.LOOKUP, desk.page)
            assertEquals(LINK, desk.input)
            assertEquals("no_rebate.notice" to ParseNoticeAction.SEARCH_SIMILAR, said())
            assertEquals(1, f.parseBodies().size)
            assertTrue("还能再点", desk.searchSimilar(only()))
            f.clipboard.onBackStack("Search", "s", setOf("s"))
            f.clipboard.onBackStack(null, null, emptySet())
            f.clipboard.onBackStack("Settings", "x", setOf("x"))
            assertNull("之后去别的页面照常关掉", desk.page)
        }

    /** 查返利页留的是它自己的查询：去搜相似的路上在别处又识别了一件，回来仍是原来那条提示（BR-PRICE-08 细则「不动原卡」）。 */
    @Test fun aLinkRecognizedOnTheWayDoesNotChangeTheLookupPage() =
        lookup {
            noRebate("无返利的商品")
            assertTrue(desk.searchSimilar(only()))
            f.clipboard.onBackStack("Search", "s", setOf("s"))
            answerNoRebate("另一件商品")
            f.system.content = ClipRead.Text(LINK)
            f.clipboard.paste(ManualPasteAction.ENTRY_HOME)
            f.settle()
            f.clipboard.consumeResult(checkNotNull(f.clipboard.result.value) { "搜索页上识别出了另一件" })
            f.clipboard.onBackStack(null, null, emptySet())
            assertEquals(RebatePage.LOOKUP, desk.page)
            assertEquals(LINK, desk.input)
            assertEquals("无返利的商品", only().title)
        }

    /** 去搜相似的路上又识别到一件买不了的，再去搜它的相似：逐层返回，每一页都还是自己那条提示（BR-PRICE-08 细则「不动原卡」）。 */
    @Test fun searchingForSimilarOnesTwiceKeepsBothPages() =
        lookup {
            noRebate("无返利的商品")
            assertTrue(desk.searchSimilar(only()))
            f.clipboard.onBackStack("Search", "s", setOf("s"))
            answerNoRebate("另一件商品")
            f.system.content = ClipRead.Text(LINK)
            f.clipboard.paste(ManualPasteAction.ENTRY_HOME)
            f.settle()
            f.clipboard.followRefused(f.clipboard.result.value as ClipboardResult.CardList, 0)
            f.clipboard.onBackStack("Search", "s2", setOf("s", "s2"))
            f.clipboard.onBackStack("Search", "s", setOf("s"))
            assertEquals("另一件商品", (f.clipboard.result.value as ClipboardResult.CardList).refused.getValue(0).title)
            f.clipboard.onBackStack(null, null, emptySet())
            assertNull("搜索页上的那一份不带到别的页面", f.clipboard.result.value)
            assertEquals(RebatePage.LOOKUP, desk.page)
            assertEquals(LINK, desk.input)
            assertEquals("无返利的商品", only().title)
            assertEquals(2, f.parseBodies().size)
        }

    /** 卡上没给平台：搜相似用链接里认出来的平台。 */
    @Test fun aCardWithoutAPlatformIsSearchedOnTheOneItsLinkBelongsTo() =
        lookup {
            for (platform in listOf("null", "\"\"")) {
                reply(
                    """{"results":[{"card":{"product_key":"jd:1","platform":$platform,"title":"保温杯","final_price_fen":2990,
                    "rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}}]}""",
                )
                ask("https://item.jd.com/100012043978.html")
                f.navigations.clear()
                assertTrue(desk.searchSimilar(only()))
                val params = f.navigations.single().second
                assertEquals(mapOf("q" to "保温杯", "platform" to "jd"), params.mapValues { (it.value as JsonPrimitive).content })
            }
        }

    @Test fun anotherSessionOrWithdrawnConsentClearsTheResultBehindTheSearch() {
        val changes =
            listOf<Clipboard0724Fixture.() -> Unit>(
                {
                    sessionEpoch += 1
                    clipboard.onSessionStored()
                },
                { clipboard.onPrivacyChanged(PrivacyState.BASIC_MODE, withdrawn = true) },
            )
        for (change in changes) {
            lookup {
                noRebate("无返利的商品")
                assertTrue(desk.searchSimilar(only()))
                f.clipboard.onBackStack("Search", "s", setOf("s"))
                f.change()
                assertNull("当时就清掉", desk.page)
                assertEquals("", desk.input)
                assertTrue(desk.rows().isEmpty())
            }
        }
    }

    private fun Scene.noRebate(title: String) {
        answerNoRebate(title)
        ask(LINK)
    }

    private fun Scene.answerNoRebate(title: String) =
        reply(
            """{"results":[{"card":{"product_key":"tb:9","platform":"taobao","title":"$title","final_price_fen":2990,
            "rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}}]}""",
        )

    /** 等结果的时候换了登录：这个结果不显示，也不记到新登录名下。 */
    @Test fun anAnswerForThePreviousLoginIsNotRememberedForTheNext() {
        for (told in listOf(true, false)) {
            lookup {
                val late = CompletableDeferred<ApiResult>()
                f.held += late
                ask(LINK)
                f.sessionEpoch += 1
                if (told) f.clipboard.onSessionStored()
                val card = """{"product_key":"tb:9","platform":"taobao","title":"甲","rebate_basis":"no_rebate","availability":"ok"}"""
                late.complete(ApiResult.Success(json("""{"results":[{"card":$card}]}"""), null, null))
                f.settle()
                assertTrue(desk.rows().isEmpty())
                assertNull(f.unbuyable.code("taobao", "tb:9"))
            }
        }
    }

    @Test fun rateLimitStopsFurtherQueries() =
        lookup {
            reply("""{"results":[{"error_code":42901}]}""")
            askNow(LINK)
            assertTrue(f.clipboard.blocked.value)
            askNow(LINK)
            assertEquals(1, f.parseBodies().size)
            assertNull("限流时也不读剪贴板", f.clipboard.pasteForRebate())
        }

    // ---------------------------------------------------------------- 页面来回与离开

    /** 维护中只是暂停购买，平台和教程都还在；即将开放、没有状态的不列（BR-PROD-10）。 */
    @Test fun lessonsStayForPlatformsUnderMaintenanceButNotForOnesNotLaunched() =
        lookup {
            desk.reset()
            f.clipboard.purchaseStatus = { mapOf("taobao" to "on", "jd" to "maintenance", "pdd" to "not_launched")[it] }
            assertEquals(setOf("taobao", "jd"), desk.platforms().toSet())
            desk.show(RebatePage.LESSON, "pdd")
            assertNull(desk.page)
            desk.show(RebatePage.LESSON, "jd")
            assertEquals(RebatePage.LESSON, desk.page)
            assertEquals("jd", desk.platform)
            f.clipboard.purchaseStatus = { null }
            assertTrue("没有状态的不列", desk.platforms().isEmpty())
        }

    @Test fun backGoesOneStepAtATime() =
        lookup {
            desk.reset()
            f.clipboard.purchaseStatus = { "on" }
            desk.show(RebatePage.GUIDE)
            desk.show(RebatePage.LESSON, "jd")
            desk.show(RebatePage.LOOKUP)
            val seen = mutableListOf<Pair<RebatePage?, String?>>()
            repeat(3) {
                desk.back()
                seen += desk.page to desk.platform
            }
            assertEquals(listOf(RebatePage.LESSON to "jd", RebatePage.GUIDE to null, null to null), seen)
        }

    @Test fun theQueryComesBackFromDetailButNotFromElsewhere() =
        lookup {
            ask(LINK)
            assertTrue(desk.viewCard(onlyCard()))
            f.clipboard.onBackStack("ProductDetail", "p", setOf("p"))
            f.clipboard.onBackStack(null, null, emptySet())
            assertEquals("从详情返回还是刚才的查询", LINK, desk.input)
            assertEquals(1, desk.rows().size)
            f.clipboard.onBackStack("Settings", "s", setOf("s"))
            f.clipboard.onBackStack(null, null, emptySet())
            assertNull(desk.page)
            assertEquals("去了别的页面就不留输入", "", desk.input)
        }

    /** 去购物 App 复制链接再回来是主路径：页面和输入留着，查到的结果和在途查询作废。 */
    @Test fun goingToTheBackgroundKeepsThePageAndDropsTheResult() =
        lookup {
            ask(LINK)
            assertEquals(1, desk.rows().size)
            f.background()
            assertEquals(RebatePage.LOOKUP, desk.page)
            assertEquals(LINK, desk.input)
            assertTrue(desk.rows().isEmpty())
            f.foreground()
            assertEquals(RebatePage.LOOKUP, desk.page)
            assertEquals("回来不自动重查", 1, f.parseBodies().size)
        }

    /** 用户开着「自动识别」时：查返利页开着就不自动读、不自动弹卡（这一页只认【粘贴】）；回到首页以后自动识别照旧。 */
    @Test fun autoRecognitionStaysQuietWhileTheLookupPageIsOpen() =
        lookup(autoImport = true) {
            // 夹具开场在首页回过一次前台，那一次自动识别照常发生；之后才打开查返利页
            val before = f.system.reads
            val parsed = f.parseBodies().size
            f.background()
            f.foreground()
            assertEquals("查返利页开着，回前台不读剪贴板", before, f.system.reads)
            assertEquals("也不发识别请求", parsed, f.parseBodies().size)
            assertEquals(RebatePage.LOOKUP, desk.page)
            desk.back()
            f.background()
            f.foreground()
            assertTrue("回到首页后自动识别照旧", f.system.reads > before)
        }

    @Test fun aReplyThatArrivesInTheBackgroundIsDropped() =
        lookup {
            val gate = CompletableDeferred<ApiResult>()
            f.held += gate
            desk.edit(LINK)
            desk.submit()
            f.settle()
            f.background()
            gate.complete(Clipboard0724Fixture.success())
            f.foreground()
            assertFalse(desk.loading)
            assertTrue(desk.rows().isEmpty())
        }

    // ---------------------------------------------------------------- 新手指南的进度与练习

    /** 游客登录后接着读；退出登录或换了账号就从头算。 */
    @Test fun lessonProgressFollowsTheAccount() {
        var account: String? = null
        val progress = GuideProgress { account }
        progress.finish(0)
        progress.open(1)
        account = "a"
        progress.sync()
        assertEquals("登录不清空", setOf(0), progress.read)
        assertEquals(1, progress.recent)
        account = null
        progress.sync()
        assertTrue(progress.read.isEmpty())
        assertNull(progress.recent)
        account = "a"
        progress.finish(2)
        account = "b"
        progress.sync()
        assertTrue("换账号也清空", progress.read.isEmpty())
    }

    @Test fun theLessonWaitsBehindTheSearchPage() =
        lookup {
            desk.reset()
            desk.show(RebatePage.GUIDE)
            desk.openChapter(0)
            assertTrue(desk.trySearch("牛奶", null))
            assertEquals("Search", f.navigations.single().first)
            f.clipboard.onBackStack("Search", "s", setOf("s"))
            f.clipboard.onBackStack("ProductDetail", "p", setOf("s", "p"))
            f.clipboard.onBackStack("Search", "s", setOf("s"))
            f.clipboard.onBackStack(null, null, emptySet())
            assertEquals(RebatePage.CHAPTER, desk.page)
            assertEquals(0, desk.chapter)
            desk.back()
            f.clipboard.onBackStack("Settings", "x", setOf("x"))
            assertNull("不是练习去的页面，照常关掉", desk.page)
        }

    @Test fun anotherSessionClosesTheLessonBehindTheSearchPage() =
        lookup {
            desk.reset()
            desk.show(RebatePage.GUIDE)
            desk.openChapter(0)
            assertTrue(desk.trySearch("牛奶", null))
            f.clipboard.onBackStack("Search", "s", setOf("s"))
            f.sessionEpoch += 1
            f.clipboard.onSessionChanged()
            assertNull(desk.page)
        }

    /** 游客从课程去订单、流水，会先被要求登录：登录完回来还在这一课；之后换号、退出照常关掉。 */
    @Test fun signingInDuringAPracticeKeepsTheLessonForThatAccountOnly() =
        lookup {
            desk.reset()
            desk.show(RebatePage.GUIDE)
            desk.openChapter(3)
            assertTrue(desk.practice { true })
            f.clipboard.onBackStack("Login", "l", setOf("l"))
            f.account = "a"
            f.sessionEpoch += 1
            f.clipboard.onSessionChanged()
            assertEquals(RebatePage.CHAPTER, desk.page)
            assertEquals(3, desk.chapter)
            f.account = "b"
            f.sessionEpoch += 1
            f.clipboard.onSessionChanged()
            assertNull("换了账号", desk.page)
        }

    @Test fun aMemberWhoSwitchesAccountsDuringAPracticeLosesTheLesson() =
        lookup {
            f.account = "a"
            desk.reset()
            desk.show(RebatePage.GUIDE)
            desk.openChapter(3)
            assertTrue(desk.practice { true })
            f.account = "b"
            f.sessionEpoch += 1
            f.clipboard.onSessionChanged()
            assertNull(desk.page)
        }

    /** 练习没有打开：停在这一课，之后去别的页面照常关掉。 */
    @Test fun aPracticeThatDidNotOpenIsForgotten() =
        lookup {
            desk.reset()
            desk.show(RebatePage.GUIDE)
            desk.openChapter(3)
            assertFalse(desk.practice { false })
            assertEquals(RebatePage.CHAPTER, desk.page)
            f.clipboard.onBackStack("Settings", "x", setOf("x"))
            assertNull(desk.page)
        }

    private companion object {
        const val JD = "https://u.jd.com/AbC123"
        const val THREE = "$LINK 「甲商品」\nhttps://e.tb.cn/h.Other1 「乙商品」\nhttps://e.tb.cn/h.Other2 「丙商品」"
    }
}
