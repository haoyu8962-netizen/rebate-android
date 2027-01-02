@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.app.clipboard

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.json
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.ClipboardCandidates.EntryState
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.clipboard.ParseNoticeAction
import com.couli.core.network.ApiResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 几条链接一起查时发什么、平台中途关了还剩什么、一行的【重试】发什么（BR-ID-16 细则「服务端开关」）。真实 AppClipboard，只替换网络、系统剪贴板与时钟；
 * 请求体逐字核对。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@Suppress("TooManyFunctions") // 每个用户看得见的结果一条
class LinkCheckFlowTest {
    private fun board(block: Clipboard0724Fixture.() -> Unit) =
        runTest {
            Clipboard0724Fixture(this, enabled = false).use {
                it.foreground()
                it.block()
            }
        }

    /** 搜索页里打开逐条核对，带着 [text] 查一次。 */
    private fun Clipboard0724Fixture.check(text: String): RebateLookup {
        clipboard.onBackStack("Search", ENTRY, setOf(ENTRY))
        clipboard.openLinkCheck(ENTRY, text)
        settle()
        return checkNotNull(clipboard.linkCheck(ENTRY))
    }

    private fun Clipboard0724Fixture.paste(text: String) {
        system.content = ClipRead.Text(text)
        clipboard.paste(ManualPasteAction.ENTRY_HOME)
        settle()
    }

    private fun Clipboard0724Fixture.share(text: String) {
        assertTrue(clipboard.receiveShare("text/plain", text))
        clipboard.onPromptAction()
        settle()
    }

    private fun Clipboard0724Fixture.switchTo(flags: String) {
        config = json(flags)
        clipboard.onRulesChanged()
        settle()
    }

    private fun Clipboard0724Fixture.enter(
        entrance: String,
        text: String,
    ) {
        when (entrance) {
            "核对页" -> check(text)
            "半屏" -> paste(text)
            else -> share(text)
        }
    }

    /** 点这一处的第一颗【重试】。 */
    private fun Clipboard0724Fixture.tryAgain() {
        val desk = clipboard.linkCheck(ENTRY)
        if (desk == null) clipboard.followRefused(card(), 0) else desk.retry(0)
        settle()
    }

    /** 接上真实的配置。返回的函数发布一份新的：页面要等主线程空下来才一份份应用。 */
    private fun Clipboard0724Fixture.connectStore(): (String) -> Unit {
        var next = ALL_ON
        val store =
            ConfigStore(
                readFile = { null },
                writeFile = {},
                fetcher = { _, done -> done(ConfigReply(ConfigReply.OK, next, null)) },
                clock = { 0L },
                bundled = ALL_ON,
            )
        store.onEachSnapshot { config = it.data }
        clipboard.watchRules(store)
        return { flags ->
            next = flags
            store.onForeground()
        }
    }

    /** 第 [index] 行画出来以后马上点它的【重试】。 */
    private fun RebateLookup.retry(index: Int) {
        rowAt(index)?.let { retry(it) }
    }

    private fun RebateLookup.canRetry(index: Int) = rowAt(index) != null

    private fun Clipboard0724Fixture.hold() = CompletableDeferred<ApiResult>().also { held += it }

    private fun Clipboard0724Fixture.uploads(): List<String> = parseBodies().map { (it["text"] as JsonPrimitive).content }

    private fun RebateLookup.states() = entries.map { it.state }

    private fun RebateLookup.said() = items().map { it.notice?.textKey }

    private fun answer(vararg rows: String) = ApiResult.Success(json("""{"results":[${rows.joinToString(",")}]}"""), "trace-000123", null)

    private fun hit(raw: String) = """"hit":{"platform":"${platformOf(raw)}","kind":"url","raw":"$raw"}"""

    private fun platformOf(raw: String) = if (raw == JD) "jd" else "taobao"

    private fun row(raw: String) =
        """{${hit(raw)},"card":{"platform":"${platformOf(raw)}","product_key":"k:$raw","title":"商品","availability":"ok",""" +
            """"rebate_basis":"normal","price_fen":3990,"final_price_fen":2990,"rebate_min_fen":269,"rebate_max_fen":269}}"""

    private fun bad(
        raw: String,
        code: Int = 50001,
    ) = """{${hit(raw)},"error_code":$code}"""

    // ---------------------------------------------------------------- 上传时带谁的标题

