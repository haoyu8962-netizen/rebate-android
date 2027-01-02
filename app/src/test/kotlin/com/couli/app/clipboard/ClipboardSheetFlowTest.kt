@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.app.clipboard

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.json
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.network.ApiResult
import com.couli.core.router.PrivacyState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 识别半屏的来去：等结果、关掉、只重发一条、看完回来还在、换人就清。真实 AppClipboard，只替换网络、系统剪贴板与时钟。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@Suppress("TooManyFunctions") // 每个用户看得见的结果一条
class ClipboardSheetFlowTest {
    private fun board(
        enabled: Boolean = false,
        block: Clipboard0724Fixture.() -> Unit,
    ) = runTest { Clipboard0724Fixture(this, enabled = enabled).use { it.block() } }

    private fun Clipboard0724Fixture.paste(text: String = LINK) {
        system.content = ClipRead.Text(text)
        clipboard.paste(ManualPasteAction.ENTRY_HOME)
        settle()
    }

    private fun Clipboard0724Fixture.hold() = CompletableDeferred<ApiResult>().also { held += it }

    private fun Clipboard0724Fixture.reply(
        to: CompletableDeferred<ApiResult>,
        answer: ApiResult = Clipboard0724Fixture.success(),
    ) {
        to.complete(answer)
        settle()
    }

    private fun Clipboard0724Fixture.openDetail() = clipboard.onBackStack("ProductDetail", "detail", setOf("detail"))

    private fun Clipboard0724Fixture.home() = clipboard.onBackStack(null, null, emptySet())

    private fun answer(vararg rows: String) = ApiResult.Success(json("""{"results":[${rows.joinToString(",")}]}"""), "trace-000123", null)

    private fun row(
        raw: String,
        key: String,
        availability: String = "ok",
    ) = """{"hit":{"platform":"taobao","kind":"url","raw":"$raw"},"card":{"platform":"taobao","product_key":"$key","title":"商品 $key",""" +
        """"availability":"$availability","rebate_basis":"normal","price_fen":3990,"final_price_fen":2990,"rebate_min_fen":269,""" +
        """"rebate_max_fen":269}}"""

    private fun bad(
        raw: String,
        code: Int,
    ) = """{"hit":{"platform":"taobao","kind":"url","raw":"$raw"},"error_code":$code}"""

    private fun texts(bodies: List<JsonObject>) = bodies.map { it["text"].toString().trim('"') }

    // ---------------------------------------------------------------- 识别中

    /** 手动粘贴与从后台回来的自动识别都先说「在识别」，几件按本机提取出的条数。 */
    @Test
    fun bothWaysOfRecognisingAreShownAsWaiting() {
        board {
            foreground()
            val reply = hold()
            paste("$LINK\n$LINK2")
            assertEquals(ClipboardRecognizing(count = 2, copied = true), clipboard.recognizing.value)
            reply(reply, answer(row(LINK, "tb:1"), row(LINK2, "tb:2")))
            assertNull(clipboard.recognizing.value)
            assertEquals(2, card().count)
        }
        board(enabled = true) {
            val reply = hold()
            foreground()
            assertEquals(ClipboardRecognizing(count = 1, copied = true), clipboard.recognizing.value)
            reply(reply)
            assertEquals(1, card().count)
        }
    }

    /** 淘宝分享文案里一条链接加一条口令说的是同一件：等的时候、出了卡、没出卡都按一件说。 */
    @Test
    fun aShareWithALinkAndATokenIsOneProduct() =
        board {
            foreground()
            for (answer in listOf(
                answer(row(LINK, "tb:1")),
                answer(bad(LINK, 30132)),
                ApiResult.TransportFailure("disconnect", null, null, false),
            )) {
                val reply = hold()
                paste("「保温杯」$LINK $TOKEN")
                assertEquals(1, clipboard.recognizing.value?.count)
                reply(reply, answer)
                assertEquals(1, card().count)
            }
            val reply = hold()
            paste("$LINK $TOKEN\n$LINK2")
            assertEquals("再多一条链接就是两件", 2, clipboard.recognizing.value?.count)
            reply(reply, answer(row(LINK, "tb:1"), bad(LINK2, 30141)))
            assertEquals(2, card().count)
        }

