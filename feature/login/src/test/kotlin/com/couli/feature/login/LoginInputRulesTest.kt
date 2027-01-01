package com.couli.feature.login

import com.couli.generated.DefaultTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 登录输入与等待文字的纯规则：号码填满没有、验证码格收下什么、剩余等待怎么写。 */
class LoginInputRulesTest {
    @Test
    fun aPhoneIsFilledByElevenDigitsWhateverTheNumberRange() {
        listOf("13800138000", "138 0013-8000", "+86 138 0013 8000", "008613800138000", "8613800138000", "12000000000").forEach {
            assertTrue(it, PhoneNumber.isFilled(it))
        }
        listOf("", "1380013800", "138001380001", "138a00138000", "+861380013800").forEach {
            assertFalse(it, PhoneNumber.isFilled(it))
        }
        assertFalse("填满不等于合法", PhoneNumber.normalize("12000000000").valid)
    }

    @Test
    fun codeEditsTakeTypedDigitsThatFitAndReplaceEverythingWithAWholeCode() {
        // 原内容、输入框给出的完整内容、格子里应留下的
        val rows =
            listOf(
                Triple("", "1", "1"),
                Triple("12345", "123456", "123456"),
                Triple("123456", "12345", "12345"),
                Triple("1234", "12934", "12934"),
                Triple("1234", "134", "134"),
                Triple("1234", "", ""),
                // 选中两位再键入一位
                Triple("1234", "194", "194"),
                Triple("", "123456", "123456"),
                Triple("", "验证码 123456", "123456"),
                Triple("", "123 456", "123456"),
                // 已有一部分再一次填入完整的 6 位：换掉原来的
                Triple("12", "12345678", "345678"),
                Triple("12", "12验证码 654321", "654321"),
                Triple("12", "65432112", "654321"),
                Triple("123456", "123456654321", "654321"),
                Triple("123456", "654321", "654321"),
                Triple("1234", "1265432134", "654321"),
                // 选中中间两位填入完整的 6 位
                Triple("1234", "16543214", "654321"),
                // 一次放进来两到五位：按键入照收
                Triple("12", "123456", "123456"),
                Triple("", "1234", "1234"),
                Triple("12", "12 34", "1234"),
                Triple("1234", "129934", "129934"),
                Triple("1234", "1884", "1884"),
                // 放不下的整次不采用，不截取
                Triple("", "12345678", ""),
                Triple("12", "1212345678", "12"),
                Triple("1234", "1234567", "1234"),
                Triple("123456", "1234567", "123456"),
            )
        val expected = rows.joinToString("\n") { (current, raw, left) -> "「$current」→「$raw」留下「$left」" }
        val actual = rows.joinToString("\n") { (current, raw, _) -> "「$current」→「$raw」留下「${CodeInput.sanitize(current, raw)}」" }
        assertEquals(expected, actual)
    }

    @Test
    fun waitingTimeUsesSecondsThenMinutesThenHoursRoundedUp() {
        val expected =
            mapOf(
                1 to "1 秒后",
                40 to "40 秒后",
                60 to "60 秒后",
                61 to "2 分钟后",
                90 to "2 分钟后",
                120 to "2 分钟后",
                3_599 to "60 分钟后",
                3_600 to "1 小时后",
                3_700 to "2 小时后",
                86_400 to "24 小时后",
            )
        expected.forEach { (seconds, wait) ->
            assertEquals("${wait}可获取验证码", WaitLabel.of(WaitLabel.GET_CODE, seconds).text(Dictionary))
            assertEquals("${wait}可重新获取", WaitLabel.of(WaitLabel.RESEND, seconds).text(Dictionary))
        }
    }

    /** 契约字典原文：少一个键就取不到字，测试会报出来。 */
    private object Dictionary : LoginTexts {
        override fun text(key: String): String = checkNotNull(DefaultTexts.text(key)) { "契约没有 $key" }

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String = vars.entries.fold(text(key)) { value, (name, replacement) -> value.replace("{$name}", replacement) }
    }
}
