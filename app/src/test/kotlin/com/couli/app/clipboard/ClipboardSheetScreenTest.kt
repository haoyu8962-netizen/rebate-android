package com.couli.app.clipboard

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.json
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 识别半屏画出来的样子：慢了才有骨架、骨架不一闪而过、标题、单件与几件、查不到价格、上面再开一层时让开。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class ClipboardSheetScreenTest {
    @get:Rule val rule = createComposeRule()
    private val board by lazy { Clipboard0724Fixture(TestScope(), enabled = false) }
    private var behind by mutableStateOf(false)

    @After fun close() = board.close()

    private fun launch() {
        rule.runOnUiThread { board.foreground() }
        rule.setContent { CouliTheme { ClipboardResultHost(board.clipboard, behind = behind) } }
    }

    private fun paste(vararg links: String = arrayOf(LINK)) {
        rule.runOnUiThread {
            board.system.content = ClipRead.Text(links.joinToString("\n"))
            board.clipboard.paste(ManualPasteAction.ENTRY_HOME)
            board.settle()
        }
    }

    private fun hold() = CompletableDeferred<ApiResult>().also { board.held += it }

    private fun reply(
        to: CompletableDeferred<ApiResult>,
        answer: ApiResult,
    ) = rule.runOnUiThread {
        to.complete(answer)
        board.settle()
    }

    private fun after(millis: Long) = rule.mainClock.advanceTimeBy(millis)

    private fun rows(vararg rows: String) = ApiResult.Success(json("""{"results":[${rows.joinToString(",")}]}"""), "trace-000123", null)

    private fun good(
        key: String,
        raw: String = LINK,
        more: String = "",
    ) = """{"hit":{"platform":"taobao","kind":"url","raw":"$raw"},"card":{"platform":"taobao","product_key":"tb:$key","title":"商品$key",""" +
        """"availability":"ok","rebate_basis":"normal","price_fen":3990,"final_price_fen":2990,"coupon_fen":1000,"rebate_min_fen":269,""" +
        """"rebate_max_fen":269,"disclaimer_keys":["price_basis","rebate_estimate"],"cta":{"text_key":"btn.buy.rebate"}$more}}"""

    /** 卡上的 ⓘ。 */
    private fun info() =
        hasAnyAncestor(hasTestTag(ClipboardScreens.CARD_PREFIX + 0)) and hasClickAction() and !hasText("购买", substring = true)

    private fun skeleton() = rule.onNodeWithTag(ClipboardScreens.LOADING)

    // ---------------------------------------------------------------- 骨架

    /** 很快就有结果：不出骨架，直接出商品。 */
    @Test fun aQuickAnswerShowsNoSkeleton() {
        launch()
        rule.mainClock.autoAdvance = false
        val answer = hold()
        paste()
        after(200)
        skeleton().assertDoesNotExist()
        rule.onNodeWithText(TITLE).assertDoesNotExist()
        reply(answer, rows(good("1")))
        rule.mainClock.autoAdvance = true
        rule.onNodeWithTag(ClipboardScreens.CARD_PREFIX + 0).assertIsDisplayed()
        skeleton().assertDoesNotExist()
    }

    /** 慢的：先出半屏和骨架；骨架刚出就有结果也多留一会儿，再在同一个半屏里换成商品。 */
    @Test fun aSlowAnswerFillsInTheSameSheet() {
        launch()
        rule.mainClock.autoAdvance = false
        val answer = hold()
        paste(LINK, LINK2)
        after(400)
        skeleton().assertExists()
        rule.onNodeWithText("你复制的 2 件商品").assertExists()
        reply(answer, rows(good("1"), good("2", LINK2)))
        after(100)
        skeleton().assertExists()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        skeleton().assertDoesNotExist()
        rule.onNodeWithText("你复制的 2 件商品").assertIsDisplayed()
        rule.onNodeWithTag(ClipboardScreens.CARD_PREFIX + 1).assertIsDisplayed()
    }

    /** 等的时候点关闭：这一次作废，结果回来不再弹。 */
    @Test fun closingTheSkeletonDropsTheAnswer() {
        launch()
        val answer = hold()
        paste()
        after(400)
        skeleton().assertIsDisplayed()
        rule.onNodeWithContentDescription("关闭").performClick()
        rule.waitForIdle()
        skeleton().assertDoesNotExist()
        reply(answer, rows(good("1")))
        rule.waitForIdle()
        rule.onNodeWithText(TITLE).assertDoesNotExist()
        assertNull(board.clipboard.result.value)
    }

    // ---------------------------------------------------------------- 内容

    /** 一件：按钮写全「购买预估返」，卡下两句口径；点卡进详情。 */
    @Test fun oneProductHasTheFullButtonAndTwoNotes() {
        launch()
        board.response = rows(good("1"))
        paste()
        rule.onNodeWithText(TITLE).assertIsDisplayed()
        rule.onNodeWithText("购买预估返 ¥2.69").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("券后价按单件计算", substring = true).assertExists()
        rule.onAllNodesWithText("预估返利以平台结算为准，未结算或订单失效时不返").assertCountEquals(1)
        rule.onNodeWithTag(ClipboardScreens.CARD_PREFIX + 0).performClick()
        rule.runOnIdle { assertEquals("ProductDetail", board.navigations.single().first) }
    }

    /** 一条链接加一条口令回一张卡、两条链接合并成一张卡：标题都是单件，和下面那张卡对得上。 */
    @Test fun oneCardIsNeverCalledSeveralProducts() {
        launch()
        rule.mainClock.autoAdvance = false
        val answer = hold()
        paste("「保温杯」$LINK ￥Zx8Cv7Bn6Mq￥")
        after(400)
        skeleton().assertExists()
        rule.onNodeWithText(TITLE).assertExists()
        reply(answer, rows(good("1")))
        rule.mainClock.autoAdvance = true
        rule.onNodeWithText(TITLE).assertIsDisplayed()
        rule.onNodeWithText("购买预估返 ¥2.69").assertIsDisplayed()
        board.response = rows(good("2"))
        paste(LINK, LINK2)
        rule.onNodeWithText("商品2", substring = true).assertExists()
        rule.onNodeWithText(TITLE).assertIsDisplayed()
    }

    /** 几件：出卡的在前，没出卡的每件一行在后，标题还是复制了几件。 */
    @Test fun whatHasNoCardGetsALineBelowTheCards() {
        launch()
        board.response =
            rows(
                """{"hit":{"platform":"taobao","kind":"url","raw":"$LINK"},"error_code":30148}""",
                good("2", LINK2),
                """{"hit":{"platform":"taobao","kind":"url","raw":"$LINK3"},"error_code":30132}""",
            )
        paste("「保温杯」$LINK", LINK2, LINK3)
        rule.onNodeWithText("你复制的 3 件商品").assertIsDisplayed()
        val card =
            rule
                .onNodeWithTag(ClipboardScreens.CARD_PREFIX + 1)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        for (index in listOf(0, 2)) {
            val line =
                rule
                    .onNodeWithTag("${ClipboardScreens.REFUSED}_$index")
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
                    .boundsInRoot
            assertTrue("在卡下面", line.top >= card.bottom)
        }
        rule.onNodeWithText("保温杯").assertIsDisplayed()
        rule.onNodeWithText("这件商品暂无返利").assertIsDisplayed()
        rule.onNodeWithText("购买预估返 ¥2.69").assertIsDisplayed()
        rule.onNodeWithTag("${ClipboardScreens.REFUSED_ACTION}_0").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Search" to json("""{"q":"保温杯","platform":"taobao"}"""), board.navigations.single()) }
    }

    /** 查不到价格：整卡点不动、没有 ⓘ；【稍后再试】点得动，点了真的再查一次，按钮转圈、卡还在。 */
    @Test fun aProductWithoutAPriceCanOnlyBeTriedAgain() {
        launch()
        board.response = rows(good("1").replace("\"ok\"", "\"price_unavailable\""))
        paste()
        val card = rule.onNodeWithTag(ClipboardScreens.CARD_PREFIX + 0)
        assertFalse(SemanticsActions.OnClick in card.fetchSemanticsNode().config)
        val inCard = hasAnyAncestor(hasTestTag(ClipboardScreens.CARD_PREFIX + 0))
        rule.onAllNodes(inCard and hasClickAction()).assertCountEquals(1)
        val answer = hold()
        rule.onNodeWithText("稍后再试").assertIsEnabled().performClick()
        rule.runOnUiThread { board.settle() }
        card.assertIsDisplayed()
        skeleton().assertDoesNotExist()
        reply(answer, rows(good("1")))
        rule.onNodeWithText("购买预估返 ¥2.69").assertIsDisplayed()
        rule.runOnIdle { assertEquals(2, board.parseBodies().size) }
    }

    /** ⓘ 的说明打开时半屏让开、只露说明；关掉说明，半屏原样回来。 */
    @Test fun theSheetStepsAsideForTheNote() {
        launch()
        board.response = rows(good("1"))
        paste()
        rule.onNode(info()).performClick()
        rule.onNodeWithText(TITLE).assertDoesNotExist()
        rule.onNodeWithText("知道了").performClick()
        rule.onNodeWithText(TITLE).assertIsDisplayed()
        rule.onNodeWithTag(ClipboardScreens.CARD_PREFIX + 0).assertIsDisplayed()
        rule.runOnIdle { assertEquals(1, board.parseBodies().size) }
    }

    /** 外壳上另有弹窗时也让开，弹窗关了再回来。 */
    @Test fun theSheetStepsAsideForOtherDialogs() {
        launch()
        board.response = rows(good("1"))
        paste()
        behind = true
        rule.onNodeWithText(TITLE).assertDoesNotExist()
        behind = false
        rule.onNodeWithText(TITLE).assertIsDisplayed()
    }

    /** ⓘ 的说明正开着，外壳上又出了弹窗：说明也让开，同一时间只有一个；弹窗关了，说明回来。 */
    @Test fun theNoteAlsoStepsAsideForOtherDialogs() {
        launch()
        board.response = rows(good("1"))
        paste()
        rule.onNode(info()).performClick()
        rule.onNodeWithText("知道了").assertIsDisplayed()
        behind = true
        rule.onNodeWithText("知道了").assertDoesNotExist()
        rule.onNodeWithText(TITLE).assertDoesNotExist()
        behind = false
        rule.onNodeWithText("知道了").assertIsDisplayed().performClick()
        rule.onNodeWithText(TITLE).assertIsDisplayed()
    }

    /** 旧的半屏还开着又在识别新的：关掉就是都不要了，骨架和新结果都不再弹。 */
    @Test fun closingAnOldSheetAlsoDropsTheOneBeingRecognised() {
        launch()
        board.response = rows(good("1"))
        paste()
        rule.onNodeWithText(TITLE).assertIsDisplayed()
        val answer = hold()
        paste(LINK2)
        rule.onNodeWithContentDescription("关闭").performClick()
        after(400)
        rule.waitForIdle()
        skeleton().assertDoesNotExist()
        rule.runOnIdle { assertFalse("别的按钮立刻能点", board.clipboard.busy.value) }
        reply(answer, rows(good("2", LINK2)))
        rule.waitForIdle()
        rule.onNodeWithText(TITLE).assertDoesNotExist()
        rule.runOnIdle { assertNull(board.clipboard.result.value) }
    }

    /** 从别的 App 分享来的：标题不说「你复制的」。 */
    @Test fun whatWasSharedIsNotCalledCopied() {
        launch()
        board.response = rows(good("1"), good("2", LINK2))
        rule.runOnUiThread {
            assertTrue(board.clipboard.receiveShare("text/plain", "$LINK\n$LINK2"))
            board.clipboard.onPromptAction()
            board.settle()
        }
        rule.onNodeWithText("识别到的商品").assertIsDisplayed()
        rule.onNodeWithText("你复制的", substring = true).assertDoesNotExist()
    }

    private companion object {
        const val LINK = Clipboard0724Fixture.LINK
        const val LINK2 = "https://e.tb.cn/h.Second"
        const val LINK3 = "https://e.tb.cn/h.Third"
        const val TITLE = "你复制的商品"
    }
}
