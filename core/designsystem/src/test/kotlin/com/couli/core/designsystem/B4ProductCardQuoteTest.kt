package com.couli.core.designsystem

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 第 4 批商品卡金额按钮（规划 08 BR-TEXT-12 细则「第 4 批商品卡金额按钮」、BR-TEXT-10，00 §8 放行记录 2026-12-16）的独立验收，组件层。
 * 判据只取自规则条文，不取实现：
 * - 采用新按钮的调用方，键为 btn.buy.rebate 且同卡单一正额返利可见、按钮正常时，可见文字是「预估返 ¥x」，读屏保留「购买」，整卡这笔返利只出现、只播报一次；
 * - 其余状态（金额未知、需登录、缺键、无返利、区间、价格不可用、加载、禁用、稍后再试、文案被覆盖）沿用各自文字，不补零、不把返利拼回按钮；
 * - 遮罩下可见文字与读屏都不露原金额；
 * - 没有显式采用的调用方按钮仍写整句。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 规则逐条
class B4ProductCardQuoteTest {
    @get:Rule
    val rule = createComposeRule()

    private data class Look(
        val card: MappedProductCard,
        val quote: Boolean = true,
        val grid: Boolean = false,
        val variant: ProductCardVariant = ProductCardVariant.SEARCH,
        val state: BuyButtonState = BuyButtonState.NORMAL,
        val hidden: Boolean = false,
        val fontScale: Float = 1f,
        val width: Dp = 358.dp,
    )

    private var look by mutableStateOf<Look?>(null)
    private var contentSet = false
    private var buys = 0
    private var infos = 0

    // ---------------------------------------------------------------- 正常金额按钮

    @Test
    fun theQuoteIsShownOnceAndStillSpokenAsABuyAction() {
        everyLayout { grid, variant ->
            show(Look(card("btn.buy.rebate"), grid = grid, variant = variant))
            val label = "grid=$grid $variant"
            val button = button()
            assertEquals("$label 可见文字", "预估返 ¥2.69", button.visible())
            assertTrue("$label 读屏保留购买动作：${button.spoken()}", button.spoken().startsWith("购买"))
            assertEquals("$label 读屏标签一次", 1, button.spoken().count("预估返"))
            assertTrue("$label 读屏金额带单位", button.spoken().contains("2.69 元"))
            assertEquals("$label 整卡可见金额一次：${allVisible()}", 1, allVisible().count("2.69"))
            assertEquals("$label 整卡可见标签一次：${allVisible()}", 1, allVisible().count("预估返"))
            assertEquals("$label 整卡播报金额一次：${allSpoken()}", 1, allSpoken().count("2.69"))
            assertFalse("$label 没有可见的购买动词：${allVisible()}", allVisible().contains("购买"))
            assertFalse("$label 不再写预估返后", allVisible().contains("预估返后"))
        }
    }

    /** 与 BR-TEXT-10 同一份格式化结果：1 分、整元、无千分位大额都照原样，不另拼、不截断。 */
    @Test
    fun theButtonReusesTheFormattedAmountOfTheSameCard() {
        mapOf(1L to "¥0.01", 500L to "¥5", 123_456L to "¥1234.56").forEach { (fen, amount) ->
            everyLayout { grid, variant ->
                val extra = mapOf("rebate_min_fen" to JsonPrimitive(fen), "rebate_max_fen" to JsonPrimitive(fen))
                show(Look(card("btn.buy.rebate", extra), grid = grid, variant = variant))
                assertEquals("grid=$grid $variant $fen 分", "预估返 $amount", button().visible())
            }
        }
    }

    /** 券信息只留券标签（app-search 规格 §2，负责人 2026-12-04 D-10）：不再有「券前 · 券」一行，服务端的通用「有券」不与券额重复，其他优惠保留。 */
    @Test
    fun theCouponStaysAsASingleTag() {
        val tags = mapOf("benefit_tags" to JsonArray(listOf(JsonPrimitive("有券"), JsonPrimitive("满减"))))
        val noCoupon = mapOf("coupon_fen" to JsonPrimitive(0L), "final_price_fen" to JsonPrimitive(3990L))
        listOf(false, true).forEach { grid ->
            show(Look(card("btn.buy.rebate", tags), grid = grid))
            val text = allVisible()
            assertEquals("grid=$grid 券额一次：$text", 1, text.count("¥10 券"))
            assertFalse("grid=$grid 没有券前价一行：$text", text.contains("券前"))
            assertFalse("grid=$grid 通用券字不重复：$text", text.contains("有券"))
            assertTrue("grid=$grid 其他优惠保留：$text", text.contains("满减"))
            show(Look(card("btn.buy.rebate", noCoupon), grid = grid))
            assertFalse("grid=$grid 无券不出券标签：${allVisible()}", allVisible().contains("券"))
        }
    }

