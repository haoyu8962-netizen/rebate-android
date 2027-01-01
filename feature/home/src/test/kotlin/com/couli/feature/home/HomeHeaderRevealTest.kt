package com.couli.feature.home

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.home.HomeCall
import com.couli.core.home.HomeContractPort
import com.couli.core.network.ApiResult
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 头部有新的一条提示时列表回到顶部：加载失败的首页同样如此；回顶不算「用户滚动过」（G16 ③）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class HomeHeaderRevealTest {
    @get:Rule
    val rule = createComposeRule()

    private val page = CompletableDeferred<ApiResult>()
    private val port =
        object : HomeContractPort {
            override suspend fun getPage(
                pageKey: String,
                call: HomeCall,
            ): ApiResult = page.await()

            override suspend fun listSectionItems(
                pageKey: String,
                sectionId: String,
                cursor: String?,
                call: HomeCall,
            ): ApiResult = HomeTestKit.items(0, 4, null)
        }
    private val timers = ManualTimers { HomeTestKit.NOON }
    private var prompt by mutableStateOf<Long?>(null)

    private fun idle() =
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }

    /** 网络迟迟不回，等满 1.5 秒后显示包内默认；[bundled] 为 null 时就是加载失败。 */
    private fun launch(bundled: String?): HomeController {
        val controller = HomeController(FakeHost.IDENTITY, testDeps(port = port, timers = timers, bundled = { bundled }))
        rule.setContent {
            CouliTheme(darkTheme = false) {
                HomeSduiScreen(
                    controller,
                    FakeSignals(),
                    header = {
                        item(key = HomeListKeys.header("prompt")) {
                            if (prompt != null) Box(Modifier.fillMaxWidth().height(80.dp).testTag(PROMPT))
                        }
                        item(key = HomeListKeys.header("tall")) { Spacer(Modifier.height(1_600.dp)) }
                    },
                    headerReveal = prompt,
                )
            }
        }
        rule.runOnUiThread { controller.start() }
        idle()
        rule.runOnUiThread { timers.fire(HomeTestKit.NOON + 1_500) }
        idle()
        return controller
    }

    private fun show(id: Long?) {
        rule.runOnUiThread { prompt = id }
        idle()
    }

    private fun scrollDown() {
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        idle()
    }

    @Test
    fun aNewPromptIsInViewOnTheLoadFailedHome() {
        val controller = launch(bundled = null)
        assertTrue("前提：加载失败", controller.state.value.loadFailed)
        // 停在最上面时出现，也从它自己开始显示
        show(1)
        rule.onNodeWithTag(PROMPT).assertIsDisplayed()
        // 同一条：滚走以后不再带回来
        scrollDown()
        assertFalse(rule.onNodeWithTag(PROMPT).isDisplayed())
        show(null)
        rule.onNodeWithTag(HomeTags.LOAD_FAILED).assertIsDisplayed()
        // 新的一条
        show(2)
        rule.onNodeWithTag(PROMPT).assertIsDisplayed()
    }

    @Test
    fun bringingAPromptIntoViewIsNotAUserScroll() {
        val controller = launch(bundled = HomeTestKit.golden("default_home").toString())
        assertEquals("前提：先显示包内默认", "default", controller.state.value.showing)
        show(1)
        rule.onNodeWithTag(PROMPT).assertIsDisplayed()
        rule.runOnUiThread { page.complete(HomeTestKit.ok(HomeTestKit.golden("main_v3"))) }
        idle()
        assertEquals("用户没有动过首页，网络版照常换上", "network", controller.state.value.showing)
        rule.onNodeWithTag(PROMPT).assertIsDisplayed()
    }

    private companion object {
        const val PROMPT = "prompt-sample"
    }
}
