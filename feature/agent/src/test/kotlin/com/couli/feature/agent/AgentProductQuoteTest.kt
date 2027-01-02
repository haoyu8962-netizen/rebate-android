package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.agent.AgentController
import com.couli.core.designsystem.BuyButtonOverride
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.ProductCardMapper
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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
 * 第 4 批 AI 商品卡金额按钮的独立验收（规划 08 BR-TEXT-12 细则 2026-12-16；AI 卡与搜索卡同一规则）：
 * - 不论存的是 list 还是旧的 grid 都显示「预估返 ¥2.69」，整卡这笔返利只出现一次；点金额不进详情，点卡片不购买；
 * - 正在购买（加载）、限流（全部置灰）时按钮不带金额，返利也不重复出现；
 * - 服务端给的不是 btn.buy.rebate 时，按钮文字与改版前一样。
 * BR-PRICE-09（负责人 2026-11-05）：AI 卡任何按钮文案都不显示「预估返后」，接口的 est_net_price_fen 不读。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentProductQuoteTest {
    @get:Rule
    val rule = createComposeRule()

    private lateinit var controller: AgentController
    private val kit = AgentUiKit()

    @Test fun listCardsShowTheQuoteOnce() = assertQuote("list")

    @Test fun gridCardsShowTheQuoteOnce() = assertQuote("grid")

    @Test fun aBusyListCardNeverRepeatsTheAmount() = assertBusy("list")

    @Test fun aBusyGridCardNeverRepeatsTheAmount() = assertBusy("grid")

    @Test fun otherServerKeysKeepTheirOwnSentence() {
        launch("list", "btn.buy")
        assertEquals("购买 · 预估返 ¥2.69", button("c2").visible())
    }

    @Test fun listCardsNeverShowEstNet() = assertNoEstNet("list", "btn.buy")

    @Test fun gridCardsNeverShowEstNet() = assertNoEstNet("grid", "btn.buy")

    @Test fun listQuoteCardsNeverShowEstNet() = assertNoEstNet("list", QUOTE_KEY)

    @Test fun gridQuoteCardsNeverShowEstNet() = assertNoEstNet("grid", QUOTE_KEY)

    /** 契约 fixture 的两张卡带 est_net_price_fen 5790 / 6790：卡上与读屏都没有「预估返后」，也没有这两笔金额；返利「预估返」照常在。 */
    private fun assertNoEstNet(
        layout: String,
        key: String,
    ) {
        launch(layout, key)
        listOf("c2", "c3").forEach { item ->
            val seen = card(item)
            assertTrue("$layout $key $item 卡片画出来了（返利在）：$seen", seen.contains("预估返 ¥2.69"))
            assertFalse("$layout $key $item 不写预估返后：$seen", seen.contains("预估返后"))
            EST_NET_AMOUNTS.forEach { assertFalse("$layout $key $item 没有预估返后金额 $it：$seen", it.containsMatchIn(seen)) }
        }
        // 读屏可能读到的全部内容：读屏名、状态说明、可见文字（合并与未合并两棵树都看）
        val heard =
            listOf(true, false)
                .flatMap { unmerged -> rule.onAllNodes(ANY, useUnmergedTree = unmerged).fetchSemanticsNodes() }
                .flatMap { node ->
                    listOfNotNull(
                        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(""),
                        node.config.getOrNull(SemanticsProperties.StateDescription),
                        node.visible().takeIf(String::isNotEmpty),
                    )
                }.joinToString("|")
        assertFalse("$layout $key 读屏不念预估返后：$heard", heard.contains("预估返后"))
        EST_NET_AMOUNTS.forEach { assertFalse("$layout $key 读屏没有预估返后金额 $it：$heard", it.containsMatchIn(heard)) }
    }

    private fun assertQuote(layout: String) {
        launch(layout, QUOTE_KEY)
        listOf("c2", "c3").forEach { item ->
            assertEquals("$layout $item", "预估返 ¥2.69", button(item).visible())
            assertEquals("$layout $item 整卡一次：${card(item)}", 1, card(item).count("2.69"))
        }
        // 旧会话里存的 layout=grid 也用同一种单列卡（BR-AI-06 细则「数量上限」）
        val first = rule.onNodeWithTag(AgentTags.product(CARD, "c2")).fetchSemanticsNode().boundsInRoot
        val second = rule.onNodeWithTag(AgentTags.product(CARD, "c3")).fetchSemanticsNode().boundsInRoot
        assertTrue("$layout 单列且按原次序", second.top >= first.bottom && second.left == first.left && second.width == first.width)
        rule.onNode(buttons("c3")).performClick()
        idle()
        assertEquals("点金额不进详情", emptyList<Any>(), kit.opens)
        rule.onNodeWithTag(AgentTags.product(CARD, "c3")).performClick()
        idle()
        assertEquals("点卡片进详情一次", 1, kit.opens.size)
    }

    private fun assertBusy(layout: String) {
        listOf(BuyButtonState.LOADING, BuyButtonState.DISABLED).forEachIndexed { round, state ->
            if (round == 0) launch(layout, QUOTE_KEY) { override }
            rule.runOnIdle { override = BuyButtonOverride(state, null) }
            idle()
            val button = button("c3")
            assertFalse("$layout $state 按钮不带金额：${button.visible()}", button.visible().contains("2.69"))
            assertFalse("$layout $state 读屏不带金额：${button.spoken()}", button.spoken().contains("2.69"))
            // 加载只是片刻：不临时补返利标签，免得卡片跳动；停用会停留，金额回到价格行，仍只出现一次
            val expected = if (state == BuyButtonState.LOADING) 0 else 1
            assertEquals("$layout $state 卡上返利：${card("c3")}", expected, card("c3").count("2.69"))
        }
    }

    /** 购买流程换了按钮的字（【复制淘口令】）：写出来，点了走那句话自己的动作，不当成购买。 */
    @Test
    fun aButtonWithItsOwnWordsRunsItsOwnAction() {
        var copied = 0
        launch("list", QUOTE_KEY) { override }
        rule.runOnIdle { override = BuyButtonOverride(BuyButtonState.NORMAL, COPY) { copied += 1 } }
        idle()
        assertEquals("换了字就不拼金额", COPY, button("c3").visible())
        val bought = kit.buys.size
        rule.onNode(buttons("c3")).performClick()
        idle()
        assertEquals("走这句话的动作", 1, copied)
        assertEquals("不当成购买", bought, kit.buys.size)
    }

    private var override by mutableStateOf<BuyButtonOverride?>(null)

    private fun launch(
        layout: String,
        key: String,
        buyButton: () -> BuyButtonOverride? = { null },
    ) {
        controller = kit.controller()
        val ui =
            AgentPageUi(
                mapCard = { ProductCardMapper.map(it, AgentUiKit.CARD_TEXTS, nowMillis = kit.now, purchaseStatus = "on") },
                buyButton = { buyButton() },
            )
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides AgentUiKit.images) { CouliTheme { AgentScreen(controller, ui) } }
        }
        idle()
        rule.runOnIdle { kit.playLines(controller, lines(layout, key)) }
        idle()
    }

    /** 契约 fixture normal 的第一张商品列表（c1：c2、c3），都换成单一返利 ¥2.69 与给定的按钮键。 */
    private fun lines(
        layout: String,
        key: String,
    ): List<String> {
        var done = false
        return AgentUiKit.fixtureLines("normal").map { line ->
            if (done || !line.contains("\"type\":\"product_list\"")) return@map line
            done = true
            val event = Json.parseToJsonElement(line).jsonObject
            val card = event.getValue("data").jsonObject
            val body = card.getValue("data").jsonObject
            val fields =
                mapOf(
                    "cta" to JsonObject(mapOf("text_key" to JsonPrimitive(key))),
                    "rebate_min_fen" to JsonPrimitive(269L),
                    "rebate_max_fen" to JsonPrimitive(269L),
                )
            val items = body.getValue("items").jsonArray.map { JsonObject(it.jsonObject + fields) }
            val changed = JsonObject(body + mapOf("items" to JsonArray(items), "layout" to JsonPrimitive(layout)))
            JsonObject(event + mapOf("data" to JsonObject(card + mapOf("data" to changed)))).toString()
        }
    }

    private fun buttons(item: String) = hasAnyAncestor(hasTestTag(AgentTags.product(CARD, item))) and IS_BUTTON and HAS_TEXT

    private fun button(item: String): SemanticsNode = rule.onNode(buttons(item)).fetchSemanticsNode()

    private fun card(item: String): String =
        rule
            .onAllNodes(hasAnyAncestor(hasTestTag(AgentTags.product(CARD, item))) and HAS_TEXT, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .joinToString("|") { it.visible() }

    private fun idle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    private fun String.count(part: String): Int = split(part).size - 1

    private fun SemanticsNode.visible(): String = config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

    private fun SemanticsNode.spoken(): String = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("") ?: visible()

    private companion object {
        const val CARD = "c1"
        const val QUOTE_KEY = "btn.buy.rebate"
        const val COPY = "复制淘口令"
        val IS_BUTTON = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val HAS_TEXT = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        val ANY = SemanticsMatcher("任意节点") { true }

        /** 两张卡的预估返后金额（57.9、67.9）：按数字边界找，¥、空格、「元」怎么写都算。 */
        val EST_NET_AMOUNTS = listOf(Regex("""(?<![0-9.])57\.90?(?![0-9])"""), Regex("""(?<![0-9.])67\.90?(?![0-9])"""))
    }
}
