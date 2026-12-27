package com.couli.app

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.search.SearchDraftTexts
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.network.percentEncode
import com.couli.feature.search.SearchConfigPort
import com.couli.feature.search.SearchHistory
import com.couli.feature.search.SearchPageConfig
import com.couli.feature.search.SearchScreen
import com.couli.feature.search.SearchTags
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 设备上的真实输入框、键盘操作和确认框；配置及 API 使用固定样例，不需要账号。 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalComposeUiApi::class)
class SearchBasicsDeviceTest {
    @get:Rule val rule = createComposeRule()
    private val api = DeviceSearch()
    private val history = SearchHistory()
    private lateinit var request: PlatformTextInputMethodRequest
    private lateinit var root: View

    // 只有选字测试由测试端担当输入法，直接驱动页面创建的 InputConnection。
    // 不同时挂系统键盘，否则它也会响应选区变化，提前结束测试端正在输入的拼音。
    private val keyboardDriver =
        PlatformTextInputInterceptor { connection, _ ->
            request = connection
            awaitCancellation()
        }

    private fun connection(): InputConnection {
        rule.waitUntil { ::request.isInitialized }
        return rule.runOnIdle { request.createInputConnection(EditorInfo()) }
    }

    private fun show(
        query: String? = null,
        narrow: Boolean = false,
        driveKeyboard: Boolean = false,
    ) {
        history.add("抽纸")
        history.add("牛奶")
        val config = SearchPageConfig(api, api, SearchDraftTexts, history, query, "jd", showSuggestions = true)
        val contents: @Composable () -> Unit =
            {
                root = LocalView.current
                CouliTheme(darkTheme = narrow) {
                    Box(if (narrow) Modifier.widthIn(max = 320.dp) else Modifier) { SearchScreen(config) }
                }
            }
        rule.setContent { if (driveKeyboard) InterceptPlatformTextInput(keyboardDriver, contents) else contents() }
    }

    @Test fun restartingTheKeyboardRetiresTheOldConnectionWithoutLockingTheNewOne() {
        show(driveKeyboard = true)
        val input = rule.onNodeWithTag(SearchTags.INPUT)
        input.performClick()
        val first = connection()
        rule.runOnIdle { assertTrue(first.setComposingText("niu", 1)) }
        rule.onNodeWithTag(SearchTags.SUBMIT).assertIsNotEnabled()

        val second = connection()
        rule.runOnIdle {
            first.commitText("迟到的旧词", 1)
            first.performEditorAction(EditorInfo.IME_ACTION_SEARCH)
            first.closeConnection()
        }
        input.assertTextEquals("niu")
        rule.onNodeWithTag(SearchTags.SUBMIT).assertIsEnabled()
        assertEquals(listOf("getSearchHotWords"), api.calls.map { it.operationId })
        rule.runOnIdle {
            assertTrue(second.setComposingRegion(0, 3))
            assertTrue(second.commitText("牛奶", 1))
        }
        input.assertTextEquals("牛奶")
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.onNodeWithText("没有找到相关商品").assertExists()
        assertEquals(listOf("getSearchHotWords", "searchProducts"), api.calls.map { it.operationId })
    }

    @Test fun releasingThePhysicalEnterKeyEndsTheCandidateGuard() {
        show(driveKeyboard = true)
        rule.onNodeWithTag(SearchTags.INPUT).performClick()
        val keyboard = connection()
        rule.runOnIdle {
            assertTrue(keyboard.setComposingText("shu", 1))
            root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            assertTrue(keyboard.commitText("书", 1))
            root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            keyboard.performEditorAction(EditorInfo.IME_ACTION_SEARCH)
        }
        rule.onNodeWithText("没有找到相关商品").assertExists()
        assertEquals(listOf("getSearchHotWords", "searchProducts"), api.calls.map { it.operationId })
        assertEquals("q=" + percentEncode("书") + "&platform=jd&sort=relevance", api.calls.last().query)
    }

    @Test fun choosingAChineseCandidateDoesNotSubmitUntilTheNextAction() {
        show(driveKeyboard = true)
        val input = rule.onNodeWithTag(SearchTags.INPUT)
        input.performClick()
        val keyboard = connection()
        rule.runOnIdle {
            assertTrue(keyboard.setComposingText("niu", 1))
            keyboard.performEditorAction(EditorInfo.IME_ACTION_SEARCH)
        }
        input.assertTextEquals("niu")
        rule.onNodeWithTag(SearchTags.SUBMIT).assertIsNotEnabled()
        assertEquals(listOf("getSearchHotWords"), api.calls.map { it.operationId })

        // 有的键盘在确认候选字的同一轮事件紧接着发搜索动作。
        rule.runOnIdle {
            assertTrue(keyboard.commitText("牛奶", 1))
            keyboard.performEditorAction(EditorInfo.IME_ACTION_SEARCH)
        }
        input.assertTextEquals("牛奶")
        assertEquals(listOf("getSearchHotWords"), api.calls.map { it.operationId })
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.onNodeWithText("没有找到相关商品").assertExists()
        assertEquals(listOf("getSearchHotWords", "searchProducts"), api.calls.map { it.operationId })
        assertEquals("q=" + percentEncode("牛奶") + "&platform=jd&sort=relevance", api.calls.last().query)
    }

