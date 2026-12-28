package com.couli.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.ProductImageLoader
import com.couli.core.router.PrivacyState
import com.couli.feature.product.ProductDetailScreen
import com.couli.generated.DefaultTexts
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 真实详情页、AppSearch、Router 与本地假服务。测试账号只在内存里，单独的待办命名空间不碰设备登录。 */
@RunWith(AndroidJUnit4::class)
class DetailActionsDeviceTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var host: DetailDeviceHost

    @After fun clear() {
        if (::host.isInitialized) rule.runOnIdle { host.close() }
    }

    @Test fun guestCanResumeOnceSeeTheSavedStarAndRemoveTheProduct() {
        launch("tb:milk2")
        val star = rule.onNodeWithTag("product_favorite")
        star.assertIsDisplayed().assertIsOff().performClick()
        assertEquals(listOf("Login"), host.routes)
        assertTrue(host.writes.isEmpty())
        rule.runOnIdle { host.login() }
        star.assertIsOn()
        assertEquals(listOf("addFavorite"), host.writes)
        assertTrue(host.has("taobao", "tb:milk2"))
        rule.runOnIdle { host.routing.router.resumePending() }
        assertEquals(1, host.writes.size)
        capture("saved")
        star.performClick()
        star.assertIsOff()
        assertEquals(listOf("addFavorite", "removeFavorite"), host.writes)
        assertFalse(host.has("taobao", "tb:milk2"))
    }

    @Test fun starredItemFromAccountAndDifferentDailyPrices() {
        launch("tb:milk", member = true)
        rule.onNodeWithTag("product_favorite").assertIsOn()
        assertEquals(listOf("getProduct"), host.calls)
        val header = rule.onNodeWithTag("product_price_trend")
        header.performScrollTo().performClick()
        rule.onNodeWithText(text("price_trend.mode.note")).assertIsDisplayed()
        rule.onNodeWithText(text("price_trend.source")).assertIsDisplayed()
        rule.onNodeWithText(text("price_trend.mode")).assertIsDisplayed()
        capture("trend")
        header.performClick()
        rule.onNodeWithText(text("price_trend.mode")).assertDoesNotExist()
        header.performClick()
        assertEquals(listOf("getProduct", "getProductPriceTrend"), host.calls)
    }

    @Test fun narrowDarkLargeTextAndPddWithoutCoupon() {
        launch("pdd:milk2", large = true)
        val header = rule.onNodeWithText(text("price_trend.title.pdd.general"))
        header.performScrollTo().performClick()
        rule.onNodeWithText(text("price_trend.mode")).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("product_favorite").assertIsDisplayed().assertIsOff()
        capture("large-dark")
        rule.onNodeWithText(text("price_trend.mode.note.pdd.general")).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(text("price_trend.source.pdd.general")).assertIsDisplayed()
        capture("large-note")
    }

    @Test fun sparsePriceHistoryHasNoGraphOrStatistics() {
        launch("jd:milk3")
        rule.onNodeWithTag("product_price_trend").performScrollTo().performClick()
        rule.onNodeWithText(text("price_trend.empty")).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(text("price_trend.mode")).assertDoesNotExist()
        rule.onNodeWithText(text("price_trend.current")).assertDoesNotExist()
        capture("empty")
    }

    @Test fun basicModeHasNoTrendReadsAndDecliningPreventsFutureFavorite() {
        launch("jd:milk2", privacy = PrivacyState.BASIC_MODE)
        rule.onNodeWithTag("product_price_trend").performScrollTo().performClick()
        rule.onNodeWithText(text("privacy.basic_mode.enable")).performScrollTo().assertIsDisplayed()
        assertEquals(listOf("getProduct"), host.calls)
        rule.onNodeWithTag("product_favorite").performClick()
        assertEquals(listOf("consent"), host.routes)
        rule.runOnIdle {
            host.routing.router.onConsentDeclined()
            host.routing.privacy.value = PrivacyState.CONSENTED
            host.login()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("product_favorite").assertIsOff()
        assertTrue(host.writes.isEmpty())
    }

    private fun launch(
        key: String,
        member: Boolean = false,
        large: Boolean = false,
        privacy: PrivacyState = PrivacyState.CONSENTED,
    ) {
        val config =
            rule.runOnIdle {
                host = DetailDeviceHost(privacy)
                if (member) host.login()
                host.config(key)
            }
        val loader =
            ProductImageLoader { url ->
                val bytes = DebugFakeTrade.image(url.substringAfter(".test"))
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap()
            }
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalProductImageLoader provides loader,
                LocalDensity provides Density(density.density, if (large) 2f else 1f),
            ) {
                CouliTheme(darkTheme = large) {
                    val width = if (large) Modifier.widthIn(max = 320.dp) else Modifier
                    Box(width.fillMaxSize().testTag("device_detail").background(CouliColors.backgroundCanvas)) {
                        ProductDetailScreen(config)
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun text(key: String) = checkNotNull(DefaultTexts.text(key))

    /** 只在本地走查显式要求时，保存测试界面到本应用缓存。 */
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("couliEvidence") != "1") return
        rule.mainClock.advanceTimeBy(600L)
        rule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = rule.onNodeWithTag("device_detail").captureToImage().asAndroidBitmap()
        val output = File(instrumentation.targetContext.cacheDir, "detail-$name.png")
        output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