    /** 几条链接是同一件商品，服务端合并成一条：标题按一件说，不管它出不出卡；断网后重试才合并的也一样。 */
    @Test
    fun linksMergedIntoOneProductCountAsOne() =
        board {
            foreground()
            val reply = hold()
            paste("$LINK\n$LINK2")
            assertEquals("还不知道是同一件", 2, clipboard.recognizing.value?.count)
            reply(reply, answer(row(LINK, "tb:1")))
            assertEquals(1, card().count)

            response = answer(row(LINK, "tb:9", "off_shelf"))
            paste("$LINK\n$LINK2")
            assertEquals("这一件没有卡", setOf(0), card().refused.keys)
            assertEquals(1, card().count)

            response = ApiResult.TransportFailure("disconnect", null, null, false)
            paste("$LINK\n$LINK2")
            assertEquals("没查成，按复制的条数", 2, card().count)
            response = answer(row(LINK, "tb:1"))
            clipboard.retry(card(), 0)
            settle()
            assertNotNull(card().rows.single().card)
            assertEquals(1, card().count)
        }

    /** 识别中关掉：这一次作废，结果回来也不弹；再粘贴照常。 */
    @Test
    fun closingWhileWaitingDropsTheAnswer() {
        for (auto in listOf(false, true)) {
            board(enabled = auto) {
                val late = hold()
                foreground()
                if (!auto) paste()
                assertNotNull(clipboard.recognizing.value)
                clipboard.dismissRecognizing()
                assertNull(clipboard.recognizing.value)
                assertFalse("关掉以后别的按钮立刻能点", clipboard.busy.value)
                reply(late)
                assertNull("迟到的结果不再弹", clipboard.result.value)
                paste()
                assertEquals(2, parseBodies().size)
                card()
            }
        }
    }

    /** 换账号、撤回同意、切到基本模式、切环境、离开这一页：马上作废，迟到的结果不给下一个人看。 */
    @Test
    fun whoeverComesNextNeverSeesTheAnswer() {
        for (change in changes() + listOf<Clipboard0724Fixture.() -> Unit>({ clipboard.onBackStack("Help", "help", setOf("help")) })) {
            board {
                foreground()
                val late = hold()
                paste()
                change()
                assertNull(clipboard.recognizing.value)
                reply(late)
                assertNull(clipboard.result.value)
            }
        }
    }

    private fun changes() =
        listOf<Clipboard0724Fixture.() -> Unit>(
            {
                sessionEpoch += 1
                account = "user-b"
                clipboard.onSessionChanged()
            },
            {
                privacy = PrivacyState.BASIC_MODE
                clipboard.onPrivacyChanged(PrivacyState.BASIC_MODE, withdrawn = true)
            },
            { clipboard.onEnvironmentSwitched() },
        )

    // ---------------------------------------------------------------- 看完回来还在

    /** 点卡看详情、在详情里跳去购物 App、再一步步回来：半屏原样还在，不重新识别、不重读剪贴板；关掉以后才没有。 */
    @Test
    fun theSheetIsStillThereAfterTheDetailAndTheShoppingApp() =
        board {
            foreground()
            response = answer(row(LINK, "tb:1"), row(LINK2, "tb:2"))
            paste("$LINK\n$LINK2")
            val before = card()
            clipboard.openCard(before, checkNotNull(before.rows[1].card))
            assertEquals(
                "tb:2",
                navigations
                    .single()
                    .second["product_key"]
                    .toString()
                    .trim('"'),
            )
            openDetail()
            assertNull("详情页上没有半屏", clipboard.result.value)
            background()
            foreground()
            home()
            settle()
            assertEquals(before.rows, card().rows)
            assertEquals(1, parseBodies().size)
            assertEquals(1, system.reads)
            clipboard.openCard(card(), checkNotNull(card().rows[0].card))
            assertEquals("回来以后照常能点", 2, navigations.size)
            openDetail()
            home()
            clipboard.consumeResult(card())
            openDetail()
            home()
            assertNull(clipboard.result.value)
            assertEquals("关闭不动剪贴板", 0, system.writes)
        }