    /** 有的平台关着：核对页、半屏、系统分享、搜索框都只带所发商品自己的标题，分不清就不带；都开着时带原文第一个。 */
    @Test fun everyEntranceSendsOnlyTheTitleOfWhatItSends() {
        val cases =
            listOf(
                Triple(JD_OFF, "「甲」$JD\n「乙」$LINK", "$LINK\n乙"),
                Triple(JD_OFF, "「乙」$LINK\n「甲」$JD", "$LINK\n乙"),
                Triple(JD_OFF, "「甲」$JD\n$LINK", LINK),
                Triple(JD_OFF, "$JD\n$LINK", LINK),
                Triple(JD_OFF, "「甲」$JD\n$THREE", THREE),
                Triple(ALL_ON, "「甲」$JD\n「乙」$LINK", "$JD\n$LINK\n甲"),
                Triple(ALL_ON, "$JD\n$LINK", "$JD\n$LINK"),
            )
        for ((flags, text, upload) in cases) {
            for (entrance in listOf("核对页", "半屏", "系统分享")) {
                board {
                    config = json(flags)
                    enter(entrance, text)
                    assertEquals("$entrance $flags $text", listOf(upload), uploads())
                }
            }
            board {
                config = json(flags)
                assertEquals("搜索框 $flags $text", upload, clipboard.searchSubmitCandidate(text)?.upload)
            }
        }
    }

    /** 整次没查成、期间关了一个平台：再查只发还开着的，标题也只带它自己的；那个平台再开也一样。 */
    @Test fun tryingAgainAfterAPlatformClosedSendsOnlyTheRestWithItsOwnTitle() =
        board {
            response = OFFLINE
            val desk = check("「甲」$JD\n「乙」$LINK")
            assertEquals(listOf("$JD\n$LINK\n甲"), uploads())
            switchTo(JD_OFF)
            assertEquals(listOf(EntryState.UNSUPPORTED, EntryState.READY), desk.states())
            assertTrue("关着的那条在页面上有自己的一行", desk.listed)
            assertEquals(
                ParseNoticeAction.RETRY,
                desk
                    .items()
                    .single()
                    .notice
                    ?.action,
            )
            switchTo(ALL_ON)
            assertEquals("再开不自动重发", 1, uploads().size)
            response = answer(row(LINK))
            desk.retry(0)
            settle()
            assertEquals("$LINK\n乙", uploads().last())
            assertEquals(listOf(2), desk.items().map { it.number })
            assertEquals(listOf(EntryState.UNSUPPORTED, EntryState.READY), desk.states())
        }

    /** 平台关着没有发、别的已经发满三条，整次断网：那个平台再开，重试发的还是同一份，不带没发那一件的标题和链接。 */
    @Test fun tryingAFullBatchAgainAfterThePlatformReopenedSendsTheSameThing() {
        for (entrance in listOf("核对页", "半屏", "系统分享")) {
            board {
                config = json(JD_OFF)
                response = OFFLINE
                enter(entrance, "「京东商品甲」$JD\n$THREE")
                val first = parseBodies().single()
                switchTo(ALL_ON)
                assertEquals("$entrance：再开不自动重发", 1, uploads().size)
                tryAgain()
                assertEquals(entrance, listOf(THREE, THREE), uploads())
                assertEquals("$entrance：整个请求体都一样", first, parseBodies().last())
                val sent = requests.joinToString("\n") { it.body.orEmpty() }
                assertFalse("$entrance：$sent", "京东商品甲" in sent || JD in sent)
            }
        }
    }

    // ---------------------------------------------------------------- 平台中途关了

    /** 关掉一个平台：只有那一条改说不支持，别的卡还能点、没查成的还能重试，原文不动；再开也不自动重发。 */
    @Test fun closingOnePlatformLeavesTheOtherLinesAsTheyWere() =
        board {
            response = answer(row(LINK), row(JD), bad(LINK2))
            val text = "$LINK\n$JD\n$LINK2"
            val desk = check(text)
            val (first, second) = desk.rows().map { it.card }
            switchTo(JD_OFF)
            assertEquals(text, desk.input)
            assertEquals(listOf(EntryState.READY, EntryState.UNSUPPORTED, EntryState.READY), desk.states())
            assertEquals("条号不变", listOf(1, 3), desk.items().map { it.number })
            assertFalse("关着的那张卡不再打开", desk.viewCard(checkNotNull(second)))
            assertTrue(desk.viewCard(checkNotNull(first)))

            switchTo(ALL_ON)
            assertEquals("再开不自动重发", 1, uploads().size)
            assertEquals(EntryState.UNSUPPORTED, desk.states()[1])
            assertTrue(desk.canRetry(1))
            response = answer(row(LINK2))
            desk.retry(1)
            settle()
            assertEquals(LINK2, uploads().last())
            assertEquals(listOf(LINK, LINK2), desk.rows().map { it.hitRaw })
            assertTrue(desk.rows().all { it.card != null })
        }

