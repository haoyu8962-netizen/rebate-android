package com.couli.feature.product

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.ProductDetailState
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * APP-13s F1：详情底栏组合胶囊左段【分享赚】只在 App 给了 onShare（Router 能打开 ProductShare）时出现；点一次交出此刻的卡，短时间内连点只算一次；
 * 下架的商品不出现。没有 onShare（Release / 内测）时与改动前一样没有这个按钮。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w411dp-h914dp-xxhdpi")
class ProductShareEntryTest {
    @get:Rule
    val rule = createComposeRule()

    private var now = 0L
    private val shared = mutableListOf<JsonObject>()

    private fun show(
        onShare: ((JsonObject) -> Unit)?,
        availability: String = "ok",
    ) {
        val config =
            ProductPageConfig(
                api = CardApi(card(availability)),
                texts = EntryTexts,
                platform = "taobao",
                productKey = "tb:1",
                itemRef = "v1.ref",
                context = { ctx() },
                actions = ProductPageActions(onShare = onShare),
                clock = { now },
            )
        rule.setContent { CouliTheme { ProductDetailScreen(config) } }
        rule.waitForIdle()
    }

    @Test
    fun withoutOnShareThereIsNoShareEntry() {
        show(onShare = null)
        rule.onNodeWithTag(ProductTags.BUY).assertExists()
        rule.onNodeWithTag(ProductTags.SHARE).assertDoesNotExist()
        rule.onNodeWithText(SHARE_LABEL).assertDoesNotExist()
    }

    @Test
    fun shareEntryHandsOverTheCurrentCardOnceForADoubleTap() {
        show(onShare = { shared += it })
        rule.onNodeWithText(SHARE_LABEL).assertExists()
        rule.onNodeWithTag(ProductTags.SHARE).performClick()
        rule.onNodeWithTag(ProductTags.SHARE).performClick()
        assertEquals(1, shared.size)
        assertEquals(
            "v1.ref",
            shared
                .single()
                .getValue("item_ref")
                .jsonPrimitive.content,
        )
        // 窗口过后可以再开
        now += 1_500
        rule.onNodeWithTag(ProductTags.SHARE).performClick()
        assertEquals(2, shared.size)
    }

    @Test
    fun offShelfProductHasNoShareEntry() {
        show(onShare = { shared += it }, availability = "off_shelf")
        rule.onNodeWithTag(ProductTags.SHARE).assertDoesNotExist()
        assertTrue(shared.isEmpty())
    }

    @Test
    fun entryGuardMergesTapsInsideTheWindow() {
        var t = 100L
        val guard = ShareEntryGuard({ t }, windowMillis = 1_000)
        assertTrue(guard.accept())
        t += 999
        assertFalse(guard.accept())
        t += 1
        assertTrue(guard.accept())
    }

    private class CardApi(
        private val card: String,
    ) : PageApi {
        override suspend fun send(call: ApiCall): ApiResult = ApiResult.Success(Json.parseToJsonElement(card), "trace-000001", null)

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs(): CallEpochs = CallEpochs(0, 0)
    }

    private object EntryTexts : ProductTexts {
        private val drafts = mapOf("platform.taobao" to "淘宝")

        override fun text(key: String): String = DefaultTexts.text(key) ?: drafts[key] ?: DefaultTexts.fallback(key) ?: ""

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String = vars.entries.fold(text(key)) { acc, (name, value) -> acc.replace("{$name}", value) }
    }

    private companion object {
        const val SHARE_LABEL = "分享赚"

        fun ctx(): JsonObject =
            JsonObject(mapOf("loggedIn" to JsonPrimitive(true), "privacy" to JsonPrimitive(ProductDetailState.PRIVACY_CONSENTED)))

        fun card(availability: String): String =
            """{"product_key":"tb:1","item_ref":"v1.ref","platform":"taobao","title":"t","price_fen":3990,"coupon_fen":1000,""" +
                """"final_price_fen":2990,"est_net_price_fen":2721,"rebate_min_fen":269,"rebate_max_fen":269,"rebate_basis":"normal",""" +
                """"is_presale":false,"cta":{"text_key":"btn.buy.coupon"},"stale":false,"age_sec":12,""" +
                """"quoted_at":"2026-10-02T09:30:00+08:00","disclaimer_keys":["price_basis"],"availability":"$availability"}"""
    }
}