    /** 半屏开着直接切去购物 App 再回来：还在，也不重新播报。 */
    @Test
    fun theSheetSurvivesATripToAnotherApp() =
        board {
            foreground()
            paste()
            val before = card()
            background()
            foreground()
            assertEquals(before.id, card().id)
            assertEquals(before.rows, card().rows)
            clipboard.openCard(card(), checkNotNull(card().rows.single().card))
            assertEquals("ProductDetail", navigations.single().first)
        }

    /** 离开期间换了账号、撤回了同意：回来没有。开着的时候也一样当场关掉。 */
    @Test
    fun anotherPersonNeverSeesAnOldSheet() {
        for (change in changes()) {
            board {
                foreground()
                paste()
                change()
                assertNull("开着的当场关掉", clipboard.result.value)
            }
            board {
                foreground()
                paste()
                clipboard.openCard(card(), checkNotNull(card().rows.single().card))
                openDetail()
                change()
                home()
                assertNull("回来没有", clipboard.result.value)
            }
        }
    }

    // ---------------------------------------------------------------- 只重发这一条

    /** 几件里有一件查不到价格：【稍后再试】只带它自己的链接重发，别的商品和标题里的件数都不动；不读此刻的剪贴板。 */
    @Test
    fun tryingAgainSendsOnlyThatProduct() =
        board {
            foreground()
            response = answer(row(LINK, "tb:1"), row(LINK2, "tb:2", "price_unavailable"), bad(LINK3, 50001))
            paste("$LINK\n$LINK2\n$LINK3")
            val before = card()
            assertEquals(listOf(false, true, true), before.rows.indices.map { clipboard.canRetry(before, it) })
            clipboard.openCard(before, checkNotNull(before.rows[1].card))
            assertTrue("查不到价格的不进详情", navigations.isEmpty())
            system.content = ClipRead.Text("https://e.tb.cn/h.Another")
            val reply = hold()
            clipboard.retry(before, 1)
            settle()
            assertEquals(ClipboardRecognizing(1, copied = true, over = before.id, row = 1), clipboard.recognizing.value)
            assertSame("等的时候原来的内容还在", before, clipboard.result.value)
            clipboard.retry(before, 2)
            settle()
            reply(reply, answer(row(LINK2, "tb:2")))
            assertEquals(listOf("$LINK\n$LINK2\n$LINK3".replace("\n", "\\n"), LINK2), texts(parseBodies()))
            val after = card()
            assertEquals(before.rows[0], after.rows[0])
            assertEquals(before.rows[2], after.rows[2])
            assertFalse("这一件有价格了", clipboard.canRetry(after, 1))
            assertEquals(3, after.count)
            assertEquals(1, system.reads)

            response = answer(bad(LINK3, 30148))
            clipboard.retry(after, 2)
            settle()
            assertEquals(LINK3, texts(parseBodies()).last())
            assertEquals(
                "no_rebate.notice",
                card()
                    .refused
                    .getValue(2)
                    .notice
                    ?.textKey,
            )
        }

    /** 同一份分享里口令那一条没查成：重试只带口令，链接那张卡不动。 */
    @Test
    fun tryingATokenAgainDoesNotSendItsLink() =
        board {
            foreground()
            response = answer(row(LINK, "tb:1"), bad(TOKEN, 50001))
            paste("$LINK $TOKEN")
            val before = card()
            response = answer(bad(TOKEN, 30132))
            clipboard.retry(before, 1)
            settle()
            assertEquals(TOKEN, texts(parseBodies()).last())
            assertEquals(before.rows[0], card().rows[0])
            assertEquals(1, card().count)
            assertEquals(
                "error.30132",
                card()
                    .refused
                    .getValue(1)
                    .notice
                    ?.textKey,
            )
        }