    @Test
    fun theButtonAndTheInfoKeepSeparateTargetsOf48() {
        everyLayout { grid, variant ->
            buys = 0
            infos = 0
            show(Look(card("btn.buy.rebate"), grid = grid, variant = variant))
            val button = button()
            assertTouch("grid=$grid $variant 金额按钮", button)
            val info = rule.onNode(hasAnyAncestor(hasTestTag(CARD)) and INFO).fetchSemanticsNode()
            assertTouch("grid=$grid $variant 说明", info)
            assertFalse("grid=$grid $variant 两个触控区不重叠", button.touchBoundsInRoot.overlaps(info.touchBoundsInRoot))
            rule.onNode(buttonMatcher()).performClick()
            assertEquals("金额按钮只触发购买", 1 to 0, buys to infos)
            rule.onNode(hasAnyAncestor(hasTestTag(CARD)) and INFO).performClick()
            assertEquals("说明只触发说明", 1 to 1, buys to infos)
        }
    }

    // ---------------------------------------------------------------- 不适用时沿用原状态

    /** 共用向量的每一行：键不是 btn.buy.rebate，或金额不是单一正额时，按钮文字仍是映射给出的那句，且不冒出返利金额。 */
    @Test
    fun everyOtherVectorKeepsItsOwnSentence() {
        var checked = 0
        CtaKeyVectors.cases.forEach { row ->
            val mapped = map(CtaKeyVectors.card(row), CtaKeyVectors.buyEnabled(row))
            if (mapped.data.amountVerbSpoken() != null) return@forEach
            listOf(false, true).forEach { grid ->
                show(Look(mapped, grid = grid, state = mapped.buyState))
                val expected = if (mapped.buyState == BuyButtonState.RETRY_LATER) mapped.retryLaterText else mapped.data.buyBase
                assertEquals("${CtaKeyVectors.label(row)} grid=$grid", expected, button().visible())
                assertFalse("${CtaKeyVectors.label(row)} grid=$grid 按钮不补金额", button().visible().contains("¥"))
            }
            checked += 1
        }
        assertTrue("向量里确有不适用的行：$checked", checked >= 5)
    }

    @Test
    fun unusableStatesNeverPutTheAmountBackOnTheButton() {
        everyLayout { grid, variant ->
            listOf(BuyButtonState.LOADING, BuyButtonState.DISABLED, BuyButtonState.RETRY_LATER).forEach { state ->
                show(Look(card("btn.buy.rebate"), grid = grid, variant = variant, state = state))
                val label = "grid=$grid $variant $state"
                val button = button()
                assertFalse("$label 可见：${button.visible()}", button.visible().contains("2.69"))
                assertFalse("$label 读屏：${button.spoken()}", button.spoken().contains("2.69"))
                // 加载只是片刻，不补标签；停用、稍后再试时按钮上没有金额，返利标签回到价格行
                val times = if (state == BuyButtonState.LOADING) 0 else 1
                assertEquals("$label 卡上这笔返利：${allVisible()}", times, allVisible().count("2.69"))
                assertFalse("$label 不回到旧的券前、推算到手价两行：${allVisible()}", Regex("券前|预估返后").containsMatchIn(allVisible()))
                assertEquals("$label 券额仍只一次：${allVisible()}", 1, allVisible().count("¥10 券"))
                assertTrue("$label 不可点", button.config.contains(SemanticsProperties.Disabled))
            }
        }
    }

    /** 点购买进入加载、再恢复：整张卡的大小和其他内容的位置都不变（只有按钮里的字在换）。 */
    @Test
    fun theCardDoesNotMoveWhileTheBuyButtonIsLoading() {
        everyLayout { grid, variant ->
            show(Look(card("btn.buy.rebate"), grid = grid, variant = variant))
            val card = rule.onNode(hasTestTag(CARD)).fetchSemanticsNode().boundsInRoot
            val others = otherTexts()
            show(Look(card("btn.buy.rebate"), grid = grid, variant = variant, state = BuyButtonState.LOADING))
            val label = "grid=$grid $variant"
            assertEquals("$label 卡片大小", card, rule.onNode(hasTestTag(CARD)).fetchSemanticsNode().boundsInRoot)
            assertEquals("$label 按钮以外的文字与位置", others, otherTexts())
        }
    }

