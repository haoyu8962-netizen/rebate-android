package com.couli.app.search

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.search.visual.SearchVisualApi
import com.couli.app.search.visual.SearchVisualFixtures
import com.couli.app.search.visual.SearchVisualHost
import com.couli.core.designsystem.BuyButtonOverride
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.ModalFocus
import com.couli.feature.search.SearchHistory
import com.couli.feature.search.SearchPageActions
import com.couli.feature.search.SearchPageConfig
import com.couli.feature.search.SearchPurchaseSlots
import com.couli.feature.search.SearchTags
import com.couli.feature.search.SearchTexts
import java.time.Duration
import kotlin.math.abs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 第 4 批搜索单双列切换的独立验收，整页：真实 SearchScreen / ViewModel / Controller / Mapper，只替换网络和外部出口。
 * 判据取自 app-search 规格 §2–§3（2026-12-16 放行）与规划 08 BR-TEXT-12 细则：
 * - 切换只换排法：不重查，搜索词、平台、排序、筛选、游标都不变，按商品标识回到原来的商品；
 * - 商品、金额、说明三个点击各走各的；归属序号按接口给的原次序，不随列数变；
 * - 奇数尾项不补假卡；右列的商品也算进本屏说明；放不下时保持单列，且不出现切换按钮。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // 列数按真实字宽判定