    /** 等的时候关掉：结果回来不再弹。 */
    @Test
    fun closingWhileTryingAgainDropsTheAnswer() =
        board {
            foreground()
            response = answer(row(LINK, "tb:1", "price_unavailable"))
            paste()
            val reply = hold()
            clipboard.retry(card(), 0)
            settle()
            clipboard.consumeResult(card())
            assertFalse(clipboard.busy.value)
            reply(reply)
            assertNull(clipboard.result.value)
        }

    /** 平台的识别期间被关了：不再上传，改说不支持。 */
    @Test
    fun aClosedPlatformIsNotSentAgain() =
        board {
            foreground()
            response = answer(row(LINK, "tb:1", "price_unavailable"))
            paste()
            config = json(CLOSED)
            clipboard.onRulesChanged()
            clipboard.retry(card(), 0)
            settle()
            assertEquals(1, parseBodies().size)
            assertEquals("error.30131", clipboard.result.value.said())
        }

    /** 从别的 App 分享来的两件，一件没查成：【重试】只发没查成的那一件，来历不变，另一张卡不动。 */
    @Test
    fun aSharedPairTriesOnlyTheFailedOneAgain() =
        board {
            foreground()
            response = answer(row(LINK, "tb:1"), bad(LINK2, 50001))
            assertTrue(clipboard.receiveShare("text/plain", "$LINK\n$LINK2"))
            clipboard.onPromptAction()
            settle()
            val before = card()
            assertFalse("分享来的不是复制的", before.copied)
            response = answer(row(LINK2, "tb:2"))
            clipboard.followRefused(before, 1)
            settle()
            assertEquals(LINK2, texts(parseBodies()).last())
            assertEquals(listOf("share_ext", "share_ext"), parseBodies().map { it["scene"].toString().trim('"') })
            assertEquals(before.rows[0], card().rows[0])
            assertNotNull(card().rows[1].card)
            assertTrue(card().refused.isEmpty())
        }

    /** 服务端合并过、又没说是哪一条：那一行没有【重试】，点了也不把整批再发一遍；说得清的那一行照常。 */
    @Test
    fun aRowThatCannotBeTracedHasNoRetry() =
        board {
            foreground()
            response = answer(row(LINK, "tb:1"), """{"error_code":50001}""")
            paste("$LINK\n$LINK2\n$LINK3")
            assertFalse(clipboard.canRetry(card(), 1))
            clipboard.followRefused(card(), 1)
            settle()
            assertEquals(1, parseBodies().size)

            response = answer(bad(LINK2, 50001), """{"error_code":50001}""")
            paste("$LINK\n$LINK2")
            assertEquals("第二条已经有了自己的那一行", listOf(true, false), listOf(0, 1).map { clipboard.canRetry(card(), it) })
        }

    /** 同一批里关掉一个平台：只有那个平台的那一行不再重发，再开也不；别的平台照常重试。 */
    @Test
    fun closingOnePlatformLeavesTheOthersRetryable() =
        board {
            foreground()
            response = answer(bad(LINK, 50001), bad(JD, 50001))
            paste("$LINK\n$JD")
            val open = config
            config = json(JD_CLOSED)
            clipboard.onRulesChanged()
            response = answer(row(LINK, "tb:1"))
            clipboard.followRefused(card(), 0)
            settle()
            assertEquals(LINK, texts(parseBodies()).last())
            assertNotNull(card().rows[0].card)

            config = open
            clipboard.onRulesChanged()
            clipboard.followRefused(card(), 1)
            settle()
            assertEquals("关过的那一条不再发", 2, parseBodies().size)
            assertEquals("error.30131", card().refused[1]?.notice?.textKey)
            assertNotNull("别的那张卡不动", card().rows[0].card)
        }