    /** 双列时右上角是商品图：说明按钮在底部一行，不盖在图上。 */
    @Test
    fun theInfoButtonNeverSitsOnTheGridPicture() {
        ProductCardVariant.entries.forEach { variant ->
            listOf("btn.buy.rebate", "btn.buy.coupon").forEach { key ->
                val shown = card(key)
                show(Look(shown, grid = true, variant = variant))
                val info = rule.onNode(INFO).fetchSemanticsNode().boundsInRoot
                val title = otherTexts().first { (text, _) -> text.contains(shown.data.title) }.second
                assertTrue("$variant $key 说明在标题下方：$info / $title", info.top >= title.bottom)
            }
        }
    }

    /** 购买流程临时换了按钮文字：显示覆盖文字，返利留在价格行，不拼进按钮。 */
    @Test
    fun anOverriddenSentenceWinsOverTheQuote() {
        val mapped = card("btn.buy.rebate")
        val overridden = mapped.copy(data = mapped.data.copy(buyBase = "安装淘宝后下单才有返利"))
        everyLayout { grid, variant ->
            show(Look(overridden, grid = grid, variant = variant))
            assertEquals("grid=$grid $variant", "安装淘宝后下单才有返利", button().visible())
            assertFalse("grid=$grid $variant 读屏不带金额：${button().spoken()}", button().spoken().contains("2.69"))
            assertEquals("grid=$grid $variant 返利仍在卡上一次：${allVisible()}", 1, allVisible().count("2.69"))
        }
    }

    @Test
    fun anUnavailablePriceShowsNoMoneyAtAll() {
        listOf(false, true).forEach { grid ->
            val gone = mapOf("price_fen" to JsonNull, "final_price_fen" to JsonNull, "est_net_price_fen" to JsonNull)
            val mapped = map(CtaKeyVectors.card("btn.buy.rebate", gone))
            show(Look(mapped, grid = grid, state = mapped.buyState))
            assertFalse("grid=$grid 不出金额：${allVisible()}", Regex("\\d+\\.\\d+").containsMatchIn(allVisible() + allSpoken()))
        }
    }

    // ---------------------------------------------------------------- 遮罩

    @Test
    fun theMaskLeaksNothingInTextSpeechOrFallback() {
        everyLayout { grid, variant ->
            BuyButtonState.entries.forEach { state ->
                show(Look(card("btn.buy.rebate"), grid = grid, variant = variant, state = state, hidden = true))
                val label = "grid=$grid $variant $state"
                assertFalse("$label 可见：${allVisible()}", allVisible().contains("2.69"))
                assertFalse("$label 读屏：${allSpoken()}", allSpoken().contains("2.69"))
                assertFalse("$label 预估返后也不露：${allVisible()}", allVisible().contains("27.21"))
            }
        }
    }

    @Test
    fun hidingAndShowingAgainRestoresTheSameButton() {
        show(Look(card("btn.buy.rebate")))
        val before = button().visible() to button().spoken()
        show(Look(card("btn.buy.rebate"), hidden = true))
        show(Look(card("btn.buy.rebate")))
        assertEquals(before, button().visible() to button().spoken())
    }

    // ---------------------------------------------------------------- 没采用的调用方

    /** 剪贴板识别结果等默认调用方：按钮仍是整句「购买预估返 ¥2.69」；版式与搜索卡相同，券只留标签、返利只在按钮上写一次（D-10）。 */
    @Test
    fun callersThatDoNotOptInKeepTheFullSentence() {
        listOf(ProductCardVariant.SEARCH, ProductCardVariant.AI).forEach { variant ->
            show(Look(card("btn.buy.rebate"), quote = false, variant = variant))
            assertEquals("$variant", "购买预估返 ¥2.69", button().visible())
            assertFalse("$variant 没有券前一行：${allVisible()}", allVisible().contains("券前"))
            assertEquals("$variant 券额一次：${allVisible()}", 1, allVisible().count("¥10 券"))
            assertEquals("$variant 返利只在按钮上：${allVisible()}", 1, allVisible().count("2.69"))
        }
    }

    // ---------------------------------------------------------------- 大字与窄卡

    /** 200% 字号、窄屏与双列格宽下：按钮不出卡边、文字不溢出，金额整段留在同一行（放不下时只允许在「预估返」之后换行）。 */
    @Test
    fun theAmountIsNeverCutByLargeTextOrNarrowCards() {
        val big = mapOf("rebate_min_fen" to JsonPrimitive(123_456L), "rebate_max_fen" to JsonPrimitive(123_456L))
        listOf(Look(card("btn.buy.rebate", big), fontScale = 2f, width = 288.dp), Look(card("btn.buy.rebate"), grid = true, width = 158.dp))
            .forEach { scene ->
                show(scene)
                val card = rule.onNode(hasTestTag(CARD)).fetchSemanticsNode().boundsInRoot
                val button = button()
                val inside = button.boundsInRoot.left >= card.left && button.boundsInRoot.right <= card.right
                assertTrue("按钮在卡内：${button.boundsInRoot} / $card", inside)
                val layout = button.layout()
                assertFalse("按钮文字没有溢出", layout.hasVisualOverflow)
                val start = button.visible().indexOf('¥')
                val last = button.visible().lastIndex
                assertEquals("金额整段同一行", layout.getLineForOffset(start), layout.getLineForOffset(last))
            }
    }

