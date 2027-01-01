@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.couli.feature.login

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.view.DragEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.robolectric.Shadows.shadowOf

/** 登录页、绑手机页的验证码框用例共用：打开真实页面、把框摆成某个样子、做一次操作、读出用户看得到的结果。 */
abstract class CodeEntryHost {
    @get:Rule val rule = createComposeRule()
    internal lateinit var f: Login17aFixture
    internal lateinit var bind: BindPhone17aPage
    private val store = PageStore17a()
    private lateinit var tag: String
    private lateinit var code: () -> String

    /** 先逐位键入 [typed]，再把光标或选区放到 [from]..[to]，然后一次放进 [text]；格子里应当留下 [left]（null 是不采用，保持原样）。 */
    internal data class Entry(
        val typed: String,
        val from: Int,
        val to: Int,
        val text: String,
        val left: String? = null,
    ) {
        override fun toString() = if (from == to) "「$typed」光标 $from 放进「$text」" else "「$typed」选中 $from..$to 放进「$text」"
    }

    @Before
    fun start() {
        f = Login17aFixture(useTestMain = false, pumpMain = { shadowOf(Looper.getMainLooper()).idle() })
    }

    @After
    fun close() {
        store.viewModelStore.clear()
        f.close()
    }

    protected fun showLogin() {
        f.model.onToggleAgreement()
        f.model.onGetCode()
        f.settle()
        f.loginAnswer = { Login17aFixture.envelope(20002) }
        store.own(f.model)
        rule.showPage(store) { LoginScreen(f.config) }
        tag = LoginTags.CODE
        code = { f.model.state.value.code }
    }

    protected fun showBind() {
        bind = BindPhone17aPage(f, Login17aFixture.Keys)
        store.own(bind.model)
        rule.showPage(store) { BindPhoneScreen(bind.config) }
        tag = BindPhoneTags.CODE
        code = { bind.model.state.value.code }
    }

    protected fun field(): SemanticsNodeInteraction = rule.onNodeWithTag(tag)

    protected fun connection(): InputConnection = rule.inputConnection(tag)

    protected fun retype(text: String) {
        field().performTextReplacement("")
        text.forEach { field().performTextInput(it.toString()) }
        rule.waitForIdle()
        assertEquals("逐位键入", text, code())
    }

    protected fun selection(): TextRange = field().fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]

    protected fun shownError(): String? = field().fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error)

    /** 操作之后用户看得到的结果：发出了登录就是提交的码（一次一个），否则是格子里的内容（屏幕与状态必须一致）。 */
    protected fun outcome(action: () -> Unit): String {
        val before = f.logins.size
        val asked = f.requests.size
        action()
        rule.waitForIdle()
        f.settle()
        rule.waitForIdle()
        val sent =
            f.logins.drop(before).map {
                it.body
                    .getValue("code")
                    .toString()
                    .trim('"')
            }
        val shown = field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("屏幕与状态一致", code(), shown)
        if (tag == BindPhoneTags.CODE) assertEquals("绑手机要等用户点【绑定】", asked, f.requests.size)
        return if (sent.isEmpty()) "格子「$shown」" else "提交 $sent"
    }

    /** [code] 留在格子里；登录页满六位就提交，绑手机页等用户点【绑定】。 */
    protected fun result(code: String): String = if (tag == LoginTags.CODE && code.length == CodeInput.LENGTH) "提交 [$code]" else "格子「$code」"

    /** 逐条摆好、放进去、比较；不采用的还要求光标或选区原样。 */
    internal fun check(
        entries: List<Entry>,
        put: (String) -> Unit,
    ) {
        val expected = entries.joinToString("\n") { "$it → ${it.left?.let(::result) ?: "格子「${it.typed}」光标 ${TextRange(it.from, it.to)}"}" }
        val actual =
            entries.joinToString("\n") { entry ->
                retype(entry.typed)
                if (entry.typed.isNotEmpty()) field().performTextInputSelection(TextRange(entry.from, entry.to))
                val shown = outcome { put(entry.text) }
                "$entry → $shown" + if (entry.left == null && shown.startsWith("格子")) "光标 ${selection()}" else ""
            }
        assertEquals(expected, actual)
    }

    protected fun copy(text: String) {
        val clipboard = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("code", text))
    }

    /** 从别的应用把一段文字拖到验证码框中间松手。 */
    protected fun drop(text: String) = drag(text, DRAG_STEPS)

    /** 拖到验证码框上又拖走，没有松手。 */
    protected fun dragAcross(text: String) = drag(text, DRAG_STEPS.map { if (it == DragEvent.ACTION_DROP) AWAY else it })

    private fun drag(
        text: String,
        steps: List<Int>,
    ) {
        val node = field().fetchSemanticsNode()
        val view = rule.viewOf(tag)
        rule.runOnUiThread {
            steps.forEach { view.dispatchDragEvent(dragEvent(it, node.boundsInRoot.center, text)) }
        }
    }

    /** 系统不公开 DragEvent 的构造：按参数类型填它的工厂方法。 */
    private fun dragEvent(
        action: Int,
        at: Offset,
        text: String,
    ): DragEvent {
        val clip = ClipData.newPlainText("code", text)
        val factory =
            DragEvent::class.java.declaredMethods
                .filter { it.name == "obtain" }
                .maxBy { it.parameterCount }
                .apply { isAccessible = true }
        val ints = ArrayDeque(listOf(action))
        val floats = ArrayDeque(listOf(at.x, at.y))
        val arguments =
            factory.parameterTypes.map { type ->
                when (type) {
                    Int::class.javaPrimitiveType -> ints.removeFirstOrNull() ?: 0
                    Float::class.javaPrimitiveType -> floats.removeFirstOrNull() ?: 0f
                    Boolean::class.javaPrimitiveType -> false
                    ClipDescription::class.java -> clip.description
                    ClipData::class.java -> clip.takeIf { action == DragEvent.ACTION_DROP }
                    else -> null
                }
            }
        return factory.invoke(null, *arguments.toTypedArray()) as DragEvent
    }

    private companion object {
        const val AWAY = DragEvent.ACTION_DRAG_EXITED
        val DRAG_STEPS =
            listOf(
                DragEvent.ACTION_DRAG_STARTED,
                DragEvent.ACTION_DRAG_ENTERED,
                DragEvent.ACTION_DRAG_LOCATION,
                DragEvent.ACTION_DROP,
                DragEvent.ACTION_DRAG_ENDED,
            )
    }
}

internal fun ComposeContentTestRule.viewOf(tag: String): View = (onNodeWithTag(tag).fetchSemanticsNode().root as ViewRootForTest).view

/** 让 [tag] 的输入框得到焦点，取系统输入法拿到的那条连接（在主线程上用）。 */
internal fun ComposeContentTestRule.inputConnection(tag: String): InputConnection {
    onNodeWithTag(tag).performSemanticsAction(SemanticsActions.RequestFocus)
    waitForIdle()
    val view = viewOf(tag)
    return runOnUiThread { checkNotNull(view.onCreateInputConnection(EditorInfo())) { "输入框没有输入法连接" } }
}

/** 输入法在一批编辑里依次做的几件事。 */
internal fun InputConnection.batch(edits: InputConnection.() -> Unit) {
    beginBatchEdit()
    edits()
    endBatchEdit()
}
