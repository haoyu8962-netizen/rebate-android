package com.couli.core.home

import com.couli.generated.DefaultTexts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** 首页失败提示里的编号（BR-TEXT-12）：句子可以由后台改，没有编号时不能露出占位。 */
class HomeErrorsTest {
    @After
    fun tearDown() = DefaultTexts.deliver(null)

    private fun deliver(sentence: String) = DefaultTexts.deliver(DefaultTexts.Delivered { key, _ -> sentence.takeIf { key == SENTENCE } })

    @Test
    fun withoutATraceThePlaceholderIsRemovedHoweverItIsWritten() {
        deliver("AI 正忙（{trace6}）")
        assertEquals("AI 正忙", HomeErrors.message(SENTENCE, null))
        deliver("AI 正忙，编号{trace6}")
        assertEquals("AI 正忙，编号", HomeErrors.message(SENTENCE, ""))
    }

    @Test
    fun theTraceIsFilledWhereTheSentencePutsItAndAddedOtherwise() {
        deliver("编号 {trace6}：AI 正忙")
        assertEquals("编号 ABC123：AI 正忙", HomeErrors.message(SENTENCE, "trace-test-ABC123"))
        deliver("AI 正忙")
        assertEquals("AI 正忙（ABC123）", HomeErrors.message(SENTENCE, "trace-test-ABC123"))
    }

    private companion object {
        /** 包内没有不带编号的备用句，所以会用到改过的这一句。 */
        const val SENTENCE = "error.50302"
    }
}
