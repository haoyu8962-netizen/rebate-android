package com.couli.app.product

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.PageApi
import com.couli.core.router.PrivacyState
import com.couli.feature.product.ProductDetailController
import com.couli.feature.product.ProductDetailScreen
import com.couli.feature.product.ProductPageConfig
import com.couli.feature.product.ProductTags
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 价格走势逐条查看、加载与失败（app-product-detail「价格走势和进店」）。走真实外壳装配，只换走势一个接口的回答。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailTrendBrowseTest {
    @get:Rule val rule = createComposeRule()
    private val fixture by lazy { DetailFavoriteTrendFixture(PrivacyState.CONSENTED) }
    private lateinit var controller: ProductDetailController
    private var answer: ApiResult? = null
    private var hold: CompletableDeferred<Unit>? = null
    private var trendCalls = 0
    private val selected get() = rule.onNodeWithTag("product_trend_selected")
    private val previous get() = rule.onNodeWithTag("product_trend_previous")
    private val next get() = rule.onNodeWithTag("product_trend_next")
    private val chart get() = rule.onNodeWithTag("product_price_curve", useUnmergedTree = true)

    @After fun close() {
        rule.runOnIdle { fixture.close() }
    }

    @Test fun arrowsStepThroughEveryRecordAndStopAtBothEnds() {
        launch()
        expand()
        selected.assertContentDescriptionEquals("10-20，51.34 元")
        selected.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        next.assertIsNotEnabled()
        previous.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        listOf("10-09，43.89 元", "10-05，45.12 元", "10-02，43.89 元").forEach {
            previous.assertIsEnabled().performClick()
            selected.assertContentDescriptionEquals(it)
        }
        previous.assertIsNotEnabled()
        next.assertIsEnabled().performClick()
        selected.assertContentDescriptionEquals("10-05，45.12 元")
    }

    @Test fun tappingOrDraggingTheChartPicksTheNearestRecordAndFoldingKeepsIt() {
        launch()
        expand()
        chart.performTouchInput { click(Offset(width * .2f, height / 2f)) }
        selected.assertContentDescriptionEquals("10-05，45.12 元")
        chart.performTouchInput {
            down(Offset(width * .2f, height / 2f))
            repeat(8) { moveBy(Offset(width * .1f, 0f)) }
            up()
        }
        selected.assertContentDescriptionEquals("10-20，51.34 元")
        chart.performTouchInput { click(Offset(0f, 0f)) }
        selected.assertContentDescriptionEquals("10-02，43.89 元")
        toggle()
        selected.assertDoesNotExist()
        toggle()
        selected.assertContentDescriptionEquals("10-02，43.89 元")
        assertEquals("收起再展开不重取", 1, trendCalls)
    }

    @Test fun aNewQuoteChangesOnlyTheCurrentPrice() {
        launch()
        expand()
        previous.performClick()
        rule.runOnIdle { controller.updateProduct { JsonObject(it + ("final_price_fen" to JsonPrimitive(4001))) } }
        rule.waitForIdle()
        // 价格卡与走势里的「当前」各一处，按钮不写价格
        assertEquals(2, rule.onAllNodesWithText("¥40.01", useUnmergedTree = true).fetchSemanticsNodes().size)
        selected.assertContentDescriptionEquals("10-09，43.89 元")
        assertEquals(1, trendCalls)
    }

    @Test fun loadingHoldsRoughlyTheSameHeightAsTheChart() {
        hold = CompletableDeferred()
        launch()
        expand()
        val loading = rule.onNodeWithTag(ProductTags.TREND_LOADING)
        loading.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("加载中")))
        val storeWhileLoading = top(ProductTags.STORE)
        hold!!.complete(Unit)
        rule.waitForIdle()
        loading.assertDoesNotExist()
        val density =
            rule
                .onNodeWithTag(ProductTags.PAGE)
                .fetchSemanticsNode()
                .layoutInfo.density.density
        assertEquals("加载完下面的内容不跳", storeWhileLoading, top(ProductTags.STORE), 8 * density)
    }

    @Test fun onlyADisconnectSaysTheNetworkIsDownAndRetryRecovers() {
        val cases =
            listOf(
                ApiResult.TransportFailure("disconnect", null, null, false) to listOf("网络不可用", "请检查网络后重试"),
                ApiResult.TransportFailure("timeout", null, null, false) to listOf("加载失败", "网络不稳定，请重试"),
                ApiResult.TransportFailure("no_envelope", 502, null, false) to listOf("加载失败", "内容没有加载出来，请重试"),
            )
        answer = cases.first().first
        launch()
        expand()
        cases.forEachIndexed { index, (_, texts) ->
            texts.forEach { rule.onNodeWithText(it, useUnmergedTree = true).assertIsDisplayed() }
            answer = cases.getOrNull(index + 1)?.first
            rule.onNode(hasText("重试") and hasClickAction()).performClick()
            rule.waitForIdle()
        }
        selected.assertIsDisplayed()
        assertEquals(cases.size + 1, trendCalls)
    }

    @Test fun loadingSnapshot() {
        hold = CompletableDeferred()
        launch()
        expand()
        capture("trend-loading-light")
    }

    @Test fun failedSnapshot() = failed("trend-failed-light", false)

    @Test fun failedSnapshotDark() = failed("trend-failed-dark", true)

    @Test fun browsedSnapshotDark() {
        launch(dark = true)
        expand()
        previous.performClick()
        capture("trend-browsed-dark")
    }

    private fun failed(
        name: String,
        dark: Boolean,
    ) {
        answer = ApiResult.TransportFailure("no_envelope", 502, null, false)
        launch(dark)
        expand()
        capture(name)
    }

    private fun capture(name: String) {
        rule.onNodeWithTag("product_price_trend").performScrollTo()
        rule.mainClock.advanceTimeBy(600L)
        rule.waitForIdle()
        rule.onNodeWithTag(ProductTags.PAGE).captureRoboImage("src/test/snapshots/product-app16/$name.png")
    }

    private fun top(tag: String): Float =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .boundsInRoot.top

    private fun toggle() {
        rule.onNodeWithTag("product_price_trend").performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun expand() = toggle()

    private fun launch(dark: Boolean = false) {
        val original = fixture.attach()
        val config =
            ProductPageConfig(
                api =
                    object : PageApi by fixture {
                        override suspend fun send(call: ApiCall): ApiResult {
                            if (call.operationId != "getProductPriceTrend") return fixture.send(call)
                            trendCalls += 1
                            hold?.await()
                            return answer ?: fixture.send(call)
                        }
                    },
                texts = original.texts,
                platform = original.platform,
                productKey = original.productKey,
                itemRef = original.itemRef,
                context = original.context,
                priceTrend = original.priceTrend,
                bindController = { controller = it },
                clock = original.clock,
                displayClock = original.displayClock,
            )
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides ProductVisualFixtures.images) {
                CouliTheme(darkTheme = dark) { ProductDetailScreen(config) }
            }
        }
        rule.waitForIdle()
    }
}
