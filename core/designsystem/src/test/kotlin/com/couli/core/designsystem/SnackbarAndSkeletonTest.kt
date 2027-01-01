package com.couli.core.designsystem

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 底部轻提示（android.md §1「轻提示」、V-2）与顶部标签的停用。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class SnackbarTest {
    @get:Rule val rule = createComposeRule()

    /** 同一句连出两次会再播报一次。 */
    @Test
    fun theSameSentenceIsSpokenAgain() {
        val spoken = mutableListOf<String>()
        var shown by mutableIntStateOf(0)
        rule.setContent {
            CompositionLocalProvider(LocalCouliAnnouncer provides CouliAnnouncer { spoken += it }) {
                CouliTheme { CouliSnackbar(message = "已取消购买", announcementId = shown) }
            }
        }
        rule.waitForIdle()
        shown++
        rule.waitForIdle()
        assertEquals(listOf("已取消购买", "已取消购买"), spoken)
    }

    @Test
    fun itStaysAboveTheBottomBarAndLeavesThePageClickable() = overBottomBar("light", dark = false)

    @Test
    fun itStaysAboveTheBottomBarInTheDark() = overBottomBar("dark", dark = true)

    @Test
    @Config(fontScale = 2f)
    fun itStaysAboveTheBottomBarAtLargeFont() = overBottomBar("font200", dark = false)

    private fun overBottomBar(
        name: String,
        dark: Boolean,
    ) {
        var searches = 0
        var pageClicks = 0
        val anchor = SnackbarAnchor()
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(200.dp)
                            .clickable { pageClicks++ }
                            .testTag("page"),
                    )
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(76.dp)
                            .background(CouliColors.brandSubtle)
                            .testTag("bar")
                            .snackbarAnchor(anchor),
                    )
                }
                CouliSnackbarHost(anchor = anchor) {
                    CouliSnackbar(
                        message = "商品已下架",
                        icon = CouliIcons.alert,
                        iconTint = CouliColors.statusWarningText,
                        action = StateAction("搜相似商品") { searches++ },
                        modifier = Modifier.testTag("snackbar"),
                    )
                }
            }
        }
        val snackbar = rule.onNodeWithTag("snackbar").fetchSemanticsNode()
        val density = snackbar.layoutInfo.density.density
        val gap =
            rule
                .onNodeWithTag("bar")
                .fetchSemanticsNode()
                .boundsInRoot.top - snackbar.boundsInRoot.bottom
        assertEquals("与底栏隔 12", 12 * density, gap, density)
        rule.onNodeWithTag("page").performClick()
        rule.onNodeWithText("搜相似商品").performClick()
        assertEquals("页面与提示里的操作都点得到", 1 to 1, pageClicks to searches)
        rule.onRoot().captureRoboImage("src/test/snapshots/Snackbar_$name.png")
    }

    /** 底栏上移（键盘弹出）、复原、消失：提示跟着走，底栏没了就回到页面底部。 */
    @Test
    fun itFollowsTheBarAndDropsBackWhenTheBarGoes() {
        val anchor = SnackbarAnchor()
        var lift by mutableStateOf(0.dp)
        var bar by mutableStateOf(true)
        rule.setContent {
            CouliTheme {
                Box(Modifier.fillMaxSize()) {
                    if (bar) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = lift)
                                .fillMaxWidth()
                                .height(76.dp)
                                .snackbarAnchor(anchor),
                        )
                    }
                }
                CouliSnackbarHost(anchor = anchor) { CouliSnackbar("商品已下架", Modifier.testTag("snackbar")) }
            }
        }

        fun bottom(): Float {
            val node = rule.onNodeWithTag("snackbar").fetchSemanticsNode()
            return node.boundsInRoot.bottom / node.layoutInfo.density.density
        }
        val resting = bottom()
        lift = 300.dp
        rule.waitForIdle()
        assertEquals("跟着底栏上移", resting - 300, bottom(), 1f)
        lift = 0.dp
        rule.waitForIdle()
        assertEquals("键盘收起后复原", resting, bottom(), 1f)
        bar = false
        rule.waitForIdle()
        assertEquals("底栏没了回到页面底部", resting + 76, bottom(), 1f)
    }

    /** 大字号折成多行时整段都在提示里，上下留白一样。 */
    @Test
    @Config(fontScale = 2f)
    fun aWrappedSentenceFitsWithEvenInsets() {
        val sentence = "这个淘宝账号暂时无法绑定到当前账号，本次购买无法获得返利"
        rule.setContent { CouliTheme { CouliSnackbar(sentence, Modifier.testTag("snackbar")) } }
        val box = rule.onNodeWithTag("snackbar").fetchSemanticsNode()
        val text = rule.onNodeWithText(sentence, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val density = box.layoutInfo.density.density
        assertEquals("上留 14", 14 * density, text.top - box.boundsInRoot.top, density)
        assertEquals("下留 14", 14 * density, box.boundsInRoot.bottom - text.bottom, density)
    }

    @Test
    fun disabledTabsKeepTheSelectionButCannotSwitch() {
        var enabled by mutableStateOf(false)
        var picked = -1
        rule.setContent {
            CouliTheme { TopTabs(listOf(TopTabItem("淘宝"), TopTabItem("京东")), 0, { picked = it }, enabled = enabled) }
        }
        rule.onNodeWithText("淘宝").assertIsSelected().assertIsNotEnabled()
        rule.onNodeWithText("京东").performClick()
        assertEquals(-1, picked)
        enabled = true
        rule.onNodeWithText("京东").assertIsEnabled().performClick()
        assertEquals(1, picked)
    }
}

