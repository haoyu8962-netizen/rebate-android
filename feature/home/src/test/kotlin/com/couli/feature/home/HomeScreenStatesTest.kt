package com.couli.feature.home

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.SKELETON_DELAY_MILLIS
import com.couli.core.designsystem.SKELETON_MIN_STAY_MILLIS
import com.couli.core.network.ApiResult
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 首页的骨架、商品区块之间的分隔线、【换一组】按钮和回顶。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeScreenStatesTest {
    @get:Rule
    val rule = createComposeRule()
    private val port = HoldPort(page(ACTS, SCROLL))
    private val top = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private lateinit var controller: HomeController

    private fun show(
        page: ApiResult,
        dark: Boolean = false,
        scale: Float = 1f,
    ) {
        port.page = page
        val signals = FakeSignals()
        controller = HomeController(FakeHost.IDENTITY, testDeps(port = port, signals = signals))
        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, scale),
                LocalProductImageLoader provides HomeTestKit.images,
            ) {
                CouliTheme(darkTheme = dark) {
                    Box(Modifier.background(CouliColors.backgroundCanvas)) { HomeSduiScreen(controller, signals, scrollToTop = top) }
                }
            }
        }
        rule.runOnUiThread { controller.start() }
    }

    private fun settle() =
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }

    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idle()
        rule.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shown(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    @After
    fun close() = rule.runOnUiThread { controller.invalidate() }

    // ---------------------------------------------------------------- 骨架

    @Test
    fun slowProductsShowASkeletonUnderTheReadyCards() {
        rule.mainClock.autoAdvance = false
        val hold = CompletableDeferred<Unit>()
        port.hold = hold
        show(page(ACTS, SCROLL))
        pass(SKELETON_DELAY_MILLIS / 2)
        assertEquals("刚开始等不画骨架", 0, shown(HomeTags.SKELETON))
        pass(SKELETON_DELAY_MILLIS)
        assertEquals(1, shown(HomeTags.SKELETON))
        assertEquals("已经到的卡照常", 1, shown(HomeTags.CARD_PREFIX + "acts"))
        rule.onNodeWithContentDescription("加载中").assertIsDisplayed()
        hold.complete(Unit)
        pass(SKELETON_MIN_STAY_MILLIS * 2)
        pass(SKELETON_MIN_STAY_MILLIS)
        assertEquals(0, shown(HomeTags.SKELETON))
        assertEquals(1, shown(HomeTags.CARD_PREFIX + "scroll"))
    }

    @Test
    fun quickProductsNeverFlashTheSkeleton() {
        rule.mainClock.autoAdvance = false
        show(page(ACTS, SCROLL))
        repeat(20) {
            pass(50)
            assertEquals(0, shown(HomeTags.SKELETON))
        }
        assertEquals(1, shown(HomeTags.CARD_PREFIX + "scroll"))
    }

    @Test
    fun skeletonLight390() = captureSkeleton(dark = false)

    @Test
    fun skeletonDark390() = captureSkeleton(dark = true)

    private fun captureSkeleton(dark: Boolean) {
        rule.mainClock.autoAdvance = false
        port.hold = CompletableDeferred()
        show(page(ACTS, SCROLL), dark)
        pass(SKELETON_DELAY_MILLIS * 2)
        pass(SKELETON_DELAY_MILLIS / 3)
        capture("home-skeleton-${if (dark) "dark" else "light"}-390")
    }

    // ---------------------------------------------------------------- 分隔线

    @Test
    fun aLineSeparatesTheGridFromTheFeedOnlyWhenBothHaveProducts() {
        show(page(GRID, FEED))
        settle()
        rule.onNodeWithTag(HomeTags.LIST).performScrollToNode(hasTestTag(HomeTags.DIVIDER_PREFIX + "feed"))
        rule.onNodeWithTag(HomeTags.DIVIDER_PREFIX + "feed").assertIsDisplayed()
    }

    @Test
    fun noLineWhenTheGridIsMissingOrSomethingSitsBetween() {
        port.items = { section, _ -> if (section == "grid") HomeTestKit.items(0, 0, null) else HomeTestKit.items(0, 2, null) }
        show(page(GRID, FEED))
        settle()
        rule.onAllNodes(hasTestTag(HomeTags.DIVIDER_PREFIX + "feed")).assertCountEquals(0)
        rule.onNodeWithTag(HomeTags.CARD_PREFIX + "feed").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- 换一组

    @Test
    fun swapButtonReplacesTheRow() {
        port.items = { _, cursor -> if (cursor == null) HomeTestKit.items(0, 3, "p2") else HomeTestKit.items(3, 3, null) }
        show(page(SCROLL))
        settle()
        rule.onNodeWithText("换一组", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("林间果 每日坚果 30袋", substring = true).assertIsDisplayed()
        rule.onNodeWithTag(HomeTags.SWAP_PREFIX + "scroll").performClick()
        settle()
        rule.onNodeWithContentDescription("林间果 每日坚果 30袋", substring = true).assertDoesNotExist()
        rule.onNodeWithContentDescription("电动牙刷替换刷头", substring = true).assertIsDisplayed()
    }

    @Test
    fun picksLight390() = capturePicks("home-picks-light-390")

    @Test
    fun picksDark390() = capturePicks("home-picks-dark-390", dark = true)

    @Test
    fun picksFont200() = capturePicks("home-picks-font200-390", scale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun picksNarrow320() = capturePicks("home-picks-light-320")

    private fun capturePicks(
        name: String,
        dark: Boolean = false,
        scale: Float = 1f,
    ) {
        port.items = { _, _ -> HomeTestKit.items(0, 4, "p2") }
        show(page(SCROLL, GRID), dark, scale)
        settle()
        capture(name)
    }

    // ---------------------------------------------------------------- 回顶

    @Test
    fun tappingHomeAgainScrollsToTheTop() {
        show(page(ACTS, SCROLL, GRID, FEED))
        settle()
        rule.onNodeWithTag(HomeTags.LIST).performScrollToIndex(5)
        rule.onNodeWithTag(HomeTags.CARD_PREFIX + "acts").assertIsNotDisplayed()
        assertTrue(top.tryEmit(Unit))
        settle()
        rule.onNodeWithTag(HomeTags.CARD_PREFIX + "acts").assertIsDisplayed()
    }

    @Test
    fun draggingMidwayStillLeavesTheNextTapWorking() {
        show(page(ACTS, SCROLL, GRID, FEED))
        settle()
        val list = rule.onNodeWithTag(HomeTags.LIST)
        list.performScrollToIndex(5)
        rule.mainClock.autoAdvance = false
        assertTrue(top.tryEmit(Unit))
        pass(FRAMES)
        list.performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(0f, -40f)) }
            up()
        }
        rule.mainClock.autoAdvance = true
        settle()
        rule.onNodeWithTag(HomeTags.CARD_PREFIX + "acts").assertIsNotDisplayed()
        assertTrue(top.tryEmit(Unit))
        settle()
        rule.onNodeWithTag(HomeTags.CARD_PREFIX + "acts").assertIsDisplayed()
    }

    @Test
    fun noLineWhenAnotherCardSitsBetweenOrTheFeedIsEmpty() {
        port.items = { section, _ -> HomeTestKit.items(0, if (section == "feed") 0 else 2, null) }
        show(page(GRID, FEED))
        settle()
        rule.onAllNodes(hasTestTag(HomeTags.DIVIDER_PREFIX + "feed")).assertCountEquals(0)
        port.items = { _, _ -> HomeTestKit.items(0, 2, null) }
        port.page = page(GRID, ACTS, FEED)
        rule.runOnUiThread { controller.refresh(controller.state.value.render) }
        settle()
        rule.onNodeWithTag(HomeTags.LIST).performScrollToNode(hasTestTag(HomeTags.CARD_PREFIX + "feed"))
        rule.onAllNodes(hasTestTag(HomeTags.DIVIDER_PREFIX + "feed")).assertCountEquals(0)
    }

    private fun capture(name: String) = rule.onNodeWithTag(HomeTags.LIST).captureRoboImage("src/test/snapshots/home-states/$name.png")

    private companion object {
        const val FRAMES = 64L
        const val ACTS =
            """{"id":"acts","type":"activity_entry","version":1,"props":{},"data_source":{"kind":"static","items":[""" +
                """{"title":"红包","subtitle":"每天都能领","action":{"route":"Help"}},""" +
                """{"title":"新手","subtitle":"三步拿返利","action":{"route":"Help"}}]}}"""
        const val SCROLL =
            """{"id":"scroll","type":"product_scroll","version":1,"props":{"title":"今日精选"},"data_source":{"kind":"product_pool"}}"""
        const val GRID =
            """{"id":"grid","type":"product_grid","version":1,"props":{"title":"超市百货","columns":2},"data_source":{"kind":"product_pool"}}"""
        const val FEED =
            """{"id":"feed","type":"feed_infinite","version":1,"data_source":{"kind":"union_material","platforms":["taobao"]}}"""
    }
}
