@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.couli.feature.login

import android.app.Activity
import android.app.Application
import android.view.ActionMode
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.view.Window
import android.widget.Magnifier
import android.widget.PopupMenu
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowKeyCharacterMap

/**
 * 验证码框的系统粘贴与拖放（登录页、绑手机页）：取出的数字正好六位才整体替换；其余一律不采用，原来的几位、光标和错误提示都不变，
 * 也不提交。剪贴板是真实的系统剪贴板，粘贴走读屏与长按菜单、硬件键盘 Ctrl+V、输入法的粘贴键。
 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    qualifiers = "w390dp-h844dp-xxhdpi",
    shadows = [CodePasteScreenTest.DeviceKeyMap::class, CodePasteScreenTest.HiddenMagnifier::class],
)
class CodePasteScreenTest : CodeEntryHost() {
    private fun pasteByAction(text: String) {
        copy(text)
        field().performSemanticsAction(SemanticsActions.PasteText)
    }

    private fun pasteByShortcut(text: String) {
        copy(text)
        field().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.V) } }
    }

    private fun pasteByKeyboardButton(text: String) {
        copy(text)
        val keyboard = connection()
        rule.runOnUiThread { keyboard.performContextMenuAction(android.R.id.paste) }
    }

    /** 长按验证码框，点系统浮动菜单里的【粘贴】。 */
    private fun pasteByLongPress(text: String) {
        copy(text)
        val view = rule.viewOf(if (bindShown) BindPhoneTags.CODE else LoginTags.CODE)
        val activity = view.context as Activity
        val menus = RecordingMenus(activity.window.callback, view)
        activity.window.callback = menus
        field().performTouchInput { longClick() }
        rule.waitForIdle()
        rule.runOnUiThread { menus.click(view.context.getString(android.R.string.paste)) }
    }

    private var bindShown = false

    private fun openBind() {
        showBind()
        bindShown = true
    }

    // ---- 登录页

    @Test
    fun loginPasteActionOnlyTakesAWholeCode() {
        showLogin()
        check(NOT_A_CODE, ::pasteByAction)
        check(WHOLE_CODE, ::pasteByAction)
    }

    @Test
    fun loginPasteShortcutOnlyTakesAWholeCode() {
        showLogin()
        check(NOT_A_CODE, ::pasteByShortcut)
        check(WHOLE_CODE, ::pasteByShortcut)
    }

    @Test
    fun loginKeyboardPasteButtonOnlyTakesAWholeCode() {
        showLogin()
        check(NOT_A_CODE, ::pasteByKeyboardButton)
        check(WHOLE_CODE, ::pasteByKeyboardButton)
    }

    @Test
    fun loginLongPressMenuOnlyTakesAWholeCode() {
        showLogin()
        checkLongPress("提交 [654321]")
    }

    @Test
    fun loginDropOnlyTakesAWholeCode() {
        showLogin()
        checkDrops("提交 [654321]")
    }

    @Test
    fun loginCursorReturnsWhenNothingIsDropped() {
        showLogin()
        checkCursorReturns()
    }

    @Test
    fun loginTypingContinuesAfterAnIgnoredPasteAndSubmitsOnce() {
        showLogin()
        retype("12345")
        assertEquals("格子「12345」", outcome { pasteByAction("6") })
        assertEquals("提交 [123457]", outcome { field().performTextInput("7") })
    }

    @Test
    fun loginKeepsTheErrorWhenAPasteIsIgnored() {
        showLogin()
        assertEquals("提交 [123456]", outcome { "123456".forEach { field().performTextInput(it.toString()) } })
        assertEquals("error.20002", shownError())
        checkErrorStays(shown = "")
    }

    // ---- 绑手机页

    @Test
    fun bindPasteActionOnlyTakesAWholeCode() {
        openBind()
        check(NOT_A_CODE + FULL_CELLS, ::pasteByAction)
        check(WHOLE_CODE, ::pasteByAction)
    }

    @Test
    fun bindPasteShortcutOnlyTakesAWholeCode() {
        openBind()
        check(NOT_A_CODE + FULL_CELLS, ::pasteByShortcut)
        check(WHOLE_CODE, ::pasteByShortcut)
    }

    @Test
    fun bindKeyboardPasteButtonOnlyTakesAWholeCode() {
        openBind()
        check(NOT_A_CODE + FULL_CELLS, ::pasteByKeyboardButton)
        check(WHOLE_CODE, ::pasteByKeyboardButton)
    }

    @Test
    fun bindLongPressMenuOnlyTakesAWholeCode() {
        openBind()
        checkLongPress("格子「654321」")
    }

    @Test
    fun bindDropOnlyTakesAWholeCode() {
        openBind()
        checkDrops("格子「654321」")
    }

    @Test
    fun bindCursorReturnsWhenNothingIsDropped() {
        openBind()
        checkCursorReturns()
    }

    @Test
    fun bindLeavesTheCursorAfterAPastedCode() {
        openBind()
        retype("1234")
        outcome { pasteByAction("654321") }
        assertEquals(TextRange(6), selection())
    }

    @Test
    fun bindKeepsTheErrorWhenAPasteIsIgnoredAndDropsItForANewCode() {
        openBind()
        rule.onNodeWithTag(BindPhoneTags.PHONE).performTextInput(Login17aFixture.PHONE)
        retype("123456")
        f.bindAnswer = { Login17aFixture.envelope(20002) }
        val settled = bind.model.state.value.resultSeq
        rule.runOnIdle { bind.model.onSubmit() }
        f.until("绑定应答已落地") { bind.model.state.value.resultSeq > settled }
        rule.waitForIdle()
        assertEquals("error.20002", shownError())
        checkErrorStays(shown = "123456")
        assertEquals("格子「654321」", outcome { pasteByAction("654321") })
        assertNull("换了验证码，旧错误不再显示", shownError())
    }

    private fun checkErrorStays(shown: String) {
        val clips = listOf("6", "12", "1234", "1234567", "验证码6", "验证码")
        val actual = clips.map { clip -> "粘贴「$clip」→ ${outcome { pasteByAction(clip) }}，提示 ${shownError()}" }
        assertEquals(clips.map { "粘贴「$it」→ 格子「$shown」，提示 error.20002" }.joinToString("\n"), actual.joinToString("\n"))
    }

    private fun checkLongPress(whole: String) {
        listOf("6", "99", "3456", "1234567", "验证码6").forEach { clip ->
            retype("12345")
            assertEquals("长按粘贴「$clip」", "格子「12345」", outcome { pasteByLongPress(clip) })
        }
        retype("12345")
        assertEquals("长按粘贴完整的码", whole, outcome { pasteByLongPress("验证码 654321") })
    }

    /** 拖动经过时系统会移动光标；不采用或拖走之后光标、选区回到原处。 */
    private fun checkCursorReturns() {
        val entries = listOf(Entry("12345", 1, 1, "6"), Entry("1234", 1, 3, "3456"), Entry("12", 0, 0, "1234567"))
        check(entries, ::drop)
        check(entries + Entry("12", 1, 1, "654321"), ::dragAcross)
    }

    /** 这里只看内容，光标见 [checkCursorReturns]。 */
    private fun checkDrops(whole: String) {
        listOf("6", "99", "3456", "1234567", "验证码6").forEach { text ->
            retype("12345")
            assertEquals("拖进「$text」", "格子「12345」", outcome { drop(text) })
        }
        retype("12")
        assertEquals("拖进四位", "格子「12」", outcome { drop("3456") })
        listOf("654321", "验证码 654321").forEach { text ->
            retype("1234")
            assertEquals("拖进「$text」", whole, outcome { drop(text) })
        }
    }

    /** 与真机一致：按住 Ctrl 的字母键不产生字符（Robolectric 的键盘表不看 Ctrl，会给出字母）。本类只按 V 与粘贴键。 */
    @Implements(KeyCharacterMap::class)
    class DeviceKeyMap : ShadowKeyCharacterMap() {
        @Implementation
        fun get(
            keyCode: Int,
            metaState: Int,
        ): Int = if (keyCode == KeyEvent.KEYCODE_V && metaState and KeyEvent.META_CTRL_ON == 0) 'v'.code else 0
    }

    /** 长按时的放大镜要用真实画面，这里不画；选区与菜单不受影响。 */
    @Implements(Magnifier::class)
    @Suppress("UNUSED_PARAMETER") // 系统方法的签名
    class HiddenMagnifier {
        @Implementation
        fun show(
            sourceX: Float,
            sourceY: Float,
        ) = Unit

        @Implementation
        fun show(
            sourceX: Float,
            sourceY: Float,
            magnifierX: Float,
            magnifierY: Float,
        ) = Unit

        @Implementation
        fun update() = Unit

        @Implementation
        fun dismiss() = Unit
    }

    /** 接住系统浮动菜单：Robolectric 里没有真正的浮动窗口，菜单项与点击仍由输入框自己给。 */
    private class RecordingMenus(
        private val original: Window.Callback,
        private val anchor: View,
    ) : Window.Callback by original {
        private var shown: ActionMode? = null

        override fun onWindowStartingActionMode(callback: ActionMode.Callback): ActionMode? = open(callback)

        override fun onWindowStartingActionMode(
            callback: ActionMode.Callback,
            type: Int,
        ): ActionMode? = open(callback)

        private fun open(callback: ActionMode.Callback): ActionMode? {
            val mode = FloatingMode(anchor, callback)
            if (!callback.onCreateActionMode(mode, mode.menu)) return null
            callback.onPrepareActionMode(mode, mode.menu)
            shown = mode
            return mode
        }

        fun click(title: String) {
            val mode = checkNotNull(shown) { "长按没有弹出菜单" }
            val items = (0 until mode.menu.size()).map(mode.menu::getItem)
            val item = checkNotNull(items.find { it.title.toString() == title }) { "菜单里没有「$title」：${items.map { it.title }}" }
            check(mode.menu.performIdentifierAction(item.itemId, 0)) { "「$title」没有处理点击" }
        }
    }

    private class FloatingMode(
        private val anchor: View,
        private val callback: ActionMode.Callback,
    ) : ActionMode() {
        private val popup =
            PopupMenu(anchor.context, anchor).also {
                it.setOnMenuItemClickListener { item -> callback.onActionItemClicked(this, item) }
            }

        override fun setTitle(title: CharSequence?) = Unit

        override fun setTitle(resId: Int) = Unit

        override fun setSubtitle(subtitle: CharSequence?) = Unit

        override fun setSubtitle(resId: Int) = Unit

        override fun setCustomView(view: View?) = Unit

        override fun invalidate() {
            callback.onPrepareActionMode(this, popup.menu)
        }

        override fun finish() = callback.onDestroyActionMode(this)

        override fun getMenu(): Menu = popup.menu

        override fun getTitle(): CharSequence? = null

        override fun getSubtitle(): CharSequence? = null

        override fun getCustomView(): View? = null

        override fun getMenuInflater() = MenuInflater(anchor.context)
    }

    private companion object {
        val NOT_A_CODE =
            listOf(
                Entry("", 0, 0, "1"),
                Entry("12345", 5, 5, "6"),
                Entry("12345", 2, 2, "6"),
                Entry("1234", 1, 3, "9"),
                Entry("1234", 0, 4, "9"),
                Entry("12345", 5, 5, "验证码6"),
                Entry("", 0, 0, "12"),
                Entry("1234", 4, 4, "56"),
                Entry("1234", 2, 2, "99"),
                Entry("1234", 1, 3, "29"),
                Entry("1234", 0, 4, "88"),
                Entry("12", 2, 2, "3456"),
                Entry("12", 1, 1, "3456"),
                Entry("12", 0, 2, "3456"),
                Entry("12", 2, 2, "验证码 3456"),
                Entry("1", 1, 1, "23456"),
                Entry("", 0, 0, "1234567"),
                Entry("12", 2, 2, "1234567"),
                Entry("1234", 2, 2, "1234567"),
                Entry("1234", 0, 4, "1234567"),
                Entry("12", 2, 2, "验证码 654321，5 分钟内有效"),
                Entry("12345", 5, 5, "验证码"),
                Entry("1234", 1, 3, ""),
            )
        val WHOLE_CODE =
            listOf(
                Entry("", 0, 0, "654321", "654321"),
                Entry("12345", 5, 5, "654321", "654321"),
                Entry("1234", 2, 2, "654321", "654321"),
                Entry("1234", 1, 3, "654321", "654321"),
                Entry("1234", 0, 4, "654321", "654321"),
                Entry("1234", 2, 4, "345678", "345678"),
                Entry("12", 2, 2, "验证码 654321", "654321"),
                Entry("12", 1, 1, "654 321", "654321"),
            )

        /** 绑手机页满六位后仍停在格子里。 */
        val FULL_CELLS = listOf(Entry("123456", 6, 6, "7"), Entry("123456", 0, 6, "7"), Entry("123456", 3, 3, "1234567"))
    }
}
