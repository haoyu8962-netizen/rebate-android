package com.couli.app.shell

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.ConsentRenewalDocument
import com.couli.app.privacy.ConsentRenewalFailure
import com.couli.app.privacy.ConsentRenewalState
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.CouliTypography
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 补同意弹窗本身的验收：正文画法与滚动、读屏、200% 字号与横屏小窗口下按钮够得着。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // 真实排版：默认模式里每个字宽 1 像素，量不出按钮和正文
class ConsentRenewalDialogAcceptanceTest {
    @get:Rule
    val rule = createComposeRule()

    private var state by mutableStateOf<ConsentRenewalState>(ConsentRenewalState.Loading)
    private var declining by mutableStateOf(false)
    private var agreements = 0
    private val opened = mutableListOf<String>()

    // ---------------------------------------------------------------- 正文

    @Test
    fun articleBlocksLookAndReadLikeTheirKind() {
        val mixed =
            """{"type":"paragraph","content":[${textJson("粗", """{"type":"bold"}""")},${textJson("斜", """{"type":"italic"}""")},""" +
                """{"type":"hardBreak"},${textJson("普通")}]}"""
        show(ready(headingJson("1", "一级"), headingJson("2", "二级"), headingJson("3", "三级"), headingJson("4", "四级"), mixed))

        val levels = listOf("一级", "二级", "三级")
        levels.forEach { rule.onNodeWithText(it).assert(isHeading()) }
        rule.onNodeWithText("四级").assertDoesNotExist()
        val sizes = levels.map { fontSize(it) }
        assertEquals("级别越低字越小", sizes.sortedDescending().distinct(), sizes)

        val text = layout(MIXED).layoutInput.text
        assertEquals(MIXED, text.text)
        rule.onNodeWithText(MIXED).assert(isHeading().not())
        val bold = text.spanStyles.single { it.item.fontWeight == FontWeight.SemiBold }
        val italic = text.spanStyles.single { it.item.fontStyle == FontStyle.Italic }
        assertEquals(listOf(0 to 1, 1 to 2), listOf(bold, italic).map { it.start to it.end })
        assertEquals("硬换行真的换了行", 2, layout(MIXED).lineCount)
    }

    @Test
    fun listsAndQuotesShowTheirMarkersAndEveryLine() {
        val inner = """{"type":"bulletList","content":[{"type":"listItem","content":[${paragraphJson("内一")}]}]}"""
        val list =
            """{"type":"orderedList","content":[{"type":"listItem","content":[${paragraphJson("外一")},$inner]},""" +
                """{"type":"listItem","content":[${paragraphJson("外二")}]}]}"""
        show(ready(list, """{"type":"blockquote","content":[${paragraphJson("引用")}]}"""))
        listOf("1.", "外一", "•", "内一", "2.", "外二", "引用").forEach { rule.onNodeWithText(it).assertIsDisplayed() }
        val left = { text: String -> node(text).positionInRoot.x }
        assertEquals("同级对齐", left("外一"), left("外二"), 1f)
        assertTrue("里层往里缩", left("内一") > left("外一"))
    }

    @Test
    fun onlySafeLinksCanBeOpened() {
        val safe = textJson("可点", """{"type":"link","attrs":{"href":"https://example.test/a"}}""")
        val plain = textJson("不可点", """{"type":"link","attrs":{"href":"http://example.test/a"}}""")
        show(ready("""{"type":"paragraph","content":[$safe]}""", """{"type":"paragraph","content":[$plain]}"""))
        assertTrue(links("不可点").isEmpty())
        val link = links("可点").single() as LinkAnnotation.Clickable
        rule.runOnIdle { link.linkInteractionListener!!.onClick(link) }
        assertEquals(listOf("https://example.test/a"), opened)
    }

