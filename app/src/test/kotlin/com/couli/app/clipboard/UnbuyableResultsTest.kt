@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.app.clipboard

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.json
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.network.ApiResult
import com.couli.core.router.PrivacyState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 识别半屏里买不了的商品（BR-PRICE-14「点购买时下架怎么显示」、BR-PRICE-08「无返利不出卡」）：不出卡，一句话加一个按钮；这次使用里再遇到同一件还是
 * 那一句，不管是哪个入口先知道的。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class UnbuyableResultsTest {
    private fun board(block: Clipboard0724Fixture.() -> Unit) =
        runTest {
            Clipboard0724Fixture(this, enabled = false).use {
                it.account = "user-a"
                it.foreground()
                it.block()
            }
        }

    private fun Clipboard0724Fixture.paste(
        vararg rows: String,
        text: String = LINK,
    ): ClipboardResult.CardList {
        response = rows(*rows)
        return pasteText(text)
    }

    private fun Clipboard0724Fixture.pasteText(text: String): ClipboardResult.CardList {
        clipboard.result.value?.let(clipboard::consumeResult)
        system.content = ClipRead.Text(text)
        clipboard.paste(ManualPasteAction.ENTRY_HOME)
        settle()
        return card()
    }

    private fun rows(vararg rows: String): ApiResult = ApiResult.Success(json("""{"results":[${rows.joinToString(",")}]}"""), "trace", null)

    private fun goods(
        key: String = "tb:1",
        basis: String = "normal",
        availability: String = "ok",
        title: String? = TITLE,
        rebate: Int? = if (basis == "normal") 269 else 0,
    ): String {
        val jd = key.startsWith("jd:")
        val platform = if (jd) "jd" else "taobao"
        val raw =
            if (jd) {
                JD
            } else if (title == OTHER) {
                LINK2
            } else {
                LINK
            }
        val named = title?.let { "\"$it\"" }
        return """{"hit":{"platform":"$platform","kind":"url","raw":"$raw"},"card":{"product_key":"$key","item_ref":"v1.ref.sig",
            "platform":"$platform","title":$named,"image":"https://img.example.test/1.jpg","price_fen":2990,"final_price_fen":2990,"coupon_fen":0,"rebate_min_fen":$rebate,
            "rebate_max_fen":$rebate,"rebate_basis":"$basis","availability":"$availability"}}"""
    }

    private fun coded(
        code: Int,
        raw: String = LINK,
    ) = """{"hit":{"platform":"taobao","kind":"url","raw":"$raw"},"error_code":$code}"""

    private fun ClipboardResult.CardList.said(): List<String?> = rows.indices.map { refused[it]?.notice?.textKey }

    @Test
    fun aRefusedProductStaysRefusedWhenItIsPastedAgain() {
        for ((answer, sentence) in listOf(
            goods(basis = "no_rebate") to "no_rebate.notice",
            goods(availability = "off_shelf") to "error.30141",
        )) {
            board {
                assertEquals(listOf(sentence), paste(answer).said())
                val again = paste(goods())
                assertEquals("接口又说能买，也还是那一句", listOf(sentence), again.said())
                clipboard.openCard(again, checkNotNull(again.rows.single().card))
                assertTrue("没有卡可点，不进详情", navigations.isEmpty())
                assertEquals("换一件照常出卡", listOf(null), paste(goods("tb:2")).said())
            }
        }
    }

    /** 搜索、详情里先知道的也算；转不了链的商品说它自己的那一句。 */
    @Test
    fun whatAnotherPageLearnedCountsHereToo() {
        for ((code, sentence) in listOf(30141 to "error.30141", 30148 to "no_rebate.notice", 30121 to "error.30121")) {
            board {
                unbuyable.record("taobao", "tb:1", code)
                assertEquals(listOf(sentence), paste(goods()).said())
            }
        }
    }

    /** 新的说法更准：之前说暂无返利，这次说已下架，照这次的说。 */
    @Test
    fun aNewRefusalReplacesTheOldSentence() =
        board {
            paste(goods(basis = "no_rebate"))
            assertEquals(listOf("error.30141"), paste(goods(availability = "off_shelf")).said())
            assertEquals(listOf("error.30141"), paste(goods()).said())
        }

    @Test
    fun similarOnesAreSearchedOnTheSamePlatformWithoutTheProductItself() =
        board {
            val shown = paste(goods(basis = "no_rebate"))
            clipboard.followRefused(shown, 0)
            clipboard.followRefused(shown, 0)
            assertEquals("Search" to json("""{"q":"$TITLE","platform":"taobao"}"""), navigations.single())
            assertEquals("tb:1", routing.similarOrigins.claim("search", TITLE, "taobao")?.productKey)
            assertNull("搜索页上没有它", clipboard.result.value)
        }

    // ---------------------------------------------------------------- 从搜索页返回（BR-PRICE-08 细则「不动原卡」）

    private fun Clipboard0724Fixture.searchPage(under: String? = null) =
        clipboard.onBackStack("Search", "search", setOfNotNull(under, "search"))

    private fun Clipboard0724Fixture.home() = clipboard.onBackStack(null, null, emptySet())

    /** 去搜了相似再返回：还是那条提示，还能再点；不重新识别，也不读剪贴板。 */
    @Test
    fun theSentenceIsStillThereAfterComingBackFromTheSearch() =
        board {
            clipboard.followRefused(paste(goods(basis = "no_rebate")), 0)
            val before = system.reads to requests.size
            searchPage()
            assertNull(clipboard.result.value)
            home()
            settle()
            assertEquals(listOf("no_rebate.notice"), card().said())
            assertEquals("不读剪贴板、不发请求", before, system.reads to requests.size)
            clipboard.followRefused(card(), 0)
            assertEquals(2, navigations.size)
            searchPage()
            home()
            clipboard.consumeResult(card())
            searchPage()
            home()
            assertNull("用户关掉以后不再出现", clipboard.result.value)
        }

    /** 几件一起识别的：返回后别的商品也都在，照常能点开；离开期间又知道买不了的那件也收起。 */
    @Test
    fun theWholeBatchIsStillThereAfterComingBack() =
        board {
            val text = "$LINK\n$LINK2\n$LINK3 「$THIRD」"
            val batch = arrayOf(goods(basis = "no_rebate"), goods("tb:2", title = OTHER), coded(30148, LINK3))
            clipboard.followRefused(paste(*batch, text = text), 2)
            assertEquals("Search" to json("""{"q":"$THIRD","platform":"taobao"}"""), navigations.single())
            searchPage()
            clipboard.onBackStack("ProductDetail", "detail", setOf("search", "detail"))
            searchPage()
            home()
            assertEquals(listOf("no_rebate.notice", null, "no_rebate.notice"), card().said())
            clipboard.followRefused(card(), 0)
            searchPage()
            unbuyable.record("taobao", "tb:2", 30141)
            home()
            assertEquals(listOf("no_rebate.notice", "error.30141", "no_rebate.notice"), card().said())
            assertEquals(1, parseBodies().size)
        }

    /** 去搜到了别的商品、跳去购物 App 再回来，是常走的路：返回后提示还在。 */
    @Test
    fun aTripToTheShoppingAppDoesNotLoseIt() =
        board {
            clipboard.followRefused(paste(goods(basis = "no_rebate")), 0)
            searchPage()
            background()
            foreground()
            clipboard.onSensitiveOverlay()
            home()
            assertEquals(listOf("no_rebate.notice"), card().said())
        }

    /** 在别的页面上弹出来的，回到那一页才出现；那一页关掉了就不再出现。 */
    @Test
    fun itComesBackOnlyOnThePageItStartedFrom() =
        board {
            clipboard.onBackStack("Favorites", "fav", setOf("fav"))
            clipboard.followRefused(paste(goods(basis = "no_rebate")), 0)
            searchPage(under = "fav")
            clipboard.onBackStack("Favorites", "fav", setOf("fav"))
            assertEquals(listOf("no_rebate.notice"), card().said())
            clipboard.followRefused(card(), 0)
            searchPage(under = "fav")
            home()
            assertNull(clipboard.result.value)
        }

    /** 换账号、重新登录、撤回同意：当时就清掉，返回不出现。 */
    @Test
    fun anotherLoginOrWithdrawnConsentClearsIt() {
        val changes =
            listOf<Clipboard0724Fixture.() -> Unit>(
                {
                    account = "user-b"
                    sessionEpoch += 1
                    clipboard.onSessionStored()
                },
                { sessionEpoch += 1 }, // 登录已经换了，通知还没到
                {
                    clipboard.onPrivacyChanged(PrivacyState.BASIC_MODE, withdrawn = true)
                    privacy = PrivacyState.BASIC_MODE
                    privacy = PrivacyState.CONSENTED // 又同意了，也不该再出现
                },
                { clipboard.onEnvironmentSwitched() },
            )
        for (change in changes) {
            board {
                clipboard.followRefused(paste(goods(basis = "no_rebate")), 0)
                searchPage()
                change()
                home()
                settle()
                assertNull(clipboard.result.value)
            }
        }
    }

    /** 离开期间有了新的识别结果：以新的为准，旧的不再出现。 */
    @Test
    fun aNewerResultReplacesIt() =
        board {
            clipboard.followRefused(paste(goods(basis = "no_rebate")), 0)
            searchPage()
            clipboard.consumeResult(paste(goods("tb:2")))
            home()
            assertNull(clipboard.result.value)
        }

    // ---------------------------------------------------------------- 搜索页选哪个平台

    /** 没有标题：【用商品名搜索】照 30132 的规则预填，平台仍是原商品的；它自己不在结果里。 */
    @Test
    fun withoutATitleTheWayOnIsSearchingByNameOnTheSamePlatform() {
        for (nameless in listOf("", null)) {
            board {
                val shown = paste(goods("jd:1", "no_rebate", title = nameless), text = JD)
                assertEquals("没有标题不显示成别的字", null, shown.refused.getValue(0).title)
                clipboard.followRefused(shown, 0)
                assertEquals("没有名字就不猜", "Search" to json("""{"platform":"jd"}"""), navigations.single())
                assertEquals("jd:1", routing.similarOrigins.claim("search", null, "jd")?.productKey)
            }
        }
    }

    /** 标题字段是 null、没有这个字段，都用复制的文字里的商品名。 */
    @Test
    fun aMissingTitleFallsBackToTheCopiedName() {
        val withNull = goods(basis = "no_rebate", title = null)
        for (answer in listOf(withNull, withNull.replace(""""title":null,""", ""))) {
            board {
                val shown = paste(answer, text = "「$TITLE」$LINK")
                assertEquals(TITLE, shown.refused.getValue(0).title)
                clipboard.followRefused(shown, 0)
                assertEquals("Search" to json("""{"q":"$TITLE","platform":"taobao"}"""), navigations.single())
            }
        }
    }

    /** 只回了错误码、没有卡：也留在半屏里说清，商品名取复制的文字里那个。 */
    @Test
    fun anAnswerWithoutACardIsAlsoOneSentence() {
        for ((code, sentence) in listOf(30141 to "error.30141", 30148 to "no_rebate.notice", 30121 to "error.30121")) {
            board {
                val shown = paste(coded(code), text = "「$TITLE」$LINK")
                assertEquals(listOf(sentence), shown.said())
                clipboard.followRefused(shown, 0)
                assertEquals("Search" to json("""{"q":"$TITLE","platform":"taobao"}"""), navigations.single())
            }
        }
    }

    /** 几件一起：买不了的各占一行，其余照常出卡、照常能点开。 */
    @Test
    fun inABatchOnlyTheRefusedOnesLoseTheirCards() =
        board {
            unbuyable.record("taobao", "tb:1", 30141)
            val shown =
                paste(
                    goods("tb:1"),
                    goods("tb:2", title = OTHER),
                    coded(30148, LINK3),
                    text = "$LINK\n$LINK2\n$LINK3 「$THIRD」",
                )
            assertEquals(listOf("error.30141", null, "no_rebate.notice"), shown.said())
            assertEquals(listOf(TITLE, THIRD), listOf(0, 2).map { shown.refused.getValue(it).title })
            clipboard.openCard(shown, checkNotNull(shown.rows[1].card))
            assertEquals("ProductDetail", navigations.single().first)
        }

    /** 结论属于发请求那一刻的登录：换了账号，之前知道的都不算，这一次的也不记到新账号名下。 */
    @Test
    fun anotherAccountStartsWithoutTheRecord() =
        board {
            paste(goods(basis = "no_rebate"))
            account = "user-b"
            sessionEpoch += 1
            clipboard.onSessionStored()
            settle()
            assertEquals("换账号后照常出卡", listOf(null), paste(goods()).said())

            val late = CompletableDeferred<ApiResult>()
            held += late
            clipboard.result.value?.let(clipboard::consumeResult)
            clipboard.paste(ManualPasteAction.ENTRY_HOME)
            settle()
            sessionEpoch += 1
            late.complete(rows(goods(basis = "no_rebate")))
            settle()
            assertNull(unbuyable.code("taobao", "tb:1"))
        }

    /** 平台暂不支持返利是平台的事：说平台那一句，不记成这件商品买不了。 */
    @Test
    fun aPlatformProblemIsNotRememberedAgainstTheProduct() =
        board {
            clipboard.purchaseStatus = { "not_launched" }
            paste(goods(basis = "no_rebate"))
            clipboard.purchaseStatus = { "on" }
            assertNull(unbuyable.code("taobao", "tb:1"))
            assertEquals(listOf(null), paste(goods()).said())
        }

    /** 查不到价格不是「暂无返利」。返利金额没给或不合理的，当次照旧说那一句，但服务端没说它没有返利，不记下来。 */
    @Test
    fun missingFactsAreNotARefusal() {
        board {
            assertEquals(listOf(null), paste(goods(basis = "no_rebate", availability = "price_unavailable")).said())
            assertNull(unbuyable.code("taobao", "tb:1"))
        }
        for (rebate in listOf(null, -1)) {
            board {
                assertEquals(listOf("no_rebate.notice"), paste(goods(rebate = rebate)).said())
                assertNull("$rebate", unbuyable.code("taobao", "tb:1"))
                assertEquals("下次给了金额照常出卡", listOf(null), paste(goods()).said())
            }
        }
    }

    private companion object {
        const val TITLE = "儿童保温杯"
        const val OTHER = "降噪耳机"
        const val THIRD = "折叠雨伞"
        const val LINK2 = "https://e.tb.cn/h.GhIjKl?tk=Zw34"
        const val JD = "https://u.jd.com/AbC123"
        const val LINK3 = "https://e.tb.cn/h.MnOpQr?tk=Uv56"
    }
}
