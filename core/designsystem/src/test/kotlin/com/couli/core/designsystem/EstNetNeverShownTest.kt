package com.couli.core.designsystem

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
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
 * BR-PRICE-09（负责人 2026-11-05）：界面任何情况都不显示「预估返后」；接口字段 est_net_price_fen 照常下发，客户端不读。
 * 组件层的守卫，判据只取自规则条文：接口卡带着 est_net_price_fen 走真实映射，商品卡的每种画法（列表、AI、搜索单列与双列、
 * 收藏与榜单、识别结果的无框卡、首页网格、详情大卡）里，可见文字和读屏都没有「预估返后」，也没有那笔金额。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EstNetNeverShownTest {
    @get:Rule
    val rule = createComposeRule()

    /** 一种画法：名字 + 用这份卡片数据画出来。 */
    private class Layout(
        val name: String,
        val draw: @Composable (ProductCardData) -> Unit,
    )

    /** 当前画着的场景：哪种画法、哪份卡片数据。 */
    private data class Scene(
        val label: String,
        val layout: Layout,
        val data: ProductCardData,
    )

    private var scene by mutableStateOf<Scene?>(null)
    private var contentSet = false

    /** 一种报价：接口卡的覆盖字段、不该出现的那笔预估返后金额、卡上该照常出现的券后价。 */
    private data class Quote(
        val name: String,
        val ctaKey: String,
        val extra: Map<String, JsonElement>,
        val estNetShown: String,
    )

    private val quotes =
        listOf(
            // 旧按钮文案（没有金额按钮）：这条路原来在副行里写「预估返后 ¥27.21」
            Quote("单一金额 · 领券购买", "btn.buy.coupon", emptyMap(), "27.21"),
            // 第 4 批金额按钮
            Quote("单一金额 · 金额按钮", "btn.buy.rebate", emptyMap(), "27.21"),
            Quote(
                "比价区间",
                "btn.buy.coupon",
                mapOf(
                    "rebate_basis" to JsonPrimitive("price_compare_risk"),
                    "rebate_min_fen" to JsonPrimitive(135L),
                    "rebate_max_fen" to JsonPrimitive(269L),
                    "est_net_price_fen" to JsonPrimitive(2855L),
                ),
                "28.55",
            ),
        )

    /** 商品卡的每种画法。 */
    private val layouts: List<Layout> =
        listOf(
            Layout("列表卡（缺省，识别结果与首页列表用）") { ProductCardList(data = it, onBuy = {}) },
            Layout("列表卡 · 无框（半屏里的识别卡）") { ProductCardList(data = it, onBuy = {}, framed = false) },
            Layout("搜索单列卡") { ProductCardList(data = it, onBuy = {}, searchRebateOnly = true) },
            Layout("搜索双列卡") { ProductCardList(data = it, onBuy = {}, modifier = GRID_CELL, searchRebateOnly = true, grid = true) },
            Layout("AI 卡") { ProductCardList(data = it, onBuy = {}, variant = ProductCardVariant.AI) },
            Layout("AI 卡 · 金额按钮") { ProductCardList(data = it, onBuy = {}, variant = ProductCardVariant.AI, searchRebateOnly = true) },
            Layout("AI 双列卡") {
                ProductCardList(
                    data = it,
                    onBuy = {},
                    modifier = GRID_CELL,
                    variant = ProductCardVariant.AI,
                    searchRebateOnly = true,
                    grid = true,
                )
            },
            Layout("收藏与榜单卡（整卡进详情）") { ProductCardList(data = it, onBuy = {}, detailOnly = true) },
            Layout("金额隐藏的列表卡") { ProductCardList(data = it, onBuy = {}, amountHidden = true) },
            Layout("首页网格卡") { ProductCardGridLayout(items = listOf(it, it)) },
            Layout("详情大卡") { ProductCardLarge(data = it) },
        )

    @Test
    fun noCardLayoutShowsOrSpeaksEstNet() {
        quotes.forEach { quote ->
            val card = map(CtaKeyVectors.card(quote.ctaKey, quote.extra))
            layouts.forEach { layout ->
                val label = "${quote.name} / ${layout.name}"
                show(Scene(label, layout, card.data))
                val seen = visible()
                val heard = spoken()
                assertTrue("$label 卡片画出来了（券后价在）：$seen", seen.contains("¥29.9"))
                assertFalse("$label 可见文字没有「预估返后」：$seen", seen.contains(EST_NET))
                assertFalse("$label 读屏没有「预估返后」：$heard", heard.contains(EST_NET))
                assertFalse("$label 可见文字没有预估返后的金额：$seen", seen.contains(quote.estNetShown))
                assertFalse("$label 读屏没有预估返后的金额：$heard", heard.contains(quote.estNetShown))
            }
        }
    }

    /** 客户端不读这个字段：改它、删它、置空，映射出来的卡片数据一个字都不变。 */
    @Test
    fun theMapperIgnoresEstNetPriceFen() {
        quotes.forEach { quote ->
            val base = CtaKeyVectors.card(quote.ctaKey, quote.extra)
            val mapped = map(base)
            listOf(
                "换一个数" to JsonPrimitive(1L),
                "置空" to null,
                "删掉" to JsonNull,
            ).forEach { (what, value) ->
                val changed =
                    when (value) {
                        null -> JsonObject(base + ("est_net_price_fen" to JsonNull))
                        else -> CtaKeyVectors.merge(base, mapOf("est_net_price_fen" to value))
                    }
                assertEquals("${quote.name}：est_net_price_fen $what，卡片数据不变", mapped, map(changed))
            }
        }
    }

    /** 副行里只剩券前与券、规格说明、无券、预售说明；没有预估返后这一行可加。 */
    @Test
    fun thePriceSubLinesNeverCarryEstNet() {
        quotes.forEach { quote ->
            val price = checkNotNull(map(CtaKeyVectors.card(quote.ctaKey, quote.extra)).data.price)
            val lines = price.subLines(specNote = "规格以下单页为准")
            assertEquals("${quote.name} 副行", listOf("券前 ¥39.9 · 券 ¥10", "规格以下单页为准"), lines)
        }
    }

    private fun map(raw: JsonObject): MappedProductCard {
        val mapped = ProductCardMapper.map(raw, CtaKeyVectors.texts("contract"), nowMillis = CtaKeyVectors.NOW, onCtaFallback = {})
        return mapped.copy(data = mapped.data.copy(platformName = "淘宝", infoLabel = "价格与返利说明"))
    }

    private fun show(next: Scene) {
        if (!contentSet) {
            contentSet = true
            rule.setContent {
                // 每个场景一个独立的 key：上一种画法的节点不留到下一种里
                scene?.let { now -> key(now.label) { CouliTheme { Column { now.layout.draw(now.data) } } } }
            }
        }
        rule.runOnIdle { scene = next }
        rule.waitForIdle()
    }

    /** 画面上所有文字节点（未合并的树，按钮里的字也算）。 */
    private fun visible(): String =
        rule
            .onAllNodes(HAS_TEXT, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .joinToString("|") { it.text() }

    /** 读屏可能读到的全部内容：每个节点的读屏名、状态说明，没有读屏名的读可见文字（合并与未合并两棵树都看）。 */
    private fun spoken(): String =
        listOf(true, false)
            .flatMap { unmerged -> rule.onAllNodes(ANY, useUnmergedTree = unmerged).fetchSemanticsNodes() }
            .flatMap { node ->
                listOfNotNull(
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(""),
                    node.config.getOrNull(SemanticsProperties.StateDescription),
                    node.text().takeIf(String::isNotEmpty),
                )
            }.joinToString("|")

    private fun SemanticsNode.text(): String = config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

    private companion object {
        const val EST_NET = "预估返后"

        /** 390 宽屏幕上双列卡的一格。 */
        val GRID_CELL = Modifier.width(171.dp)
        val HAS_TEXT = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        val ANY = SemanticsMatcher("任意节点") { true }
    }
}
