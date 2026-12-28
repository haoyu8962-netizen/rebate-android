package com.couli.app.product

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.numwrap.NumWrap
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.PageApi
import com.couli.core.router.PrivacyState
import com.couli.feature.product.ProductDetailScreen
import com.couli.feature.product.ProductPageConfig
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 统计与坐标轴都显示极长金额时，整段可达且折线仍有空间。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w320dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailTrendNumberTest {
    @get:Rule val rule = createComposeRule()
    private val fixture by lazy { DetailFavoriteTrendFixture(PrivacyState.CONSENTED) }

    @After fun close() {
        rule.runOnIdle { fixture.close() }
    }

    @Test fun extremeModeAndAxisAreWholeAtDoubleFontSize() {
        val config = withLargePrices(fixture.attach())
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalProductImageLoader provides ProductVisualFixtures.images,
                LocalDensity provides Density(density.density, 2f),
            ) {
                CouliTheme(darkTheme = true) { ProductDetailScreen(config) }
            }
        }
        rule.onNodeWithTag("product_price_trend").performScrollTo().performClick()
        rule.waitForIdle()
        val full = CouliFormat.money(HIGH)
        val amounts = rule.onAllNodesWithText(full, useUnmergedTree = true)
        assertEquals(2, amounts.fetchSemanticsNodes().size)
        for (i in 0..1) {
            NumWrap.checkRun(rule, amounts[i], full, "走势金额 $i")
        }
        rule.onNodeWithTag("product_price_curve", useUnmergedTree = true).assertWidthIsAtLeast(CouliSizes.touchTarget)
    }

    private fun withLargePrices(original: ProductPageConfig): ProductPageConfig =
        ProductPageConfig(
            api =
                object : PageApi by fixture {
                    override suspend fun send(call: ApiCall): ApiResult {
                        if (call.operationId != "getProductPriceTrend") return fixture.send(call)
                        return ApiResult.Success(Json.parseToJsonElement(TREND), ProductVisualApi.TRACE, null)
                    }
                },
            texts = original.texts,
            platform = original.platform,
            productKey = original.productKey,
            itemRef = original.itemRef,
            context = original.context,
            priceTrend = original.priceTrend,
            clock = original.clock,
            displayClock = original.displayClock,
        )

    private companion object {
        const val HIGH = 1234567890123456L
        const val TREND =
            """{"status":"ok","window_days":30,"source_key":"price_trend.source","start_date":"2026-10-02",
                "mode_price_fen":$HIGH,"points":[
                    {"date":"2026-10-02","final_price_fen":$HIGH},
                    {"date":"2026-10-05","final_price_fen":4512},
                    {"date":"2026-10-09","final_price_fen":$HIGH}
                ]}"""
    }
}
