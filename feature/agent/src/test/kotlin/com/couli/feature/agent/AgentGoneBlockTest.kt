package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.agent.AgentController
import com.couli.core.agent.AgentProductView
import com.couli.core.designsystem.CouliAnnouncer
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.designsystem.LocalProductImageLoader
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 点购买时买不了、追加在对话末尾的一条（BR-PRICE-14）怎么显示、滚到哪；以及已经在本页时再点一次底栏 AI 回到最上面。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentGoneBlockTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val kit = AgentUiKit()
    private val again = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val announced = mutableListOf<String>()

    private fun show(
        c: AgentController,
        reader: Boolean = false,
    ) {
        val ui = kit.ui(reader = reader, scrollToTop = again)
        composeRule.setContent {
            CompositionLocalProvider(
                LocalProductImageLoader provides AgentUiKit.images,
                LocalCouliAnnouncer provides CouliAnnouncer { announced += it },
            ) {
                CouliTheme { key(c.serial) { AgentScreen(c, ui) } }
            }
        }
        idle()
    }

    private fun idle() =
        repeat(ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
        }

    /** 两轮找货，长到要滚动。 */
    private fun talk(): AgentController =
        kit.controller().also { c ->
            kit.play(c, "normal", text = FIRST)
            kit.play(c, "normal", text = "再便宜点")
        }

    private fun AgentController.product(turn: Int = 0): AgentProductView =
        snapshot.value.turns[turn]
            .cards
            .first()
            .products
            .first()

    private fun refuse(
        c: AgentController,
        code: Int = 30141,
    ) {
        val view = c.product()
        composeRule.runOnIdle { assertTrue(c.cannotBuy(checkNotNull(view.buy).ref, view.json, code)) }
        idle()
    }

    private fun swipeUpwards() {
        repeat(SWIPES) { composeRule.onNodeWithTag(AgentTags.LIST).performTouchInput { swipeDown() } }
        idle()
    }

    private fun count(tag: String): Int = composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun inGone(text: String) =
        composeRule.onNode(textMatcher(text, substring = true) and hasAnyAncestor(hasTestTag(AgentTags.GONE)), useUnmergedTree = true)

    @Test
    fun theLineComesIntoViewEvenWhenReadingEarlierMessages() {
        val c = talk()
        show(c)
        swipeUpwards()
        assertEquals("先翻到上面", 0, count(AgentTags.GONE))
        refuse(c)
        composeRule.onNodeWithTag(AgentTags.GONE).assertIsDisplayed()
        inGone("商品已下架").assertIsDisplayed()
        inGone("演示纯牛奶").assertIsDisplayed()
        composeRule.onNodeWithTag(AgentTags.GONE_SEARCH).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(AgentTags.GONE_REFRESH).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        // 再翻上去点同一件：不多出一条，还是把它带到眼前
        swipeUpwards()
        assertEquals(0, count(AgentTags.GONE))
        refuse(c)
        composeRule.onNodeWithTag(AgentTags.GONE).assertIsDisplayed()
    }

    @Test
    fun theButtonsSearchOrAskForAnotherBatch() {
        val c = talk()
        show(c)
        refuse(c)
        composeRule.onNodeWithTag(AgentTags.GONE_SEARCH).performClick()
        assertEquals(c.product().json, kit.searches.single())
        composeRule.onNodeWithTag(AgentTags.GONE_REFRESH).assertIsEnabled().performClick()
        idle()
        assertEquals(
            "换一批",
            c.snapshot.value.turns
                .last()
                .userText,
        )
    }

    /** 正在回复时不能再发消息，去搜索不受影响。 */
    @Test
    fun anotherBatchWaitsWhileAReplyIsComing() {
        val c = kit.controller()
        kit.play(c, "normal", text = FIRST)
        show(c)
        composeRule.runOnIdle { kit.play(c, "normal", text = "再便宜点", upTo = 2, end = false) }
        refuse(c)
        composeRule.onNodeWithTag(AgentTags.GONE_REFRESH).assertIsNotEnabled()
        composeRule.onNodeWithTag(AgentTags.GONE_SEARCH).assertIsEnabled()
    }

    @Test
    fun aScreenReaderHearsTheReasonAndTheProductEachTimeItIsTapped() {
        val c = talk()
        show(c, reader = true)

        fun heard() = announced.count { "商品已下架" in it && "演示纯牛奶" in it }
        refuse(c)
        assertEquals("$announced", 1, heard())
        refuse(c)
        assertEquals("$announced", 2, heard())
    }

    @Test
    fun tappingTheTabAgainGoesToTheFirstMessageAndKeepsTheDraft() {
        val c = talk()
        show(c)
        composeRule.onNodeWithTag(AgentTags.INPUT).performTextInput("还没发的话")
        idle()
        assertEquals("打开时在末尾", 0, firstMessages())
        composeRule.runOnIdle { again.tryEmit(Unit) }
        idle()
        composeRule.onNode(textMatcher(FIRST)).assertIsDisplayed()
        composeRule.onNode(hasTestTag(AgentTags.INPUT) and textMatcher("还没发的话")).assertExists()
        // 之后的新内容不把页面拉回末尾
        composeRule.runOnIdle { kit.play(c, "normal", text = "只看京东") }
        idle()
        composeRule.onNode(textMatcher(FIRST)).assertIsDisplayed()
    }

    private fun firstMessages(): Int = composeRule.onAllNodes(textMatcher(FIRST)).fetchSemanticsNodes().size

    private companion object {
        const val ROUNDS = 4
        const val SWIPES = 8
        const val FIRST = "帮我找纯牛奶"
    }
}
