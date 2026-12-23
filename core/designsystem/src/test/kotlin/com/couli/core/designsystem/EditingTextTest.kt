package com.couli.core.designsystem

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** 输入框与外部值的对账规则（纯逻辑）；画面与输入法行为见 [LateEchoInputTest]。 */
class EditingTextTest {
    private fun EditingText.typed(vararg texts: String) = texts.fold(this) { state, text -> state.edited(at(text)) }

    private fun at(
        text: String,
        cursor: Int = text.length,
    ) = TextFieldValue(text, TextRange(cursor))

    private fun state(
        text: String,
        cursor: Int = text.length,
    ) = EditingText(at(text, cursor))

    @Test
    fun sameExternalValueKeepsTheEditedText() {
        val state = state("1").typed("13")
        assertSame(state, state.observed("1", focused = true))
    }

    @Test
    fun echoesSettleTheAccountWithoutTouchingTheText() {
        val typed = state("").typed("1", "13", "138")
        val afterFirst = typed.observed("1", focused = true)
        assertEquals("138", afterFirst.content.text)
        assertEquals(listOf("13", "138"), afterFirst.pending.map { it.text })
        // 中间值被合并掉，直接收到最后一个
        val afterLast = typed.observed("138", focused = true)
        assertEquals(emptyList<SentText>(), afterLast.pending)
        assertEquals("138", afterLast.content.text)
    }

    @Test
    fun sameTextTypedTwiceIsMatchedInOrder() {
        val typed = state("").typed("1", "", "1")
        val first = typed.observed("1", focused = true)
        assertEquals(listOf("", "1"), first.pending.map { it.text })
        val second = first.observed("", focused = true)
        assertEquals("旧的空串不清掉新输入", "1", second.content.text)
        assertEquals(emptyList<SentText>(), second.observed("1", focused = true).pending)
    }

    @Test
    fun valueNobodyTypedReplacesTheTextAndForgetsPendingInput() {
        val cleared = state("13").typed("138", "1380").observed("", focused = true)
        assertEquals("", cleared.content.text)
        assertEquals(emptyList<SentText>(), cleared.pending)
    }

    @Test
    fun settlingFallsBackToTheExternalValue() {
        val refused = state("12").typed("12a").settled(focused = true)
        assertEquals("12", refused.content.text)
        val same = state("1").typed("", "1").settled(focused = true)
        assertEquals("1", same.content.text)
        assertEquals(emptyList<SentText>(), same.pending)
    }

    @Test
    fun cursorFollowsItsPlaceWhenTheTextIsReplaced() {
        fun cursorAfter(
            old: TextFieldValue,
            new: String,
            focused: Boolean = true,
        ) = EditingText(old).observed(new, focused).content.selection
        assertEquals("在末尾的仍在末尾", TextRange(4), cursorAfter(at("12"), "1234"))
        assertEquals("中间被去掉一个字", TextRange(2), cursorAfter(at("13a8", 3), "138"))
        assertEquals("尾部被截断", TextRange(3), cursorAfter(at("abxcd", 3), "abxc"))
        assertEquals("整段换掉放到末尾", TextRange(2), cursorAfter(at("138", 1), "99"))
        assertEquals("没有焦点时不动", TextRange(0), cursorAfter(at("", 0), "很长的一段", focused = false))
        assertEquals("没有焦点也不越界", TextRange(1), cursorAfter(at("138"), "9", focused = false))
    }

    @Test
    fun filteredInputShowsAtOnceAndKeepsTheCursorPlace() {
        val digits = { text: String -> text.filter(Char::isDigit) }
        val changed = state("138", 1).edited(at("1a2b38", 4), digits)
        assertEquals("1238", changed.content.text)
        assertEquals(TextRange(2), changed.content.selection)
        assertEquals(listOf("1238"), changed.pending.map { it.text })
        val ignored = state("138").edited(at("138x"), digits)
        assertEquals("138", ignored.content.text)
        assertEquals("没有变化就不等回写", emptyList<SentText>(), ignored.pending)
    }
}