    /** 服务端没写是哪一条、只按顺序对得上的结果：关掉一条以后，剩下的还是各自那一条。 */
    @Test fun linesMatchedByOrderStayWithTheirLinks() =
        board {
            response = answer("""{"error_code":50001}""", """{"error_code":50001}""", """{"error_code":30141}""")
            val desk = check("$JD\n$LINK\n$LINK2")
            switchTo(JD_OFF)
            assertEquals(listOf(2, 3), desk.items().map { it.number })
            desk.retry(0)
            settle()
            assertEquals(LINK, uploads().last())
        }

    /** 几条的平台都关了：每条各说各的，没有别的结果，也没有可重试的。 */
    @Test fun closingEveryPlatformExplainsEachLine() =
        board {
            response = answer(row(LINK), bad(JD))
            val desk = check("$LINK\n$JD")
            switchTo(BOTH_OFF)
            assertEquals(listOf(EntryState.UNSUPPORTED, EntryState.UNSUPPORTED), desk.states())
            assertTrue(desk.listed && desk.unsent)
            assertTrue(desk.rows().isEmpty())
            assertEquals("error.30131", desk.messageKey)
            desk.retry(0)
            settle()
            assertEquals(1, uploads().size)
        }

    /** 首页查返利只查了一件，平台关了：说不支持，不留着能点的卡。 */
    @Test fun theOnlyProductOfAClosedPlatformIsExplained() =
        board {
            val desk = clipboard.rebateLookup
            desk.show(RebatePage.LOOKUP)
            response = answer(row(JD))
            desk.edit("「甲」$JD")
            desk.submit()
            settle()
            val card = checkNotNull(desk.rows().single().card)
            switchTo(JD_OFF)
            assertEquals(listOf("error.30131"), desk.said())
            assertEquals("甲", desk.items().single().prefill)
            assertFalse(desk.viewCard(card))
        }

    /** 整批还在查，里面有一条的平台关了：这一次整个作废（与识别半屏一致），迟到的结果不出现，原文留着。 */
    @Test fun aPlatformClosedWhileEverythingIsBeingCheckedDropsThatCheck() =
        board {
            val late = hold()
            val desk = check("$LINK\n$JD")
            assertTrue(desk.loading)
            switchTo(JD_OFF)
            switchTo(ALL_ON)
            late.complete(answer(row(LINK), row(JD)))
            settle()
            assertFalse(desk.loading)
            assertTrue(desk.items().isEmpty())
            assertEquals("$LINK\n$JD", desk.input)
            assertEquals(1, uploads().size)
        }

    /** 正在单独重查的那一条的平台关了：这一次作废，改说不支持；重查的是别的平台的，照常回到它自己那一行。 */
    @Test fun aPlatformClosedWhileOneLineIsBeingRetriedOnlyStopsItsOwnLine() {
        board {
            response = answer(bad(JD), bad(LINK))
            val desk = check("$JD\n$LINK")
            val late = hold()
            desk.retry(0)
            settle()
            switchTo(JD_OFF)
            assertNull(desk.retrying)
            late.complete(answer(row(JD)))
            settle()
            assertEquals(listOf(LINK), desk.rows().map { it.hitRaw })
            assertTrue("别的那一行还能重试", desk.canRetry(0))
        }
        board {
            response = answer(bad(JD), bad(LINK), row(LINK2))
            val desk = check("$JD\n$LINK\n$LINK2")
            val late = hold()
            desk.retry(1)
            settle()
            switchTo(JD_OFF)
            assertEquals("这一行往上挪了一位", 0, desk.retrying)
            late.complete(answer(row(LINK)))
            settle()
            assertNull(desk.retrying)
            assertEquals(listOf(LINK, LINK2), desk.rows().map { it.hitRaw })
            assertTrue(desk.rows().all { it.card != null })
        }
    }

    /** 规则刚变、页面还没收到通知就点了：按最新的规则办。 */
    @Test fun aTapRightAfterThePlatformClosedFollowsTheNewRule() =
        board {
            response = answer(bad(JD), row(LINK))
            val desk = check("$JD\n$LINK")
            config = json(JD_OFF)
            desk.retry(0)
            settle()
            assertEquals(1, uploads().size)
            assertEquals(listOf(EntryState.UNSUPPORTED, EntryState.READY), desk.states())
            assertNotNull(desk.rows().single().card)
        }