    @Test
    fun aLongTextScrollsToItsLastParagraphByHand() {
        val paragraphs = List(LONG) { paragraphJson("第 $it 段。" + "这一段用来把正文撑长。".repeat(3)) }
        show(ready(*paragraphs.toTypedArray(), paragraphJson(LAST)))
        rule.onNodeWithText(LAST).assertDoesNotExist()
        val composed = rule.onAllNodesWithText("这一段用来把正文撑长", substring = true).fetchSemanticsNodes().size
        assertTrue("只排看得见的几段：$composed", composed < LONG / 2)
        var swipes = 0
        while (rule.onAllNodesWithText(LAST).fetchSemanticsNodes().isEmpty() && swipes++ < LONG) {
            rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).performTouchInput { swipeUp() }
        }
        rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).performTouchInput { swipeUp() }
        assertWhole(LAST)
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsDisplayed()
    }

    /** 首屏一行文字都没有（全是分隔线）：滚到露出文字之前不能同意。 */
    @Test
    fun agreementWaitsUntilALineOfTextIsOnScreen() {
        show(ready(*Array(LONG) { """{"type":"horizontalRule"}""" }, paragraphJson(LAST)))
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsNotEnabled()
        var swipes = 0
        while (rule.onAllNodesWithText(LAST).fetchSemanticsNodes().isEmpty() && swipes++ < LONG) {
            rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).performTouchInput { swipeUp() }
        }
        rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).performTouchInput { swipeUp() }
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsEnabled()
    }

    /** 一段就比窗口长：最后一行也要看得到。 */
    @Test
    fun aSingleHugeParagraphScrollsToItsEnd() {
        show(ready(paragraphJson("这一段很长。".repeat(HUGE)), paragraphJson(LAST)))
        repeat(HUGE / 10) { rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).performTouchInput { swipeUp() } }
        assertWhole(LAST)
    }

    /** 看到一半去二次说明再回来，还在原来的位置。 */
    @Test
    fun theReadingPositionSurvivesTheSecondNotice() {
        show(ready(*Array(LONG) { paragraphJson("第 $it 段") }))
        rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).performScrollToNode(hasText("第 40 段"))
        rule.runOnIdle { declining = true }
        rule.onNodeWithText("第 40 段").assertDoesNotExist()
        rule.runOnIdle { declining = false }
        rule.onNodeWithText("第 40 段").assertIsDisplayed()
    }

    /** 界面兜底：坏正文显示加载失败，不能同意。重试由协调器的加载失败状态覆盖。 */
    @Test
    fun aBrokenTextIsAFailureThatCanBeRetriedNotAgreedTo() {
        show(ready("""{"type":"horizontalRule"}"""))
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsNotEnabled()
        rule.onNodeWithTag(PRIVACY_DISAGREE_TAG).assertIsEnabled()
        rule.onNode(liveRegion() and hasText("加载失败", substring = true).or(hasText("没有加载出来", substring = true))).assertIsDisplayed()
    }

    @Test
    fun aBrokenTextCannotBeAgreedToFromTheSecondNoticeEither() {
        show(ready("""{"type":"horizontalRule"}"""), second = true)
        rule.onNodeWithTag(PRIVACY_STILL_DISAGREE_TAG).assertIsEnabled()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsEnabled().performClick()
        rule.onNodeWithText(SECOND_TITLE).assertDoesNotExist()
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsNotEnabled()
        assertEquals(0, agreements)
    }

    /** 深层嵌套超过解析上限时，仍能显示外层正文并在两层弹窗之间切换。 */
    @Test
    fun aVeryDeepTextDoesNotCrashTheDialog() {
        var node = JsonObject(mapOf("type" to JsonPrimitive("paragraph")))
        repeat(VERY_DEEP) { node = JsonObject(mapOf("type" to JsonPrimitive("blockquote"), "content" to JsonArray(listOf(node)))) }
        val readable = renewalDocument(paragraphJson(LAST)).body.getValue("content") as JsonArray
        val body = JsonObject(mapOf("type" to JsonPrimitive("doc"), "content" to JsonArray(readable + node)))
        show(ConsentRenewalState.Ready(ConsentRenewalDocument(RENEWAL_TITLE, 3, body)))
        rule.onNodeWithText(LAST).assertIsDisplayed()
        rule.runOnIdle { declining = true }
        rule.runOnIdle { declining = false }
        rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsEnabled()
    }

    // ---------------------------------------------------------------- 读屏

    @Test
    fun theTitleIsAHeadingAndGetsTheFocusOnEachLayer() {
        show(ready(paragraphJson(LAST)))
        rule.mainClock.advanceTimeBy(FOCUS_MILLIS)
        rule.onNode(hasText(RENEWAL_TITLE) and isHeading()).assertIsFocused()
        assertEquals(RENEWAL_TITLE, paneTitle())
        rule.runOnIdle { declining = true }
        rule.mainClock.advanceTimeBy(FOCUS_MILLIS)
        rule.onNode(hasText(SECOND_TITLE) and isHeading()).assertIsFocused()
        assertEquals(SECOND_TITLE, paneTitle())
        rule.runOnIdle { declining = false }
        rule.mainClock.advanceTimeBy(FOCUS_MILLIS)
        rule.onNode(hasText(RENEWAL_TITLE) and isHeading()).assertIsFocused()
    }

    /** 加载中、可同意、提交中、失败用的是同一个播报区：换字才会被读出来，每次新建一个节点读不出来。 */
    @Test
    fun everyStateIsAnnouncedInOneLiveRegion() {
        val document = renewalDocument(paragraphJson(LAST))
        show(ConsentRenewalState.Loading)
        val region = status("加载中")
        val steps =
            listOf(
                ConsentRenewalState.Ready(document) to "版本 3",
                ConsentRenewalState.Submitting(document) to "提交中",
                ConsentRenewalState.Failed(ConsentRenewalFailure.SUBMIT, document, 0L) to "提交失败",
                ConsentRenewalState.Loading to "加载中",
                ConsentRenewalState.Failed(ConsentRenewalFailure.LOAD, null, 0L) to "没有加载出来",
                ConsentRenewalState.Failed(ConsentRenewalFailure.VERSION_CHANGED, null, 0L) to "已更新",
            )
        steps.forEach { (next, words) ->
            rule.runOnIdle { state = next }
            assertEquals("「$words」换了一个节点", region, status(words))
        }
    }

    /** 版本与加载或提交状态都只在第一层显示。 */
    @Test
    fun theSecondNoticeDoesNotMentionTheVersion() {
        show(ready(paragraphJson(LAST)), second = true)
        rule.onNodeWithText(SECOND_TITLE).assertIsDisplayed()
        rule.onAllNodesWithText("版本", substring = true).assertCountEquals(0)
        rule.onNode(liveRegion()).assertDoesNotExist()
    }

    @Test
    fun nothingIsShownWhenHidden() {
        show(ConsentRenewalState.Hidden, second = true)
        rule.onNodeWithTag(CONSENT_RENEWAL_TAG).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 大字与小窗口

    @Test
    fun buttonsAreReachableOnAPhone() = assertEveryStateFits()

    @Test
    @Config(fontScale = 2f)
    fun buttonsAreReachableWithDoubleText() = assertEveryStateFits()

    @Test
    @Config(qualifiers = "w320dp-h480dp-xhdpi", fontScale = 2f)
    fun buttonsAreReachableOnASmallPhoneWithDoubleText() = assertEveryStateFits()

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-xhdpi")
    fun buttonsAreReachableInAShortWindow() = assertEveryStateFits()

    /** 横屏大字下保留完整的说明行和按钮，失败说明也能滚到。 */
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-xhdpi", fontScale = 2f)
    fun buttonsAreReachableInAShortWindowWithDoubleText() = assertEveryStateFits()

    /** 320 高的窗口去掉 24 的状态栏与 24 的手势条，弹窗实际能用的高度。 */
    @Test
    @Config(qualifiers = "w640dp-h272dp-land-xhdpi")
    fun buttonsAreReachableInAShortWindowBetweenTheBars() = assertEveryStateFits()

    @Test
    @Config(qualifiers = "w640dp-h272dp-land-xhdpi", fontScale = 2f)
    fun buttonsAreReachableInAShortWindowBetweenTheBarsWithDoubleText() = assertEveryStateFits()

    @Test
    @Config(qualifiers = "w360dp-h320dp-xhdpi", fontScale = 2f)
    fun buttonsAreReachableInANarrowShortWindowWithDoubleText() = assertEveryStateFits()

    /** 每个状态两个按钮（失败时还有【重试】）都完整在屏幕里、触达区不小于 48dp、文字没被截断，正文能滚到底；一次报全所有不合格的。 */
    private fun assertEveryStateFits() {
        val document = renewalDocument(headingJson("1", "标题"), paragraphJson("正文。".repeat(60)), paragraphJson(LAST))
        val states =
            listOf(
                ConsentRenewalState.Loading,
                ConsentRenewalState.Ready(document),
                ConsentRenewalState.Submitting(document),
                ConsentRenewalState.Failed(ConsentRenewalFailure.SUBMIT, document, 0L),
                ConsentRenewalState.Failed(ConsentRenewalFailure.LOAD, null, 0L),
            )
        show(states.first())
        val problems = mutableListOf<String>()
        for (next in states) {
            for (second in listOf(false, true)) {
                rule.runOnIdle {
                    state = next
                    declining = second
                }
                val reason = (next as? ConsentRenewalState.Failed)?.reason?.name.orEmpty()
                val name = "${next::class.simpleName}$reason${if (second) " 二次说明" else ""}"
                val tags = mutableListOf(PRIVACY_AGREE_TAG, if (second) PRIVACY_STILL_DISAGREE_TAG else PRIVACY_DISAGREE_TAG)
                if (next is ConsentRenewalState.Failed && !second) tags += CONSENT_RENEWAL_RETRY_TAG
                tags.forEach { tag -> problems += buttonProblems(tag).map { "$name $tag $it" } }
                if (next is ConsentRenewalState.Ready && !second) {
                    problems += readingProblems().map { "$name $it" }
                    rule.onNodeWithTag(PRIVACY_AGREE_TAG).assertIsEnabled()
                }
                if (second) problems += noticeProblems().map { "$name $it" } else problems += statusProblems().map { "$name $it" }
            }
        }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    /** 状态（加载中、提交失败……）是失败时唯一的说明，不能被按钮挤没。 */
    private fun statusProblems(): List<String> {
        rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).performScrollToNode(liveRegion())
        val text = layoutOf(rule.onNode(liveRegion()).fetchSemanticsNode())
        val needed = text.multiParagraph.height
        return if (text.didOverflowHeight) listOf("状态文字只露出 ${text.size.height}，要 ${needed}px") else emptyList()
    }

    /** 二次说明的正文至少能完整露出一行，才滚得着、读得了。 */
    private fun noticeProblems(): List<String> {
        val body = rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).fetchSemanticsNode()
        val visible = body.boundsInRoot.height
        val line = with(body.layoutInfo.density) { CouliTypography.footnote.lineHeight.toPx() }
        return if (visible < line) listOf("说明只露出 $visible，一行要 ${line}px") else emptyList()
    }

    private fun buttonProblems(tag: String): List<String> {
        val node = rule.onNodeWithTag(tag).fetchSemanticsNode()
        val density = node.layoutInfo.density.density
        val view = (node.root as ViewRootForTest).view
        val origin = IntArray(2).also { rule.runOnUiThread { view.getLocationOnScreen(it) } }
        val bounds = node.boundsInRoot
        val onScreen = bounds.translate(Offset(origin[0].toFloat(), origin[1].toFloat()))
        val metrics = view.resources.displayMetrics
        val touch = node.touchBoundsInRoot
        val target = MIN_TARGET * density - 1
        val label = labelLayout(tag)
        return listOfNotNull(
            "被裁掉：可见 ${bounds.height / density}dp / 应有 ${node.size.height / density}dp".takeIf { bounds.height < node.size.height - 1 },
            "越出屏幕：$onScreen".takeIf {
                onScreen.left < 0 || onScreen.top < 0 || onScreen.right > metrics.widthPixels || onScreen.bottom > metrics.heightPixels
            },
            "触达区只有 ${touch.width / density}×${touch.height / density}dp".takeIf { minOf(touch.width, touch.height) < target },
            "文字被截断".takeIf { label.hasVisualOverflow },
        )
    }

    private fun labelLayout(tag: String): TextLayoutResult {
        val action = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        val matcher = action and hasAnyAncestor(hasTestTag(tag))
        return layoutOf(rule.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode())
    }

    private fun readingProblems(): List<String> {
        rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).performScrollToNode(hasText(LAST))
        repeat(2) { rule.onNodeWithTag(CONSENT_RENEWAL_BODY_TAG).performTouchInput { swipeUp() } }
        val last = rule.onAllNodesWithText(LAST).fetchSemanticsNodes().singleOrNull() ?: return listOf("滚不到最后一段")
        val visible = last.boundsInRoot.height
        return if (visible < last.size.height - 1) listOf("最后一段只露出 $visible / ${last.size.height}px") else emptyList()
    }

    // ---------------------------------------------------------------- 工具

    private fun ready(vararg blocks: String) = ConsentRenewalState.Ready(renewalDocument(*blocks))

    private fun show(
        first: ConsentRenewalState,
        second: Boolean = false,
    ) {
        state = first
        declining = second
        val actions = ConsentRenewalActions({ agreements++ }, {}, {}, { declining = false }, {}, openLink = { opened += it })
        rule.setContent { CouliTheme { ConsentRenewalDialog(state, declining, actions) } }
        rule.waitForIdle()
    }

    private fun liveRegion() = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)

    private fun status(words: String): Int = rule.onNode(liveRegion() and hasText(words, substring = true)).fetchSemanticsNode().id

    private fun paneTitle() =
        rule
            .onNodeWithTag(CONSENT_RENEWAL_TAG)
            .fetchSemanticsNode()
            .config[SemanticsProperties.PaneTitle]

    private fun layout(text: String) = layoutOf(node(text))

    private fun node(text: String) = rule.onNodeWithText(text).fetchSemanticsNode()

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(results) }
        return results.single()
    }

    private fun fontSize(text: String): Float {
        val style = layout(text).layoutInput.style
        return style.fontSize.value
    }

    private fun links(text: String) =
        layout(text)
            .layoutInput.text
            .let { it.getLinkAnnotations(0, it.length) }
            .map { it.item }

    private fun assertWhole(text: String) {
        val node = rule.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode()
        assertEquals("整段都看得到", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    private companion object {
        const val LAST = "最后一段"
        const val MIXED = "粗斜\n普通"
        const val SECOND_TITLE = "温馨提示"
        const val LONG = 120
        const val HUGE = 400
        const val VERY_DEEP = 5_000
        const val FOCUS_MILLIS = 300L
        const val MIN_TARGET = 48
    }
}
