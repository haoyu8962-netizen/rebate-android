package com.couli.app.search.submit

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardResultHost
import com.couli.app.clipboard.ClipboardScreens
import com.couli.app.clipboard.unbuyableCode
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import com.couli.feature.search.SearchScreen
import com.couli.feature.search.SearchTags
import com.couli.generated.DefaultTexts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * D10-651 ①（v3）：真实搜索页提交 + 外壳原有结果宿主。30141 显示「商品已下架」与【搜相似商品】，点后按标题关键词搜一次；口令 30132 的
 * 【用商品名搜索】与粘贴同一个组件、同一个动作（填进本页并搜）。测试不发布结果、不直接调 AppClipboard 的按钮入口。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
class SearchLinkNoticeSubmitTest {
    @get:Rule val rule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var fixture: SearchSubmitFixture

    @After fun close() {
        try {
            rule.runOnIdle { if (::fixture.isInitialized) fixture.close() }
        } finally {
            scope.cancel()
        }
    }

    @Test fun offShelfShowsNoticeWithSimilarSearchThatSearchesTitleOnce() {
        launch()
        submit(TITLED_LINK)
        reply(offShelfRow())
        assertConcludedWithoutSearch()
        rule
            .onNode(hasText(DefaultTexts.text("error.30141").orEmpty(), substring = true), useUnmergedTree = true)
            .assertIsDisplayed()
        val similar = DefaultTexts.text("btn.search_similar").orEmpty()
        assertTrue("前提：契约字典有 btn.search_similar", similar.isNotEmpty())
        rule.onNode(hasText(similar) and hasClickAction()).assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTitleSearchedOnce()
    }

    /** 买不了的单件不进详情，说一句、给一个按钮；这次刚说的，和之前别处知道的一样（BR-PRICE-14、BR-PRICE-08）。 */
    @Test fun aProductWithoutRebateIsOneSentenceInsteadOfItsDetail() {
        launch()
        submit(TITLED_LINK)
        reply(cardRow("no_rebate", 0))
        assertSimilarInsteadOfDetail("no_rebate.notice")
        assertEquals(30148, fixture.clipboard.unbuyableCode("taobao", KEY))
    }

    @Test fun aProductAlreadyKnownToBeGoneDoesNotOpenItsDetail() {
        launch()
        rule.runOnUiThread { fixture.clipboard.unbuyable?.record("taobao", KEY, 30141) }
        submit(TITLED_LINK)
        reply(cardRow("normal", 269))
        assertSimilarInsteadOfDetail("error.30141")
    }

    /** 去搜了相似再返回：那一句还在原来的搜索页上，不重新识别（BR-PRICE-08 细则「不动原卡」）。 */
    @Test fun theSentenceIsStillThereAfterComingBackFromTheSimilarSearch() {
        launch()
        submit(TITLED_LINK)
        reply(cardRow("no_rebate", 0))
        assertSimilarInsteadOfDetail("no_rebate.notice")
        rule.runOnUiThread { fixture.stack("Search", "similar", setOf(SearchSubmitFixture.HOME, SearchSubmitFixture.ENTRY, "similar")) }
        rule.onNodeWithTag(ClipboardScreens.REFUSED).assertDoesNotExist()
        rule.runOnUiThread { fixture.onSearchPage() }
        rule.onNodeWithTag(ClipboardScreens.REFUSED).assertIsDisplayed()
        assertEquals(listOf("parseInput"), operations())
    }

    /** 搜索页选着淘宝、提交的是京东链接：在本页搜相似也换到京东；京东搜索关着才用默认平台。 */
    @Test fun aRefusedJdProductIsSearchedOnJd() = searchedOn("jd", jd = "on", TITLED_JD, 30148)

    @Test fun aClosedPlatformFallsBackToTheDefaultOne() = searchedOn("taobao", jd = "off", TITLED_JD, 30141)

    private fun searchedOn(
        platform: String,
        jd: String,
        input: String,
        code: Int,
    ) {
        launch()
        openPlatforms(jd)
        submit(input)
        reply(codedRow(code, JD, "jd"))
        rule.onNodeWithTag(ClipboardScreens.REFUSED_ACTION).performClick()
        rule.waitForIdle()
        assertTitleSearchedOnce()
        assertEquals(platform, searchedPlatform())
    }

    /** 取不到标题：输入框留空，接着搜的第一个词用原商品的平台，之后照用户自己选的来。 */
    @Test fun withoutATitleTheNextWordIsSearchedOnThatPlatform() {
        launch()
        openPlatforms("on")
        submit(JD)
        reply(codedRow(30148, JD, "jd"))
        rule.onNodeWithTag(ClipboardScreens.REFUSED_ACTION).performClick()
        assertEquals("没有词不搜", listOf("parseInput"), operations())
        rule.onNodeWithTag(SearchTags.INPUT).performTextInput("保温杯")
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.waitForIdle()
        assertEquals("jd", searchedPlatform())
    }