    @Test fun aFreshSearchKeyAfterTheCompositionWindowSubmitsOnlyTheChosenWord() {
        show(driveKeyboard = true)
        val input = rule.onNodeWithTag(SearchTags.INPUT)
        input.performClick()
        val keyboard = connection()
        rule.runOnIdle { assertTrue(keyboard.setComposingText("cha", 1)) }
        input.assertTextEquals("cha")
        rule.runOnIdle { assertTrue(keyboard.commitText("茶叶", 1)) }
        input.assertTextEquals("茶叶")
        assertEquals(listOf("getSearchHotWords"), api.calls.map { it.operationId })
        val committed = SystemClock.uptimeMillis()
        rule.waitUntil { SystemClock.uptimeMillis() - committed >= 300L }
        rule.runOnIdle { keyboard.performEditorAction(EditorInfo.IME_ACTION_SEARCH) }
        rule.onNodeWithText("没有找到相关商品").assertExists()
        assertEquals(listOf("getSearchHotWords", "searchProducts"), api.calls.map { it.operationId })
        assertEquals("q=" + percentEncode("茶叶") + "&platform=jd&sort=relevance", api.calls.last().query)
    }

    @Test fun suggestionsAreLocalAndOneTapSubmitsOneQuery() {
        show()
        val input = rule.onNodeWithTag(SearchTags.INPUT)
        input.performTextInput("牛")
        rule.onAllNodesWithText("牛奶").assertCountEquals(1)
        rule.onNodeWithText("抽纸").assertDoesNotExist()
        rule.onNodeWithText("牛肉干").assertIsDisplayed()
        assertEquals(listOf("getSearchHotWords"), api.calls.map { it.operationId })
        rule.onNodeWithText("牛肉干").performClick()
        rule.onNodeWithText("没有找到相关商品").assertIsDisplayed()
        assertEquals(listOf("getSearchHotWords", "searchProducts"), api.calls.map { it.operationId })
    }

    @Test fun editingOnANarrowDarkPageCanCancelOrUseTheImeToSearch() {
        show(query = "牛奶", narrow = true)
        rule.onNodeWithTag(SearchTags.COUPON).performClick()
        rule.onNodeWithText("清除筛选条件").performScrollTo().performClick()
        rule.onNodeWithText("重新搜索").performScrollTo().performClick()
        val input = rule.onNodeWithTag(SearchTags.INPUT)
        input.performTextReplacement("咖啡")
        rule.onNodeWithContentDescription("返回").performClick()
        input.assertTextEquals("牛奶")
        assertEquals(3, api.calls.size)
        rule.onNodeWithTag(SearchTags.CLEAR).performClick()
        input.performTextInput("咖啡")
        input.performImeAction()
        rule.onNodeWithText("没有找到相关商品").assertExists()
        assertEquals(4, api.calls.size)
        val last = api.calls.last()
        assertEquals("q=" + percentEncode("咖啡") + "&platform=jd&sort=relevance", last.query)
    }

    @Test fun clearingHistoryNeedsConfirmationAndDoesNotSearch() {
        show()
        rule.onNodeWithTag(SearchTags.HISTORY_CLEAR).performClick()
        rule.onNodeWithText("清空搜索历史？").assertIsDisplayed()
        assertEquals(2, history.items.size)
        rule.onNode(hasText("清空") and hasAnyAncestor(isDialog())).performClick()
        rule.onNodeWithTag(SearchTags.HISTORY_CLEAR).assertDoesNotExist()
        assertEquals(emptyList<String>(), history.items)
        assertEquals(listOf("getSearchHotWords"), api.calls.map { it.operationId })
    }
}

private class DeviceSearch :
    PageApi,
    SearchConfigPort {
    val calls = mutableListOf<ApiCall>()

    override suspend fun send(call: ApiCall): ApiResult {
        calls += call
        val data =
            when (call.operationId) {
                "getSearchHotWords" -> """{"hot_words":[{"text":"牛奶"},{"text":"牛肉干"}]}"""
                "searchProducts" -> """{"items":[],"fallback_items":[],"has_more":false,"next_cursor":null}"""
                else -> error(call.operationId)
            }
        return ApiResult.Success(Json.parseToJsonElement(data), "device-search", null)
    }

    override fun cancelOwned(owner: CallOwnership) = Unit

    override fun epochs() = CallEpochs(0, 0)

    override fun statusLayers() = Json.parseToJsonElement("""{"current":{"taobao":"on","jd":"on","pdd":"on"}}""").jsonObject

    override fun refresh() = Unit

    override fun issuedMark() = 0L

    override fun appliedMark() = 0L

    override fun subscribe(listener: () -> Unit): () -> Unit = {}
}
