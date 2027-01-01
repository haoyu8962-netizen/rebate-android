package com.couli.app.share

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.ClipboardResult
import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.RouteDestination
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.favorites
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.network.ApiResult
import com.couli.core.router.PrivacyState
import com.couli.feature.product.ShareHandoff
import com.couli.feature.product.SharePayload
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 分享赚选品页（F-SHARE-11）：识别、选中、生成三步都由用户点；选品本身不转链、不生成分享链接。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class ShareHubTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }

    @After fun close() = host.close()

    private fun launch(reply: () -> ApiResult = { MeVisualFixtures.ok(favorites()) }) {
        host.start(HUB)
        host.api.reply = { reply() }
        host.show { ShareHubRoute(host.access, host.clipboard.clipboard, host.share) {} }
    }

    @Test fun pasteOnlyFillsTheFieldAndOnlyOnTap() {
        launch()
        assertEquals(0, host.clipboard.system.reads)
        rule.onNodeWithTag("hub.paste").performClick()
        rule.onNodeWithText(LINK).assertExists()
        assertEquals(1, host.clipboard.system.reads)
        assertTrue(host.clipboard.requests.isEmpty())
        rule.runOnUiThread { host.clipboard.privacy = PrivacyState.BASIC_MODE }
        rule.onNodeWithTag("hub.paste").performClick()
        assertEquals(1, host.clipboard.system.reads)
    }

    @Test fun recognisingNeverOpensOrCreatesAShareLink() {
        launch()
        rule.onNode(hasSetTextAction()).performTextReplacement(LINK)
        assertTrue(host.clipboard.requests.isEmpty())
        recognise()
        assertTrue(host.clipboard.navigations.isEmpty())
        rule.onNodeWithTag("hub.share").performClick()
        val (route, params) = host.clipboard.navigations.single()
        assertEquals("ProductShare", route)
        assertEquals(setOf("platform", "product_key"), params.keys)
        assertTrue(host.sent("createShare").isEmpty())
    }

    // ---------------------------------------------------------------- 两张卡常驻

    @Test fun bothWaysToPickAreOpenFromTheStart() {
        launch { MeVisualFixtures.ok(favorites(favorite("jd:1", "收藏的茶杯"))) }
        rule.onNodeWithTag("hub.parse").assertExists()
        rule.onNodeWithText("收藏的茶杯", substring = true).assertExists()
        assertEquals(1, host.sent("listFavorites").size)
        recognise(LINK)
        rule.onNodeWithText("0724商品", substring = true).assertExists()
        rule.onNodeWithText("收藏的茶杯", substring = true).assertExists()
        assertEquals(1, host.sent("listFavorites").size)
    }

    /** 每一行的【去分享】打开的就是那一行：筛过平台、翻过页、另一张卡里识别过之后也一样。 */
    @Test fun everyRowSharesItsOwnProduct() {
        var page =
            JsonObject(
                favorites(favorite("jd:1", "甲"), taobao("tb:1", "乙"), favorite("jd:2", "丙")) + ("next_cursor" to JsonPrimitive("more")),
            )
        launch { MeVisualFixtures.ok(page) }
        shareRow("丙")
        assertEquals("jd:2", lastShared())
        rule.onNodeWithTag("hub.platform.taobao").performScrollTo().performClick()
        rule.onAllNodesWithTag("hub.product").assertCountEquals(1)
        shareRow("乙")
        assertEquals("tb:1", lastShared())
        rule.onNodeWithTag("hub.platform.pdd").performScrollTo().performClick()
        rule.onAllNodesWithTag("hub.product").assertCountEquals(0)
        rule.onNodeWithText("已加载的收藏中没有匹配商品").assertExists()
        rule.onNodeWithText("全部").performScrollTo().performClick()
        page = favorites(favorite("jd:9", "丁"))
        rule.onNodeWithText("加载更多").performScrollTo().performClick()
        recognise(LINK)
        shareRow("甲")
        assertEquals("jd:1", lastShared())
        shareRow("丁")
        assertEquals("jd:9", lastShared())
        shareRow("0724商品")
        assertEquals("tb:0724", lastShared())
        assertTrue(host.sent("createShare").isEmpty())
    }

    /** 没能打开分享页：只在点的那一行说明，别的行和收藏都还在。 */
    @Test fun aRowThatCannotOpenSaysSoItself() {
        launch { MeVisualFixtures.ok(favorites(favorite("jd:1", "甲"), favorite("jd:2", "乙"))) }
        rule.runOnUiThread { host.env.routes -= "ProductShare" }
        shareRow("乙")
        assertTrue(host.clipboard.navigations.isEmpty())
        rule.onAllNodesWithText(CHANGED).assertCountEquals(1)
        rule.onAllNodesWithTag("hub.product").assertCountEquals(2)
    }

    @Test fun managingFavoritesNeedsTheFavoritesPage() {
        launch()
        rule.onNodeWithText("管理收藏").assertDoesNotExist()
    }

    @Test fun managingFavoritesOpensTheFavoritesPage() {
        host.env.routes += "Favorites"
        launch()
        rule.onNodeWithText("管理收藏").performScrollTo().performClick()
        assertEquals(
            "Favorites",
            host.env.opened
                .single()
                .first,
        )
    }

    @Test fun rulesAreHiddenUntilTheyAreConfigured() {
        launch()
        rule.onNodeWithText("分享规则").assertDoesNotExist()
    }

    @Test fun rulesOpenTheConfiguredArticle() {
        host.env.routes += "Help"
        host.config = json("""{"help_links":{"share_rules":{"route":"Help","params":{"article_id":"rules-1"}}}}""")
        launch()
        rule.onNodeWithText("分享规则").performClick()
        assertEquals("Help" to json("""{"article_id":"rules-1"}"""), host.env.opened.single())
    }

    // ---------------------------------------------------------------- 识别失败：是哪一条、能改、能搜

    /** 三条里第二条没认出来：【修改】拿出来的正好是第二条，改完只换这一段，旧结果撤下，不自动再查。 */
    @Test fun fixingAFailedLinkTouchesOnlyThatLink() {
        launch()
        host.clipboard.response =
            results("""{"card":${card("jd:1", "甲")}}""", """{"error_code":30132}""", """{"card":${card("jd:3", "丙")}}""")
        recognise("\n\n  🎉 $JD 「甲」\n\n\n$LINK\n\n🎁 $JD2 「丙」\n")
        rule.onNodeWithText("第 2 条").assertExists()
        rule.onNodeWithText("这个链接或口令暂时识别不了").assertExists()
        rule.onNodeWithTag("rebate.fix.2").performScrollTo().performClick()
        field("rebate.fix.input").assert(textMatcher(LINK))
        field("rebate.fix.input").performTextReplacement(OTHER)
        rule.onNodeWithTag("rebate.fix.confirm").performClick()
        field("hub.input").assert(textMatcher("\n\n  🎉 $JD 「甲」\n\n\n$OTHER\n\n🎁 $JD2 「丙」\n"))
        rule.onAllNodesWithTag("hub.product").assertCountEquals(0)
        rule.onNodeWithText("第 2 条").assertDoesNotExist()
        assertEquals(1, host.clipboard.parseBodies().size)
    }

    /** 同一个坏链接贴了两次：各按自己的位置改。 */
    @Test fun theSameBadLineTwiceIsFixedByPosition() {
        launch()
        host.clipboard.response = results("""{"card":${card("jd:1", "甲")}}""", """{"card":${card("jd:3", "丙")}}""")
        recognise("$JD\nabc123xyz\n$JD2\nabc123xyz")
        rule.onNodeWithTag("rebate.fix.2").assertExists()
        rule.onNodeWithTag("rebate.fix.4").performScrollTo().performClick()
        field("rebate.fix.input").performTextReplacement(OTHER)
        rule.onNodeWithTag("rebate.fix.confirm").performClick()
        field("hub.input").assert(textMatcher("$JD\nabc123xyz\n$JD2\n$OTHER"))
    }

    /** 没取到商品名：带着平台去搜索，搜索框留空。 */
    @Test fun aFailedLinkWithoutATitleSearchesItsPlatformOnly() {
        launch()
        for (code in listOf(30131, 30132)) {
            host.clipboard.navigations.clear()
            host.clipboard.response = results("""{"error_code":$code}""")
            recognise(LINK)
            rule.onNodeWithTag("rebate.fix.1").assertExists()
            rule.onNodeWithText("用商品名搜索").performScrollTo().performClick()
            assertEquals("$code", "Search" to json("""{"platform":"taobao"}"""), host.clipboard.navigations.single())
        }
    }

    /** 平台的识别关着：不上传，每一条都说清，各能改、能搜。 */
    @Test fun linksOfAClosedPlatformAreListedOneByOne() {
        launch()
        host.clipboard.config = json("""{"features":{"flags":{"clipboard.enabled.jd":false}}}""")
        recognise("$JD\n$JD2 「保温杯」")
        assertTrue(host.clipboard.parseBodies().isEmpty())
        rule.onNodeWithTag("rebate.fix.1").assertExists()
        rule.onNodeWithTag("rebate.fix.2").assertExists()
        rule.onNodeWithTag("rebate.entry.search.1").performScrollTo().performClick()
        rule.onNodeWithTag("rebate.entry.search.2").performScrollTo().performClick()
        val opened = host.clipboard.navigations.map { it.second }
        assertEquals(listOf(json("""{"platform":"jd"}"""), json("""{"q":"保温杯","platform":"jd"}""")), opened)
    }

    // ---------------------------------------------------------------- 暂无返利、已下架、价格过期

    @Test fun noRebateAndOffShelfAreToldApartAndLeadToSimilarOnes() {
        launch()
        val none = card("jd:1", "保温杯", "no_rebate")
        val off = card("jd:1", "保温杯").replace("\"availability\":\"ok\"", "\"availability\":\"off_shelf\"")
        val cases =
            listOf(
                """{"card":$none}""" to "这件商品暂无返利",
                """{"error_code":30148}""" to "这件商品暂无返利",
                """{"card":$off}""" to "商品已下架",
                """{"error_code":30141}""" to "商品已下架",
            )
        for ((row, sentence) in cases) {
            host.clipboard.navigations.clear()
            host.clipboard.response = results(row)
            recognise("$JD 「保温杯」")
            rule.onNodeWithText(sentence).assertExists()
            // 说的是这件商品，不是链接没认出来：没有【修改】；只有一件时不写标题
            rule.onNodeWithText("修改").assertDoesNotExist()
            rule.onNode(textMatcher("保温杯")).assertDoesNotExist()
            rule.onNodeWithTag("hub.share").assertDoesNotExist()
            rule.onNodeWithText("搜相似商品").performScrollTo().performClick()
            assertEquals(row, "Search" to json("""{"q":"保温杯","platform":"jd"}"""), host.clipboard.navigations.single())
        }
        assertTrue(host.sent("createShare").isEmpty())
    }

    @Test fun withoutATitleTheWayOnIsSearchingByName() {
        launch()
        for (row in listOf("""{"card":${card("jd:1", "", "no_rebate")}}""", """{"error_code":30148}""", """{"error_code":30141}""")) {
            host.clipboard.navigations.clear()
            host.clipboard.response = results(row)
            recognise(JD)
            rule.onNodeWithText("搜相似商品").assertDoesNotExist()
            rule.onNodeWithText("修改").assertDoesNotExist()
            rule.onNodeWithText("用商品名搜索").performScrollTo().performClick()
            assertEquals(row, "Search" to json("""{"platform":"jd"}"""), host.clipboard.navigations.single())
        }
        assertTrue(host.sent("createShare").isEmpty())
    }

    /** 转不了链是这件商品的事；平台暂不支持返利时，这一行什么按钮都没有。 */
    @Test fun aProductOrPlatformProblemIsNotFixedByChangingTheLink() {
        launch()
        host.clipboard.response = results("""{"error_code":30121}""")
        recognise("$JD 「保温杯」")
        rule.onNodeWithText("搜相似商品").assertExists()
        rule.onNodeWithText("修改").assertDoesNotExist()
        rule.runOnUiThread {
            host.clipboard.clipboard.purchaseStatus = { ProductCardMapper.PURCHASE_NOT_LAUNCHED }
            host.clipboard.clipboard.onPurchaseStatusChanged()
        }
        host.clipboard.response = results("""{"card":${card("jd:1", "保温杯")}}""")
        recognise("$JD 「保温杯」")
        rule.onNodeWithText("暂不支持返利", substring = true).assertExists()
        listOf("修改", "搜相似商品", "用商品名搜索").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
    }

    /** 刚识别出来没有返利或已下架的商品，收藏里的旧卡也不能再分享；改了输入、再识别别的，也不回来。 */
    @Test fun aProductJustFoundUnshareableLeavesTheFavoritesToo() {
        val off = card("jd:2", "乙").replace("\"availability\":\"ok\"", "\"availability\":\"off_shelf\"")
        launch { MeVisualFixtures.ok(favorites(favorite("jd:1", "甲"), favorite("jd:2", "乙"), favorite("jd:3", "丙"))) }
        host.clipboard.response = results("""{"card":${card("jd:1", "甲", "no_rebate")}}""", """{"card":$off}""")
        recognise("$JD\n$JD2")
        rule.onAllNodesWithTag("hub.product").assertCountEquals(1)
        host.clipboard.response = results("""{"card":${card("jd:9", "丁")}}""")
        recognise(JD)
        rule.onAllNodesWithTag("hub.product").assertCountEquals(2)
        shareRow("丙")
        assertEquals("jd:3", lastShared())
        host.clipboard.response = results("""{"card":${card("jd:3", "丙", "no_rebate")}}""")
        recognise(JD)
        rule.onAllNodesWithTag("hub.product").assertCountEquals(0)
        rule.onNodeWithText("有 3 件收藏的商品暂时看不到").assertExists()
        assertEquals(1, host.clipboard.navigations.size)
    }

    /** 再识别到同一件，接口却说能买：还是原来那一句和原来的去处，不出卡。 */
    @Test fun theSameProductKeepsItsAnswerWhenRecognisedAgain() {
        launch()
        val none = card("jd:1", "保温杯", "no_rebate")
        host.clipboard.response = results("""{"card":$none}""")
        recognise("$JD 「保温杯」")
        host.clipboard.response = results("""{"card":${card("jd:1", "保温杯")}}""", """{"card":${card("jd:2", "甲")}}""")
        recognise("$JD\n$JD2")
        rule.onNodeWithText("这件商品暂无返利").assertExists()
        rule.onAllNodesWithTag("hub.product").assertCountEquals(1)
        rule.onAllNodesWithText(CHANGED).assertCountEquals(0)
        rule.onNodeWithText("搜相似商品").performScrollTo().performClick()
        assertEquals("Search" to json("""{"q":"保温杯","platform":"jd"}"""), host.clipboard.navigations.single())
        shareRow("甲")
        assertEquals("jd:2", lastShared())
    }

    /** 别的页面先知道买不了的商品：识别到它不出卡，收藏里没有它；换一次登录后照常出现。 */
    @Test fun whatAnotherPageLearnedCountsHereToo() {
        launch { MeVisualFixtures.ok(favorites(favorite("jd:1", "甲"), favorite("jd:2", "乙"))) }
        rule.runOnUiThread { host.clipboard.unbuyable.record("jd", "jd:1", 30141) }
        host.clipboard.response = results("""{"card":${card("jd:1", "甲")}}""")
        recognise(JD)
        rule.onNodeWithText("商品已下架").assertExists()
        rule.onAllNodesWithTag("hub.product").assertCountEquals(1)
        shareRow("乙")
        assertEquals("jd:2", lastShared())
        rule.onNodeWithText("搜相似商品").performScrollTo().performClick()
        assertEquals("Search" to json("""{"q":"甲","platform":"jd"}"""), host.clipboard.navigations.last())
        assertTrue(host.sent("createShare").isEmpty())
    }

    /** 去搜了相似再返回：输入和结果都还在，不重新识别（BR-PRICE-08 细则「不动原卡」）；换了登录就没有了。 */
    @Test fun theResultIsStillThereAfterSearchingForSimilarOnes() {
        var covered by mutableStateOf(false)
        host.start(HUB)
        host.api.reply = { MeVisualFixtures.ok(favorites()) }
        host.show { if (!covered) ShareHubRoute(host.access, host.clipboard.clipboard, host.share) {} }

        fun searchAndReturn(away: () -> Unit = {}) {
            rule.runOnUiThread {
                host.clipboard.clipboard.onBackStack("Search", "search", setOf("entry", "search"))
                covered = true
            }
            rule.waitForIdle()
            rule.runOnUiThread(away)
            rule.runOnUiThread {
                host.clipboard.clipboard.onBackStack(HUB, "entry", setOf("entry"))
                covered = false
            }
            rule.waitForIdle()
        }
        host.clipboard.response =
            results("""{"card":${card("jd:1", "保温杯", "no_rebate")}}""", """{"card":${card("jd:2", "", "no_rebate")}}""")
        recognise("$JD\n$JD2")
        rule.onNodeWithText("搜相似商品").performScrollTo().performClick()
        searchAndReturn()
        rule.onAllNodesWithText("这件商品暂无返利").assertCountEquals(2)
        rule.onNodeWithText("$JD\n$JD2").assertExists()
        rule.onNodeWithText("用商品名搜索").performScrollTo().performClick()
        assertEquals("没有标题也带平台", "Search" to json("""{"platform":"jd"}"""), host.clipboard.navigations.last())
        searchAndReturn()
        rule.onAllNodesWithText("这件商品暂无返利").assertCountEquals(2)
        assertEquals(1, host.clipboard.parseBodies().size)
        rule.onNodeWithText("搜相似商品").performScrollTo().performClick()
        searchAndReturn {
            host.clipboard.sessionEpoch += 1
            host.clipboard.clipboard.onSessionStored()
        }
        rule.onAllNodesWithText("这件商品暂无返利").assertCountEquals(0)
        rule.onNodeWithText("$JD\n$JD2").assertDoesNotExist()
    }

    /** 去搜相似的路上又识别到一件买不了的，再去搜它的相似：逐层返回，这一页仍是自己那次结果。 */
    @Test fun searchingForSimilarOnesTwiceKeepsTheFirstResult() {
        var covered by mutableStateOf(false)
        host.start(HUB)
        host.api.reply = { MeVisualFixtures.ok(favorites()) }
        host.show { if (!covered) ShareHubRoute(host.access, host.clipboard.clipboard, host.share) {} }
        host.clipboard.response = results("""{"card":${card("jd:1", "保温杯", "no_rebate")}}""")
        recognise(JD)
        rule.onNodeWithText("搜相似商品").performScrollTo().performClick()
        rule.runOnUiThread {
            val board = host.clipboard.clipboard
            board.onBackStack("Search", "search", setOf("entry", "search"))
            covered = true
            host.clipboard.response = results("""{"card":${card("jd:2", "雨伞", "no_rebate")}}""")
            host.clipboard.system.content = ClipRead.Text(JD2)
            board.paste(ManualPasteAction.ENTRY_HOME)
            host.clipboard.settle()
            board.followRefused(board.result.value as ClipboardResult.CardList, 0)
            board.onBackStack("Search", "search2", setOf("entry", "search", "search2"))
            board.onBackStack("Search", "search", setOf("entry", "search"))
        }
        rule.waitForIdle()
        rule.runOnUiThread {
            host.clipboard.clipboard.onBackStack(HUB, "entry", setOf("entry"))
            covered = false
        }
        rule.waitForIdle()
        rule.onAllNodesWithText("这件商品暂无返利").assertCountEquals(1)
        rule.onNodeWithText(JD).assertExists()
        rule.onNodeWithText("搜相似商品").performScrollTo().performClick()
        assertEquals("Search" to json("""{"q":"保温杯","platform":"jd"}"""), host.clipboard.navigations.last())
        assertEquals(2, host.clipboard.parseBodies().size)
    }

    /** 还是先前那一句，按钮看这一次有没有标题：有标题就按它搜相似，没有就用商品名搜。 */
    @Test fun theActionFollowsTheTitleOfTheLatestAnswer() {
        launch()
        host.clipboard.response = results("""{"card":${card("jd:1", "", "no_rebate")}}""")
        recognise(JD)
        rule.onNodeWithText("用商品名搜索").assertExists()
        host.clipboard.response = results("""{"card":${card("jd:1", "保温杯")}}""")
        recognise(JD)
        rule.onNodeWithText("这件商品暂无返利").assertExists()
        rule.onNodeWithText("用商品名搜索").assertDoesNotExist()
        rule.onNodeWithText("搜相似商品").performScrollTo().performClick()
        assertEquals("Search" to json("""{"q":"保温杯","platform":"jd"}"""), host.clipboard.navigations.single())
        val origins = host.clipboard.routing.similarOrigins
        assertEquals("原商品不在相似结果里", "jd:1", origins.claim("search", "保温杯", "jd")?.productKey)
        host.clipboard.response = results("""{"card":${card("jd:1", "")}}""")
        recognise(JD)
        rule.onNodeWithText("这件商品暂无返利").assertExists()
        rule.onNodeWithText("用商品名搜索").assertExists()
        rule.onNodeWithText("搜相似商品").assertDoesNotExist()
    }

    /** 先识别、收藏后到：迟到的收藏里也没有它。 */
    @Test fun favoritesThatArriveLaterLeaveItOutAsWell() {
        var page = JsonObject(favorites(favorite("jd:5", "戊")) + ("next_cursor" to JsonPrimitive("more")))
        launch { MeVisualFixtures.ok(page) }
        host.clipboard.response = results("""{"card":${card("jd:1", "甲", "no_rebate")}}""")
        recognise(JD)
        page = favorites(favorite("jd:1", "甲"), favorite("jd:6", "己"))
        rule.onNodeWithText("加载更多").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onAllNodesWithTag("hub.product").assertCountEquals(2)
        rule.onNode(hasTestTag("hub.share") and hasStateDescription("甲")).assertDoesNotExist()
    }

    @Test fun anOutdatedPriceAsksToPickAgain() {
        launch()
        host.clipboard.response = results("""{"card":${card("jd:1", "保温杯").replace("\"cta\"", "\"stale\":true,\"cta\"")}}""")
        recognise(JD)
        rule.onNodeWithText(CHANGED).assertExists()
        rule.onNodeWithTag("hub.share").assertDoesNotExist()
        assertTrue(host.clipboard.navigations.isEmpty())
    }

    // ---------------------------------------------------------------- 收藏

    /** 有可选商品时，查不到和无返利的商品不出行、不报原因和件数（D-32）。 */
    @Test fun favoritesThatCannotEarnCannotBeChosen() {
        launch {
            MeVisualFixtures.ok(
                favorites(
                    favorite("jd:1", "能分享的音箱"),
                    favorite("jd:2", "没有返利的杯子", basis = "no_rebate"),
                    favorite("jd:3", "下架的旧商品", invalid = true),
                ),
            )
        }
        rule.onAllNodesWithTag("hub.share").assertCountEquals(1)
        rule.onNodeWithText("没有返利的杯子", substring = true).assertDoesNotExist()
        rule.onNodeWithText("下架的旧商品", substring = true).assertDoesNotExist()
        rule.onNodeWithText("暂时看不到", substring = true).assertDoesNotExist()
        assertEquals(
            "listFavorites",
            host.api.calls
                .last()
                .operationId,
        )
    }

    @Test fun favoriteBodyViewsTheProductWithoutSharingIt() {
        host.env.routes += "ProductDetail"
        launch { MeVisualFixtures.ok(favorites(favorite("jd:3", "收藏的茶杯"))) }
        rule.onNodeWithTag("hub.detail").performScrollTo().performClick()
        val (route, args) = host.clipboard.navigations.single()
        assertEquals("ProductDetail", route)
        assertEquals(JsonPrimitive("jd:3"), args["product_key"])
        assertTrue(host.sent("createShare").isEmpty())
    }

    @Test fun sharingAFavoriteOpensTheSharePageWithoutCreatingALink() {
        launch { MeVisualFixtures.ok(favorites(favorite("jd:4"))) }
        assertTrue(host.clipboard.navigations.isEmpty())
        rule.onNodeWithText("去分享").performScrollTo().performClick()
        val (route, args) = host.clipboard.navigations.single()
        assertEquals("ProductShare", route)
        assertEquals(json("""{"platform":"jd","product_key":"jd:4"}"""), args)
        assertTrue(host.sent("createShare").isEmpty())
    }

    @Test fun onlyAnEmptyCollectionOffersTheWayHome() {
        launch()
        rule.onNodeWithText("收藏夹还没有商品，先去逛逛吧").assertExists()
        rule.onNodeWithText("去首页逛逛").performScrollTo().performClick()
        val destination = host.env.opened.single()
        assertEquals("Home", destination.first)
        assertTrue(host.sent("createShare").isEmpty())
    }

    @Test fun leavingTheEligibleScopeStopsThePickerFromReadingAnotherPage() {
        launch {
            host.env.scope = "deletion_only"
            MeVisualFixtures.ok(JsonObject(favorites(favorite("jd:1", invalid = true)) + ("next_cursor" to JsonPrimitive("more"))))
        }
        assertEquals(1, host.sent("listFavorites").size)
        rule.onNodeWithTag("hub.share").assertDoesNotExist()
        rule.onNodeWithText("暂时看不到", substring = true).assertDoesNotExist()
    }

    @Test fun allUnavailableFavoritesShowOneNoticeAndNoClearButton() {
        launch { MeVisualFixtures.ok(favorites(favorite("jd:1", invalid = true), favorite("jd:2", basis = "no_rebate"))) }
        rule.onNodeWithText("有 2 件收藏的商品暂时看不到").assertExists()
        rule.onNodeWithText("清除").assertDoesNotExist()
        rule.onNodeWithText("去首页逛逛").assertDoesNotExist()
        rule.onAllNodesWithTag("hub.product").assertCountEquals(0)
        rule.onNodeWithTag("hub.share").assertDoesNotExist()
    }

    /** 平台进入维护，这一行的按钮立刻点不了。 */
    @Test fun aClosedPlatformStopsSharing() {
        launch { MeVisualFixtures.ok(favorites(favorite())) }
        rule.onNodeWithTag("hub.share").assertIsEnabled()
        rule.runOnUiThread {
            host.clipboard.clipboard.purchaseStatus = { "maintenance" }
            host.clipboard.clipboard.onPurchaseStatusChanged()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("hub.share").assertIsNotEnabled()
        rule.onNodeWithText("去分享").assertDoesNotExist()
        assertTrue(host.clipboard.navigations.isEmpty())
    }

    private fun recognise(text: String? = null) {
        if (text != null) field("hub.input").performTextReplacement(text)
        rule.onNodeWithTag("hub.parse").performScrollTo().performClick()
        rule.runOnUiThread { host.clipboard.settle() }
        rule.waitForIdle()
    }

    private fun field(tag: String) = rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))

    private fun shareRow(title: String) {
        rule.onNode(hasTestTag("hub.share") and hasStateDescription(title)).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun lastShared() =
        (
            host.clipboard.navigations
                .last()
                .second["product_key"] as JsonPrimitive
        ).content

    private fun results(vararg rows: String) = MeVisualFixtures.ok(json("""{"results":[${rows.joinToString(",")}]}"""))

    private fun taobao(
        key: String,
        title: String,
    ) = favorite(key, title).replace("\"platform\":\"jd\"", "\"platform\":\"taobao\"")

    @Test fun ordersOpenTheShareTabAndEarningsFollowTheSwitch() {
        launch()
        rule.onNodeWithText("分享订单").performScrollTo().performClick()
        assertEquals("OrderList" to json("""{"scope":"share"}"""), host.env.opened.single())
        host.env.earnings = false
        rule.onNodeWithText("收益看板").performScrollTo().performClick()
        assertEquals(1, host.env.opened.size)
    }

    /** 服务端以 30413 拒绝后，分享赚和邀请好友本次登录内一直不再出现（BR-INV-19 只管这两个）；补填邀请码照旧跟服务端给的资格走；换了账号不受影响。 */
    @Test fun aRestrictedAccountLosesTheEntriesUntilItChanges() {
        launch()
        host.api.reply = { MeVisualFixtures.ok(host.profile()) }
        rule.runOnUiThread {
            assertTrue(host.access.allows(HUB))
            assertTrue(host.access.allows(BACKFILL))
            host.access.restricted()
            host.access.refresh()
            listOf(HUB, "ProductShare", "InviteShare").forEach { assertFalse(it, host.access.allows(it)) }
            assertTrue(host.access.allows(BACKFILL))
            val next = host.access.user.copy(epoch = host.access.user.epoch + 1L)
            host.env.identityFlow.value = next
            PromotionAccess(host.deps, next).apply {
                refresh()
                assertTrue(allows(HUB))
                close()
            }
        }
    }

    /** 商品详情的【分享赚】：资料没取到、未满 18 岁、换了账号都不给；点击时按最新资料再判。 */
    @Test fun theDetailEntryUsesTheLatestProfile() {
        launch()
        val shown = host.deps.repo.state.value
        assertTrue(host.access.detailShareAllowed(shown))
        host.api.reply = {
            MeVisualFixtures.ok(host.profile("invite_code" to JsonNull, "invite_blocked_reason" to JsonPrimitive("self_minor")))
        }
        rule.runOnUiThread { host.access.refresh() }
        rule.waitForIdle()
        assertFalse(host.access.detailShareAllowed(shown))
        host.env.identityFlow.value =
            host.env
                .identity()
                .copy(epoch = 9)
        assertFalse(host.access.detailShareAllowed(shown))
    }

    /** 换登录后，旧分享页的复制和系统分享都失效，也不能再打开。 */
    @Test fun anOldSharePageCannotExportAfterANewSession() =
        runTest {
            host.start(HUB)
            var epoch = 1L
            val share = AppShare(host.api, host.clipboard.routing, { "same" }, { null }, { true }, sessionEpoch = { epoch })
            val page = RouteDestination("ProductShare", """{"platform":"jd","product_key":"jd:1"}""", false)
            val handoff = ShareHandoff { true }
            val old = checkNotNull(share.config(page, "entry", handoff, {}))
            var closed = false
            old.bindLeave { closed = true }
            assertTrue(old.copy("first"))
            epoch++
            assertFalse(old.copy("second"))
            assertFalse(old.handoff.handOff(SharePayload(emptyList(), "old")))
            assertNull(share.config(page, "entry", handoff, {}))
            assertTrue(closed)
            assertTrue(checkNotNull(share.config(page, "fresh", handoff, {})).copy("fresh"))
        }

    private companion object {
        const val JD = "https://u.jd.com/AbC123"
        const val JD2 = "https://u.jd.com/AbC124"
        const val OTHER = "https://e.tb.cn/h.Other1"
        const val CHANGED = "商品状态已变化，请重新选品"
    }
}