@Suppress("TooManyFunctions") // 规格逐条
class SearchGridLayoutTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { SearchVisualHost(rule) }
    private val opened = mutableListOf<Triple<String, String, String?>>()
    private val bought = mutableListOf<Pair<JsonObject, String>>()
    private var leave: () -> Unit = {}
    private var ticks = 0L
    private var texts: SearchTexts = SearchDraftTexts

    @After fun close() = rule.runOnIdle { leave() }

    // ---------------------------------------------------------------- 切换

    @Test fun theToggleOnlyChangesTheArrangement() {
        launch(cards(5))
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        host.sortBy("sales_desc")
        rule.waitForIdle()
        val calls = host.api.calls.map { it.query }
        assertColumns(1)
        val toggle = rule.onNodeWithContentDescription(TO_GRID).fetchSemanticsNode()
        assertEquals(Role.Button, toggle.config.getOrNull(SemanticsProperties.Role))
        assertTrue(toggle.touchBoundsInRoot.height / toggle.layoutInfo.density.density >= 47.5f)

        rule.onNodeWithContentDescription(TO_GRID).performClick()
        rule.waitForIdle()
        assertColumns(2)
        assertEquals("切换不重查", calls, host.api.calls.map { it.query })
        rule.onNodeWithTag(SearchTags.COUPON).assertIsSelected()
        rule.onNodeWithTag(SearchTags.SORT).assertTextEquals("销量")
        val input = rule.onNodeWithTag(SearchTags.INPUT).fetchSemanticsNode()
        assertEquals(QUERY, input.config.getOrNull(SemanticsProperties.EditableText)?.text)

        rule.onNodeWithContentDescription(TO_LIST).performClick()
        rule.waitForIdle()
        assertColumns(1)
        assertEquals("切回也不重查", calls, host.api.calls.map { it.query })
    }

    /** 已选双列后换条件：只发那一次新查询，新结果仍按双列排。 */
    @Test fun aNewQueryKeepsTheChosenArrangement() {
        launch(cards(4))
        toGrid()
        val before = host.api.calls.size
        host.sortBy("sales_desc")
        rule.waitForIdle()
        assertEquals(before + 1, host.api.calls.size)
        assertColumns(2)
    }

    // ---------------------------------------------------------------- 点击与归属

    @Test fun everyCardKeepsItsOwnTargetsAndOriginalPosition() {
        val items = cards(5)
        launch(items)
        toGrid()
        items.forEachIndexed { index, raw ->
            opened.clear()
            bought.clear()
            val tag = tag(index)
            rule.onNodeWithTag(SearchTags.RESULTS).performScrollToIndex(1 + index / 2)
            rule.waitForIdle()
            rule.onNode(inCard(tag) and textMatcher(QUOTE)).performClick()
            assertEquals("第 ${index + 1} 件点金额", listOf(raw to "search.result_list.${index + 1}"), bought)
            assertEquals("第 ${index + 1} 件点金额不进详情", emptyList<Any>(), opened)
            rule.onNodeWithTag(tag).performClick()
            assertEquals("第 ${index + 1} 件点卡片", listOf(Triple("taobao", key(index), "ref-$index")), opened)
            assertEquals("点卡片不购买", 1, bought.size)
        }
        assertEquals("点击都不重查", 1, host.api.calls.size)
    }

    /** 奇数件时最后一张在左列、与上面的卡同宽，右边空着，不补假卡。 */
    @Test fun anOddTailStaysInTheLeftColumn() {
        launch(cards(5))
        toGrid()
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToIndex(3)
        rule.waitForIdle()
        val above = node(tag(2)).boundsInRoot
        val tail = node(tag(4)).boundsInRoot
        assertEquals(above.left, tail.left, 1f)
        assertEquals(above.width, tail.width, 1f)
        val shown = rule.onAllNodes(CARD_TAG).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
        assertEquals("没有多出来的卡", shown.distinct(), shown)
        assertTrue("$shown", shown.all { it in (0 until 5).map(::tag) })
    }

    /** 说明从右列打开，关掉后焦点回到右列那张卡的 i，不落到左边。 */
    @Test fun closingTheNoteReturnsFocusToTheRightColumn() {
        launch(cards(4))
        toGrid()
        val info = inCard(tag(1)) and hasContentDescription(INFO)
        rule.onNode(info).performClick()
        rule.waitForIdle()
        assertEquals("打开说明不购买、不进详情", 0, bought.size + opened.size)
        rule.onNode(textMatcher("知道了") and hasClickAction()).performClick()
        rule.mainClock.advanceTimeBy(ModalFocus.RESTORE_DELAY_MILLIS + 500)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ModalFocus.RESTORE_DELAY_MILLIS + 500))
        rule.waitForIdle()
        rule.onNode(info).assertIsFocused()
        assertEquals(1, host.api.calls.size)
    }

    // ---------------------------------------------------------------- 位置与翻页

    @Test fun switchingComesBackToTheSameProduct() {
        launch(cards(30))
        // 第 12 件（下标 11）停在最上面：双列里它在右列
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToIndex(12)
        rule.waitForIdle()
        assertTop(11)
        toGrid()
        assertTop(11)
        rule.onNodeWithContentDescription(TO_LIST).performClick()
        rule.waitForIdle()
        assertTop(11)
        assertEquals(1, host.api.calls.size)
    }

    @Test fun theGridLoadsEachPageOnceAndKeepsItsPlace() {
        launch(cards(20), next = cards(20, from = 20))
        toGrid()
        assertEquals("还没到底不翻页", 1, host.api.calls.size)
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToIndex(10)
        rule.waitForIdle()
        assertEquals("到底只翻一页", 2, host.api.calls.size)
        val last = host.api.calls.last()
        assertTrue(last.query.orEmpty().contains("cursor=$CURSOR"))
        rule.onNodeWithTag(tag(19)).assertIsDisplayed()
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToIndex(11)
        rule.waitForIdle()
        rule.onNodeWithTag(tag(20)).assertIsDisplayed()
        rule.onNodeWithTag(tag(21)).assertIsDisplayed()
        bought.clear()
        rule.onNode(inCard(tag(21)) and textMatcher(QUOTE)).performClick()
        assertEquals("第二页接着原序号", listOf("search.result_list.22"), bought.map { it.second })
        assertEquals(2, host.api.calls.size)
    }

    // ---------------------------------------------------------------- 本屏说明

    /** 左列普通返利、右列比价返利：两句都要在。 */
    @Test fun theFooterCoversTheRightColumn() {
        val compare =
            mapOf(
                "rebate_min_fen" to JsonPrimitive(56L),
                "rebate_max_fen" to JsonPrimitive(112L),
                "rebate_basis" to JsonPrimitive("compare"),
                "disclaimer_keys" to JsonArray(listOf(JsonPrimitive("price_basis"), JsonPrimitive("rebate_compare"))),
                "cta" to JsonObject(mapOf("text_key" to JsonPrimitive("btn.buy"))),
            )
        launch(listOf(card(0), card(1, compare)))
        toGrid()
        assertColumns(2)
        rule.onNodeWithTag(SearchTags.RESULTS).performScrollToNode(hasTestTag(SearchTags.DISCLAIMER))
        val lines =
            rule
                .onAllNodes(hasAnyAncestor(hasTestTag(SearchTags.DISCLAIMER)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .fetchSemanticsNodes()
                .joinToString("|") { it.text() }
        assertTrue("普通返利句：$lines", lines.contains("预估返利"))
        assertTrue("右列的比价句：$lines", lines.contains("以结算为准"))
    }

    // ---------------------------------------------------------------- 无结果时的推荐

    @Test fun recommendationsFollowTheSameRules() {
        launch(emptyList(), fallback = cards(3))
        toGrid()
        assertColumns(2)
        rule.onNodeWithTag(SearchTags.EMPTY).assertIsDisplayed()
        rule.onNode(inCard(tag(1)) and textMatcher(QUOTE)).performClick()
        assertEquals(listOf("search.result_list.2"), bought.map { it.second })
        assertEquals(1, host.api.calls.size)
    }

    // ---------------------------------------------------------------- 购买流程的临时状态

    /** 正在购买的那张卡不露金额，旁边的卡不受影响。 */
    @Test fun aBusyCardHidesTheAmountOnItsOwnButtonOnly() {
        val busy = BuyButtonOverride(BuyButtonState.LOADING, null)
        listOf(false, true).forEach { grid ->
            if (!grid) {
                launch(cards(2), button = { card -> busy.takeIf { card["product_key"] == JsonPrimitive(key(1)) } })
            } else {
                toGrid()
            }
            assertEquals("grid=$grid 左边照常", 1, rule.onAllNodes(inCard(tag(0)) and textMatcher(QUOTE)).fetchSemanticsNodes().size)
            val busy = rule.onAllNodes(inCard(tag(1)) and IS_BUTTON).fetchSemanticsNodes().joinToString("|") { it.text() + it.spoken() }
            assertFalse("grid=$grid 加载中的按钮不带金额：$busy", busy.contains("2.69"))
        }
    }

    // ---------------------------------------------------------------- 放不下时

    @Test
    @Config(qualifiers = "w320dp-h700dp-xhdpi")
    fun aNarrowPhoneStaysInOneColumnWithoutAToggle() = assertListOnly(1f, cards(4))

    @Test fun largeTextStaysInOneColumnWithoutAToggle() = assertListOnly(2f, cards(4))

    /** 有一张卡的金额在半宽里放不下：整组单列，不拆金额。 */
    @Test fun oneOversizedAmountKeepsTheWholeListInOneColumn() {
        val big = 123_456_789L
        val extra =
            mapOf(
                "price_fen" to JsonPrimitive(big * 10),
                "final_price_fen" to JsonPrimitive(big * 10),
                "rebate_min_fen" to JsonPrimitive(big),
                "rebate_max_fen" to JsonPrimitive(big),
            )
        assertListOnly(1f, listOf(card(0), card(1, extra)))
    }

    private fun assertListOnly(
        fontScale: Float,
        items: List<JsonObject>,
    ) {
        launch(items, fontScale = fontScale)
        rule.onNodeWithContentDescription(TO_GRID).assertDoesNotExist()
        rule.onNodeWithContentDescription(TO_LIST).assertDoesNotExist()
        val list = node(SearchTags.RESULTS).boundsInRoot
        assertTrue("整宽一列", node(tag(0)).boundsInRoot.width > list.width * 0.8f)
    }

    /** 没有结果可排（输入态、加载、出错）时不给切换按钮。 */
    @Test fun thereIsNoToggleWithoutProducts() {
        host.launch("error")
        leave = { host.close() }
        rule.onNodeWithContentDescription(TO_GRID).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 输入

    /** 在搜索框里打字不该重算已经显示的商品卡：数映射每张卡时必取的按钮文案。 */
    @Test fun typingDoesNotRebuildTheVisibleCards() {
        val counting = CountingTexts()
        texts = counting
        launch(cards(20))
        val before = counting.buys
        assertTrue("前提：映射确实经过这里", before > 0)
        repeat(3) {
            rule.onNodeWithTag(SearchTags.INPUT).performTextInput("奶")
            rule.waitForIdle()
        }
        assertEquals("打字期间重算的卡", 0, counting.buys - before)
    }

    // ---------------------------------------------------------------- 辅助

    private class CountingTexts : SearchTexts {
        var buys = 0

        override fun text(key: String): String = SearchDraftTexts.text(key)

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String {
            if (key == "btn.buy.rebate") buys += 1
            return SearchDraftTexts.format(key, vars)
        }
    }

    private fun launch(
        items: List<JsonObject>,
        next: List<JsonObject>? = null,
        fallback: List<JsonObject> = emptyList(),
        fontScale: Float = 1f,
        button: (JsonObject) -> BuyButtonOverride? = { null },
    ) {
        host.api.answer = { call ->
            val second = call.query.orEmpty().contains("cursor=")
            val page =
                if (second) {
                    page(next.orEmpty(), emptyList(), null)
                } else {
                    page(items, fallback, CURSOR.takeIf { next != null })
                }
            SearchVisualApi.success(page)
        }
        host.show(
            SearchPageConfig(
                api = host.api,
                config = host.port,
                texts = texts,
                history = SearchHistory(),
                query = QUERY,
                platform = "taobao",
                // 与真机一样，每次取到的时间都不同
                clock = { SearchVisualFixtures.now + ticks++ },
                bindLeave = { leave = it },
                bindController = { host.controller = it },
                purchase = SearchPurchaseSlots(button = { button(it) }),
                actions =
                    SearchPageActions(
                        onOpenProduct = { platform, key, ref -> opened += Triple(platform, key, ref) },
                        onBuyIntent = { card, spm -> bought += card to spm },
                    ),
            ),
            fontScale = fontScale,
        )
        rule.waitForIdle()
    }

    private fun page(
        items: List<JsonObject>,
        fallback: List<JsonObject>,
        cursor: String?,
    ): JsonObject =
        JsonObject(
            SearchVisualFixtures.page(items, fallback) +
                mapOf("has_more" to JsonPrimitive(cursor != null), "next_cursor" to JsonPrimitive(cursor)),
        )

    private fun toGrid() {
        rule.onNodeWithContentDescription(TO_GRID).performClick()
        rule.waitForIdle()
    }

    private fun cards(
        count: Int,
        from: Int = 0,
    ): List<JsonObject> = (from until from + count).map { card(it) }

    private fun card(
        index: Int,
        extra: Map<String, JsonElement> = emptyMap(),
    ): JsonObject =
        JsonObject(
            SearchVisualFixtures.card("tb_single") +
                mapOf(
                    "product_key" to JsonPrimitive(key(index)),
                    "item_ref" to JsonPrimitive("ref-$index"),
                    "title" to JsonPrimitive("样例商品 $index"),
                    "rebate_min_fen" to JsonPrimitive(269L),
                    "rebate_max_fen" to JsonPrimitive(269L),
                    "cta" to JsonObject(mapOf("text_key" to JsonPrimitive("btn.buy.rebate"))),
                ) + extra,
        )

    private fun key(index: Int) = "taobao:grid-$index"

    private fun tag(index: Int) = SearchTags.CARD_PREFIX + key(index)

    private fun inCard(tag: String) = hasAnyAncestor(hasTestTag(tag))

    private fun node(tag: String): SemanticsNode = rule.onNodeWithTag(tag).fetchSemanticsNode()

    private fun assertColumns(columns: Int) {
        val first = node(tag(0)).boundsInRoot
        val second = node(tag(1)).boundsInRoot
        if (columns == 2) {
            assertEquals("同一排", first.top, second.top, 1f)
            assertTrue("原次序从左到右", second.left >= first.right)
            assertEquals("两列同宽", first.width, second.width, 1f)
        } else {
            assertTrue("上下排", second.top >= first.bottom)
            assertEquals(first.left, second.left, 1f)
        }
    }

    /** 这件商品所在的一排贴着列表顶部（容许列表内边距）。 */
    private fun assertTop(index: Int) {
        val list = node(SearchTags.RESULTS)
        val gap = (node(tag(index)).positionInRoot.y - list.positionInRoot.y) / list.layoutInfo.density.density
        assertTrue("第 ${index + 1} 件仍在最上面一排，实际离顶部 $gap dp", abs(gap) <= 17f)
    }

    private fun SemanticsNode.text(): String = config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

    private fun SemanticsNode.spoken(): String = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("").orEmpty()

    private companion object {
        const val QUERY = "样例"
        const val QUOTE = "预估返 ¥2.69"
        const val CURSOR = "sample-page-2"
        const val TO_GRID = "切换到双列"
        const val TO_LIST = "切换到单列"
        const val INFO = "价格与返利说明"
        val IS_BUTTON = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val CARD_TAG =
            SemanticsMatcher("商品卡") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(SearchTags.CARD_PREFIX) == true }
    }
}
