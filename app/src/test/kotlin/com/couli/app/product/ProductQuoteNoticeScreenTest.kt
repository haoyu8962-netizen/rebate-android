package com.couli.app.product

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.feature.product.ProductTags
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w320dp-h1800dp-xhdpi")
class ProductQuoteNoticeScreenTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun yesterdayQuoteUsesOneNoticeBelowTheCouponAtDoubleFontScale() {
        val stale = ProductVisualFixtures.card("stale")
        val card = JsonObject(stale + ("quoted_at" to JsonPrimitive("2026-10-21T23:50:00+08:00")))
        host.api.answer = ApiResult.Success(card, ProductVisualApi.TRACE, null)
        host.launch("stale", dark = true, fontScale = 2f)

        val expected = "取价 10-21 23:50 · 价格可能已变化，以下单页为准"
        val notice = rule.onNodeWithText(expected, useUnmergedTree = true).performScrollTo()
        notice.assertNoTextOverflow()
        val layout = notice.textLayout()
        assertTrue(layout.lineCount > 1)
        val timeStart = expected.indexOf("23:50")
        assertEquals(layout.getLineForOffset(timeStart), layout.getLineForOffset(timeStart + "23:50".lastIndex))
        val coupon = rule.onNodeWithTag(ProductTags.COUPON).fetchSemanticsNode()
        assertTrue(notice.fetchSemanticsNode().boundsInRoot.top >= coupon.boundsInRoot.bottom)
    }
}
