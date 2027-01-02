package com.couli.app.product

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliColors
import com.couli.core.network.ApiResult
import com.couli.feature.product.FavoriteNotice
import com.couli.feature.product.ProductFavoriteControl
import com.couli.feature.product.ProductFavoriteState
import com.couli.feature.product.ProductSnapshot
import com.couli.feature.product.ProductTags
import com.couli.generated.DefaultTexts
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 收藏、反馈的轻提示放在底栏上方；页面自己不拦系统返回，开着的半屏与大图先关（android.md §1「轻提示」「返回」）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductDetailNoticeTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }
    private val control = Favorite()
    private val notice get() = rule.onNodeWithTag("product_notice")
    private val buy get() = rule.onNodeWithTag(ProductTags.BUY)
    private val added = checkNotNull(DefaultTexts.text("favorite.added"))

    @After fun close() = host.close()

    private fun launch(
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.favorite = control
        host.launch(dark = dark, fontScale = fontScale)
    }

    private fun tell(value: FavoriteNotice) {
        rule.runOnIdle { control.messages.trySend(value) }
        rule.waitForIdle()
    }

    private fun sendFeedback(
        answer: () -> Unit = {
            host.api.answer = ApiResult.Success(buildJsonObject { put("feedback_id", "ok") }, ProductVisualApi.TRACE, null)
        },
    ) {
        openFeedback()
        rule.onNodeWithTag("product_feedback_rebate").performClick()
        answer()
        rule.onNodeWithTag("product_feedback_submit").performClick()
        rule.waitForIdle()
    }

    private fun openFeedback() {
        rule.onNodeWithTag("product_feedback").performScrollTo().performClick()
        rule.onNodeWithTag("product_feedback_sheet").assertIsDisplayed()
    }

    /** 提示整块在 [tag] 上方，而且在屏幕下半部分。 */
    private fun sitsAbove(tag: String) {
        val shown = notice.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val limit = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val page = rule.onNodeWithTag(ProductTags.PAGE).fetchSemanticsNode().boundsInRoot
        assertTrue("$shown 要在 $limit 上方", shown.bottom <= limit.top)
        assertTrue("$shown 要在页面下半部分 $page", shown.top > page.center.y)
    }

    @Test fun theFavoriteNoticeSitsAboveTheBottomBarAndGoesAway() {
        launch()
        tell(FavoriteNotice("favorite.added", success = true))
        rule.onNodeWithText(added).assertIsDisplayed()
        sitsAbove(ProductTags.BUY)
        buy.assertIsEnabled().performClick()
        assertEquals("提示开着也能买", 1, host.buys.size)
        rule.mainClock.advanceTimeBy(5_000L)
        notice.assertDoesNotExist()
    }

    @Test fun theFeedbackNoticeSitsInTheSamePlace() {
        launch()
        sendFeedback()
        rule.onNodeWithText("已收到，谢谢反馈").assertIsDisplayed()
        sitsAbove(ProductTags.BUY)
    }

    /** 底栏上方还有超时提示条、待跟单卡时，再让开它们。 */
    @Test fun theNoticeAlsoClearsThePurchaseBanner() {
        host.banner = {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .background(CouliColors.brandSubtle)
                    .testTag(BANNER),
            )
        }
        launch()
        tell(FavoriteNotice("favorite.added", success = true))
        sitsAbove(BANNER)
    }

    @Test fun aLaterNoticeReplacesTheEarlierOneAndARepeatIsSpokenAgain() {
        launch()
        sendFeedback()
        tell(FavoriteNotice("favorite.added", success = true))
        rule.onNodeWithText("已收到，谢谢反馈").assertDoesNotExist()
        rule.onNodeWithText(added).assertIsDisplayed()
        tell(FavoriteNotice("favorite.added", success = true))
        assertEquals(2, host.spoken.count { it == added })
    }

    @Test fun aFailureKeepsItsTraceCode() {
        launch()
        tell(FavoriteNotice("error.50001", traceId = ProductVisualApi.TRACE))
        rule.onNodeWithText("000123", substring = true).assertIsDisplayed()
    }

    /** 对勾只给成功的：反馈没收下（30145）时，提示的文字从边上开始，前面没有对勾。 */
    @Test fun aFeedbackThatWasNotTakenHasNoCheckMark() {
        launch()
        sendFeedback { host.api.fail(FEEDBACK_CLOSED) }
        val plain = textIndent("反馈功能暂未开放")
        tell(FavoriteNotice("favorite.added", success = true))
        val afterCheck = textIndent(added)
        assertTrue("有对勾的从 $afterCheck 开始，没有的从 $plain 开始", plain < afterCheck)
    }

    /** 提示的文字离提示左边多远。 */
    private fun textIndent(text: String): Float {
        val words = rule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        return words.boundsInRoot.left - notice.fetchSemanticsNode().boundsInRoot.left
    }

    @Test fun onlyASavedFavoriteVibrates() {
        launch()
        sendFeedback()
        rule.onNodeWithText("已收到，谢谢反馈").assertIsDisplayed()
        assertEquals("反馈收下了", emptyList<HapticFeedbackType>(), host.vibrations)
        tell(FavoriteNotice("error.50001", traceId = ProductVisualApi.TRACE))
        assertEquals("收藏没成功", emptyList<HapticFeedbackType>(), host.vibrations)
        tell(FavoriteNotice("favorite.added", success = true))
        assertEquals(listOf(HapticFeedbackType.Confirm), host.vibrations)
    }

    // ---------------------------------------------------------------- 系统返回

    @Test fun systemBackIsLeftToTheNavigator() {
        launch()
        host.systemBack()
        assertEquals("交给导航，页面不先接走", 1 to 1, host.popped to host.backs)
    }

    @Test fun systemBackClosesTheFeedbackSheetFirst() {
        launch()
        openFeedback()
        Espresso.pressBack()
        rule.waitForIdle()
        rule.onNodeWithTag("product_feedback_sheet").assertDoesNotExist()
        assertEquals("还在详情", 0, host.backs)
        host.systemBack()
        assertEquals(1, host.popped)
    }

    @Test fun systemBackClosesThePictureFirst() {
        launch()
        rule.onNodeWithTag("product_hero").performClick()
        rule.onNodeWithTag("product_image_viewer").assertIsDisplayed()
        Espresso.pressBack()
        rule.waitForIdle()
        rule.onNodeWithTag("product_image_viewer").assertDoesNotExist()
        assertEquals("还在详情", 0, host.backs)
    }

    // ---------------------------------------------------------------- 画面

    @Test fun noticeLight() = capture("light")

    @Test fun noticeDark() = capture("dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h720dp-xhdpi")
    fun noticeFont200() = capture("font200-w320-light", fontScale = 2f)

    @OptIn(ExperimentalRoborazziApi::class)
    private fun capture(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        launch(dark, fontScale)
        tell(FavoriteNotice("favorite.added", success = true))
        sitsAbove(ProductTags.BUY)
        captureScreenRoboImage("src/test/snapshots/product-v/ProductNotice-$name.png")
    }

    private class Favorite : ProductFavoriteControl {
        val messages = Channel<FavoriteNotice>(Channel.BUFFERED)
        override val state = MutableStateFlow(ProductFavoriteState(enabled = true))
        override val notices: Flow<FavoriteNotice> = messages.receiveAsFlow()

        override fun sync(snapshot: ProductSnapshot) = Unit

        override fun toggle() = Unit

        override fun leave() = Unit
    }

    private companion object {
        const val BANNER = "banner"
        const val FEEDBACK_CLOSED = 30145
    }
}
