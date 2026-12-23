package com.couli.app

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.search.SearchDraftTexts
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.ProductImageLoader
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.feature.product.ProductDetailScreen
import com.couli.feature.product.ProductPageConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 只替换图片源和 PageApi。设备实际滑动和提交，不连接外网，也不依赖登录账号。 */
@RunWith(AndroidJUnit4::class)
class ProductGalleryFeedbackDeviceTest {
    @get:Rule val rule = createComposeRule()

    @Test fun swipeOpenReturnAndSendOneGuestReport() {
        val api = DeviceProductApi()
        val config =
            ProductPageConfig(
                api = api,
                texts = SearchDraftTexts,
                platform = "taobao",
                productKey = "tb:device",
                itemRef = null,
                context = {
                    buildJsonObject {
                        put("loggedIn", false)
                        put("privacy", "consented")
                    }
                },
            )
        val loader =
            ProductImageLoader { url ->
                Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(url.hashCode() or -0x1000000) }.asImageBitmap()
            }
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides loader) { CouliTheme { ProductDetailScreen(config) } }
        }
        repeat(2) { rule.onNodeWithTag("product_hero").performTouchInput { swipeLeft() } }
        rule.onNodeWithTag("product_hero").performClick()
        rule.onNodeWithContentDescription("第 3 张，共 5 张", useUnmergedTree = true).assertIsDisplayed()
        repeat(2) { rule.onNodeWithTag("product_image_viewer").performTouchInput { swipeLeft() } }
        rule.onNodeWithTag("product_image_close").performClick()
        rule.onNodeWithContentDescription("第 5 张，共 5 张", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("product_feedback").performScrollTo().performClick()
        rule.onNodeWithTag("product_feedback_submit").assertIsNotEnabled()
        rule.onNodeWithTag("product_feedback_rebate").performScrollTo().performClick()
        rule.onNodeWithTag("product_feedback_submit").performClick()
        rule.onNodeWithText("已收到，谢谢反馈").assertIsDisplayed()
        val body = Json.parseToJsonElement(checkNotNull(api.posts.single().body)).jsonObject
        assertEquals(JsonPrimitive("rebate"), body["reason"])
        assertEquals(JsonNull, body["shown_rebate_fen"])
    }
}

private class DeviceProductApi : PageApi {
    val posts = mutableListOf<ApiCall>()

    override suspend fun send(call: ApiCall): ApiResult {
        val data =
            when (call.operationId) {
                "getProduct" -> {
                    product()
                }

                "submitProductFeedback" -> {
                    posts += call
                    buildJsonObject { put("feedback_id", "test") }
                }

                else -> {
                    error(call.operationId)
                }
            }
        return ApiResult.Success(data, "trace", null)
    }

    override fun cancelOwned(owner: CallOwnership) = Unit

    override fun epochs() = CallEpochs(0, 0)

    private fun product() =
        buildJsonObject {
            put("platform", "taobao")
            put("product_key", "tb:device")
            put("title", "测试商品")
            put("link_id", "device-link")
            put("price_fen", 990)
            put("coupon_fen", 0)
            put("final_price_fen", 990)
            put("quoted_at", "2026-12-23T10:00:00+08:00")
            put("rebate_basis", "login_required")
            put("cta", buildJsonObject { put("text_key", "btn.buy") })
            put("images", buildJsonArray { for (i in 1..5) add(buildJsonObject { put("url", "https://img.test/$i") }) })
        }
}
