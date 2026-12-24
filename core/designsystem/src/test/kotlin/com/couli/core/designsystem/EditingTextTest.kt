package com.couli.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** 输入框与外部值的对账规则（纯逻辑）；画面与输入法行为见 [LateEchoInputTest]。 */
class EditingTextTest {
    private fun EditingText.typed(vararg texts: String) = texts.fold(this) { state, text -> state.edited(text) }

    @Test
    fun sameExternalValueKeepsTheEditedText() {
        val state = EditingText("1").typed("13")
        assertSame(state, state.observed("1"))
    }

    @Test
    fun echoesSettleTheAccountWithoutTouchingTheText() {
        val typed = EditingText("").typed("1", "13", "138")
        val afterFirst = typed.observed("1")
        assertEquals("138", afterFirst.text)
        assertEquals(listOf("13", "138"), afterFirst.pending.map { it.text })
        // 中间值被合并掉，直接收到最后一个
        val afterLast = typed.observed("138")
        assertEquals(emptyList<SentText>(), afterLast.pending)
        assertEquals("138", afterLast.text)
    }

    @Test
    fun sameTextTypedTwiceIsMatchedInOrder() {
        val typed = EditingText("").typed("1", "", "1")
        val first = typed.observed("1")
        assertEquals(listOf("", "1"), first.pending.map { it.text })
        val second = first.observed("")
        assertEquals("旧的空串不清掉新输入", "1", second.text)
        assertEquals(emptyList<SentText>(), second.observed("1").pending)
    }

    @Test
    fun valueNobodyTypedReplacesTheTextAndForgetsPendingInput() {
        val cleared = EditingText("13").typed("138", "1380").observed("")
        assertEquals("", cleared.text)
        assertEquals(emptyList<SentText>(), cleared.pending)
    }

    @Test
    fun settlingFallsBackToTheExternalValue() {
        assertEquals("12", EditingText("12").typed("12a").settled().text)
        val same = EditingText("1").typed("", "1").settled()
        assertEquals("1", same.text)
        assertEquals(emptyList<SentText>(), same.pending)
    }

    @Test
    fun unchangedTextIsNotWaitedFor() {
        val state = EditingText("138")
        assertSame(state, state.edited("138"))
    }
}
