@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.app.search.submit

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardResult
import com.couli.app.clipboard.only
import com.couli.app.clipboard.said
import com.couli.app.search.submit.SubmitReplies.LINK
import com.couli.app.search.submit.SubmitReplies.SECOND_LINK
import com.couli.app.search.submit.SubmitReplies.TITLE
import com.couli.app.search.submit.SubmitReplies.history
import com.couli.app.search.submit.SubmitReplies.operations
import com.couli.core.clipboard.ClipboardCandidates.EntryState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 搜索框里的商品链接，平台的识别被后台关着（BR-ID-16 细则「服务端开关」）：只在本机说「暂不支持」，链接不当关键词发出去、不写搜索历史；同一次里
 * 别的平台的链接照常识别。普通关键词不受影响。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class SearchClosedPlatformSubmitTest {
    @Before fun useTestMain() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun resetMain() = Dispatchers.resetMain()

    private fun submitted(
        text: String,
        vararg closed: String,
        check: SearchSubmitFixture.() -> Unit,
    ) = runTest {
        SearchSubmitFixture(backgroundScope, closed = closed.toList()).use { f ->
            f.onSearchPage()
            f.submit(text)
            advanceUntilIdle()
            // 识别跑在后台作用域里，要再推一下才算跑完
            runCurrent()
            f.check()
        }
    }

    /** 一条：出「暂不支持」那一句，可以用它自己的商品名搜。 */
    @Test
    fun aSingleClosedLinkIsOnlyExplained() =
        submitted("「$TITLE」$SECOND_LINK", "jd") {
            assertNothingLeft()
            val shown = clipboard.result.value
            assertEquals("error.30131", shown.said())
            assertEquals(TITLE, shown.only()?.prefill)
            assertFalse("不是复制来的", (shown as ClipboardResult.CardList).copied)
            assertEquals("框里的字不动", "「$TITLE」$SECOND_LINK", model.input.value)
        }

    /** 几条都关着：进逐条核对，一条都不上传，说「暂不支持」那一句。 */
    @Test
    fun severalClosedLinksAreExplainedOneByOne() =
        submitted("$LINK\n$SECOND_LINK", "taobao", "jd") {
            assertNothingLeft()
            val desk = checkNotNull(clipboard.linkCheck(SearchSubmitFixture.ENTRY))
            assertEquals(listOf(EntryState.UNSUPPORTED, EntryState.UNSUPPORTED), desk.entries.map { it.state })
            assertEquals("error.30131", desk.messageKey)
        }

    /** 关着一部分：关着的那条不上传、占一行说明；另一条照常识别。 */
    @Test
    fun theOpenLinkIsStillRecognisedWithoutTheClosedOne() =
        submitted("$LINK\n$SECOND_LINK", "jd") {
            assertEquals(listOf("parseInput"), operations(this))
            val body = api.calls.single().body
            assertTrue(body, body?.contains(LINK) == true)
            assertFalse(body, body?.contains("jd.com") == true)
            val desk = checkNotNull(clipboard.linkCheck(SearchSubmitFixture.ENTRY))
            assertEquals(listOf(EntryState.READY, EntryState.UNSUPPORTED), desk.entries.map { it.state })
            assertEquals(emptyList<String>() to emptyList<String>(), history(this))
        }

    /** 关着的那一条是口令也一样：不悄悄丢掉。 */
    @Test
    fun aClosedTokenIsNotDroppedSilently() =
        submitted("$SECOND_LINK\n$TOKEN", "taobao") {
            assertEquals(listOf("parseInput"), operations(this))
            val body = api.calls.single().body
            assertTrue(body, body?.contains(SECOND_LINK) == true)
            assertFalse(body, body?.contains(TOKEN) == true)
            val desk = checkNotNull(clipboard.linkCheck(SearchSubmitFixture.ENTRY))
            assertEquals(listOf(EntryState.READY, EntryState.UNSUPPORTED), desk.entries.map { it.state })
        }

    /** 普通关键词、不是商品的链接照旧按关键词搜。 */
    @Test
    fun ordinaryWordsAreStillSearched() {
        for (word in listOf("全脂纯牛奶", "https://example.com/a")) {
            submitted(word, "taobao", "jd", "pdd") {
                assertEquals(listOf("searchProducts"), operations(this))
                assertNull(clipboard.result.value)
            }
        }
    }

    private fun SearchSubmitFixture.assertNothingLeft() {
        assertEquals("一个请求都不发", emptyList<String>(), operations(this))
        assertEquals("不写历史", emptyList<String>() to emptyList<String>(), history(this))
    }

    private companion object {
        const val TOKEN = "￥Zx8Cv7Bn6Mq￥"
    }
}