    // ---------------------------------------------------------------- 辅助

    private fun everyLayout(check: (Boolean, ProductCardVariant) -> Unit) {
        listOf(false, true).forEach { grid -> ProductCardVariant.entries.forEach { variant -> check(grid, variant) } }
    }

    private fun card(
        key: String,
        extra: Map<String, JsonElement> = emptyMap(),
    ): MappedProductCard = map(CtaKeyVectors.card(key, extra))

    private fun map(
        raw: kotlinx.serialization.json.JsonObject,
        buyEnabled: Boolean = true,
    ): MappedProductCard {
        val mapped =
            ProductCardMapper.map(
                raw,
                CtaKeyVectors.texts("contract"),
                nowMillis = CtaKeyVectors.NOW,
                buyEnabled = buyEnabled,
                onCtaFallback = {},
            )
        return mapped.copy(data = mapped.data.copy(platformName = "淘宝", infoLabel = INFO_LABEL))
    }

    private fun show(next: Look) {
        if (!contentSet) {
            contentSet = true
            rule.setContent { look?.let { Card(it) } }
        }
        rule.runOnIdle { look = next }
        rule.waitForIdle()
    }

    @Composable
    private fun Card(it: Look) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, it.fontScale)) {
            CouliTheme {
                ProductCardList(
                    data = it.card.data,
                    onBuy = { buys += 1 },
                    modifier = Modifier.width(it.width).testTag(CARD),
                    variant = it.variant,
                    buyState = it.state,
                    amountHidden = it.hidden,
                    retryLaterText = it.card.retryLaterText,
                    onInfo = { infos += 1 },
                    searchRebateOnly = it.quote,
                    grid = it.grid,
                )
            }
        }
    }

    private fun buttonMatcher() = hasAnyAncestor(hasTestTag(CARD)) and IS_BUTTON and !INFO

    private fun button(): SemanticsNode {
        val nodes = rule.onAllNodes(buttonMatcher()).fetchSemanticsNodes()
        assertEquals("卡里除说明外只有一个按钮：${nodes.map { it.visible() }}", 1, nodes.size)
        return nodes.single()
    }

    /** 整卡看得到的文字（未合并的文字节点，每段只算一次）。 */
    private fun allVisible(): String =
        rule
            .onAllNodes(hasAnyAncestor(hasTestTag(CARD)) and HAS_TEXT, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .joinToString("|") { it.visible() }

    /** 按钮以外的文字与各自的位置。 */
    private fun otherTexts(): List<Pair<String, Rect>> =
        rule
            .onAllNodes(hasAnyAncestor(hasTestTag(CARD)) and HAS_TEXT and !hasAnyAncestor(IS_BUTTON), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .map { it.visible() to it.boundsInRoot }

    /** 读屏会逐个停留的节点（合并后的树）：有读屏名读读屏名，否则读可见文字。 */
    private fun allSpoken(): String =
        rule
            .onAllNodes(hasAnyAncestor(hasTestTag(CARD)) and (HAS_TEXT or HAS_NAME))
            .fetchSemanticsNodes()
            .joinToString("|") { it.spoken() }

    private fun SemanticsNode.visible(): String = config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

    private fun SemanticsNode.spoken(): String = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("") ?: visible()

    private fun SemanticsNode.layout(): androidx.compose.ui.text.TextLayoutResult {
        val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.runOnIdle { config[SemanticsActions.GetTextLayoutResult].action?.invoke(out) }
        return out.single()
    }

    private fun String.count(part: String): Int = split(part).size - 1

    private fun assertTouch(
        what: String,
        node: SemanticsNode,
    ) {
        val density = node.layoutInfo.density.density
        assertTrue("$what 宽 ≥ 48", node.touchBoundsInRoot.width / density >= 47.5f)
        assertTrue("$what 高 ≥ 48", node.touchBoundsInRoot.height / density >= 47.5f)
    }

    private companion object {
        const val CARD = "b4_quote_card"
        const val INFO_LABEL = "价格与返利说明"
        val IS_BUTTON = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val HAS_TEXT = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        val HAS_NAME = SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)
        val INFO = SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(INFO_LABEL))
    }
}