    /** 整次没查成、期间关过一个平台：重试只发还开着的，关过的那一条另说一句，件数不变。 */
    @Test
    fun tryingTheWholeBatchAgainLeavesOutTheClosedOne() =
        board {
            foreground()
            response = ApiResult.TransportFailure("disconnect", null, null, false)
            paste("$LINK\n$JD")
            val open = config
            config = json(JD_CLOSED)
            clipboard.onRulesChanged()
            config = open
            clipboard.onRulesChanged()
            response = answer(row(LINK, "tb:1"))
            clipboard.followRefused(card(), 0)
            settle()
            assertEquals(LINK, texts(parseBodies()).last())
            assertNotNull(card().rows[0].card)
            assertEquals("error.30131", card().refused[1]?.notice?.textKey)
            assertEquals(2, card().count)
        }

    /** 整次重试后有一条又没查成，旁边还多了关过的那一条：没查成的那一条照样能单独再试。 */
    @Test
    fun aRowStaysRetryableNextToTheClosedOne() =
        board {
            foreground()
            response = ApiResult.TransportFailure("disconnect", null, null, false)
            paste("$LINK\n$JD\n$LINK2")
            config = json(JD_CLOSED)
            clipboard.onRulesChanged()
            response = answer(row(LINK, "tb:1"), """{"error_code":50001}""")
            clipboard.followRefused(card(), 0)
            settle()
            assertEquals("$LINK\\n$LINK2", texts(parseBodies()).last())
            assertEquals(listOf(LINK, LINK2, JD), card().rows.map { it.hitRaw })
            assertEquals(listOf(false, true, false), card().rows.indices.map { clipboard.canRetry(card(), it) })
            response = answer(row(LINK2, "tb:2"))
            clipboard.followRefused(card(), 1)
            settle()
            assertEquals(LINK2, texts(parseBodies()).last())
            assertEquals(setOf(2), card().refused.keys)
        }

    // ---------------------------------------------------------------- 没查成、认不出

    /** 断网、超时、没响应各说各的，都能重试。 */
    @Test
    fun eachKindOfFailureHasItsOwnSentence() {
        for ((kind, sentence) in listOf(
            "disconnect" to "net.unavailable",
            "timeout" to "state.timeout",
            "no_envelope" to "state.load_failed.desc",
        )) {
            board {
                foreground()
                response = ApiResult.TransportFailure(kind, null, null, false)
                paste()
                assertEquals(sentence, clipboard.result.value.said())
                response = Clipboard0724Fixture.success()
                clipboard.followRefused(card(), 0)
                settle()
                assertNotNull(card().rows.single().card)
                assertEquals(1, system.reads)
            }
        }
    }

    /** 剪贴板是空的、没有链接也没有口令：手动粘贴说一声识别不了，不上传；自动识别安静。邀请文字另走邀请条。 */
    @Test
    fun nothingToRecogniseIsSaidOnlyWhenAsked() {
        for (content in listOf(ClipRead.Unavailable, ClipRead.Text(""), ClipRead.Text("今天天气不错"))) {
            board(enabled = true) {
                system.content = content
                foreground()
                assertNull("自动识别不打扰", clipboard.result.value)
                clipboard.paste(ManualPasteAction.ENTRY_HOME)
                settle()
                assertEquals("error.30132", clipboard.result.value.said())
                assertNull(
                    "搜索框留空，不把剪贴板里的字带过去",
                    clipboard.result.value
                        .only()
                        ?.prefill,
                )
                assertEquals(0, parseBodies().size)
                clipboard.followRefused(card(), 0)
                assertEquals("Search" to JsonObject(emptyMap()), navigations.single())
                home()
                assertNull("去搜了就不再摆回来", clipboard.result.value)
            }
        }
    }

    /** 平台没开放返利：只说这一句，没有按钮；维护中的照常出卡，购买稍后再试。 */
    @Test
    fun onlyAPlatformThatIsNotOpenSaysSo() =
        board {
            foreground()
            clipboard.purchaseStatus = { ProductCardMapper.PURCHASE_NOT_LAUNCHED }
            paste()
            val notice =
                checkNotNull(
                    clipboard.result.value
                        .only()
                        ?.notice,
                )
            assertEquals("platform_no_rebate" to null, notice.textKey to notice.action)
            clipboard.purchaseStatus = { ProductCardMapper.PURCHASE_MAINTENANCE }
            paste()
            assertTrue(card().refused.isEmpty())
        }

