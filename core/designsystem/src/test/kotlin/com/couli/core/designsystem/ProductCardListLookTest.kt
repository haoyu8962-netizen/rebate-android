package com.couli.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 列表商品卡全 App 一套写法（design/ui-rules README §2「商品 Cell」、D-10、D-15、BR-PRICE-07、BR-TEXT-17）。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h2400dp-xhdpi")
class ProductCardListLookTest {
    @get:Rule val rule = createComposeRule()

    private fun card(
        coupon: Long = 1000,
        basis: String = "normal",
        fen: Long? = 269,
        presale: Boolean = false,
        adLabel: String? = null,
    ) = ProductCardData(
        platformName = "淘宝",
        title = "全脂纯牛奶 250ml × 24 盒 整箱装 早餐奶",
        price = if (basis == "amount_unknown") null else PriceTagModel.make("taobao", 3990, coupon, 3990 - coupon, presale),
        rebate = RebateTagModel.make(basis, fen, fen, false),
        buyBase = "去购买",
        imageLabel = "商品图",
        disclaimer = listOf(PriceTerms.PRICE_BASIS),
        infoLabel = "口径说明",
        adLabel = adLabel,
    )

    /** 默认调用方的整句里带着金额（btn.buy.rebate）：隐藏金额、停用、加载时都不能从按钮漏出来。 */
    @Test
    fun theDefaultSentenceNeverLeaksTheAmount() {
        val filled = card().copy(buyBase = "购买预估返 ¥2.69", buyVerbAmount = BuyVerbAmount("购买预估返 ¥2.69", "购买预估返 2.69 元"))
        rule.setContent {
            CouliTheme {
                Column {
                    ProductCardList(data = filled, onBuy = {}, amountHidden = true)
                    ProductCardList(data = filled, onBuy = {}, buyState = BuyButtonState.DISABLED)
                    ProductCardList(data = filled, onBuy = {}, buyState = BuyButtonState.LOADING)
                    ProductCardList(data = filled, onBuy = {}, buyState = BuyButtonState.RETRY_LATER, retryLaterText = "稍后再试")
                }
            }
        }
        val buttons =
            rule
                .onAllNodes(
                    SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and
                        SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
                ).fetchSemanticsNodes()
                .map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } }
        assertEquals(listOf("购买", "购买", "购买", "稍后再试"), buttons)
    }

    /** 推广标识原样画在商品图右上角，不压名次，也读得到（BR-TEXT-17）。 */
    @Test
    fun theAdLabelSitsOnThePictureAwayFromTheRank() {
        val label = " 推广 "
        rule.setContent {
            CouliTheme {
                Column {
                    ProductCardList(
                        data = card(adLabel = label),
                        onBuy = {},
                        modifier = Modifier.testTag("list"),
                        rank = ProductRank(1, "第 1 名", null),
                    )
                    ProductCardList(
                        data = card(adLabel = label),
                        onBuy = {},
                        modifier = Modifier.width(180.dp).testTag("grid"),
                        grid = true,
                    )
                }
            }
        }
        val ads =
            rule.onAllNodes(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.Text,
                    listOf(
                        androidx.compose.ui.text
                            .AnnotatedString(label),
                    ),
                ),
            )
        val (inList, inGrid) = ads.fetchSemanticsNodes().also { assertEquals("横排、双列各一枚", 2, it.size) }
        val rank = rule.onNode(hasContentDescription("第 1 名")).fetchSemanticsNode()
        val density = inList.layoutInfo.density.density
        val list = rule.onNodeWithTag("list").fetchSemanticsNode().boundsInRoot
        assertFalse("不压名次", inList.boundsInRoot.overlaps(rank.boundsInRoot))
        assertTrue("在 96 的商品图里", inList.boundsInRoot.right <= list.left + (12 + 96) * density)
        assertTrue("贴右上", inList.boundsInRoot.left > rank.boundsInRoot.right)
        val grid = rule.onNodeWithTag("grid").fetchSemanticsNode().boundsInRoot
        assertTrue("双列也在图的右上", inGrid.boundsInRoot.center.x > grid.center.x && inGrid.boundsInRoot.top - grid.top < 16 * density)
    }

    /** 大字号、两位数名次：一行放不下时角标换到名次下面，仍在图里。 */
    @Test
    @Config(qualifiers = "w320dp-h2400dp-xhdpi", fontScale = 2f)
    fun theAdLabelMovesBelowAWideRankAtLargeFont() {
        rule.setContent {
            CouliTheme { ProductCardList(data = card(adLabel = "推广"), onBuy = {}, rank = ProductRank(12, "第 12 名", null)) }
        }
        val ad = rule.onNodeWithText("推广").fetchSemanticsNode()
        val rank = rule.onNode(hasContentDescription("第 12 名")).fetchSemanticsNode()
        assertFalse("不叠在名次上", ad.boundsInRoot.overlaps(rank.boundsInRoot))
        assertTrue("在 96 的商品图里", ad.boundsInRoot.right <= (12 + 96) * ad.layoutInfo.density.density)
    }

    /** 券额比主价长、右栏放不下：价格区移到整卡宽，券额整段一行（D10-1265），不从数字中间断开。 */
    @Test
    @Config(qualifiers = "w320dp-h2400dp-xhdpi", fontScale = 2f)
    fun aLongCouponIsNeverSplitInsideTheNumber() {
        val price = PriceTagModel.make("taobao", 1_234_567_899, 1_234_567_890, 9, false)
        rule.setContent { Page { ProductCardList(data = card(basis = "no_rebate", fen = 0).copy(price = price), onBuy = {}) } }
        val coupon = checkNotNull(price.couponAmount)
        val layouts = mutableListOf<TextLayoutResult>()
        val node = rule.onNodeWithText(coupon, substring = true, useUnmergedTree = true).fetchSemanticsNode()
        val readLayout = node.config[SemanticsActions.GetTextLayoutResult]
        readLayout.action?.invoke(layouts)
        val lines = layouts.single()
        val shown = lines.layoutInput.text.text
        val start = shown.indexOf(coupon)
        assertEquals("券额在同一行", lines.getLineForOffset(start), lines.getLineForOffset(start + coupon.length - 1))
        val picture = rule.onNodeWithText("商品图", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("价格区移到商品图下面，不留在右栏里横滑", node.boundsInRoot.top >= picture.boundsInRoot.bottom)
        rule.onRoot().captureRoboImage("src/test/snapshots/ProductCardLongCoupon.png")
    }

    @Test
    fun noLabelMeansNoCorner() {
        rule.setContent { CouliTheme { ProductCardList(data = card(), onBuy = {}) } }
        rule.onNodeWithText("推广").assertDoesNotExist()
    }

    @Test
    fun statesWithoutASingleAmountShareTheSameLook() {
        rule.setContent {
            Page {
                ProductCardList(data = card(basis = "amount_unknown", fen = null), onBuy = {})
                ProductCardList(
                    data = card().copy(price = null, priceUnavailableText = "暂时查不到该商品价格"),
                    onBuy = {},
                    buyState = BuyButtonState.RETRY_LATER,
                    retryLaterText = "稍后再试",
                )
                ProductCardList(data = card(), onBuy = {}, amountHidden = true)
                ProductCardList(data = card(coupon = 0), onBuy = {}, buyState = BuyButtonState.LOADING)
                ProductCardList(data = card(coupon = 0, presale = true).copy(specNote = "价格对应 1 箱规格"), onBuy = {})
                ProductCardList(data = card(basis = "no_rebate", fen = 0), onBuy = {})
            }
        }
        rule.onAllNodes(hasText("券前", substring = true)).fetchSemanticsNodes().let { assertTrue("不写券前", it.isEmpty()) }
        rule.onAllNodes(hasText(PriceTerms.NO_COUPON)).fetchSemanticsNodes().let { assertTrue("不写无券", it.isEmpty()) }
        rule.onNodeWithText(PriceTerms.PRESALE_NOTE).assertExists()
        rule.onNodeWithText("价格对应 1 箱规格").assertExists()
        rule.onRoot().captureRoboImage("src/test/snapshots/ProductCardListStates.png")
    }

    @Test
    fun plainRowsWithDividers() = plainRows("light", dark = false)

    @Test
    fun plainRowsWithDividersInTheDark() = plainRows("dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h2400dp-xhdpi", fontScale = 2f)
    fun plainRowsWithDividersAtLargeFont() = plainRows("w320_font200", dark = false)

    /** 搜索横排（设计稿 goods.list）：白底、没有卡框、条目间一条线。 */
    private fun plainRows(
        name: String,
        dark: Boolean,
    ) {
        val rows = listOf(card(), card(adLabel = "推广").copy(platformName = "天猫"), card(coupon = 0))
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                Column(
                    Modifier.background(CouliColors.backgroundSurface).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
                ) {
                    rows.forEachIndexed { index, row ->
                        ProductCardList(data = row, onBuy = {}, framed = false, divider = index < rows.lastIndex)
                    }
                }
            }
        }
        rule.onRoot().captureRoboImage("src/test/snapshots/ProductCardPlainRows_$name.png")
    }

    @Composable
    private fun Page(content: @Composable () -> Unit) {
        CouliTheme {
            Column(
                Modifier.background(CouliColors.backgroundCanvas).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            ) { content() }
        }
    }
}
