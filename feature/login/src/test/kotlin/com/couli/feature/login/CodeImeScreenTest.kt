package com.couli.feature.login

import android.app.Application
import android.view.inputmethod.InputConnection
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 输入法经 InputConnection 放进验证码框的内容（登录页、绑手机页）都按键入处理：一批里的几位、组字改写、删除照收，总长不超过六位；
 * 超出的整次不采用；一次填入正好六位的整体替换。登录页第六位到齐只提交一次。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class CodeImeScreenTest : CodeEntryHost() {
    /** 框里先有 [typed]、光标在 [at]，输入法做完 [edits] 后格子里应当是 [left]。 */
    private class Typing(
        val name: String,
        val typed: String,
        val at: Int,
        val left: String,
        val edits: InputConnection.() -> Unit,
    )

    private fun checkTyping(rows: List<Typing>) {
        val actual =
            rows.joinToString("\n") { row ->
                retype(row.typed)
                if (row.typed.isNotEmpty()) field().performTextInputSelection(TextRange(row.at))
                val keyboard = connection()
                "「${row.typed}」光标 ${row.at} ${row.name} → ${outcome { rule.runOnUiThread { row.edits(keyboard) } }}"
            }
        val expected = rows.joinToString("\n") { "「${it.typed}」光标 ${it.at} ${it.name} → ${result(it.left)}" }
        assertEquals(expected, actual)
    }

    /** 输入法把已有的「1」当作组字内容，依次改写成 [steps]；同一条连接，每一步都看结果。 */
    private fun checkComposingGrows(steps: List<String>) {
        retype("1")
        val keyboard = connection()
        rule.runOnUiThread { keyboard.setComposingRegion(0, 1) }
        val actual = steps.map { text -> outcome { rule.runOnUiThread { keyboard.setComposingText(text, 1) } } }
        assertEquals(steps.map(::result), actual)
        assertEquals("组字结束", result(steps.last()), outcome { rule.runOnUiThread { keyboard.finishComposingText() } })
    }

    @Test
    fun loginTakesEveryDigitOfOneBatch() {
        showLogin()
        checkTyping(BATCHES)
    }

    @Test
    fun loginTakesCommittedTextAsTyping() {
        showLogin()
        checkTyping(COMMITS)
    }

    @Test
    fun loginFollowsAComposingRewrite() {
        showLogin()
        checkComposingGrows(listOf("12", "123"))
        checkComposingGrows(listOf("123"))
        checkTyping(COMPOSING)
    }

    @Test
    fun bindTakesEveryDigitOfOneBatch() {
        showBind()
        checkTyping(BATCHES)
    }

    @Test
    fun bindTakesCommittedTextAsTyping() {
        showBind()
        checkTyping(COMMITS)
    }

    @Test
    fun bindFollowsAComposingRewrite() {
        showBind()
        checkComposingGrows(listOf("12", "123"))
        checkComposingGrows(listOf("123"))
        checkTyping(COMPOSING)
    }

    private companion object {
        fun commits(vararg texts: String): InputConnection.() -> Unit = { batch { texts.forEach { commitText(it, 1) } } }

        fun rewrites(
            start: Int,
            end: Int,
            text: String,
        ): InputConnection.() -> Unit =
            {
                setComposingRegion(start, end)
                setComposingText(text, 1)
                finishComposingText()
            }

        val BATCHES =
            listOf(
                Typing("一批 3、4", "12", 2, "1234", commits("3", "4")),
                Typing("一批 1、2、3", "", 0, "123", commits("1", "2", "3")),
                Typing("一批 9、9", "123", 1, "19923", commits("9", "9")),
                Typing("一批 5、6", "1234", 4, "123456", commits("5", "6")),
                Typing("一批 9、9", "1234", 2, "129934", commits("9", "9")),
                Typing("一批「5 」、6", "1234", 2, "125634", commits("5 ", "6")),
                Typing("一批六位", "", 0, "123456", commits("1", "2", "3", "4", "5", "6")),
                Typing("一批 6、7", "12345", 5, "12345", commits("6", "7")),
                Typing("一批退格再键入 9", "1234", 4, "1239") {
                    batch {
                        deleteSurroundingText(1, 0)
                        commitText("9", 1)
                    }
                },
                Typing("一批退格再键入 6、7", "12345", 5, "123467") {
                    batch {
                        deleteSurroundingText(1, 0)
                        commitText("6", 1)
                        commitText("7", 1)
                    }
                },
            )
        val COMMITS =
            listOf(
                Typing("提交 3", "12", 2, "123") { commitText("3", 1) },
                Typing("提交 34", "12", 2, "1234") { commitText("34", 1) },
                Typing("提交 56", "1234", 4, "123456") { commitText("56", 1) },
                Typing("提交 3456", "12", 2, "123456") { commitText("3456", 1) },
                Typing("提交 567", "1234", 4, "1234") { commitText("567", 1) },
                Typing("提交 1234567", "12", 2, "12") { commitText("1234567", 1) },
                Typing("填入 654321", "", 0, "654321") { commitText("654321", 1) },
                Typing("填入 654321", "12", 2, "654321") { commitText("654321", 1) },
                Typing("填入 654321", "12345", 3, "654321") { commitText("654321", 1) },
                Typing("先后提交「5 」、6", "1234", 2, "125634") {
                    commitText("5 ", 1)
                    commitText("6", 1)
                },
                Typing("先后提交「 」、5、6", "1234", 2, "125634") {
                    commitText(" ", 1)
                    commitText("5", 1)
                    commitText("6", 1)
                },
                Typing("选中 3 提交「3 」再提交 9", "1234", 2, "12394") {
                    setSelection(2, 3)
                    commitText("3 ", 1)
                    commitText("9", 1)
                },
                Typing("删一位", "1234", 4, "123") { deleteSurroundingText(1, 0) },
                Typing("删两位", "1234", 3, "14") { deleteSurroundingText(2, 0) },
            )
        val COMPOSING =
            listOf(
                Typing("组字 123 改成 1", "123", 3, "1", rewrites(0, 3, "1")),
                Typing("组字 23 改成 299", "1234", 3, "12994", rewrites(1, 3, "299")),
                Typing("组字 12345 改成 123456", "12345", 5, "123456", rewrites(0, 5, "123456")),
                Typing("组字 12345 改成 1234567", "12345", 5, "12345", rewrites(0, 5, "1234567")),
            )
    }
}