    /** 结果回来之前规则已经变了、页面还没收到通知：关着的那一件不出卡。整批在途的整次作废，单独重查的只去掉它那一行。 */
    @Test fun anAnswerThatArrivesBeforeTheNoticeFollowsTheNewRule() {
        board {
            val late = hold()
            val desk = check("$LINK\n$JD")
            config = json(JD_OFF)
            late.complete(answer(row(LINK), row(JD)))
            settle()
            assertTrue(desk.items().isEmpty())
            assertFalse(desk.loading)
        }
        board {
            response = answer(bad(JD), row(LINK))
            val desk = check("$JD\n$LINK")
            val late = hold()
            desk.retry(0)
            settle()
            config = json(JD_OFF)
            late.complete(answer(row(JD)))
            settle()
            assertEquals(listOf(LINK), desk.rows().map { it.hitRaw })
            assertEquals(listOf(EntryState.UNSUPPORTED, EntryState.READY), desk.states())
            assertNull(desk.retrying)
        }
        board {
            val late = hold()
            paste("$LINK\n$JD")
            config = json(JD_OFF)
            late.complete(answer(row(LINK), row(JD)))
            settle()
            assertNull(clipboard.result.value)
        }
    }

    /** 平台关了又开，页面还没来得及处理中间那一次：那次关闭照样算数，卡不能点、不再发、在途的不出结果。 */
    @Test fun aPlatformThatClosedAndReopenedUnnoticedStillCountsAsClosed() {
        board {
            val publish = connectStore()
            response = answer(row(LINK), row(JD))
            val desk = check("$LINK\n$JD")
            val (open, closed) = desk.rows().map { checkNotNull(it.card) }
            publish(JD_OFF)
            publish(ALL_ON)
            assertEquals("前提：还没处理", listOf(EntryState.READY, EntryState.READY), desk.states())
            assertFalse(desk.viewCard(closed))
            assertEquals(listOf(EntryState.READY, EntryState.UNSUPPORTED), desk.states())
            assertTrue(desk.viewCard(open))
        }
        board {
            val publish = connectStore()
            response = OFFLINE
            val desk = check("「甲」$JD\n「乙」$LINK")
            publish(JD_OFF)
            publish(ALL_ON)
            desk.retry(0)
            settle()
            assertEquals(listOf("$JD\n$LINK\n甲", "$LINK\n乙"), uploads())
        }
        for (entrance in listOf("核对页", "半屏")) {
            board {
                val publish = connectStore()
                val late = hold()
                enter(entrance, "$LINK\n$JD")
                late.complete(answer(row(LINK), row(JD)))
                publish(JD_OFF)
                publish(ALL_ON)
                settle()
                assertEquals(entrance, 1, uploads().size)
                assertTrue(
                    entrance,
                    clipboard
                        .linkCheck(ENTRY)
                        ?.items()
                        .orEmpty()
                        .isEmpty(),
                )
                assertNull(entrance, clipboard.result.value)
            }
        }
    }

    // ---------------------------------------------------------------- 一行的重试

    /** 平台关了、那一行已经去掉，原来画出来的按钮才点到：只认它自己那一条，不重查挪上来的另一件；留下的那一行照样能重试。 */
    @Test fun aLateTapOnlyRetriesItsOwnLine() {
        for ((text, gone) in listOf("$JD\n$LINK" to 0, "$LINK\n$JD" to 1)) {
            board {
                response = answer(*text.lines().map { bad(it) }.toTypedArray())
                val desk = check(text)
                val rows = listOf(0, 1).map { checkNotNull(desk.rowAt(it)) }
                switchTo(JD_OFF)
                desk.retry(rows[gone])
                settle()
                assertEquals(text, listOf(text), uploads())
                assertEquals(listOf(LINK), desk.rows().map { it.hitRaw })
                response = answer(row(LINK))
                desk.retry(rows[1 - gone])
                settle()
                assertEquals(listOf(text, LINK), uploads())
                assertNotNull(desk.rows().single().card)
            }
        }
    }

    /** 已经换了一次结果，之前画出来的按钮才点到：不再发一次。重查过的那一行、整次重查的都一样。 */
    @Test fun aTapOnAnOlderAnswerDoesNothing() {
        board {
            response = answer(row(LINK), bad(LINK2))
            val desk = check("$LINK\n$LINK2")
            val old = checkNotNull(desk.rowAt(1))
            response = answer(bad(LINK2))
            desk.retry(old)
            settle()
            desk.retry(old)
            settle()
            assertEquals(2, uploads().size)
            desk.retry(1)
            settle()
            assertEquals("重画以后还能再试", 3, uploads().size)
        }
        board {
            response = OFFLINE
            val desk = check("$LINK\n$LINK2")
            val old = checkNotNull(desk.rowAt(0))
            desk.retry(old)
            settle()
            desk.retry(old)
            settle()
            assertEquals(2, uploads().size)
            desk.retry(0)
            settle()
            assertEquals(3, uploads().size)
        }
    }