/** 骨架：超过 300ms 才露面、露面后至少留 300ms；微光按系统动画开关播放。 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class SkeletonTimingTest {
    private class Motion : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    private val motion = Motion()

    @get:Rule val rule = createComposeRule(motion)

    private var loading by mutableStateOf(false)
    private var visible = false

    private fun start() {
        rule.mainClock.autoAdvance = false
        rule.setContent { visible = rememberSkeletonVisible(loading) }
        rule.mainClock.advanceTimeByFrame()
        load(true)
    }

    private fun load(value: Boolean) {
        rule.runOnIdle { loading = value }
        settle()
    }

    /** 主时钟手动推进时，状态写入要先送达，再给一帧重组。 */
    private fun settle() {
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    /** 逐帧推进 [millis]，返回这段时间里骨架有没有露过面。 */
    private fun seenWithin(millis: Long): Boolean {
        var seen = visible
        repeat((millis / FRAME).toInt()) {
            settle()
            seen = seen || visible
        }
        return seen
    }

    @Test
    fun aQuickAnswerNeverFlashesTheSkeleton() {
        start()
        assertTrue("100ms 内没有骨架", !seenWithin(100))
        load(false)
        assertTrue("回来以后也不补出", !seenWithin(1_000))
    }

    @Test
    fun onceShownItStaysForAWhile() {
        start()
        assertTrue("超过 300ms 露面", seenWithin(400))
        load(false)
        seenWithin(100)
        assertTrue("刚露面就回来了：先留着", visible)
        seenWithin(400)
        assertTrue("留够以后让出位置", !visible)
        load(true)
        assertTrue("下一次加载重新计时", !seenWithin(200))
        assertTrue(seenWithin(300))
    }

    @Test
    fun theGlowMovesOnlyWhileSystemAnimationsAreOn() {
        rule.mainClock.autoAdvance = false
        rule.setContent { CouliTheme { Skeleton(Modifier.width(200.dp).size(200.dp, 20.dp).testTag("skeleton")) } }
        rule.mainClock.advanceTimeByFrame()
        val still = pixels()
        rule.mainClock.advanceTimeBy(400)
        assertEquals("开头一段是静态底色", still, pixels())
        rule.mainClock.advanceTimeBy(700)
        assertNotEquals("随后有光带扫过", still, pixels())
        rule.runOnIdle { motion.scaleFactor = 0f }
        settle()
        rule.mainClock.advanceTimeBy(100)
        assertEquals("关掉系统动画立即回到静态", still, pixels())
        rule.mainClock.advanceTimeBy(1_100)
        assertEquals("一直不动", still, pixels())
    }

    /** Robolectric 里 captureToImage 给空白图，用 View.draw 取像素（与 [FuNavBarTabBarTest] 同一做法）。 */
    private fun pixels(): List<Int> {
        val node = rule.onNodeWithTag("skeleton").fetchSemanticsNode()
        val view = (node.root as ViewRootForTest).view
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        val box = node.boundsInRoot
        return (box.left.toInt() until box.right.toInt()).map { bitmap.getPixel(it, box.center.y.toInt()) }
    }

    private companion object {
        const val FRAME = 16L
    }
}