    private fun openPlatforms(jd: String) {
        rule.runOnUiThread { fixture.pushSearchStatus("on", jd) }
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun searchedPlatform(): String? =
        Uri
            .parse(
                "https://fixture.invalid/?${fixture.api.calls.last { it.operationId == "searchProducts" }.query}",
            ).getQueryParameter("platform")

    /** 等识别结果的时候换了登录：不显示，也不记到新登录名下。 */
    @Test fun anAnswerForThePreviousLoginIsNotRememberedForTheNext() {
        launch()
        submit(TITLED_LINK)
        rule.runOnUiThread { fixture.bumpLoginEpoch() }
        reply(cardRow("no_rebate", 0))
        rule.onNodeWithTag(ClipboardScreens.REFUSED).assertDoesNotExist()
        assertEquals(null, fixture.clipboard.unbuyableCode("taobao", KEY))
    }

    private fun assertSimilarInsteadOfDetail(sentence: String) {
        assertConcludedWithoutSearch()
        rule.onNode(hasText(DefaultTexts.text(sentence).orEmpty(), substring = true), useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(ClipboardScreens.REFUSED_ACTION).performClick()
        rule.runOnIdle {
            val expected = SearchSubmitFixture.json("""{"q":"$CARD_TITLE","platform":"taobao"}""")
            assertEquals("同平台、按商品标题搜相似", "Search" to expected, fixture.navigations.single())
        }
    }

    private fun cardRow(
        basis: String,
        rebate: Int,
    ): ApiResult =
        ApiResult.Success(
            SearchSubmitFixture.json(
                """{"results":[{"hit":{"platform":"taobao","kind":"url","raw":"$LINK"},"card":{"platform":"taobao","product_key":"$KEY",
                "title":"$CARD_TITLE","price_fen":2990,"final_price_fen":2990,"rebate_basis":"$basis","rebate_min_fen":$rebate,
                "rebate_max_fen":$rebate,"availability":"ok"}}]}""",
            ),
            null,
            null,
        )

    @Test fun unrecognizedTokenSearchByNameFillsTitleAndSearchesOnceLikePaste() {
        launch()
        submit(TITLED_TOKEN)
        reply(failure(30132))
        assertConcludedWithoutSearch()
        rule.onNodeWithTag(ClipboardScreens.UNRECOGNIZED, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(ClipboardScreens.SEARCH_BY_NAME, useUnmergedTree = true).assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTitleSearchedOnce()
    }

    private fun launch() {
        rule.runOnUiThread {
            fixture = SearchSubmitFixture(scope)
            fixture.clipboard.onBackStack("Search", SearchSubmitFixture.ENTRY, setOf("home", SearchSubmitFixture.ENTRY))
        }
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides null) {
                CouliTheme {
                    Box {
                        SearchScreen(fixture.pageConfig)
                        // 与 AppShell 相同的结果宿主，读真实 AppClipboard 的状态（用途说明宿主随 C2 删除）。
                        ClipboardResultHost(fixture.clipboard)
                    }
                }
            }
        }
        rule.onNodeWithTag(SearchTags.PAGE).assertIsDisplayed()
    }

    private fun submit(input: String) {
        rule.onNodeWithTag(SearchTags.INPUT).performTextInput(input)
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.runOnIdle { assertEquals("前提：输入是候选，先只发识别", listOf("parseInput"), operations()) }
    }

    private fun reply(result: ApiResult) {
        rule.runOnUiThread { fixture.api.parseReply.complete(result) }
        rule.waitForIdle()
    }

    private fun assertConcludedWithoutSearch() {
        rule.runOnIdle {
            assertEquals("认出了但有结论：不回落关键词搜", listOf("parseInput"), operations())
            assertTrue("不得进详情或另开页面", fixture.navigations.isEmpty())
            assertEquals("按提示呈现的不写搜索历史", emptyList<String>(), fixture.pageConfig.history.items)
        }
    }

    private fun assertTitleSearchedOnce() {
        rule.runOnIdle {
            assertEquals("点按钮后按标题在本页关键词搜一次，不再识别", listOf("parseInput", "searchProducts"), operations())
            val query = Uri.parse("https://fixture.invalid/?${fixture.api.calls.last().query}")
            assertEquals("搜索词取标题，不是原始链接 / 口令", TITLE, query.getQueryParameter("q"))
            assertTrue("本页搜索，不导航", fixture.navigations.isEmpty())
        }
    }

    private fun operations(): List<String> = fixture.api.calls.map { it.operationId }

    private fun offShelfRow(): ApiResult = codedRow(30141, LINK, "taobao")

    private fun codedRow(
        code: Int,
        raw: String,
        platform: String,
    ): ApiResult =
        ApiResult.Success(
            SearchSubmitFixture.json("""{"results":[{"hit":{"platform":"$platform","kind":"url","raw":"$raw"},"error_code":$code}]}"""),
            null,
            null,
        )

    private fun failure(code: Int): ApiResult =
        ApiResult.Failure(
            code,
            "",
            JsonObject(emptyMap()),
            null,
            ErrorEffect(code, ErrorEffectKind.GENERIC_ERROR, ReplayMode.NONE, registerPending = false),
            null,
        )

    private companion object {
        const val LINK = "https://item.taobao.com/item.htm?id=123456"
        const val KEY = "tb:123456"
        const val CARD_TITLE = "示例纯牛奶 250ml 整箱"
        const val TOKEN = "￥Zx8Cv7Bn6Mq￥"
        const val TITLE = "示例纯牛奶整箱"
        const val TITLED_LINK = "「$TITLE」$LINK"
        const val JD = "https://u.jd.com/AbC123"
        const val TITLED_JD = "「$TITLE」$JD"
        const val TITLED_TOKEN = "「$TITLE」$TOKEN"
    }
}
