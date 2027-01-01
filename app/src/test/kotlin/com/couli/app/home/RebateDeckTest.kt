package com.couli.app.home

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.DeckSurface
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 首页卡组：几张都能排、到期就撤、记得停在哪一张。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RebateDeckTest {
    @get:Rule val rule = createComposeRule()
    private val opened = mutableListOf<String>()
    private val memory = DeckMemory()
    private var cards by mutableStateOf(emptyList<DeckCard>())
    private var shown by mutableStateOf(true)
    private var now = 100L

    private fun card(
        id: String,
        endsAt: Long? = null,
        startsAt: Long? = null,
    ) = DeckCard(id, "标题 $id", "说明", "去看看", DeckSurface.GUIDE, startsAt = startsAt, endsAt = endsAt) { opened += id }

    private fun show(vararg list: DeckCard) {
        cards = list.toList()
        rule.setContent {
            CouliTheme {
                Box(Modifier.fillMaxWidth().testTag("host")) {
                    if (shown) RebateDeck(cards, memory = memory, now = { now })
                }
            }
        }
        rule.waitForIdle()
    }

    private fun dots() = rule.onAllNodes(hasContentDescription("第 ", substring = true))

    @Test fun anEmptyDeckTakesNoSpace() {
        show()
        rule.onNodeWithTag("host").assertHeightIsEqualTo(0.dp)
    }

    @Test fun oneCardHasNoDotsAndOpens() {
        show(card("a"))
        dots().assertCountEquals(0)
        rule.onNodeWithTag("rebate.card.0").performClick()
        assertEquals(listOf("a"), opened)
    }

    @Test fun fiveCardsAreAllReachable() {
        show(*(1..5).map { card("c$it") }.toTypedArray())
        dots().assertCountEquals(5)
        rule.onNodeWithContentDescription(RebateCopy.cardIndex(5, 5)).performClick().assertIsSelected()
        rule.onNodeWithTag("rebate.card.4").assertIsDisplayed().performClick()
        assertEquals(listOf("c5"), opened)
        assertEquals("c5", memory.cardId)
    }

    @Test fun cardsOutsideTheirDatesAreLeftOut() {
        show(card("early", startsAt = 101), card("over", endsAt = 100), card("on", startsAt = 100, endsAt = 101))
        rule.onNodeWithText("标题 on").assertIsDisplayed()
        dots().assertCountEquals(0)
        // 停在页面上时到期：点了不打开，那张卡撤下
        now = 101
        rule.onNodeWithTag("rebate.card.0").performClick()
        assertEquals(emptyList<String>(), opened)
        rule.onNodeWithText("标题 early").assertIsDisplayed()
        rule.onNodeWithText("标题 on").assertDoesNotExist()
    }

    @Test fun comingBackStaysOnTheSameCardUntilItIsGone() {
        show(card("a"), card("b"), card("c"))
        rule.onNodeWithContentDescription(RebateCopy.cardIndex(2, 3)).performClick()
        rule.runOnIdle { shown = false }
        rule.runOnIdle { shown = true }
        rule.onNodeWithText("标题 b").assertIsDisplayed()
        // 前面插进一张：还是看的那张
        rule.runOnIdle { cards = listOf(card("new")) + cards }
        rule.onNodeWithText("标题 b").assertIsDisplayed()
        rule.runOnIdle { cards = cards.filter { it.id != "b" } }
        rule.onNodeWithText("标题 new").assertIsDisplayed()
    }
}
