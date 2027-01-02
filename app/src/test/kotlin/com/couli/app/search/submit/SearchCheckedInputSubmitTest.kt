@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.app.search.submit

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.search.submit.SubmitReplies.LINK
import com.couli.app.search.submit.SubmitReplies.SECOND_LINK
import com.couli.core.router.PrivacyState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 拿去逐条核对的那段原文：自己返回时还在搜索框里；换了人、撤回同意、切环境时，搜索框和它的保存状态一起清掉。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class SearchCheckedInputSubmitTest {
    @Before fun useTestMain() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun resetMain() = Dispatchers.resetMain()

    private fun page(
        typed: String = PAIR,
        block: SearchSubmitFixture.() -> Unit,
    ) = runTest {
        SearchSubmitFixture(backgroundScope).use { f ->
            f.onSearchPage()
            f.submit(typed)
            advanceUntilIdle()
            f.block()
        }
    }

    private val changes =
        mapOf<String, SearchSubmitFixture.() -> Unit>(
            "换账号、退出" to { switchAccount() },
            "撤回同意" to { withdrawPrivacy() },
            "切基本模式" to { clipboard.onPrivacyChanged(PrivacyState.BASIC_MODE) },
            "切环境" to { switchEnvironment() },
        )

    @Test
    fun whoeverComesNextFindsAnEmptyBox() {
        for ((name, change) in changes) {
            page {
                assertNotNull(clipboard.linkCheck(SearchSubmitFixture.ENTRY))
                change()
                assertNull(name, clipboard.linkCheck(SearchSubmitFixture.ENTRY))
                assertBox(name, "")
            }
            page {
                clipboard.closeLinkCheck(SearchSubmitFixture.ENTRY)
                coverWithDetail()
                change()
                assertBox("$name：已经返回、上面又盖了详情", "")
            }
        }
    }

    /** 自己返回、去详情看一眼、去别的 App 再回来：原文都在。 */
    @Test
    fun thePersonWhoTypedItKeepsIt() =
        page {
            clipboard.closeLinkCheck(SearchSubmitFixture.ENTRY)
            coverWithDetail()
            onSearchPage()
            clipboard.onBackground()
            clipboard.onForeground(cold = false, hasFocus = true)
            assertBox("原文还在", PAIR)
            notifySessionChanged()
            assertBox("登录没变，只是会话状态的恢复通知", PAIR)
        }

    /** 不是拿去核对的字不动。 */
    @Test
    fun ordinaryWordsStay() {
        for (change in changes.values) {
            page("全脂纯牛奶") {
                change()
                assertBox("普通关键词", "全脂纯牛奶")
            }
        }
    }

    private fun SearchSubmitFixture.assertBox(
        why: String,
        text: String,
    ) {
        assertEquals(why, text, model.input.value)
        assertEquals("$why（保存状态）", text, saveState().get<String>("search.input"))
    }

    private companion object {
        const val PAIR = "$LINK\n$SECOND_LINK"
    }
}
