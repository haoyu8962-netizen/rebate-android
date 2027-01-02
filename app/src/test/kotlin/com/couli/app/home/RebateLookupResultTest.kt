package com.couli.app.home

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.core.clientcore.AmountMaskStore
import com.couli.core.clipboard.ClipRead
import com.couli.core.network.ApiResult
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
import org.robolectric.annotation.GraphicsMode

/** 查返利页的结果在几种不顺的情形下还剩什么：剪贴板是空的、查不到价格、限流、结果对不上条数。真实外壳，只替换网络和系统剪贴板。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RebateLookupResultTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { HomeVisualTestHost(rule) }

    @After fun close() = host.close()

    // ---------------------------------------------------------------- 点了粘贴、剪贴板里没有文字

    /** 查到结果以后点【粘贴】而剪贴板里没有文字：结果和输入都在，只多 30132 那一句，不发请求（BR-ID-16 细则、BR-TEXT-14 表 A 30132）。 */
    @Test fun pastingNothingKeepsTheProductThatWasFound() {
        host.api.reply = { Clipboard0724Fixture.success() }
        ask(LINK)
        for (content in listOf(ClipRead.NotText, ClipRead.Unavailable, ClipRead.Text(" \n "))) {
            rule.runOnUiThread { host.system.content = content }
            rule.onNodeWithTag("rebate.paste").performClick()
            rule.onAllNodesWithText(UNRECOGNIZED).assertCountEquals(1)
            rule.onNodeWithTag("rebate.open").assertIsEnabled()
            assertTrue("$content：${rowText()}", rowText().contains("2.69"))
            assertEquals("$content", LINK, host.clipboard.rebateLookup.input)
        }
        assertEquals(1, parses())
        rule.onNodeWithTag("rebate.open").performClick()
        host.idle()
        assertEquals("ProductDetail", openedRoute())
    }

    @Test fun pastingNothingKeepsEveryProductOfABatch() {
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(rows(card("tb:1", "甲"), card("tb:2", "乙"))), "t", null) }
        ask("$LINK\n$OTHER")
        rule.onNodeWithTag("rebate.source").performClick()
        rule.onNodeWithTag("rebate.paste").performClick()
        rule.onAllNodesWithText(UNRECOGNIZED).assertCountEquals(1)
        rule.onNodeWithText("识别到 2 件商品").assertExists()
        listOf("rebate.product.0", "rebate.product.1").forEach { rule.onNodeWithTag(it).assertIsEnabled() }
        assertEquals("$LINK\n$OTHER", host.clipboard.rebateLookup.input)
        assertEquals(1, parses())
    }

    /** 没有卡、只有一句「商品已下架」也是查到了结果：原句、【搜相似商品】和输入都在，上面只多那一句。 */
    @Test fun pastingNothingKeepsWhatWasSaidAboutTheProduct() {
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(rows("""{"error_code":30141}""")), "t", null) }
        val typed = "$LINK 「儿童保温杯」"
        ask(typed)
        rule.onNodeWithTag("rebate.paste").performClick()
        rule.onAllNodesWithText(UNRECOGNIZED).assertCountEquals(1)
        assertEquals("商品已下架|搜相似商品", rowText())
        assertEquals(typed, host.clipboard.rebateLookup.input)
        assertEquals(1, parses())
        rule.onNodeWithText("搜相似商品").performClick()
        host.idle()
        assertEquals("Search", openedRoute())
        assertEquals("儿童保温杯", openedQuery())
    }

    /** 那一句说的是这一次粘贴：之后粘贴到了内容，就换成新的输入，旧结果和那一句一起撤下。 */
    @Test fun theNextPasteReplacesTheResultAndTheSentence() {
        host.api.reply = { Clipboard0724Fixture.success() }
        ask(LINK)
        rule.onNodeWithTag("rebate.paste").performClick()
        rule.onNodeWithText(UNRECOGNIZED).assertExists()
        rule.runOnUiThread { host.system.content = ClipRead.Text(OTHER) }
        rule.onNodeWithTag("rebate.paste").performClick()
        rule.onNodeWithText(UNRECOGNIZED).assertDoesNotExist()
        rule.onNodeWithTag("rebate.row.0").assertDoesNotExist()
        assertEquals(OTHER, host.clipboard.rebateLookup.input)
        assertEquals(1, parses())
    }

    /** 还没查过时：那一句和【用商品名搜索】都在，输入不动；搜索框留空，不拿输入里的字去填。 */
    @Test fun pastingNothingBeforeAQueryKeepsTheInputAndOpensAnEmptySearch() {
        openLookup()
        val typed = "$LINK 「儿童保温杯」"
        rule.onNode(hasSetTextAction()).performTextReplacement(typed)
        rule.onNodeWithTag("rebate.paste").performClick()
        rule.onNodeWithText(UNRECOGNIZED).assertIsDisplayed()
        assertEquals(typed, host.clipboard.rebateLookup.input)
        rule.onNodeWithText("用商品名搜索").performClick()
        host.idle()
        assertEquals("Search", openedRoute())
        assertNull(openedQuery())
        assertEquals(0, parses())
    }

    // ---------------------------------------------------------------- 查不到价格、金额隐藏

    /** 查不到价格（BR-PRICE-01）：不显示任何金额，说「暂时查不到该商品价格」，按钮是点不了的「稍后再试」。 */
    @Test fun aProductWithoutAPriceShowsNoAmount() {
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(rows(priceless("tb:1", "查不到价格的商品"))), "t", null) }
        ask(LINK)
        assertNoAmount(rowText())
        rule
            .onNodeWithTag("rebate.open")
            .assertTextEquals("稍后再试")
            .assertIsNotEnabled()
            .performClick()
        rule.onNodeWithTag("rebate.product.0").assertIsNotEnabled().performClick()
        host.idle()
        assertNull("不打开详情", host.routing.router.lastOutcome.value)
    }

    @Test fun aProductWithoutAPriceInABatchShowsNoAmount() {
        host.api.reply = {
            ApiResult.Success(Clipboard0724Fixture.json(rows(card("tb:1", "甲"), priceless("tb:2", "查不到价格的商品"))), "t", null)
        }
        ask("$LINK\n$OTHER")
        assertTrue("有价格的那一件照常：${rowText()}", rowText().contains("3.12"))
        assertNoAmount(rowText(1))
        rule.onNodeWithTag("rebate.product.0").assertIsEnabled()
        rule.onNodeWithTag("rebate.product.1").assertIsNotEnabled()
        rule
            .onNode(hasText("稍后再试") and (hasTestTag("rebate.product.1") or hasAnyAncestor(hasTestTag("rebate.row.1"))))
            .assertIsNotEnabled()
    }

    /** 平台维护中（BR-PROD-10）：只是暂时买不了，【查看商品】照常打开详情。 */
    @Test fun aProductOnAPausedPlatformCanStillBeViewed() {
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(rows(card("tb:1", "甲"))), "t", null) }
        ask(LINK)
        pausePlatforms()
        rule.onNodeWithTag("rebate.product.0").assertIsEnabled()
        rule
            .onNodeWithTag("rebate.open")
            .assertTextEquals(RebateCopy.DETAIL)
            .assertIsEnabled()
            .performClick()
        host.idle()
        assertEquals("ProductDetail", openedRoute())
    }

    @Test fun aBatchOnAPausedPlatformSaysTryLaterButOpensDetails() {
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(rows(card("tb:1", "甲"), card("tb:2", "乙"))), "t", null) }
        ask("$LINK\n$OTHER")
        pausePlatforms()
        rule.onAllNodesWithText("稍后再试").assertCountEquals(2)
        rule.onAllNodesWithText("稍后再试")[1].assertIsNotEnabled()
        rule.onNodeWithTag("rebate.product.1").assertIsEnabled().performClick()
        host.idle()
        assertEquals("ProductDetail", openedRoute())
    }

    private fun pausePlatforms() {
        rule.runOnUiThread {
            host.clipboard.purchaseStatus = { "maintenance" }
            host.clipboard.onPurchaseStatusChanged()
        }
        host.idle()
    }

    private fun assertNoAmount(row: String) {
        assertTrue(row, row.contains("暂时查不到该商品价格"))
        listOf("¥", "2.69", "预估返").forEach { assertFalse("$it：$row", row.contains(it)) }
    }

    /** 「金额隐藏」只管余额和订单，识别结果上的返利照常显示（BR-TEXT-10 细则「金额隐藏」）。 */
    @Test fun hidingAmountsLeavesTheLookupResultReadable() {
        val mask = AmountMaskStore(ApplicationProvider.getApplicationContext<Application>())
        mask.toggle()
        assertTrue(mask.hidden.value)
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(rows(card("tb:1", "甲"))), "t", null) }
        ask(LINK)
        listOf("3.12", "49.9").forEach { assertTrue(rowText(), rowText().contains(it)) }
        assertFalse(rowText(), rowText().contains("****"))
    }

    // ---------------------------------------------------------------- 限流、对不上的条数

    /** 操作太频繁：禁用期里【重试】和查询按钮都点不了（BR-TEXT-14 表 A 42901）。 */
    @Test fun aRateLimitedQueryCannotBeRetriedYet() {
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json("""{"results":[{"error_code":42901}]}"""), "t", null) }
        ask(LINK)
        rule.onNodeWithText("操作太频繁，请稍后再试").assertIsDisplayed()
        rule
            .onNodeWithTag("rebate.next")
            .assertTextEquals("重试")
            .assertIsNotEnabled()
            .performClick()
        rule.onNodeWithTag("rebate.submit").assertIsNotEnabled()
        host.idle()
        assertEquals(1, parses())
    }

    /** 几条里有一条限流：每一行的【重试】都点不了，查到的商品照常能看。 */
    @Test fun aRateLimitedRowDisablesEveryRetryInTheBatch() {
        host.api.reply = {
            ApiResult.Success(
                Clipboard0724Fixture.json(rows(card("tb:1", "甲"), """{"error_code":50001}""", """{"error_code":42901}""")),
                "t",
                null,
            )
        }
        ask("$LINK\n$OTHER\nhttps://e.tb.cn/h.Other2")
        val retries = rule.onAllNodesWithText("重试")
        retries.assertCountEquals(2)
        repeat(2) { retries[it].assertIsNotEnabled().performClick() }
        host.idle()
        assertEquals(1, parses())
        rule.onNodeWithTag("rebate.product.0").assertIsEnabled()
    }

    /** 没有限流时，出故障那一行的【重试】可以点，点一次只再发一次。 */
    @Test fun aFailedRowCanBeRetriedWhenNotLimited() {
        host.api.reply = {
            ApiResult.Success(Clipboard0724Fixture.json(rows(card("tb:1", "甲"), """{"error_code":50001}""")), "t", null)
        }
        ask("$LINK\n$OTHER")
        rule.onNodeWithText("重试").assertIsEnabled().performClick()
        host.idle()
        assertEquals(2, parses())
    }

    /** 交了三条、回来两条，又没说是哪两条：不写「第几条」，也不拿别的商品的标题来说。 */
    @Test fun rowsThatCannotBeMatchedAreNotNumbered() {
        host.api.reply = {
            ApiResult.Success(Clipboard0724Fixture.json(rows("""{"error_code":30141}""", """{"error_code":30132}""")), "t", null)
        }
        ask("$LINK 「甲商品」\n$OTHER 「乙商品」\nhttps://e.tb.cn/h.Other2 「丙商品」")
        assertEquals("商品已下架|用商品名搜索", rowText())
        assertEquals("$UNRECOGNIZED|用商品名搜索", rowText(1))
    }

    // ---------------------------------------------------------------- 点下一步带去搜索的词

    /** 交了两条、只回来一条：点【用商品名搜索】带的是它说的那一条的标题；没说是哪条就打开空的搜索页。 */
    @Test fun oneAnswerForTwoLinksSearchesItsOwnTitle() =
        searchAfter("""{"hit":{"platform":"taobao","kind":"url","raw":"$OTHER"},"error_code":30132}""", "用商品名搜索", "乙商品")

    @Test fun oneAnswerThatNamesNoLinkOpensAnEmptySearch() = searchAfter("""{"error_code":30132}""", "用商品名搜索", null)

    /** 卡上没有标题：【搜相似商品】带的是分享文案里那一条的标题。 */
    @Test fun anUntitledProductSearchesTheTitleOfItsText() =
        searchAfter(
            """{"card":{"product_key":"tb:1","platform":"taobao","title":"","price_fen":100,"coupon_fen":0,"final_price_fen":100,
            "rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}}""",
            "搜相似商品",
            "儿童保温杯",
            typed = "$LINK 「儿童保温杯」",
        )

    /** 买不了又没有标题：搜索框留空，平台仍是原商品的（BR-PRICE-08 细则「搜相似商品」）；没认出来的那一句不带平台。 */
    @Test fun anUntitledRefusedProductKeepsItsPlatform() {
        searchAfter("""{"error_code":30148}""", "用商品名搜索", null, typed = JD)
        assertEquals("jd", openedParam("platform"))
    }

    @Test fun anUnrecognizedLinkDoesNotChooseAPlatform() {
        searchAfter("""{"error_code":30132}""", "用商品名搜索", "乙商品", typed = "$LINK 「乙商品」")
        assertEquals(null, openedParam("platform"))
    }

    private fun searchAfter(
        row: String,
        button: String,
        query: String?,
        typed: String = "$LINK 「甲商品」\n$OTHER 「乙商品」",
    ) {
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(rows(row)), "t", null) }
        ask(typed)
        rule.onNodeWithText(button).performClick()
        host.idle()
        assertEquals("Search", openedRoute())
        assertEquals(query, openedQuery())
    }

    // ---------------------------------------------------------------- 一批里有一条的平台关着识别

    /** 关着的那一条照样能【用商品名搜索】，带它自己的标题（BR-TEXT-14 表 A 30131、BR-ID-16 细则「服务端开关」）；别的商品照常。 */
    @Test fun aClosedPlatformInABatchCanBeSearchedByItsOwnTitle() {
        askWithJdClosed("$LINK 「甲商品」\n$JD 「乙商品」")
        rule.onNodeWithText(UNSUPPORTED, substring = true).assertIsDisplayed()
        rule.onNodeWithTag("rebate.product.0").assertIsEnabled()
        searchByName("乙商品")
        val sent =
            host.api.calls
                .single { it.operationId == "parseInput" }
                .body
                .orEmpty()
        assertFalse(sent, sent.contains("jd.com"))
    }

    @Test fun aClosedPlatformListedFirstKeepsItsOwnTitle() {
        askWithJdClosed("「乙商品」\n$JD\n「甲商品」\n$LINK")
        searchByName("乙商品")
    }

    /** 关着的那一条没有标题：打开空的搜索页，不带别的条目的标题，也不带聊天文字。 */
    @Test fun aClosedPlatformWithoutATitleOpensAnEmptySearch() {
        askWithJdClosed("$LINK 「甲商品」\n帮我看看 $JD")
        searchByName(null)
    }

    /** 只有这一条时也一样：那一句和【用商品名搜索】都在，标题照带，不发请求。 */
    @Test fun aClosedPlatformAloneCanBeSearchedByItsTitle() {
        askWithJdClosed("$JD 「乙商品」")
        rule.onNodeWithText(UNSUPPORTED).assertIsDisplayed()
        searchByName("乙商品")
        assertEquals(0, parses())
    }

    /** 【修改】还在，只换这一条的原文。 */
    @Test fun aClosedPlatformInABatchCanStillBeEdited() {
        askWithJdClosed("$LINK 「甲商品」\n$JD 「乙商品」")
        rule.onNodeWithText("用商品名搜索").assertIsEnabled()
        rule.onNodeWithTag("rebate.fix.2").performClick()
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(OTHER)
        rule.onNodeWithTag("rebate.fix.confirm").performClick()
        host.idle()
        assertEquals("$LINK 「甲商品」\n$OTHER", host.clipboard.rebateLookup.input)
        assertEquals("改完要用户自己再点查询", 1, parses())
    }

    /** 重复的和认不出的那几条不多出搜索按钮。 */
    @Test fun onlyTheClosedPlatformOffersTheSearch() {
        askWithJdClosed("$LINK 「甲商品」\n$LINK\nabc123xyz\n$JD 「乙商品」")
        rule.onAllNodesWithText("用商品名搜索").assertCountEquals(1)
        searchByName("乙商品")
    }

    /** 查完以后平台才关：那一条从结果里撤下，改在上面占一行说明，能改、能搜；另一张卡还在、还能打开。 */
    @Test fun aPlatformClosedAfterTheAnswerOnlyChangesItsOwnLine() {
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(rows(card("tb:1", "甲"), card("jd:1", "乙", "jd"))), "t", null) }
        ask("$LINK 「甲商品」\n$JD 「乙商品」")
        rule.onNodeWithTag("rebate.product.1").assertExists()
        rule.runOnUiThread {
            closeJd()
            host.clipboard.onRulesChanged()
        }
        host.idle()
        rule.onNodeWithTag("rebate.product.1").assertDoesNotExist()
        rule.onNodeWithTag("rebate.entry.2").assertExists()
        rule.onNodeWithTag("rebate.fix.2").assertExists()
        rule.onNodeWithTag("rebate.entry.search.2").assertExists()
        assertEquals(1, parses())
        rule.onNodeWithTag("rebate.product.0").performClick()
        host.idle()
        assertEquals("ProductDetail", openedRoute())
    }

    /** 平台刚关、页面还没重画，就点到了它原来那颗【重试】：什么都不发，不会去重查挪到这个位置的另一件。 */
    @Test fun aTapOnTheLineThatJustClosedRetriesNothing() = tapBeforeRedraw("$JD\n$OTHER", closed = 0)

    /** 关着的是最后一行也一样：不会变成把剩下的整批再查一次。 */
    @Test fun aTapOnTheLastLineThatJustClosedRetriesNothing() = tapBeforeRedraw("$OTHER\n$JD", closed = 1)

    private fun tapBeforeRedraw(
        text: String,
        closed: Int,
    ) {
        host.api.reply = {
            ApiResult.Success(Clipboard0724Fixture.json(rows("""{"error_code":50001}""", """{"error_code":50001}""")), "t", null)
        }
        ask(text)
        val taps = rule.onAllNodesWithText("重试").fetchSemanticsNodes().map { checkNotNull(it.config[SemanticsActions.OnClick].action) }
        assertEquals(2, taps.size)
        rule.runOnUiThread {
            closeJd()
            host.clipboard.onRulesChanged()
            taps[closed]()
        }
        host.idle()
        assertEquals(1, parses())
        rule.onNodeWithTag("rebate.next").performClick()
        host.idle()
        assertEquals("留下的那一件照样能重试", 2, parses())
        val sent =
            host.api.calls
                .last { it.operationId == "parseInput" }
                .body
                .orEmpty()
        assertTrue(sent, OTHER in sent && JD !in sent)
    }

    private fun closeJd() {
        host.config =
            Clipboard0724Fixture.json(
                """{"clipboard":{"consent_version":"1"},"features":{"flags":{"clipboard.enabled.jd":false},
                "platform_status":{"taobao":"on"},"search_status":{"taobao":"on"}}}""",
            )
    }

    private fun askWithJdClosed(text: String) {
        closeJd()
        host.api.reply = { ApiResult.Success(Clipboard0724Fixture.json(rows(card("tb:1", "甲"))), "t", null) }
        ask(text)
    }

    /** 页面上只有一个【用商品名搜索】，点了带去的词是 [query]。 */
    private fun searchByName(query: String?) {
        rule.onNodeWithText("用商品名搜索").assertIsEnabled().performClick()
        host.idle()
        assertEquals("Search", openedRoute())
        assertEquals(query, openedQuery())
    }

    private fun openedQuery() = openedParam("q")

    private fun openedParam(name: String) =
        checkNotNull(host.routing.router.lastOutcome.value)
            .request.params
            ?.get(name)
            ?.let { (it as JsonPrimitive).content }

    private fun card(
        key: String,
        title: String,
        platform: String = "taobao",
    ) = """{"card":{"product_key":"$key","item_ref":"v1.a.b","platform":"$platform","title":"$title","price_fen":5990,
        "final_price_fen":4990,"coupon_fen":1000,"rebate_min_fen":312,"rebate_max_fen":312,"rebate_basis":"normal","availability":"ok",
        "disclaimer_keys":["price_basis","rebate_estimate"]}}"""

    private fun priceless(
        key: String,
        title: String,
    ) = """{"card":{"product_key":"$key","platform":"taobao","title":"$title","rebate_min_fen":269,"rebate_max_fen":269,
        "rebate_basis":"normal","availability":"price_unavailable"}}"""

    private fun rows(vararg cards: String) = """{"results":[${cards.joinToString(",")}]}"""

    private fun openedRoute() = checkNotNull(host.routing.router.lastOutcome.value).request.route

    private fun openLookup() {
        host.launch()
        rule.onNodeWithTag("home_rebate_action").performClick()
    }

    private fun ask(text: String) {
        openLookup()
        rule.onNode(hasSetTextAction()).performTextReplacement(text)
        rule.onNodeWithTag("rebate.submit").performClick()
        host.idle()
    }

    private fun parses() = host.api.calls.count { it.operationId == "parseInput" }

    /** 第 [index] 条结果（从 0 数）里的全部可见文字。 */
    private fun rowText(index: Int = 0): String =
        rule
            .onAllNodes(hasAnyAncestor(hasTestTag("rebate.row.$index")) and hasText("", substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") }
            .joinToString("|")

    private companion object {
        const val UNRECOGNIZED = "这个链接或口令暂时识别不了"
        const val UNSUPPORTED = "暂不支持这个链接或平台"
        const val OTHER = "https://e.tb.cn/h.Other1"
        const val JD = "https://u.jd.com/AbC123"
    }
}
