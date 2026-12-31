package com.couli.app.product

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.ProductImageLoader
import com.couli.core.network.ApiResult
import com.couli.feature.product.ProductTags
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductGalleryFeedbackTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }
    private val hero get() = rule.onNodeWithTag("product_hero")
    private val viewer get() = rule.onNodeWithTag("product_image_viewer")
    private val entry get() = rule.onNodeWithTag("product_feedback")
    private val submit get() = rule.onNodeWithTag("product_feedback_submit")
    private val rebate get() = rule.onNodeWithTag("product_feedback_rebate")
    private val field get() = rule.onNodeWithContentDescription("补充说明（选填）")

    @After fun close() = host.close()

    @Test fun fullScreenStartsAtThirdZoomTakesDragAndClosingKeepsFifth() {
        launch()
        repeat(2) { hero.performTouchInput { swipeLeft() } }
        position(3)
        hero.performClick()
        position(3)
        viewer.performTouchInput { click() }
        viewer.performTouchInput { swipeLeft() }
        position(3)
        viewer.performTouchInput { click() }
        repeat(2) { viewer.performTouchInput { swipeLeft() } }
        position(5)
        rule.onNodeWithTag("product_image_close").performClick()
        viewer.assertDoesNotExist()
        position(5)
        rule.runOnIdle { host.controller.updateProduct { JsonObject(it + ("final_price_fen" to JsonPrimitive(4500))) } }
        position(5)
        rule.runOnIdle { host.controller.refreshCard() }
        position(5)
        rule.runOnIdle { host.controller.updateProduct { gallery(2) } }
        position(2, 2)
        host.updateTo("tb_off_shelf")
        hero.assertDoesNotExist()
        entry.assertDoesNotExist()
    }

    @Test fun onlyNeighborsLoadAndTheFailedPictureIsRetriedWhenShown() {
        val loaded = mutableListOf<String>()
        host.imageLoader =
            ProductImageLoader { url ->
                loaded += url
                if (url == image(2) && loaded.count { it == url } <= 2) null else ProductVisualFixtures.images.load(url)
            }
        launch()
        assertEquals(listOf(image(1), image(2)), loaded.sorted())
        hero.performTouchInput { swipeLeft() }
        position(2)
        rule.onNode(hasTestTag("product_hero") and hasClickAction()).assertDoesNotExist()
        assertEquals("预取失败的图第一次滑到就重取", listOf(image(1), image(2), image(2), image(3)), loaded.sorted())
        hero.performTouchInput { swipeLeft() }
        position(3)
        rule.onNode(hasTestTag("product_hero") and hasClickAction()).assertExists()
        hero.performTouchInput { swipeRight() }
        position(2)
        assertEquals("又失败：滑走再回来还会重取", 3, loaded.count { it == image(2) })
        rule.onNodeWithTag("product_image_retry").assertDoesNotExist()
        hero.performClick()
        viewer.assertIsDisplayed()
    }

    @Test fun closingTheViewerInTheMiddleOfASwipeLeavesOnePictureOnThePage() {
        launch()
        hero.performClick()
        viewer.assertIsDisplayed()
        rule.mainClock.autoAdvance = false
        // 只滑四成：松手后要靠吸附动画走完剩下的，滑满一屏的话一帧就停稳了
        viewer.performTouchInput { swipeLeft(startX = width * 0.7f, endX = width * 0.3f) }
        rule.mainClock.advanceTimeByFrame()
        assertEquals("先正：关闭时两张都露着", 2, pictures("product_image_viewer").size)
        rule.onNodeWithTag("product_image_close").performClick()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        viewer.assertDoesNotExist()
        assertEquals("头图只露出一张、铺满", listOf(hero.fetchSemanticsNode().boundsInRoot), pictures("product_hero"))
    }

    /** [tag] 里此刻露出来的商品图。 */
    private fun pictures(tag: String): List<Rect> =
        rule
            .onAllNodes(
                (hasContentDescription("商品主图") or hasContentDescription("商品图 ", substring = true)) and hasAnyAncestor(hasTestTag(tag)),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            .map { it.boundsInRoot }

    @Test fun guestSubmitsOnceAndSeesConfirmation() {
        host.loggedIn = false
        launch()
        openFeedback()
        submit.assertIsNotEnabled()
        rebate.performClick()
        submit.assertIsEnabled()
        field.performScrollTo().performTextInput("字".repeat(99) + "😀尾")
        rule.onNodeWithText("100/100").assertExists()
        host.api.answer = ApiResult.Success(buildJsonObject { put("feedback_id", "ok") }, ProductVisualApi.TRACE, null)
        submit.performClick()
        submit.assertDoesNotExist()
        rule.onNodeWithText("已收到，谢谢反馈").assertIsDisplayed()
        val post = host.api.calls.single { it.operationId == "submitProductFeedback" }
        val body = Json.parseToJsonElement(checkNotNull(post.body)).jsonObject
        assertEquals(JsonPrimitive("字".repeat(99) + "😀"), body["note"])
        assertEquals(JsonPrimitive("rebate"), body["reason"])
        assertEquals(JsonNull, body["shown_rebate_fen"])
        assertTrue(host.buys.isEmpty())
    }

    @Test fun closingDropsDraftAndGuestWithdrawalHidesBothSurfaces() {
        host.loggedIn = false
        launch()
        openFeedback()
        rebate.performClick()
        field.performScrollTo().performTextInput("说明")
        rule.onNodeWithContentDescription("关闭").performClick()
        openFeedback()
        rebate.assertIsNotSelected()
        rule.onNodeWithText("0/100").assertExists()
        rebate.performClick()
        host.privacy = "basic"
        host.refresh()
        submit.assertDoesNotExist()
        entry.assertDoesNotExist()
        assertEquals(1, host.api.calls.size)
    }

    @Test fun outsideTapAndSwipeBothDiscardTheDraft() {
        launch()
        openFeedback()
        val sheet = rule.onNodeWithTag("product_feedback_sheet")
        repeat(2) { index ->
            rebate.performClick()
            field.performTextInput("说明")
            val top = sheet.fetchSemanticsNode().boundsInRoot.top
            sheet.performTouchInput {
                if (index == 0) click(Offset(width / 2f, -top / 2f)) else swipeDown(startY = 1f, endY = height.toFloat() * 2)
            }
            sheet.assertDoesNotExist()
            openFeedback()
            rebate.assertIsNotSelected()
            rule.onNodeWithText("0/100").assertExists()
        }
    }

    @Test fun sendingDisablesDismissalUntilResponseArrives() {
        launch()
        openFeedback()
        rebate.performClick()
        val hold = CompletableDeferred<Unit>()
        host.api.hold = hold
        host.api.fail(20001)
        submit.performClick()
        submit.assertIsNotEnabled()
        rule.onNodeWithContentDescription("关闭").assertDoesNotExist()
        androidx.test.espresso.Espresso
            .pressBack()
        rule.onNodeWithTag("product_feedback_sheet").assertExists()
        hold.complete(Unit)
        rule.onNodeWithText("填写内容有误，请检查").assertIsDisplayed()
        rebate.assertIsSelected()
        assertEquals(1, host.api.calls.count { it.operationId == "submitProductFeedback" })
    }

    @Test fun offlineRetainsFormAndServiceDisabledRemovesEntry() {
        launch()
        openFeedback()
        rebate.performClick()
        field.performScrollTo().performTextInput("说明")
        host.api.answer = ApiResult.TransportFailure("offline", null, null, false)
        submit.performClick()
        rule.onNodeWithText("网络不稳定，请重试").assertIsDisplayed()
        rebate.assertIsSelected()
        rule.onNodeWithText("2/100").assertExists()
        host.api.fail(30145)
        submit.performClick()
        entry.assertDoesNotExist()
        submit.assertDoesNotExist()
        rule.onNodeWithText("反馈功能暂未开放").assertIsDisplayed()
    }

    @Test fun darkGalleryAndSheet() = capture("dark", true, 1f)

    @Test
    @Config(qualifiers = "w320dp-h720dp-xhdpi")
    fun narrowLargeTextGalleryAndSheet() = capture("font200-w320", false, 2f)

    @OptIn(ExperimentalRoborazziApi::class)
    private fun capture(
        name: String,
        dark: Boolean,
        scale: Float,
    ) {
        launch(dark, scale)
        position(1)
        rule.onNodeWithTag(ProductTags.BUY).assertIsDisplayed()
        captureScreenRoboImage("src/test/snapshots/product-v/ProductGallery-$name.png")
        entry.performScrollTo().assertIsDisplayed()
        captureScreenRoboImage("src/test/snapshots/product-v/ProductFeedbackEntry-$name.png")
        entry.performClick()
        rebate.performScrollTo().performClick()
        submit.assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("0/100").assertIsDisplayed()
        rule.waitForIdle()
        captureScreenRoboImage("src/test/snapshots/product-v/ProductFeedbackSheet-$name.png")
    }

    private fun position(
        index: Int,
        total: Int = 5,
    ) {
        rule.onNodeWithContentDescription("第 $index 张，共 $total 张", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun openFeedback() {
        entry.performScrollTo().performClick()
        rule.onNodeWithText("反馈问题").assertIsDisplayed()
    }

    private fun launch(
        dark: Boolean = false,
        scale: Float = 1f,
    ) {
        host.api.answer = ApiResult.Success(gallery(5), ProductVisualApi.TRACE, null)
        host.launch(name = "ad_label", dark = dark, fontScale = scale)
    }

    private fun gallery(count: Int): JsonObject {
        val images = buildJsonArray { for (index in 1..count) add(buildJsonObject { put("url", image(index)) }) }
        return JsonObject(ProductVisualFixtures.card("ad_label") + ("images" to images))
    }

    private fun image(index: Int) = "https://img.example.test/product-v/$index.png"
}
