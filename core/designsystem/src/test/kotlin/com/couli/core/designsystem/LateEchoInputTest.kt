package com.couli.core.designsystem

import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 输入框在外部值晚到时的行为。业务值先存进 [Late]，由测试决定何时送回界面，等同于经 StateFlow 回写时晚一拍或晚几拍；
 * 时钟手动推进，先后次序固定。登录手机号、绑手机、搜索的接线在各自模块另有测试。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w411dp-h914dp-xxhdpi")
class LateEchoInputTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** [accept] 把输入变成业务值（过滤、截断、拒绝）；与 StateFlow 相同，值没变就不发。 */
    private class Late(
        initial: String = "",
        private val accept: (old: String, new: String) -> String = { _, new -> new },
    ) {
        var shown by mutableStateOf(initial)
        var business = initial
            private set
        val calls = mutableListOf<String>()
        private val queue = ArrayDeque<String>()

        fun type(text: String) {
            calls += text
            write(accept(business, text))
        }

        /** 业务主动改值，也从同一条队列回到界面。 */
        fun write(text: String) {
            if (text == business) return
            business = text
            queue += text
        }

        /** StateFlow 只留最后一个值：改了又改回来，界面什么都收不到。 */
        fun conflate() {
            queue.clear()
            if (business != shown) queue += business
        }

        fun deliverOne() {
            shown = queue.removeFirst()
        }

        fun deliverAll() {
            while (queue.isNotEmpty()) deliverOne()
        }
    }

    private val input get() = rule.onNode(hasSetTextAction())

    private fun shownText() = input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun cursor() = input.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]

    private fun show(content: @Composable () -> Unit) {
        rule.setContent { CouliTheme { Column { content() } } }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun showField(late: Late) =
        show { CouliTextField(value = late.shown, onValueChange = late::type, clearLabel = CLEAR, placeholder = "请输入") }

    /** 推进一帧；前后各等一次主线程排空（时钟停着，不会多走帧），状态变更才进得了这一帧。 */
    private fun frame() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    private fun key(text: String) {
        input.performTextInput(text)
        frame()
    }

    private fun onUi(action: () -> Unit) {
        rule.runOnUiThread(action)
        frame()
    }

    /** 不再有回写：等过宽限。 */
    private fun settle() {
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun typeWithEachEchoOneFrameLate(
        late: Late,
        text: String,
    ) = text.forEach {
        key(it.toString())
        onUi(late::deliverAll)
    }

    @Test
    fun digitsKeepTheirOrderWhenEveryEchoIsOneFrameLate() {
        val late = Late()
        showField(late)
        typeWithEachEchoOneFrameLate(late, PHONE)
        assertEquals(PHONE, shownText())
        assertEquals(PHONE, late.business)
        assertEquals(TextRange(PHONE.length), cursor())
    }

    @Test
    fun codeCellsKeepTheirOrderWhenEveryEchoIsOneFrameLate() {
        val late = Late()
        show { CodeInput(value = late.shown, onValueChange = late::type, accessibilityLabel = "验证码") }
        typeWithEachEchoOneFrameLate(late, "130245")
        assertEquals("130245", shownText())
        assertEquals("130245", late.business)
    }

    /** 卡顿的典型情形：几次按键落在同一帧里，中间没有重组。三个入口用同一段操作。 */
    private fun editTwiceInOneFrame(late: Late) {
        input.performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        val ime = connect()
        rule.runOnUiThread { "1380".forEach { ime.commitText(it.toString(), 1) } }
        frame()
        onUi(late::deliverAll)
        assertEquals("一帧里连按四个键", "1380", shownText())
        assertEquals("1380", late.business)
        rule.runOnUiThread {
            ime.commitText("9", 1)
            ime.deleteSurroundingText(1, 0)
        }
        frame()
        assertEquals("输错马上退格", "1380", shownText())
        assertEquals("1380", late.business)
        onUi(late::deliverAll)
        assertEquals("1380", shownText())
        rule.runOnUiThread {
            ime.setSelection(2, 2)
            ime.commitText("7", 1)
            ime.deleteSurroundingText(1, 0)
        }
        frame()
        onUi(late::deliverAll)
        settle()
        assertEquals("中间插入马上退格", "1380", shownText())
        assertEquals("1380", late.business)
    }

    @Test
    fun editsWithinOneFrameAllArriveInTheTextField() {
        val late = Late()
        showField(late)
        editTwiceInOneFrame(late)
    }

    @Test
    fun editsWithinOneFrameAllArriveInTheCodeCells() {
        val late = Late()
        show { CodeInput(value = late.shown, onValueChange = late::type, accessibilityLabel = "验证码") }
        editTwiceInOneFrame(late)
    }

    @Test
    fun editsWithinOneFrameAllArriveInTheBareField() {
        val late = Late()
        show { CouliBasicTextField(value = late.shown, onValueChange = late::type, cursorBrush = SolidColor(Color.Black)) }
        editTwiceInOneFrame(late)
    }

    @Test
    fun illegalCharactersWithinOneFrameDoNotSwallowLegalOnes() {
        val late = Late()
        show { CodeInput(value = late.shown, onValueChange = late::type, accessibilityLabel = "验证码") }
        val ime = connect()
        rule.runOnUiThread { "1a2".forEach { ime.commitText(it.toString(), 1) } }
        frame()
        onUi(late::deliverAll)
        assertEquals("12", shownText())
        assertEquals("12", late.business)
    }

    @Test
    fun oneTooManyWithinOneFrameCanBeTakenBack() {
        val late = Late()
        show { CouliTextField(value = late.shown, onValueChange = late::type, maxLength = 3) }
        val ime = connect()
        rule.runOnUiThread {
            "1234".forEach { ime.commitText(it.toString(), 1) }
            ime.deleteSurroundingText(1, 0)
        }
        frame()
        onUi(late::deliverAll)
        assertEquals("123", shownText())
        assertEquals("123", late.business)
        onUi { ime.deleteSurroundingText(1, 0) }
        assertEquals("12", late.business)
    }

    @Test
    fun aKeyTypedJustBeforeTheGraceEndsIsNotTakenBack() {
        val late = Late("1380")
        showField(late)
        select(4)
        val ime = connect()
        // 改了又改回来：不会有回写，从这里开始等宽限
        rule.runOnUiThread {
            ime.commitText("9", 1)
            ime.deleteSurroundingText(1, 0)
            late.conflate()
        }
        repeat(14) { frame() }
        key("5")
        repeat(4) {
            frame()
            assertEquals("13805", shownText())
        }
        onUi(late::deliverAll)
        assertEquals("13805", shownText())
        assertEquals("13805", late.business)
        assertEquals(TextRange(5), cursor())
    }

    @Test
    fun oldEchoesNeverOverwriteNewerInput() {
        val late = Late()
        showField(late)
        "138".forEach { key(it.toString()) }
        repeat(2) {
            onUi(late::deliverOne)
            assertEquals("138", shownText())
        }
        key("0")
        onUi(late::deliverAll)
        assertEquals("1380", shownText())
        assertEquals("1380", late.business)
        assertEquals(TextRange(4), cursor())
    }

    @Test
    fun insertingInTheMiddleKeepsTheCursorBehindTheNewText() {
        val late = Late("138000")
        showField(late)
        select(3)
        typeWithEachEchoOneFrameLate(late, "12")
        assertEquals("13812000", shownText())
        assertEquals("13812000", late.business)
        assertEquals(TextRange(5), cursor())
    }

    @Test
    fun externalClearWinsAtOnceEvenWithEchoesOutstanding() {
        val late = Late("13")
        showField(late)
        select(2)
        key("8")
        key("0")
        // 切换账号等：业务直接清空，中间的回声不再出现
        onUi {
            late.write("")
            late.shown = ""
        }
        assertEquals("", shownText())
        key("5")
        assertEquals("5", shownText())
        assertEquals("5", late.business)
    }

    @Test
    fun restoredValueShowsAtOnceAndCanBeEdited() {
        val late = Late()
        showField(late)
        key("1")
        onUi(late::deliverAll)
        onUi {
            late.write("恢复的草稿")
            late.deliverAll()
        }
        assertEquals("恢复的草稿", shownText())
        select(5)
        key("！")
        assertEquals("恢复的草稿！", late.business)
    }

    @Test
    fun autofilledCodeReplacesWhatWasTyped() {
        val late = Late()
        show { CodeInput(value = late.shown, onValueChange = late::type, accessibilityLabel = "验证码") }
        key("4")
        onUi(late::deliverAll)
        input.performTextReplacement("829 130")
        frame()
        assertEquals("829130", shownText())
        assertEquals("829130", late.business)
        onUi {
            late.write("")
            late.deliverAll()
        }
        assertEquals("", shownText())
    }

    @Test
    fun rewrittenInputEndsUpAsTheBusinessValue() {
        val late = Late { _, new -> new.uppercase() }
        showField(late)
        typeWithEachEchoOneFrameLate(late, "ab")
        assertEquals("AB", shownText())
        assertEquals(TextRange(2), cursor())
    }

    @Test
    fun charactersFilteredWithoutAnyEchoDisappear() {
        val late = Late { _, new -> new.filter(Char::isDigit) }
        showField(late)
        typeWithEachEchoOneFrameLate(late, "13x")
        settle()
        assertEquals("13", shownText())
        assertEquals(TextRange(2), cursor())
        typeWithEachEchoOneFrameLate(late, "8")
        assertEquals("138", shownText())
        assertEquals("138", late.business)
    }

    @Test
    fun refusedInputFallsBackToTheBusinessValue() {
        val late = Late("保留", accept = { old, _ -> old })
        showField(late)
        select(2)
        key("改")
        key("动")
        settle()
        assertEquals("保留", shownText())
        assertEquals("保留", late.business)
        assertEquals(TextRange(2), cursor())
    }

    @Test
    fun lengthLimitAppliesAtOnceAndStillTellsTheBusiness() {
        val late = Late()
        show { CouliTextField(value = late.shown, onValueChange = late::type, maxLength = 3) }
        "1234".forEach { key(it.toString()) }
        assertEquals("123", shownText())
        assertEquals("超出的那次也通知业务（撤掉旧错误）", listOf("1", "12", "123", "123"), late.calls)
        rule.onNodeWithText("3/3").assertExists()
    }

    @Test
    fun clearButtonWorksBeforeTheEchoArrives() {
        val late = Late()
        showField(late)
        key("1")
        key("3")
        rule.onNodeWithContentDescription(CLEAR).performClick()
        frame()
        assertEquals("", shownText())
        onUi(late::deliverAll)
        assertEquals("", shownText())
        assertEquals("", late.business)
    }

    @Test
    fun disabledFieldStillFollowsTheBusinessValue() {
        val late = Late("旧值")
        show { CouliTextField(value = late.shown, onValueChange = late::type, enabled = false) }
        val node = rule.onNodeWithText("旧值").assertIsNotEnabled()
        assertEquals(false, node.fetchSemanticsNode().config.contains(SemanticsActions.SetText))
        onUi {
            late.write("新值")
            late.deliverAll()
        }
        rule.onNodeWithText("新值").assertIsNotEnabled()
    }

    @Test
    fun composingChineseIsNotInterruptedByLateEchoes() {
        val late = Late()
        showField(late)
        val ime = connect()
        listOf("n", "ni", "ni h", "ni ha").forEach {
            onUi { ime.setComposingText(it, 1) }
            // 晚一帧的回声到的时候还在组字
            onUi(late::deliverOne)
            assertEquals(it, shownText())
        }
        onUi { ime.commitText("你哈", 1) }
        onUi(late::deliverAll)
        assertEquals("你哈", shownText())
        assertEquals("你哈", late.business)
        assertEquals(TextRange(2), cursor())
    }

    @Test
    fun refusedCompositionStillAcceptsTheCommittedText() {
        // 业务不收拼音字母：组字期间业务值不变、也没有回写，宽限过后退回业务值；之后选定的字照常进来
        val late = Late { old, new -> if (new.any { it in 'a'..'z' }) old else new }
        showField(late)
        val ime = connect()
        onUi { ime.setComposingText("ni", 1) }
        settle()
        assertEquals("", shownText())
        onUi { ime.commitText("你", 1) }
        onUi(late::deliverAll)
        settle()
        assertEquals("你", shownText())
        assertEquals("你", late.business)
    }

    private fun select(at: Int) {
        input.performSemanticsAction(SemanticsActions.RequestFocus)
        frame()
        input.performSemanticsAction(SemanticsActions.SetSelection) { it(at, at, false) }
        frame()
        assertEquals(TextRange(at), cursor())
    }

    /** 输入法连接：与系统输入法走同一个入口。 */
    private fun connect(): InputConnection {
        input.performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        var connection: InputConnection? = null
        rule.runOnUiThread {
            connection = editor(rule.activity.window.decorView)?.onCreateInputConnection(EditorInfo())
        }
        assertNotNull("输入框已接上输入法", connection)
        return checkNotNull(connection)
    }

    private fun editor(view: View): View? =
        when {
            view.onCheckIsTextEditor() -> view
            view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { editor(view.getChildAt(it)) }
            else -> null
        }

    private companion object {
        const val PHONE = "13800000000"
        const val CLEAR = "清除"
    }
}
