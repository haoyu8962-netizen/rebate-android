package com.couli.app.home

import android.app.Application
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.ClipboardDraftTexts
import com.couli.app.clipboard.ClipboardScreens
import com.couli.app.clipboard.RebatePage
import com.couli.app.shell.HOME_SEARCH_ENTRY_TAG
import com.couli.app.shell.inAppRequest
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.ClipboardUi
import com.couli.core.designsystem.DeckSurface
import com.couli.core.home.HomeLevel
import com.couli.core.network.ApiResult
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.UpdateCheck
import com.couli.feature.home.HomeTags
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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

/** 首页、查返利和新手指南（B4-03 / B4-04 / B4-05）的验收：真实外壳、首页与剪贴板接线，只替换网络和系统剪贴板。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RebateHomeTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { HomeVisualTestHost(rule) }

    @After fun close() = host.close()

    // ---------------------------------------------------------------- 入口与来回

    @Test fun everyLookupEntryOpensTheSamePageWithoutReadingTheClipboard() {
        host.launch()
        listOf("home_rebate_action", "rebate.card.0").forEach { entry ->
            rule.onNodeWithTag(entry).performClick()
            rule.onNodeWithTag("rebate.input").assertIsDisplayed()
            assertEquals(entry, RebatePage.LOOKUP, host.clipboard.rebateLookup.page)
            systemBack()
            rule.onNodeWithTag(HOME_SEARCH_ENTRY_TAG).assertIsDisplayed()
        }
        assertEquals(0, host.system.reads)
        assertEquals(0, parses())
    }

    @Test fun theTabBarLeavesOnInnerPagesAndComesBack() {
        host.launch()
        rule.onNodeWithText(MINE).assertIsDisplayed()
        rule.onNodeWithTag("home_rebate_action").performClick()
        rule.onNodeWithText(MINE).assertDoesNotExist()
        systemBack()
        rule.onNodeWithText(MINE).assertIsDisplayed()
    }

    @Test fun aQueryIsSentOnlyByTheButtonAndEditingRemovesItsResult() {
        host.api.reply = { Clipboard0724Fixture.success() }
        openLookup()
        rule.onNodeWithTag("rebate.submit").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement(LINK)
        assertEquals("输入不等于查询", 0, parses())
        rule.onNodeWithTag("rebate.submit").assertIsEnabled().performClick()
        host.idle()
        assertEquals(1, parses())
        rule.onNodeWithText("0724商品", substring = true).assertExists()
        rule.onNode(hasSetTextAction()).performTextReplacement("$LINK ")
        rule.onNodeWithTag("rebate.row.0").assertDoesNotExist()
        assertEquals(1, parses())
    }

    @Test fun pasteSaysWhenThereIsNothingToPaste() {
        openLookup()
        rule.onNodeWithTag("rebate.paste").performClick()
        rule.onNodeWithText(RebateCopy.EMPTY_CLIP).assertIsDisplayed()
        rule.runOnUiThread { host.system.content = ClipRead.Text(LINK) }
        rule.onNodeWithTag("rebate.paste").performClick()
        rule.onNodeWithText(RebateCopy.EMPTY_CLIP).assertDoesNotExist()
        rule.onNodeWithText(LINK).assertExists()
        assertEquals("点一次读一次", 2, host.system.reads)
        assertEquals(0, parses())
    }

    // ---------------------------------------------------------------- 结果的金额与无返利

    @Test fun theResultShowsTheServerPriceAndRebateOnce() {
        host.api.reply = { Clipboard0724Fixture.success() }
        ask(LINK)
        val row = rowText()
        assertEquals(row, 1, Regex("29\\.9").findAll(row).count())
        assertEquals(row, 1, Regex("2\\.69").findAll(row).count())
    }

    /** 无返利不出卡（BR-PRICE-08 细则）：只有提示与【搜相似商品】。 */
    @Test fun aProductWithoutRebateShowsNoCard() {
        host.api.reply = {
            ApiResult.Success(
                Clipboard0724Fixture.json(
                    """{"results":[{"card":{"product_key":"tb:1","platform":"taobao","title":"没有返利的商品","price_fen":3990,
                    "final_price_fen":2990,"rebate_basis":"no_rebate","rebate_min_fen":0,"rebate_max_fen":0,"availability":"ok"}}]}""",
                ),
                "t",
                null,
            )
        }
        ask(LINK)
        assertEquals("这件商品暂无返利|搜相似商品", rowText())
        rule.onNodeWithTag("rebate.similar").performClick()
        host.idle()
        val request = checkNotNull(host.routing.router.lastOutcome.value).request
        assertEquals("Search", request.route)
        assertEquals(JsonPrimitive("没有返利的商品"), request.params?.get("q"))
    }

    /** 下架卡不显示价格与返利，只留标题、「商品已下架」和【搜相似商品】（BR-PRICE-14 细则）；同时没有返利时也按下架显示。 */
    @Test fun anOffShelfProductShowsNoPriceOrRebate() {
        for (basis in listOf("normal", "no_rebate")) {
            val rebate = if (basis == "normal") 269 else 0
            host.api.reply = {
                ApiResult.Success(
                    Clipboard0724Fixture.json(
                        """{"results":[{"card":{"product_key":"tb:1","platform":"taobao","title":"已经下架的商品",
                        "price_fen":3990,"final_price_fen":2990,"rebate_basis":"$basis","rebate_min_fen":$rebate,
                        "rebate_max_fen":$rebate,"availability":"off_shelf"}}]}""",
                    ),
                    "t",
                    null,
                )
            }
            if (basis == "normal") {
                ask(LINK)
            } else {
                rule.onNodeWithTag("rebate.submit").performClick()
                host.idle()
            }
            val row = rowText()
            assertTrue("$basis：$row", row.endsWith("商品已下架|搜相似商品"))
            assertFalse("$basis：$row", row.contains("¥") || row.contains("29.9") || row.contains("2.69") || row.contains("暂无返利"))
        }
        rule.onNodeWithTag("rebate.similar").performClick()
        host.idle()
        assertEquals(
            "Search",
            checkNotNull(host.routing.router.lastOutcome.value)
                .request.route,
        )
    }

    /** 真机上发现：点了查询键盘还开着，会把结果挡住。查询后输入框要放掉焦点。 */
    @Test fun queryingPutsTheKeyboardAway() {
        host.api.reply = { Clipboard0724Fixture.success() }
        openLookup()
        rule.onNode(hasSetTextAction()).performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement(LINK)
        rule.onNode(hasSetTextAction()).assertIsFocused()
        rule.onNodeWithTag("rebate.submit").performClick()
        host.idle()
        rule.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    /** 超过一次能查的条数时，查前几条并在结果上方说明。 */
    @Test fun moreLinksThanTheLimitShowTheNotice() {
        host.api.reply = { Clipboard0724Fixture.success() }
        ask((1..4).joinToString("\n") { "https://e.tb.cn/h.Other$it" })
        rule.onNodeWithTag("rebate.limit").assertIsDisplayed()
        rule.onNodeWithText("一次最多识别 3 个链接。").assertExists()
    }

    // ---------------------------------------------------------------- 首页卡组、平台栏与运营入口

    @Test
    @Config(qualifiers = "w390dp-h2800dp-xhdpi")
    fun largeTextListsEveryEntryWithoutSwiping() {
        host.launch(fontScale = 2f)
        rule.onNodeWithTag("rebate.deck").assertDoesNotExist()
        rule.onNodeWithTag("rebate.card.0").assertIsDisplayed()
        rule.onAllNodesWithText(RebateCopy.GUIDE).assertCountEquals(2)
        rule.onAllNodesWithText(RebateCopy.GUIDE)[1].performClick()
        rule.waitForIdle()
        assertEquals(RebatePage.GUIDE, host.clipboard.rebateLookup.page)
    }

    @Test fun theRailShowsLivePlatformsAndOperatorShortcutsCoverTheRest() {
        host.launch()
        rule.onNodeWithTag("rebate.shop.taobao").assertDoesNotExist()
        listOf("淘宝", "京东", "拼多多").forEach { assertEquals(it, 1, shortcuts(it)) }
        rule.runOnUiThread {
            host.clipboard.purchaseStatus = { if (it == "taobao") "on" else "maintenance" }
            host.clipboard.onPurchaseStatusChanged()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("rebate.shop.taobao").assertIsDisplayed()
        rule.onNodeWithTag("rebate.shop.jd").assertDoesNotExist()
        assertEquals("平台栏里已经有的，运营入口不再重复", 0, shortcuts("淘宝"))
        listOf("京东", "拼多多", "超市百货").forEach { assertEquals(it, 1, shortcuts(it)) }
        rule.onNodeWithTag("rebate.shop.taobao").performClick()
        assertEquals(RebatePage.LESSON, host.clipboard.rebateLookup.page)
        rule.onNodeWithText(checkNotNull(RebateLessons.platform("taobao")).steps.first().body).assertIsDisplayed()
    }

    /** 运营配置的图标入口里叫这个名字的有几个（商品卡上的平台名不算）。 */
    private fun shortcuts(name: String): Int =
        rule
            .onAllNodes(
                SemanticsMatcher("运营入口 $name") { node ->
                    node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("home_tap_icons_") == true &&
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == name } == true
                },
            ).fetchSemanticsNodes()
            .size

    @Test fun legacyIconFromOperationsOpensOrderHelp() {
        val main = HomeVisualFixtures.page("main_v3")
        val sections = main.getValue("sections").jsonArray.toMutableList()
        val icons = sections.first().jsonObject
        val source = icons.getValue("data_source").jsonObject
        val entry =
            JsonObject(
                mapOf(
                    "icon" to JsonPrimitive("builtin:guide"),
                    "title" to JsonPrimitive("找回订单"),
                    "action" to JsonObject(mapOf("route" to JsonPrimitive("FindOrder"))),
                ),
            )
        sections[0] = JsonObject(icons + ("data_source" to JsonObject(source + ("items" to JsonArray(listOf(entry))))))
        host.port.page = JsonObject(main + ("sections" to JsonArray(sections)))
        host.launch()
        val tag = HomeTags.tap("icons", 1)
        rule.onNodeWithText("找回订单", useUnmergedTree = true).assertDoesNotExist()
        rule.onNode(hasText("订单帮助") and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).assertExists()
        rule.onNodeWithTag(tag).assertContentDescriptionEquals("订单帮助").performClick()
        host.idle()
        val request = checkNotNull(host.routing.router.lastOutcome.value).request
        assertEquals("Help", request.route)
        assertTrue(request.params.isNullOrEmpty())
    }

    @Test fun basicModeKeepsTheReadOnlyHome() {
        host.launch(level = HomeLevel.BASIC)
        listOf("home_rebate_action", "rebate.deck", "rebate.card.0", "rebate.shop.taobao").forEach {
            rule.onNodeWithTag(it).assertDoesNotExist()
        }
        rule.runOnUiThread { host.clipboard.rebateLookup.show(RebatePage.LOOKUP) }
        assertNull("基本模式打不开查返利", host.clipboard.rebateLookup.page)
    }

    @Test fun withdrawingConsentClosesTheLookupAndForgetsTheInput() {
        openLookup()
        rule.onNode(hasSetTextAction()).performTextReplacement(LINK)
        host.withdrawToBasicMode()
        assertNull(host.clipboard.rebateLookup.page)
        assertEquals("", host.clipboard.rebateLookup.input)
        rule.onNodeWithTag("rebate.input").assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 新手指南

    @Test fun aLessonIsReadOnlyWhenTheUserSaysSo() {
        openGuide()
        rule.onNodeWithText(RebateCopy.progress(0)).assertIsDisplayed()
        rule.onNodeWithTag("rebate.chapter.1").performScrollTo().performClick()
        rule.onNodeWithText(RebateCopy.chapterTitle(2)).assertIsDisplayed()
        rule.onNodeWithText(RebateCopy.UNREAD).assertExists()
        rule.onNodeWithText(RebateCopy.TO_CONTENTS).performScrollTo().performClick()
        rule.onNodeWithText(RebateCopy.progress(0)).assertExists()
        rule.onNodeWithText(RebateCopy.RECENT, useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("rebate.guide.start").performClick()
        rule.onNodeWithText(RebateCopy.chapterTitle(2)).assertIsDisplayed()
        rule.onNodeWithTag("rebate.chapter.done").performScrollTo().performClick()
        rule.onNodeWithText(RebateCopy.chapterTitle(3)).assertIsDisplayed()
        systemBack()
        assertEquals("下一课返回的是目录，不是上一课", RebatePage.GUIDE, host.clipboard.rebateLookup.page)
        rule.onNodeWithText(RebateCopy.progress(1)).assertExists()
    }

    @Test fun progressIsStillThereAfterGoingHome() {
        openGuide()
        rule.onNodeWithText(RebateCopy.START).performClick()
        rule.onNodeWithTag("rebate.chapter.done").performScrollTo().performClick()
        repeat(2) { systemBack() }
        rule.onNodeWithTag(HOME_SEARCH_ENTRY_TAG).assertIsDisplayed()
        rule.onNodeWithText(RebateCopy.GUIDE).performClick()
        rule.onNodeWithText(RebateCopy.progress(1)).assertExists()
        rule.onNodeWithText(RebateCopy.resume(2)).assertExists()
    }

    @Test fun finishingEveryLessonReturnsToTheContents() {
        openGuide()
        rule.onNodeWithText(RebateCopy.START).performClick()
        repeat(RebateLessons.chapters.size) { rule.onNodeWithTag("rebate.chapter.done").performScrollTo().performClick() }
        rule.onNodeWithText(RebateCopy.GUIDE_DONE).assertExists()
        rule.onNodeWithText(RebateCopy.REVIEW).performClick()
        rule.onNodeWithText(RebateCopy.NEXT).assertExists()
    }

    /** 练习打开搜索页，返回时还在刚才那一课，可以接着标已读。 */
    @Test fun practisingOpensTheSearchAndComesBackToTheLesson() {
        openGuide()
        rule.onNodeWithText(RebateCopy.START).performClick()
        rule.onNodeWithTag("rebate.practice").performScrollTo().performClick()
        host.idle()
        val request = checkNotNull(host.routing.router.lastOutcome.value).request
        assertEquals("Search", request.route)
        assertEquals(mapOf("q" to JsonPrimitive("牛奶")), request.params?.toMap())
        assertEquals(RebatePage.CHAPTER, host.clipboard.rebateLookup.page)
        assertEquals(0, host.clipboard.rebateLookup.chapter)
        systemBack()
        rule.onNodeWithText(RebateCopy.chapterTitle(1)).assertIsDisplayed()
    }

    /** 首页上方那一条分享提示里的【查返利】（搜索栏和卡片上也有同名按钮）；按钮的名字在读屏名里。 */
    private fun sharePrompt() =
        rule
            .onNodeWithTag(ClipboardUi.PROMPT_ACTION)
            .assertContentDescriptionEquals(ClipboardDraftTexts.text("clipboard.share_prompt.action"))

    /** 试搜后去购物 App 把商品分享回来：回到首页就看到【查返利】提示，不被课程页盖住；读到哪一课还记得。 */
    @Test fun aSharedProductIsOfferedOnTheHomePageAfterPractising() {
        openGuide()
        rule.onNodeWithText(RebateCopy.START).performClick()
        rule.onNodeWithTag("rebate.practice").performScrollTo().performClick()
        host.idle()
        share(LINK)
        assertTrue(checkNotNull(host.clipboard.prompt.value).share)
        assertNull(host.clipboard.rebateLookup.page)
        sharePrompt().assertIsDisplayed()
        rule.onNodeWithText(RebateCopy.GUIDE).performClick()
        rule.onNodeWithText(RebateCopy.resume(1)).assertExists()
    }

    /** 平台教程正开着时分享进来，也要看到提示；分享的内容认不出来同样要说。 */
    @Test fun anOpenLessonMakesWayForWhatWasShared() {
        host.launch()
        rule.runOnUiThread {
            host.clipboard.purchaseStatus = { "on" }
            host.clipboard.onPurchaseStatusChanged()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("rebate.shop.jd").performClick()
        share("只是一句话")
        assertNull(host.clipboard.rebateLookup.page)
        rule.onNodeWithTag(ClipboardScreens.UNRECOGNIZED).assertIsDisplayed()
        // 提示还在首页上时打开教程，是用户自己要看，不关
        rule.onNodeWithTag("rebate.shop.jd").performClick()
        host.idle()
        assertEquals(RebatePage.LESSON, host.clipboard.rebateLookup.page)
        share(LINK)
        assertNull(host.clipboard.rebateLookup.page)
        sharePrompt().assertIsDisplayed()
    }

    /** 没有订单和余额流水的去处时，不给点了没用的按钮，只写怎么走过去。 */
    @Test fun aLessonWithoutItsTargetTellsTheWayInstead() {
        var chapter by mutableIntStateOf(3)
        host.overlay = { ChapterPractice(chapter, host.clipboard.rebateLookup, onOrders = null, onLedger = null) }
        host.launch()
        listOf(3 to RebateCopy.ORDERS_PATH, 4 to RebateCopy.LEDGER_PATH).forEach { (index, path) ->
            rule.runOnUiThread { chapter = index }
            rule.onNodeWithText(path).assertExists()
            rule.onNodeWithTag("rebate.practice").assertDoesNotExist()
        }
    }

    /** 更新状态没查到时，外部链接把首页开成只读：课程不显示，底栏也不能跟着没有。 */
    @Test fun aReadonlyHomeKeepsTheTabBarEvenWithALessonOpen() {
        openGuide()
        rule.onNodeWithTag("rebate.chapter.0").performScrollTo().performClick()
        rule.onNodeWithText(MINE).assertDoesNotExist()
        rule.runOnUiThread {
            host.routing.update.value = UpdateCheck.UNKNOWN
            host.routing.router.open(RouteRequest("Home", JsonObject(emptyMap()), RouteSource.DEEPLINK))
        }
        host.idle()
        rule.onNodeWithText(RebateCopy.chapterTitle(1)).assertDoesNotExist()
        rule.onNodeWithText(MINE).assertIsDisplayed()
    }

    /** 第 4 课去订单 Tab：点回首页还在这一课；之后再切走就照常关掉，和没练习过一样。 */
    @Test fun systemBackFromTheOrdersTabReturnsToTheLesson() {
        practiseLesson(3, RebateCopy.SEE_ORDERS)
        assertEquals("OrderList", openedRoute())
        systemBack()
        rule.onNodeWithText(RebateCopy.chapterTitle(4)).assertIsDisplayed()
    }

    @Test fun systemBackFromAnotherTabGoesHomeInsteadOfLeavingTheApp() {
        host.launch()
        rule.runOnUiThread { host.routing.router.open(inAppRequest("OrderList")) }
        host.idle()
        rule.onNodeWithTag(HOME_SEARCH_ENTRY_TAG).assertDoesNotExist()
        systemBack()
        rule.onNodeWithTag(HOME_SEARCH_ENTRY_TAG).assertIsDisplayed()
    }

    @Test fun theOrdersLessonOpensTheOrdersTabAndWaitsOnce() {
        practiseLesson(3, RebateCopy.SEE_ORDERS)
        assertEquals("OrderList", openedRoute())
        rule.onNodeWithText(RebateCopy.chapterTitle(4)).assertDoesNotExist()
        rule.onNodeWithText(HOME).performClick()
        host.idle()
        rule.onNodeWithText(RebateCopy.chapterTitle(4)).assertIsDisplayed()
        rule.runOnUiThread { host.routing.router.open(inAppRequest("OrderList")) }
        host.idle()
        assertNull(host.clipboard.rebateLookup.page)
        rule.onNodeWithText(HOME).performClick()
        host.idle()
        rule.onNodeWithTag(HOME_SEARCH_ENTRY_TAG).assertIsDisplayed()
    }

    /** 第 5 课去余额流水，返回还在这一课；之后去别的页面再回来，看到的是首页。 */
    @Test fun theLedgerLessonOpensTheLedgerAndWaitsOnce() {
        practiseLesson(4, RebateCopy.SEE_LEDGER)
        assertEquals("Ledger", openedRoute())
        systemBack()
        host.idle()
        rule.onNodeWithText(RebateCopy.chapterTitle(5)).assertIsDisplayed()
        rule.runOnUiThread { host.routing.router.open(inAppRequest("Help")) }
        host.idle()
        assertNull(host.clipboard.rebateLookup.page)
        systemBack()
        rule.onNodeWithTag(HOME_SEARCH_ENTRY_TAG).assertIsDisplayed()
    }

    /** 从课时页回目录，焦点还给那一课；从平台教程回来不抢焦点，页面停在原处。 */
    @Test fun onlyComingBackFromALessonMovesTheFocus() {
        host.launch()
        rule.runOnUiThread {
            host.clipboard.purchaseStatus = { "on" }
            host.clipboard.onPurchaseStatusChanged()
        }
        rule.waitForIdle()
        rule.onNodeWithText(RebateCopy.GUIDE).performClick()
        rule.onNodeWithTag("rebate.chapter.0").performScrollTo().performClick()
        systemBack()
        lessonTitle(0).assertIsFocused()
        rule.onNodeWithTag("rebate.shop.jd").performScrollTo().performClick()
        assertEquals(RebatePage.LESSON, host.clipboard.rebateLookup.page)
        systemBack()
        assertEquals(RebatePage.GUIDE, host.clipboard.rebateLookup.page)
        lessonTitle(0).assertIsNotFocused()
    }

    @Test fun eachPlatformHasItsOwnLesson() {
        host.launch()
        rule.runOnUiThread {
            host.clipboard.purchaseStatus = { "on" }
            host.clipboard.onPurchaseStatusChanged()
        }
        val titles =
            listOf("taobao" to "牛奶", "jd" to "耳机", "pdd" to "抽纸").map { (shop, query) ->
                rule.onNodeWithTag("rebate.shop.$shop").performClick()
                val lesson = checkNotNull(RebateLessons.platform(shop))
                rule.onNodeWithText(lesson.title).assertIsDisplayed()
                rule.onNodeWithText(lesson.answer).assertExists()
                rule.onNodeWithTag("rebate.practice").performClick()
                host.idle()
                val request = checkNotNull(host.routing.router.lastOutcome.value).request
                assertEquals(mapOf("q" to JsonPrimitive(query), "platform" to JsonPrimitive(shop)), request.params?.toMap())
                systemBack()
                rule.onNodeWithTag("rebate.lesson.check").performScrollTo().performClick()
                assertEquals(RebatePage.LOOKUP, host.clipboard.rebateLookup.page)
                assertEquals(shop, host.clipboard.rebateLookup.platform)
                repeat(2) { systemBack() }
                lesson.title
            }
        assertEquals(3, titles.toSet().size)
    }

    @Test fun moreQuestionsOpenTheHelpCentre() {
        openGuide()
        rule.onNodeWithTag("rebate.guide.help").performScrollTo().performClick()
        host.idle()
        assertEquals(
            "Help",
            checkNotNull(host.routing.router.lastOutcome.value)
                .request.route,
        )
    }

    /** 指南不承诺立减、比例或到账时间：这些由平台结算决定（BR-TEXT 合规用语）。 */
    @Test fun theGuideMakesNoPromiseAboutMoney() {
        val lessons =
            RebateLessons.chapters.flatMap {
                listOf(
                    it.title,
                    it.summary,
                    it.question,
                    it.answer,
                ) + it.steps.flatMap { step -> listOf(step.title, step.body) }
            }
        val shops =
            listOf("taobao", "jd", "pdd").mapNotNull(RebateLessons::platform).flatMap {
                listOf(it.title, it.question, it.answer) + it.steps.flatMap { step -> listOf(step.title, step.body) }
            }
        val page =
            listOf(
                RebateCopy.GUIDE_INTRO,
                RebateCopy.GUIDE_SAMPLE,
                RebateCopy.EXAMPLE_TITLE,
                RebateCopy.EXAMPLE_NOTE,
                RebateCopy.ORDERS_PATH,
                RebateCopy.LEDGER_PATH,
                RebateCopy.shopNote("taobao", "淘宝"),
            )
        val all = (lessons + shops + page).joinToString("\n")
        listOf("%", "％", "最高", "立减", "秒到", "保证", "一定", "全网最低", "¥").forEach { assertFalse(it, all.contains(it)) }
        assertFalse("不写具体到账天数", Regex("\\d+ ?(天|小时|个工作日)").containsMatchIn(all))
    }

    /** 卡组底色固定、不随深色反转，两种模式下都用白字。 */
    @Test fun theDeckKeepsReadableContrastInBothModes() {
        DeckSurface.entries.forEach { surface ->
            listOf(surface.start, surface.end).forEach { fill ->
                val ratio = 1.05f / (fill.luminance() + 0.05f)
                assertTrue("$surface 白字对比度 $ratio", ratio >= 4.5f)
            }
        }
    }

    private fun openGuide() {
        host.launch()
        rule.onNodeWithText(RebateCopy.GUIDE).performClick()
    }

    private fun practiseLesson(
        index: Int,
        label: String,
    ) {
        openGuide()
        rule.onNodeWithTag("rebate.chapter.$index").performScrollTo().performClick()
        rule.onNodeWithText(label).performScrollTo().performClick()
        host.idle()
    }

    private fun openedRoute() = checkNotNull(host.routing.router.lastOutcome.value).request.route

    /** 目录里这一课的标题。 */
    private fun lessonTitle(index: Int) =
        rule.onNode(
            hasText(RebateLessons.chapters[index].title) and hasAnyAncestor(hasTestTag("rebate.chapter.$index")),
            useUnmergedTree = true,
        )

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

    /** 第一条结果里的全部可见文字。 */
    private fun rowText(): String =
        rule
            .onAllNodes(hasAnyAncestor(hasTestTag("rebate.row.0")) and hasText("", substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") }
            .joinToString("|")

    /** 从购物 App 分享进来：凑狸在后台时收到，随后回到前台。 */
    private fun share(text: String) {
        rule.runOnUiThread {
            host.clipboard.onBackground()
            assertTrue(host.clipboard.receiveShare("text/plain", text))
            host.clipboard.onForeground(cold = false, hasFocus = true)
        }
        host.idle()
    }

    private fun systemBack() {
        val view = (rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val activity = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<ComponentActivity>().first()
        rule.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private companion object {
        const val MINE = "我的"
        const val HOME = "首页"
    }
}
