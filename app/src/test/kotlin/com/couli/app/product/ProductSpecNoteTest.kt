package com.couli.app.product

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.DETAIL_TITLE_TAG
import com.couli.core.network.ApiResult
import com.couli.feature.product.ProductTags
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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

/** 价格对应的规格无法确定（price_spec_hint=spec_uncertain）时，详情价格旁显示「规格以下单页为准」（BR-PROD-04）；只加这一句，不动金额。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductSpecNoteTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }
    private val note = DefaultTexts.text("spec_min_price_note").orEmpty()

    @After fun close() = host.close()

    @Test fun couponCardShowsTheNoteBetweenPriceAndTitle() = assertNote("tb_coupon_range", "¥46.78", "券后 46.78 元")

    @Test fun noCouponCardShowsTheNoteBetweenPriceAndTitle() = assertNote("jd_no_coupon_single", "¥45.6", "售价 45.6 元")

    @Test fun pddCardShowsTheNoteBetweenPriceAndTitle() = assertNote("pdd_coupon", "¥12.34", "拼单券后 12.34 元")

    @Test fun nullHintShowsNothing() = assertNoNote("tb_coupon_range", JsonNull)

    @Test fun missingHintShowsNothing() = assertNoNote("tb_coupon_range", null)

    @Test fun unknownHintShowsNothing() = assertNoNote("tb_coupon_range", JsonPrimitive("future"))

    /** 起价按契约不加这句旁注。 */
    @Test fun priceFromNeverGetsTheUncertainNote() = assertNoNote("pdd_coupon", JsonPrimitive("price_from"))

    @Test fun unavailablePriceLeavesNoNote() = assertNoNote("price_unavailable", UNCERTAIN)

    @Test fun offShelfLeavesNoNote() = assertNoNote("tb_off_shelf", UNCERTAIN)

    @Test fun amountUnknownLeavesNoNote() = assertNoNote("amount_unknown", UNCERTAIN)

    @Test fun buyButtonIsTheSameWithAndWithoutTheHint() {
        launch("jd_no_coupon_single", UNCERTAIN)
        rule.onNodeWithText(note).assertExists()
        val hinted = buySpoken()
        rule.runOnIdle { host.controller.updateProduct { JsonObject(it - HINT) } }
        rule.waitForIdle()
        rule.onNodeWithText(note).assertDoesNotExist()
        assertEquals(buySpoken(), hinted)
    }

    @Test
    @Config(qualifiers = "w320dp-h1800dp-xhdpi")
    fun largeFontOnNarrowScreenDoesNotClipTheNote() {
        launch("tb_coupon_range", UNCERTAIN, fontScale = 2f)
        rule.onNodeWithText(note, useUnmergedTree = true).assertNoTextOverflow()
    }

    private fun assertNote(
        name: String,
        amount: String,
        spoken: String,
    ) {
        launch(name, UNCERTAIN)
        // 合并树里也只有一处：读屏能单独读到这句
        rule.onAllNodesWithText(note).assertCountEquals(1)
        val top = rule.onNodeWithText(note).fetchSemanticsNode().boundsInRoot
        val price = rule.onNodeWithText(amount, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val title = rule.onNodeWithTag(DETAIL_TITLE_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue("在主价之下、标题之上", top.top >= price.bottom && top.bottom <= title.top)
        rule.onNodeWithContentDescription(spoken).assertExists()
    }

    private fun assertNoNote(
        name: String,
        hint: JsonElement?,
    ) {
        launch(name, hint)
        rule.onNodeWithTag(DETAIL_TITLE_TAG).assertExists()
        rule.onNodeWithText(note, substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun launch(
        name: String,
        hint: JsonElement?,
        fontScale: Float = 1f,
    ) {
        val card = ProductVisualFixtures.card(name)
        val answer = if (hint == null) card else JsonObject(card + (HINT to hint))
        host.api.answer = ApiResult.Success(answer, ProductVisualApi.TRACE, null)
        host.launch(name, fontScale = fontScale)
    }

    private fun buySpoken(): String = rule.onNodeWithTag(ProductTags.BUY).fetchSemanticsNode().readableText()

    private companion object {
        const val HINT = "price_spec_hint"
        val UNCERTAIN = JsonPrimitive("spec_uncertain")
    }
}
