package com.couli.app.clipboard

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.json
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.designsystem.CouliAnnouncer
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.network.ApiResult
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 识别半屏里只有一件、它买不了：整块就一句话，打开时读屏要把这一句读出来，不只读标题。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class UnbuyableSheetTest {
    @get:Rule val rule = createComposeRule()
    private val board by lazy { Clipboard0724Fixture(TestScope(), enabled = false) }
    private val spoken = mutableListOf<String>()

    @After fun close() = board.close()

    private fun paste(vararg rows: String) {
        rule.runOnUiThread {
            board.response = ApiResult.Success(json("""{"results":[${rows.joinToString(",")}]}"""), null, null)
            board.clipboard.result.value
                ?.let(board.clipboard::consumeResult)
            board.clipboard.paste(ManualPasteAction.ENTRY_HOME)
            board.settle()
        }
        rule.waitForIdle()
    }

    /** 去掉标题：弹层没关就换了一组结果时，标题按原规则再读一次。 */
    private fun sentences() = spoken.filter { it != "你复制的商品" }

    @Test fun theOnlySentenceIsReadOutOncePerResult() {
        rule.runOnUiThread { board.foreground() }
        rule.setContent {
            CompositionLocalProvider(LocalCouliAnnouncer provides CouliAnnouncer { spoken += it }) {
                CouliTheme { ClipboardResultHost(board.clipboard) }
            }
        }
        paste("""{"error_code":30148}""")
        assertEquals(listOf("这件商品暂无返利"), spoken)
        rule.runOnUiThread { board.clipboard.onPurchaseStatusChanged() }
        rule.waitForIdle()
        assertEquals("重组不重复读", 1, spoken.size)
        paste("""{"error_code":30141}""")
        assertEquals("商品已下架", spoken.last())
        val single = sentences()
        paste("""{"error_code":30141}""", """{"error_code":30148}""")
        assertEquals("几件时照列表逐条读，不在打开时播报", single, sentences())
    }
}