    /** 行内 10405 照旧进强制更新、不出半屏；行内 42901 照旧启动等待期，等待期里半屏的按钮不执行。 */
    @Test
    fun forcedUpdateAndTheWaitStayAsTheyWere() =
        board {
            var forced = 0
            clipboard.onForceUpdate = { forced += 1 }
            foreground()
            response = answer(row(LINK, "tb:1"), bad(LINK2, 10405))
            paste("$LINK\n$LINK2")
            assertEquals(1, forced)
            assertNull(clipboard.result.value)
            system.content = ClipRead.Text("$LINK\n$LINK2")
            val reply = hold()
            clipboard.paste(ManualPasteAction.ENTRY_HOME)
            test.testScheduler.runCurrent()
            reply.complete(answer(row(LINK, "tb:1"), bad(LINK2, 42901)))
            test.testScheduler.runCurrent()
            assertTrue(clipboard.blocked.value)
            val shown = card()
            clipboard.openCard(shown, checkNotNull(shown.rows[0].card))
            clipboard.followRefused(shown, 1)
            clipboard.retry(shown, 1)
            test.testScheduler.runCurrent()
            assertTrue(navigations.isEmpty())
            assertEquals(2, parseBodies().size)
        }

    /** 自动识别到的全是不支持的链接时不打扰；同一次里还有别的商品时，它也占一行，和标题里的件数对得上。 */
    @Test
    fun autoNeverTalksAboutUnsupportedLinks() {
        board(enabled = true) {
            response = answer(bad(LINK, 30131))
            foreground()
            assertEquals(1, parseBodies().size)
            assertNull(clipboard.result.value)
        }
        board(enabled = true) {
            response = answer(row(LINK, "tb:1"), bad(LINK2, 30131))
            system.content = ClipRead.Text("$LINK\n$LINK2")
            foreground()
            assertEquals(2, card().rows.size)
            assertEquals(2, card().count)
            assertEquals(setOf(1), card().refused.keys)
            assertEquals(
                "error.30131",
                card()
                    .refused
                    .getValue(1)
                    .notice
                    ?.textKey,
            )
        }
    }

    // ---------------------------------------------------------------- 邀请条

    /** 游客点【绑定】：只记下，轻提示说记下了；不发请求、不去登录。 */
    @Test
    fun bindingAnInviteAsAGuestOnlyWritesItDown() {
        for (auto in listOf(true, false)) {
            board(enabled = auto) {
                system.content = ClipRead.Text("邀请码 K7M2QX")
                foreground()
                if (auto) {
                    clipboard.onPromptAction(checkNotNull(clipboard.prompt.value).id)
                } else {
                    clipboard.paste(ManualPasteAction.ENTRY_HOME)
                    settle()
                    clipboard.confirmManualInvite(clipboard.result.value as ClipboardResult.InviteConfirm)
                }
                val notice = clipboard.result.value as ClipboardResult.Notice
                assertEquals("已记下好友邀请码 K7M2QX", notice.text)
                assertTrue(notice.done)
                assertEquals("K7M2QX", clipboard.pendingInvite.peek())
                assertTrue(requests.isEmpty() && navigations.isEmpty())
            }
        }
    }

    private companion object {
        const val LINK2 = "https://e.tb.cn/h.Second"
        const val LINK3 = "https://e.tb.cn/h.Third"
        const val JD = "https://item.jd.com/100200.html"
        const val JD_CLOSED = """{"clipboard":{"consent_version":"1"},"features":{"flags":{"clipboard.enabled.jd":false}}}"""
        const val TOKEN = "￥Zx8Cv7Bn6Mq￥"
        const val CLOSED = """{"clipboard":{"consent_version":"1"},"features":{"flags":{"clipboard.enabled.taobao":false}}}"""
    }
}
