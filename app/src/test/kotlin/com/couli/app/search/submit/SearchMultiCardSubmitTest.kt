package com.couli.app.search.submit

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardResultHost
import com.couli.app.clipboard.ClipboardScreens
import com.couli.app.home.RebateCopy
import com.couli.app.search.SearchPage
import com.couli.core.clipboard.CandidateExtractor
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.network.ApiResult
import com.couli.feature.search.SearchTags
import com.couli.generated.DefaultTexts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonArray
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

/**
 * 搜索框里两条及以上链接：提交后进逐条核对页，带着原文自动查一次；改一条不影响别的，返回时搜索框里还是原文。搜索页真实提交，不在测试侧注入结果。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@Suppress("TooManyFunctions") // 每个用户看得见的结果一条
class SearchMultiCardSubmitTest {
    @get:Rule val rule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var fixture: SearchSubmitFixture
    private lateinit var backKey: OnBackPressedDispatcher

    @After fun close() {
        try {
            rule.runOnIdle { if (::fixture.isInitialized) fixture.close() }
        } finally {
            scope.cancel()
        }
    }

    @Test fun severalLinksAreCheckedOneByOneWithoutNavigationOrKeywordSearch() {
        launch()
        submit()
        reply()
        assertChecked()
    }

    @Test fun clickingSecondCardOpensItsDetailOnceWithItemRef() = opensCard(1, SECOND_PARAMS)

    @Test fun clickingFirstCardOpensItsDetailOnceWithoutInventingItemRef() = opensCard(0, FIRST_PARAMS)

    @Test fun mixedInputUploadsOnlyCandidatesWithoutClipboardConsentOrNotice() {
        launch()
        val originalPreferences = fixture.preferences.importPreferences().snapshot()
        assertNull(originalPreferences.enabled)
        val input = "本地备注 $LINK https://x.test $SECOND_LINK"
        val expected = "$LINK\n$SECOND_LINK"
        // 独立固定期望，同时核对当前 CandidateExtractor；不以提取器输出替代请求体的期望值。
        assertEquals(expected, CandidateExtractor.extract(input).uploadText)
        submit(input, expected)
        reply()
        assertChecked(input)
        assertEquals("提交不得改写本机剪贴板开关", originalPreferences, fixture.preferences.importPreferences().snapshot())
    }

    /** 返回就是刚才的搜索输入页，框里还是原文；再提交一次照样逐条核对。 */
    @Test fun goingBackKeepsWhatWasTyped() {
        launch()
        submit()
        reply()
        back()
        rule.onNodeWithTag(CHECK_INPUT).assertDoesNotExist()
        rule.onNodeWithTag(SearchTags.INPUT).assertIsDisplayed().assert(hasText("$LINK $SECOND_LINK"))
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.onNodeWithTag(CHECK_INPUT).assertExists()
        rule.runOnIdle { assertEquals(listOf("parseInput", "parseInput"), operations()) }
    }

    /** 查到一半就返回：这一次作废，迟到的结果哪里都不出现。 */
    @Test fun goingBackWhileCheckingDropsTheAnswer() {
        launch()
        submit()
        back()
        reply()
        rule.onNodeWithTag(SearchTags.INPUT).assert(hasText("$LINK $SECOND_LINK"))
        rule.runOnIdle {
            assertNull(fixture.clipboard.result.value)
            assertNull(fixture.clipboard.linkCheck(SearchSubmitFixture.ENTRY))
            assertTrue(fixture.navigations.isEmpty())
        }
    }

    /** 改第 2 条：只换它那一段，第 1 条一字不动；不自动再查，由用户点。 */
    @Test fun fixingOneLinkLeavesTheOthersAlone() {
        launch()
        submit("$LINK\nhttps://u.jd.com/abc", "$LINK\nhttps://u.jd.com/abc")
        rule.runOnUiThread { fixture.api.parseReply.complete(parsedCards(secondCode = 30132)) }
        rule.waitForIdle()
        rule.runOnIdle {
            val desk = checkNotNull(fixture.clipboard.linkCheck(SearchSubmitFixture.ENTRY))
            assertTrue(desk.replace(desk.entries[1], SECOND_LINK))
            assertEquals("$LINK\n$SECOND_LINK", desk.input)
            assertEquals("改完由用户自己再查", listOf("parseInput"), operations())
        }
        rule.onNodeWithTag("rebate.submit").performScrollTo().performClick()
        rule.runOnIdle {
            val sent =
                SearchSubmitFixture.json(
                    checkNotNull(
                        fixture.api.calls
                            .last()
                            .body,
                    ),
                )
            assertEquals(JsonPrimitive("$LINK\n$SECOND_LINK"), sent["text"])
        }
    }

    /** 读屏和点击都只在上面这一页；没有【粘贴】，不多一个读剪贴板的地方。 */
    @Test fun thePageBelowCannotBeReachedAndNothingReadsTheClipboard() {
        launch()
        submit()
        reply()
        rule.onNodeWithTag(SearchTags.INPUT).assertDoesNotExist()
        rule.onNodeWithTag("rebate.paste").assertDoesNotExist()
        rule.onNodeWithText("$LINK $SECOND_LINK", useUnmergedTree = true).assertExists()
    }

    /** 换了账号、撤回同意：核对页、结果和搜索框里的原文当场清掉，不留给下一个人。 */
    @Test fun anotherAccountOrWithdrawnConsentClosesTheCheck() {
        launch()
        submit()
        reply()
        rule.runOnUiThread { fixture.switchAccount() }
        rule.waitForIdle()
        assertNothingLeft()
    }

    @Test fun withdrawnConsentClosesTheCheck() {
        launch()
        submit()
        reply()
        rule.runOnUiThread { fixture.withdrawPrivacy() }
        assertNothingLeft()
    }

    private fun assertNothingLeft() {
        rule.waitForIdle()
        rule.onNodeWithTag(CHECK_INPUT).assertDoesNotExist()
        rule.onNodeWithTag(SearchTags.INPUT).assertIsDisplayed()
        rule.onNodeWithText("taobao.com", substring = true, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("jd.com", substring = true, useUnmergedTree = true).assertDoesNotExist()
        rule.runOnIdle { assertNull(fixture.clipboard.linkCheck(SearchSubmitFixture.ENTRY)) }
    }

    /** 系统返回键也一样：回到搜索页，原文还在，不离开搜索页。 */
    @Test fun theSystemBackKeyLeavesOnlyTheCheck() {
        launch()
        submit()
        reply()
        rule.runOnUiThread { backKey.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithTag(CHECK_INPUT).assertDoesNotExist()
        rule.onNodeWithTag(SearchTags.INPUT).assertIsDisplayed().assert(hasText("$LINK $SECOND_LINK"))
        rule.runOnIdle { assertTrue(fixture.navigations.isEmpty()) }
    }

    /** 核对到一半去别的 App 再回来：结果和原文都在，不重新识别，卡照常能点。 */
    @Test fun theCheckSurvivesATripToAnotherApp() {
        launch()
        submit()
        reply()
        rule.runOnUiThread {
            fixture.clipboard.onBackground()
            fixture.clipboard.onForeground(cold = false, hasFocus = true)
        }
        assertChecked()
        rule.onNodeWithTag("rebate.product.1").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf("ProductDetail" to SECOND_PARAMS), fixture.navigations) }
    }

    /** 一行的【重试】只重新查这一条：等的时候别的卡还在，回来只换这一行；【重新查询】才整批再查。 */
    @Test fun retryingOneLineSendsOnlyThatLink() {
        launch()
        submit()
        rule.runOnUiThread { fixture.api.parseReply.complete(parsedCards(secondCode = 50001)) }
        retryButton(1).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf("$LINK\n$SECOND_LINK", SECOND_LINK), uploads()) }
        rule.onNodeWithTag("rebate.product.0").assertExists()
        rule.runOnUiThread { fixture.api.reply(1).complete(single(SECOND_CARD, SECOND_LINK)) }
        rule.waitForIdle()
        rule.runOnIdle {
            val desk = checkNotNull(fixture.clipboard.linkCheck(SearchSubmitFixture.ENTRY))
            assertEquals(listOf(FIRST_CARD, SECOND_CARD), desk.rows().map { it.card })
            assertEquals("条号不变", listOf(1, 2), desk.items().map { it.number })
        }
        rule.onNodeWithTag("rebate.product.1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("rebate.source").performScrollTo().performClick()
        rule.onNodeWithTag("rebate.submit").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("$LINK\n$SECOND_LINK", uploads().last()) }
    }

    /** 这一行又没查成：还是这一行说，别的卡不动，能再试。 */
    @Test fun aLineThatFailsAgainCanBeRetriedAgain() {
        launch()
        submit()
        rule.runOnUiThread { fixture.api.parseReply.complete(parsedCards(secondCode = 50001)) }
        retryButton(1).performScrollTo().performClick()
        rule.runOnUiThread { fixture.api.reply(1).complete(SubmitReplies.transport()) }
        rule.waitForIdle()
        rule.onNodeWithTag("rebate.product.0").assertExists()
        retryButton(1).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf("$LINK\n$SECOND_LINK", SECOND_LINK, SECOND_LINK), uploads()) }
    }

    /** 说不清是哪一条的那一行没有【重试】；整次都没查成时，【重试】才是整批再查。 */
    @Test fun onlyAWholeFailureIsSentAgainAsAWhole() {
        launch()
        val three = "$LINK\n$SECOND_LINK\nhttps://e.tb.cn/h.Third"
        submit(three, three)
        rule.runOnUiThread { fixture.api.parseReply.complete(SubmitReplies.transport()) }
        rule.onNodeWithText("重试").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf(three, three), uploads()) }
        val rows = JsonArray(listOf(good(FIRST_CARD, LINK), SearchSubmitFixture.json("""{"error_code":50001}""")))
        rule.runOnUiThread { fixture.api.reply(1).complete(ApiResult.Success(JsonObject(mapOf("results" to rows)), "t", null)) }
        rule.waitForIdle()
        rule.onNodeWithTag("rebate.row.1").assertExists()
        rule.onNodeWithText("重试").assertDoesNotExist()
    }

    private fun retryButton(row: Int) = rule.onNode(hasText("重试") and hasAnyAncestor(hasTestTag("rebate.row.$row")))

    private fun uploads(): List<String> =
        fixture.api.parseCalls.map { (SearchSubmitFixture.json(checkNotNull(it.body))["text"] as JsonPrimitive).content }

    /** 去详情看一眼、去购物 App 再回来：核对的结果还在，不重新识别。 */
    @Test fun theResultsAreStillThereAfterLookingAtOne() {
        launch()
        submit()
        reply()
        rule.onNodeWithTag("rebate.product.0").performScrollTo().performClick()
        rule.runOnUiThread {
            fixture.coverWithDetail()
            fixture.onSearchPage()
        }
        assertChecked(opened = 1)
    }

    /** 同一件商品的链接加口令（淘宝分享文案）只算一件，照单件走。 */
    @Test fun aTaobaoShareWithLinkAndTokenIsOneProduct() {
        launch()
        rule.runOnIdle {
            val board = fixture.clipboard
            assertFalse(board.severalLinks("「示例商品」https://e.tb.cn/h.AbCdEf ￥Zx8Cv7Bn6Mq￥"))
            assertFalse(board.severalLinks(LINK))
            assertFalse(board.severalLinks("全脂纯牛奶"))
            assertTrue(board.severalLinks("$LINK\n$SECOND_LINK"))
            assertTrue("重复的也要逐条说", board.severalLinks("$LINK\n$LINK"))
        }
    }

    /** 平台的识别关着的那一条：不上传，在核对页上自己占一行说明；另一张卡照常出。 */
    @Test fun aClosedPlatformGetsItsOwnLine() {
        launch(closed = listOf("jd"))
        submit(upload = LINK)
        rule.runOnUiThread { fixture.api.parseReply.complete(single(FIRST_CARD, LINK)) }
        rule.waitForIdle()
        rule.onNodeWithTag("rebate.product.0").performScrollTo().assertIsDisplayed()
        val said = hasText(checkNotNull(DefaultTexts.text("error.30131")), substring = true)
        rule
            .onNode(said and hasAnyAncestor(hasTestTag("rebate.entry.2")), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
    }

    /** 几条的平台都关着：每条占一行，各有说明、【用商品名搜索】和【修改】；一个请求都不发，也不另出一句笼统的。 */
    @Test fun everyClosedLinkHasItsOwnLineAndButtons() {
        launch(closed = listOf("taobao", "jd"))
        rule.onNodeWithTag(SearchTags.INPUT).performTextInput("$LINK 「甲商品」\n$SECOND_LINK 「乙商品」")
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.waitForIdle()
        for (number in 1..2) {
            val said = hasText(checkNotNull(DefaultTexts.text("error.30131")), substring = true)
            rule
                .onNode(said and hasAnyAncestor(hasTestTag("rebate.entry.$number")), useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()
            rule.onNodeWithTag("rebate.fix.$number").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("rebate.entry.search.$number").performScrollTo().performClick()
        }
        rule.onNodeWithTag("rebate.row.0").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals("各搜各的商品名", listOf("甲商品", "乙商品").map(::searchFor), fixture.navigations)
            assertTrue("一个请求都不发", operations().isEmpty())
        }
    }

    private fun searchFor(name: String) = "Search" to SearchSubmitFixture.json("""{"q":"$name"}""")

    private fun launch(closed: List<String> = emptyList()) {
        rule.runOnUiThread {
            fixture = SearchSubmitFixture(scope, closed = closed)
            fixture.clipboard.onBackStack("Search", SearchSubmitFixture.ENTRY, setOf("home", SearchSubmitFixture.ENTRY))
        }
        rule.setContent {
            backKey = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            CompositionLocalProvider(LocalProductImageLoader provides null) {
                CouliTheme {
                    Box {
                        SearchPage(fixture.clipboard, SearchSubmitFixture.ENTRY, fixture.pageConfig)
                        // 与 AppShell 相同的结果宿主，读真实 AppClipboard 的状态（用途说明宿主随 C2 删除）。
                        ClipboardResultHost(fixture.clipboard)
                    }
                }
            }
        }
        rule.onNodeWithTag(SearchTags.PAGE).assertIsDisplayed()
        assertNoConsentNotice()
    }

    private fun submit(
        input: String = "$LINK $SECOND_LINK",
        upload: String = "$LINK\n$SECOND_LINK",
    ) {
        rule.onNodeWithTag(SearchTags.INPUT).performTextInput(input)
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.runOnIdle {
            assertEquals("自动查一次；识别在途只能有 parse，不得抢先关键词搜索", listOf("parseInput"), operations())
            assertTrue("识别返回前不得导航", fixture.navigations.isEmpty())
            val call = fixture.api.calls.single()
            assertEquals(
                "只上传最小候选，不上传原文包装或非白名单链接",
                JsonObject(mapOf("text" to JsonPrimitive(upload), "scene" to JsonPrimitive("search"))),
                SearchSubmitFixture.json(checkNotNull(call.body)),
            )
            assertTrue("识别必须携带有效页面归属", call.ownership?.stillOwned() == true)
        }
        assertNoConsentNotice()
    }

    private fun reply() {
        rule.runOnUiThread { fixture.api.parseReply.complete(parsedCards()) }
        rule.waitForIdle()
    }

    /** 页面左上角的返回。 */
    private fun back() {
        rule.onNodeWithContentDescription(RebateCopy.BACK).performClick()
        rule.waitForIdle()
    }

    private fun assertChecked(
        input: String = "$LINK $SECOND_LINK",
        opened: Int = 0,
    ) {
        rule.runOnIdle {
            assertEquals("只查了一次，没有回落关键词搜索", listOf("parseInput"), operations())
            assertEquals("多卡不得擅自挑一张直进详情", opened, fixture.navigations.size)
            assertNull("不再另出识别半屏", fixture.clipboard.result.value)
            val desk = checkNotNull(fixture.clipboard.linkCheck(SearchSubmitFixture.ENTRY))
            assertEquals("原文一字不动", input, desk.input)
            assertEquals(listOf(FIRST_CARD, SECOND_CARD), desk.rows().map { it.card })
        }
        rule.onNodeWithTag(ClipboardScreens.CARD_LIST).assertDoesNotExist()
        listOf("第一件示例商品", "第二件示例商品").forEachIndexed { index, title ->
            val row = hasAnyAncestor(hasTestTag("rebate.product.$index"))
            rule.onNode(hasText(title, substring = true) and row, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
        assertNoConsentNotice()
    }

    private fun opensCard(
        index: Int,
        params: JsonObject,
    ) {
        launch()
        submit()
        reply()
        assertChecked()
        rule.onNodeWithTag("rebate.product.$index").performScrollTo().performClick()
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals("点选哪张就完整透传哪张的详情参数，且只导航一次", listOf("ProductDetail" to params), fixture.navigations)
            assertEquals("点卡也不得发关键词或再次识别", listOf("parseInput"), operations())
            val selected = if (index == 0) FIRST_CARD else SECOND_CARD
            assertEquals(
                "沿用 openDetail 的商品种子，保留 parse 卡的 link_id",
                selected,
                fixture.clipboard.seeds.claim("selected-detail", (params.getValue("product_key") as JsonPrimitive).content),
            )
        }
        assertNoConsentNotice()
    }

    private fun assertNoConsentNotice() {
        // 用途说明弹层已随 C2 删除；保留「界面上没有该弹层」作回归守卫
        rule.onNodeWithTag("clipboard_consent_notice").assertDoesNotExist()
    }

    private fun operations(): List<String> = fixture.api.calls.map { it.operationId }

    /** [secondCode]：第二条没认出来时的错误码。 */
    private fun parsedCards(secondCode: Int? = null): ApiResult =
        ApiResult.Success(
            JsonObject(
                mapOf(
                    "results" to
                        JsonArray(
                            listOf(FIRST_CARD to LINK, SECOND_CARD to SECOND_LINK).map { (card, raw) ->
                                val row = good(card, raw)
                                if (secondCode == null || raw != SECOND_LINK) row else bad(row, secondCode)
                            },
                        ),
                ),
            ),
            "parse-submit-000123",
            null,
        )

    private fun good(
        card: JsonObject,
        raw: String,
    ) = JsonObject(
        mapOf(
            "hit" to
                JsonObject(
                    mapOf("platform" to card.getValue("platform"), "kind" to JsonPrimitive("url"), "raw" to JsonPrimitive(raw)),
                ),
            "card" to card,
        ),
    )

    private fun bad(
        row: JsonObject,
        code: Int,
    ) = JsonObject(row - "card" + ("error_code" to JsonPrimitive(code)))

    private fun single(
        card: JsonObject,
        raw: String,
    ): ApiResult = ApiResult.Success(JsonObject(mapOf("results" to JsonArray(listOf(good(card, raw))))), "parse-submit-000124", null)

    private companion object {
        const val CHECK_INPUT = "rebate.input"
        const val LINK = "https://item.taobao.com/item.htm?id=123456"
        const val SECOND_LINK = "https://item.jd.com/100200.html"
        val FIRST_PARAMS = SearchSubmitFixture.json("""{"platform":"taobao","product_key":"tb:7Kq9LmN3pQ"}""")
        val SECOND_PARAMS = SearchSubmitFixture.json("""{"platform":"jd","product_key":"jd:100200","item_ref":"v1.ref.sig"}""")
        val FIRST_CARD = card(FIRST_PARAMS, "第一件示例商品", "0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a70")
        val SECOND_CARD = card(SECOND_PARAMS, "第二件示例商品", "0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a71")

        fun card(
            params: JsonObject,
            title: String,
            linkId: String,
        ): JsonObject =
            JsonObject(
                params +
                    SearchSubmitFixture.json(
                        """
                        {
                          "title":"$title","availability":"ok","rebate_basis":"normal","link_id":"$linkId",
                          "price_fen":3990,"coupon_fen":1000,"final_price_fen":2990,
                          "rebate_min_fen":269,"rebate_max_fen":269,"est_net_price_fen":2721,
                          "disclaimer_keys":["price_basis"],"cta":{"text_key":"btn.buy.coupon"}
                        }
                        """.trimIndent(),
                    ),
            )
    }
}
