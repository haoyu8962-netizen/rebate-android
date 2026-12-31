package com.couli.app.product

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.ProductImageLoader
import com.couli.core.network.ApiResult
import com.couli.feature.product.ProductTags
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 详情改版的新增状态：标签行、优惠说明、店铺卡、图片取不到与断网。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductDetailCardsSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun allLabels() = labels("cards-all-labels-light")

    @Test fun allLabelsDark() = labels("cards-all-labels-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h1500dp-xhdpi")
    fun allLabelsFont200() = labels("cards-all-labels-font200-w320-light", fontScale = 2f)

    @Test fun startingPriceWithPddStore() {
        launch(
            "pdd_coupon",
            """{"price_spec_hint":"price_from","sales_text":"10万+","shop_name":"样例店铺",
                "shop_scores":[{"key":"desc","value":"4.8"},{"key":"serv","value":"4.9"},{"key":"lgst","value":"4.7"}]}""",
        )
        shoot("cards-price-from-pdd-light")
    }

    @Test fun tmallStore() {
        launch("tb_coupon_range", """{"shop_type":"tmall","coupon_end_at":"2099-01-02T23:59:00+08:00"}""")
        shoot("cards-tmall-light")
    }

    @Test fun noShopInformation() {
        launch("tb_coupon_range", """{"shop_name":null}""", dark = true)
        shoot("cards-no-shop-dark")
    }

    @Test fun couponSheet() = sheet("coupon-sheet-light")

    @Test fun couponSheetDark() = sheet("coupon-sheet-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h720dp-xhdpi")
    fun couponSheetFont200() = sheet("coupon-sheet-font200-w320-light", fontScale = 2f)

    @Test fun failedPicture() {
        host.imageLoader = ProductImageLoader { null }
        launch("tb_coupon_range")
        shoot("image-failed-light")
    }

    @Test fun offline() = offline("state-offline-light", 1f)

    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun offlineFont200() = offline("state-offline-font200-w320-light", 2f)

    private fun offline(
        name: String,
        fontScale: Float,
    ) {
        host.api.answer = ApiResult.TransportFailure("disconnect", null, null, false)
        host.launch(fontScale = fontScale)
        shoot(name)
    }

    private fun labels(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.plusNote = true
        launch("jd_no_coupon_single", ProductPriceCardTest.ALL_LABELS, dark, fontScale)
        if (fontScale > 1f) rule.onNodeWithTag(ProductTags.CUSTOMER_SERVICE).performScrollTo()
        shoot(name)
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun sheet(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch("tb_coupon_range", dark = dark, fontScale = fontScale)
        rule.onNodeWithTag(ProductTags.COUPON).performScrollTo().performClick()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(600)
        captureScreenRoboImage("src/test/snapshots/product-v/$name.png")
    }

    private fun launch(
        name: String,
        extra: String = "{}",
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val card = JsonObject(ProductVisualFixtures.card(name) + Json.parseToJsonElement(extra).jsonObject)
        host.api.answer = ApiResult.Success(card, ProductVisualApi.TRACE, null)
        host.launch(name, dark = dark, fontScale = fontScale)
    }

    private fun shoot(name: String) {
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("src/test/snapshots/product-v/$name.png")
    }
}
