package com.couli.feature.search

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 搜索框与价格区间的快速输入：真实页面接真实 ViewModel。打字期间把页面的生命周期降到 CREATED，界面收不到 StateFlow 的新值
 * （等同于设备卡顿时回写晚到），打完再恢复。界面与提交出去的内容都必须是按键的先后次序。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w411dp-h914dp-xxhdpi")
class LateEchoTypingTest {
    @get:Rule val rule = createComposeRule()

    private val calls = mutableListOf<String>()
    private val lifecycle =
        object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }

    @Before
    fun resumed() {
        lifecycle.lifecycle.currentState = Lifecycle.State.RESUMED
    }

    private fun show(query: String?) {
        val config = SearchPageConfig(api = Api(), config = OnlyTaobao, texts = Texts, history = SearchHistory(), query = query)
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycle) { CouliTheme { SearchScreen(config) } }
        }
        rule.waitForIdle()
    }

    private fun typeFast(
        tag: String,
        text: String,
    ) {
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { lifecycle.lifecycle.currentState = Lifecycle.State.CREATED }
        text.forEach {
            rule.onNodeWithTag(tag).performTextInput(it.toString())
            rule.mainClock.advanceTimeByFrame()
        }
        rule.runOnUiThread { lifecycle.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    private fun shown(tag: String) =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text

    @Test
    fun searchKeywordKeepsTheTypedOrderAndIsSubmittedAsTyped() {
        show(query = null)
        typeFast(SearchTags.INPUT, "milk250ml")
        assertEquals("milk250ml", shown(SearchTags.INPUT))
        rule.onNodeWithTag(SearchTags.SUBMIT).performClick()
        rule.waitForIdle()
        assertTrue("提交的是屏幕上的字：$calls", calls.any { it.contains("q=milk250ml") })
        // 清空后马上能接着输
        rule.onNodeWithTag(SearchTags.CLEAR).performClick()
        rule.waitForIdle()
        assertEquals("", shown(SearchTags.INPUT))
        typeFast(SearchTags.INPUT, "tea")
        assertEquals("tea", shown(SearchTags.INPUT))
    }

    @Test
    fun priceRangeKeepsTheTypedOrder() {
        show(query = "milk")
        rule.onNodeWithTag(SearchTags.PRICE).performClick()
        rule.waitForIdle()
        typeFast(SearchTags.PRICE_MIN, "12.5")
        typeFast(SearchTags.PRICE_MAX, "340")
        assertEquals("12.5", shown(SearchTags.PRICE_MIN))
        assertEquals("340", shown(SearchTags.PRICE_MAX))
    }

    private inner class Api : PageApi {
        override suspend fun send(call: ApiCall): ApiResult {
            calls += call.query.orEmpty()
            val item =
                """{"product_key":"tb:1","platform":"taobao","title":"item","price_fen":3990,"coupon_fen":1000,"final_price_fen":2990,""" +
                    """"rebate_min_fen":269,"rebate_max_fen":269,"rebate_basis":"normal","disclaimer_keys":["price_basis"],""" +
                    """"age_sec":12,"cta":{"text_key":"btn.buy.rebate"},"availability":"ok"}"""
            val body = """{"items":[$item],"next_cursor":null,"has_more":false,"fallback_items":[]}"""
            return ApiResult.Success(Json.parseToJsonElement(body), "0199a3b4-5c6d-7e8f-9a0b-1c2d3e000123", null)
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs(): CallEpochs = CallEpochs(0, 0)
    }

    private object OnlyTaobao : SearchConfigPort {
        override fun statusLayers(): JsonObject = Json.parseToJsonElement("""{"current":{"taobao":"on"}}""").jsonObject

        override fun refresh() = Unit

        override fun issuedMark(): Long = 0

        override fun appliedMark(): Long = 0

        override fun subscribe(listener: () -> Unit): () -> Unit = {}
    }

    private object Texts : SearchTexts {
        override fun text(key: String): String = DefaultTexts.text(key) ?: DefaultTexts.fallback(key) ?: key

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String = vars.entries.fold(text(key)) { text, (name, value) -> text.replace("{$name}", value) }
    }
}
