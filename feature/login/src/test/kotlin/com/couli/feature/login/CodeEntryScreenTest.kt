@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.couli.feature.login

import android.app.Application
import androidx.compose.ui.autofill.FillableData
import androidx.compose.ui.autofill.createFromText
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 登录页与绑手机页的验证码输入（真实页面 + 真实输入框）：不经剪贴板一次放进来的两到五位按键入照收，总长超过六位的整次不采用，
 * 正好六位的整体替换；逐位键入、退格、选中后键入一位、系统自动填充照常。剪贴板粘贴见 [CodePasteScreenTest]，输入法连接见 [CodeImeScreenTest]。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class CodeEntryScreenTest : CodeEntryHost() {
    private fun type(text: String) = field().performTextInput(text)

    // ---- 登录页

    @Test
    fun loginTakesSeveralTypedDigitsAtOnceWhenTheyFit() {
        showLogin()
        check(SEVERAL + TOO_LONG, ::type)
    }

    @Test
    fun loginReplacesEverythingWithASixDigitCodeEnteredAtOnceAndSubmitsIt() {
        showLogin()
        check(WHOLE, ::type)
    }

    /** 放进来的内容与原来的几位碰巧有重合时，仍按放进来的那一段算。 */
    @Test
    fun loginJudgesTheEnteredTextItselfWhenItOverlapsTheOldDigits() {
        showLogin()
        check(OVERLAPPING_WHOLE + OVERLAPPING_SHORT, ::type)
    }

    @Test
    fun loginIgnoresAShortPasteFromTheClipboard() {
        showLogin()
        copy("3456")
        retype("12")
        assertEquals("格子「12」", outcome { field().performSemanticsAction(SemanticsActions.PasteText) })
    }

    @Test
    fun loginTypingDeletingAndTheSixthDigitWorkAsUsual() {
        showLogin()
        checkSingleEdits()
        retype("12345")
        assertEquals("提交 [123456]", outcome { field().performTextInput("6") })
    }

    @Test
    fun loginSubmitsAnAutofilledCodeWhateverWasTyped() {
        showLogin()
        listOf("" to "123456", "12" to "123456", "1234" to "654321").forEach { (typed, filled) ->
            retype(typed)
            assertEquals("「$typed」自动填充 $filled", "提交 [$filled]", outcome { autofill(filled) })
        }
    }

    // ---- 绑手机页

    @Test
    fun bindTakesSeveralTypedDigitsAtOnceWhenTheyFit() {
        showBind()
        check(SEVERAL + OVERLAPPING_SHORT, ::type)
    }

    @Test
    fun bindReplacesEverythingWithASixDigitCodeEnteredAtOnceAndIgnoresALongerOne() {
        showBind()
        check(WHOLE + OVERLAPPING_WHOLE, ::type)
        check(TOO_LONG, ::type)
    }

    @Test
    fun bindTypingDeletingAndAutofillWorkAsUsual() {
        showBind()
        checkSingleEdits()
        listOf("" to "123456", "12" to "123456", "1234" to "654321").forEach { (typed, filled) ->
            retype(typed)
            assertEquals("「$typed」自动填充 $filled", "格子「$filled」", outcome { autofill(filled) })
        }
    }

    private fun checkSingleEdits() {
        check(listOf(Entry("1234", 2, 2, "9", "12934"), Entry("1234", 1, 3, "9", "194"), Entry("1234", 0, 4, "9", "9")), ::type)
        listOf(TextRange(4) to "123", TextRange(2) to "134", TextRange(1, 3) to "14").forEach { (selection, left) ->
            retype("1234")
            field().performTextInputSelection(selection)
            assertEquals("退格 $selection", "格子「$left」", outcome { field().performKeyInput { pressKey(Key.Backspace) } })
        }
    }

    private fun autofill(text: String) {
        val data = checkNotNull(FillableData.createFromText(text))
        field().performSemanticsAction(SemanticsActions.OnFillData) { it(data) }
    }

    private companion object {
        val SEVERAL =
            listOf(
                Entry("12", 2, 2, "3456", "123456"),
                Entry("", 0, 0, "1234", "1234"),
                Entry("1234", 2, 2, "99", "129934"),
                Entry("1234", 0, 0, "99", "991234"),
                Entry("1234", 1, 3, "88", "1884"),
                Entry("1234", 1, 3, "8877", "188774"),
                Entry("1234", 0, 4, "88776", "88776"),
            )
        val TOO_LONG =
            listOf(
                Entry("12345", 5, 5, "67"),
                Entry("1234", 2, 2, "567"),
                Entry("1234", 1, 3, "88776"),
                Entry("", 0, 0, "12345678"),
                Entry("12", 2, 2, "7654321"),
                Entry("1234", 2, 2, "7654321"),
                Entry("1234", 0, 4, "7654321"),
            )
        val WHOLE =
            listOf(
                Entry("", 0, 0, "654321", "654321"),
                Entry("12", 2, 2, "654321", "654321"),
                Entry("12", 0, 0, "654321", "654321"),
                Entry("1234", 2, 2, "654321", "654321"),
                Entry("1234", 1, 3, "654321", "654321"),
                Entry("1234", 0, 4, "654321", "654321"),
            )
        val OVERLAPPING_WHOLE =
            listOf(
                Entry("123", 0, 3, "123456", "123456"),
                Entry("1234", 2, 4, "345678", "345678"),
                Entry("12", 0, 0, "123412", "123412"),
            )
        val OVERLAPPING_SHORT = listOf(Entry("1234", 1, 3, "29", "1294"))
    }
}