    /** 交了两件、只回来一件的错误：核对页和半屏都只再发这一件，不带上另一件；又断网也还是只发它。 */
    @Test fun theOnlyAnswerForTwoProductsIsTriedAgainAlone() {
        board {
            response = answer(bad(LINK))
            val desk = check("$LINK\n$JD")
            assertEquals(1, desk.items().single().number)
            response = OFFLINE
            desk.retry(0)
            settle()
            assertEquals(listOf("net.unavailable"), desk.said())
            response = answer(row(LINK))
            desk.retry(0)
            settle()
            assertEquals(listOf("$LINK\n$JD", LINK, LINK), uploads())
            assertNotNull(desk.rows().single().card)
        }
        board {
            response = answer(bad(LINK))
            paste("$LINK\n$JD")
            clipboard.followRefused(card(), 0)
            settle()
            assertEquals(listOf("$LINK\n$JD", LINK), uploads())
        }
    }

    /** 链接和口令说的是同一件、只有这一句：两处都把它们一起再发。 */
    @Test fun aLinkAndItsTokenAreTriedAgainTogether() {
        board {
            response = answer(bad(LINK))
            val desk = check("$LINK $TOKEN")
            desk.retry(0)
            settle()
            assertEquals(listOf("$LINK\n$TOKEN", "$LINK\n$TOKEN"), uploads())
        }
        board {
            response = answer(bad(LINK))
            paste("$LINK $TOKEN")
            clipboard.followRefused(card(), 0)
            settle()
            assertEquals(listOf("$LINK\n$TOKEN", "$LINK\n$TOKEN"), uploads())
        }
    }

    /** 单独重查也固定点按那一刻的会员账号（03 §4.2）；游客不固定。 */
    @Test fun aRetriedLineKeepsTheAccountThatStartedIt() {
        for (member in listOf("user-a", null)) {
            board {
                account = member
                response = answer(row(LINK), bad(LINK2))
                val desk = check("$LINK\n$LINK2")
                desk.retry(1)
                settle()
                assertEquals(LINK2, uploads().last())
                assertEquals(listOf(member, member), requests.filter { it.operationId == "parseInput" }.map { it.expectedAccount })
            }
        }
    }

    /** 单独重查被限流：进入共享禁用期，期间不再发；别的卡不动。 */
    @Test fun aRetriedLineThatIsLimitedStartsTheWait() =
        board {
            response = answer(row(LINK), bad(LINK2))
            val desk = check("$LINK\n$LINK2")
            val before = desk.rows()[0]
            response = answer(bad(LINK2, 42901))
            desk.retry(1)
            test.testScheduler.runCurrent()
            assertTrue(clipboard.blocked.value)
            desk.retry(1)
            test.testScheduler.runCurrent()
            assertEquals(2, uploads().size)
            assertEquals(before, desk.rows()[0])
        }

    /** 单独重查要求强制更新：去更新，这一行和别的行都不动。 */
    @Test fun aRetriedLineThatNeedsAnUpdateLeadsThere() =
        board {
            var forced = 0
            clipboard.onForceUpdate = { forced += 1 }
            response = answer(row(LINK), bad(LINK2))
            val desk = check("$LINK\n$LINK2")
            val before = desk.rows()
            response = answer(bad(LINK2, 10405))
            desk.retry(1)
            settle()
            assertEquals(1, forced)
            assertEquals(before, desk.rows())
            assertNull(desk.retrying)
        }

    private companion object {
        const val ENTRY = "entry"
        const val LINK2 = "https://e.tb.cn/h.Other1"
        const val THREE = "$LINK\n$LINK2\nhttps://e.tb.cn/h.Other2"
        const val JD = "https://u.jd.com/AbC123"
        const val TOKEN = "￥Zx8Cv7Bn6Mq￥"
        const val ALL_ON = """{"features":{"flags":{}}}"""
        const val JD_OFF = """{"features":{"flags":{"clipboard.enabled.jd":false}}}"""
        const val BOTH_OFF = """{"features":{"flags":{"clipboard.enabled.jd":false,"clipboard.enabled.taobao":false}}}"""
        val OFFLINE = ApiResult.TransportFailure("disconnect", null, null, false)
    }
}
