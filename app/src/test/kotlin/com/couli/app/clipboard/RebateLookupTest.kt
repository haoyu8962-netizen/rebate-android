package com.couli.app.clipboard

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.json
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
            assertEquals(SearchExclusion("jd:1", onlyKeyword = null), f.routing.similarOrigins.claim("page", "无返利的商品", "jd"))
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

    @Test fun lessonsOnlyExistForPlatformsThatAreOn() =
        lookup {
            desk.reset()
            f.clipboard.purchaseStatus = { if (it == "jd") "on" else "maintenance" }
            assertEquals(listOf("jd"), desk.platforms())
            desk.show(RebatePage.LESSON, "pdd")
            assertNull(desk.page)
            desk.show(RebatePage.LESSON, "jd")
            assertEquals(RebatePage.LESSON, desk.page)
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
}
