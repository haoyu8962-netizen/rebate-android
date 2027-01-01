package com.couli.app.home

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.shell.HOME_SEARCH_ENTRY_TAG
import com.couli.app.shell.ShellDraftTexts
import com.couli.app.shell.inAppRequest
import com.couli.core.clipboard.ClipboardUi
import com.couli.core.home.HomeLevel
import com.couli.feature.home.HomeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 首页列表与分享提示条：新的一条分享提示出现时列表回到顶部，提示条整条看得见；同一条提示只带一次，提示消失时列表不动。
 * 真实外壳、首页列表与剪贴板接线，只替换网络和系统剪贴板；屏幕高度取普通手机，首页有好几屏长。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeSharePromptScrollTest {
    @get:Rule
    val rule = createComposeRule()
    private val restoration by lazy { StateRestorationTester(rule) }

    /** 界面经 [restoration] 装入，才能模拟旋转屏幕引起的重建。 */
    private val host by lazy {
        HomeVisualTestHost(
            object : ComposeContentTestRule by rule {
                override fun setContent(composable: @Composable () -> Unit) = restoration.setContent(composable)
            },
        )
    }

    @After
    fun close() = host.close()

    // ---------------------------------------------------------------- 新的一条提示：看得见

    @Test
    fun aShareReceivedWhileScrolledDownIsOfferedInView() {
        host.launch()
        scrollToEnd()
        share(LINK)
        assertPromptInView()
        assertEquals("只是让人看见，没有替用户确认", 0, parses())
        assertEquals("不读剪贴板", 0, host.system.reads)
    }

    /** 首页滚到下面以后去了别的 Tab，再从购物 App 分享进来。 */
    @Test
    fun aShareReceivedOnAnotherTabIsOfferedInView() {
        host.launch()
        scrollToEnd()
        openOrders()
        share(LINK)
        assertPromptInView()
    }

    /** 首页滚到下面以后打开了子页面，再从购物 App 分享进来。 */
    @Test
    fun aShareReceivedOnAnInnerPageIsOfferedInView() {
        host.launch()
        scrollToEnd()
        rule.runOnUiThread { host.routing.router.open(inAppRequest("Help")) }
        host.idle()
        rule.onNodeWithTag(HOME_SEARCH_ENTRY_TAG).assertDoesNotExist()
        share(LINK)
        assertPromptInView()
    }

    /** 看过一条、又往下滚了，再分享一次（哪怕是同一件商品）是新的一条。 */
    @Test
    fun everyNewShareIsOfferedInView() {
        host.launch()
        share(LINK)
        assertPromptInView()
        val seen = mutableSetOf(promptId())
        listOf("https://e.tb.cn/h.Other1", "https://e.tb.cn/h.Other1").forEach { link ->
            scrollToEnd()
            share(link)
            assertTrue("新的一条提示", seen.add(promptId()))
            assertPromptInView()
        }
    }

    @Test
    fun aGuestWithLargeTextSeesTheShareToo() {
        host.launch(level = HomeLevel.GUEST, fontScale = 2f)
        scrollToEnd()
        share(LINK)
        assertPromptInView()
    }

    // ---------------------------------------------------------------- 同一条提示：不再带回顶部

    @Test
    fun rotatingKeepsThePlaceWhileTheSamePromptIsWaiting() {
        host.launch()
        share(LINK)
        val id = promptId()
        val place = scrollToEnd()
        repeat(2) {
            restoration.emulateSavedInstanceStateRestore()
            host.idle()
            assertEquals("前提：还是同一条提示", id, promptId())
            assertPlace(place)
        }
    }

    @Test
    fun updatesOnTheHomePageKeepThePlaceWhileTheSamePromptIsWaiting() {
        host.launch()
        share(LINK)
        val id = promptId()
        val place = scrollToEnd()
        listOf("on", "maintenance").forEach { status ->
            rule.runOnUiThread {
                host.clipboard.purchaseStatus = { status }
                host.clipboard.onPurchaseStatusChanged()
            }
            host.idle()
            assertEquals("前提：还是同一条提示", id, promptId())
            assertPlace(place)
        }
    }

    @Test
    fun comingBackFromAnotherTabKeepsThePlace() {
        host.launch()
        share(LINK)
        val place = scrollToEnd()
        openOrders()
        rule.onNodeWithText(ShellDraftTexts.TAB_HOME).performClick()
        host.idle()
        assertPlace(place)
    }

    // ---------------------------------------------------------------- 提示消失：列表不动

    /** 提示还没点、人已经滚到下面，切出去再回来：提示这一轮已经作废，列表还在刚才的位置。 */
    @Test
    fun thePlaceIsKeptWhenThePromptGoesAway() {
        host.launch()
        share(LINK)
        val place = scrollToEnd()
        rule.runOnUiThread { host.clipboard.onBackground() }
        host.idle()
        assertNull("前提：提示已经没有了", host.clipboard.prompt.value)
        assertPlace(place)
        rule.runOnUiThread { host.clipboard.onForeground(cold = false, hasFocus = true) }
        host.idle()
        assertPlace(place)
    }

    // ---------------------------------------------------------------- 操作与断言

    /** 滚到首页最底（口径说明那一段），返回它此刻在屏幕上的位置。 */
    private fun scrollToEnd(): Float {
        rule.onNodeWithTag(HomeTags.LIST).performScrollToNode(hasTestTag(HomeTags.DISCLAIMER))
        host.idle()
        rule.onNodeWithTag(ClipboardUi.PROMPT_ACTION).assertIsScrolledAway()
        rule.onNodeWithTag("rebate.card.0").assertIsScrolledAway()
        return endTop()
    }

    private fun endTop(): Float {
        val end = rule.onNodeWithTag(HomeTags.DISCLAIMER)
        end.assertIsDisplayed()
        return end.fetchSemanticsNode().positionInRoot.y
    }

    private fun assertPlace(expected: Float) {
        assertEquals("列表停在用户滚到的位置", expected, endTop(), 1f)
        rule.onNodeWithTag(ClipboardUi.PROMPT_ACTION).assertIsScrolledAway()
    }

    private fun SemanticsNodeInteraction.assertIsScrolledAway() = assertFalse("此刻不在屏幕上", isDisplayed())

    /** 提示条的说明、【查返利】和关闭都完整露出，没有被搜索行或屏幕边缘截掉。 */
    private fun assertPromptInView() {
        host.idle()
        rule.onNodeWithTag(HOME_SEARCH_ENTRY_TAG).assertIsDisplayed()
        assertTrue("提示来自分享", checkNotNull(host.clipboard.prompt.value).share)
        listOf(ClipboardUi.PROMPT_BAR, ClipboardUi.PROMPT_ACTION, ClipboardUi.PROMPT_CLOSE).forEach { tag ->
            val node = rule.onNodeWithTag(tag)
            node.assertIsDisplayed()
            val shown = node.fetchSemanticsNode()
            assertNotEquals("$tag 有高度", 0, shown.size.height)
            assertEquals("$tag 完整露出", shown.size.height.toFloat(), shown.boundsInRoot.height, 1f)
        }
    }

    private fun promptId(): Long = checkNotNull(host.clipboard.prompt.value).id

    private fun openOrders() {
        rule.runOnUiThread { host.routing.router.open(inAppRequest("OrderList")) }
        host.idle()
        rule.onNodeWithTag(HOME_SEARCH_ENTRY_TAG).assertDoesNotExist()
    }

    /** 从购物 App 分享进来：凑狸在后台时收到，随后回到前台。 */
    private fun share(text: String) {
        rule.runOnUiThread {
            host.clipboard.onBackground()
            assertTrue(host.clipboard.receiveShare("text/plain", text))
            host.clipboard.onForeground(cold = false, hasFocus = true)
        }
        host.idle()
    }

    private fun parses() = host.api.calls.count { it.operationId == "parseInput" }
}
