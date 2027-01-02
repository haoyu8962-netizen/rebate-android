package com.couli.app.clipboard

import android.app.Application
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClipboardInlineVisualTest {
    @get:Rule val rule = createComposeRule()
    private val driver by lazy { ClipboardVisualDriver(rule) }

    @After fun close() = driver.close()

    @Test fun unrecognizedIsOneSentenceAboveAnOutlinedButton() {
        driver.launch()
        driver.parse(ClipboardVisualFixtures.unrecognized())
        assertSentence("这个链接或口令暂时识别不了", "用商品名搜索")
    }

    @Test fun noAnswerIsOneSentenceAboveAnOutlinedRetry() {
        driver.launch()
        driver.parse(ApiResult.TransportFailure("io", null, null, false))
        assertSentence("内容没有加载出来，请重试", "重试")
    }

    @Test fun retryReusesApprovedCandidateWithoutRereadingClipboard() {
        driver.launch()
        driver.parse(ApiResult.TransportFailure("io", null, null, false))
        val first =
            driver.host.api.calls
                .single { it.operationId == "parseInput" }
        val reads = driver.host.system.reads
        driver.host.api.reply = { ClipboardVisualFixtures.cards(ClipboardVisualFixtures.card()) }
        driver.host.system.content =
            com.couli.core.clipboard.ClipRead
                .Text("https://item.taobao.com/item.htm?id=999999")
        rule.onNodeWithTag(ACTION).performTouchInput { click() }
        driver.host.idle()
        val calls =
            driver.host.api.calls
                .filter { it.operationId == "parseInput" }
        assertEquals(2, calls.size)
        assertEquals(first.body, calls.last().body)
        assertEquals(reads, driver.host.system.reads)
        rule.onNodeWithTag(ClipboardScreens.CARD_PREFIX + 0).assertIsDisplayed()
    }

    @Test fun searchActionKeepsExistingPrefillAndDoesNotBuy() {
        driver.launch()
        driver.parse(ClipboardVisualFixtures.unrecognized())
        val before =
            driver.host.api.calls
                .toList()
        rule.onNodeWithTag(ACTION).performTouchInput { click() }
        driver.host.idle()
        assertEquals(before, driver.host.api.calls)
        assertEquals(
            JsonPrimitive("全脂纯牛奶"),
            driver.host.routing.router.lastOutcome.value
                ?.request
                ?.params
                ?.get("q"),
        )
        assertEquals(
            "Search",
            driver.host.routing.lastTrace.value
                ?.route,
        )
    }

    /** 半屏里只有一句话：标题在上，句子居中，按钮在句子下面、描边、够 48。 */
    private fun assertSentence(
        text: String,
        button: String,
    ) {
        val title =
            rule
                .onNode(hasText("你复制的商品") and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val block =
            rule
                .onNodeWithTag(ClipboardScreens.REFUSED + "_0")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val body =
            rule
                .onNode(hasText(text) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val action =
            rule
                .onNodeWithTag(ACTION)
                .assertIsDisplayed()
                .assert(hasText(button))
                .fetchSemanticsNode()
        assertTrue("标题、句子、按钮自上而下", title.bottom <= body.top && body.bottom <= action.boundsInRoot.top)
        assertEquals("句子居中", block.center.x, body.center.x, 1f)
        assertEquals("按钮居中", block.center.x, action.boundsInRoot.center.x, 1f)
        val probe = OverlayVisualProbe(rule)
        probe.assertTarget48(action)
        probe.assertOutline(action, driver.host.surface.toArgb(), driver.host.border.toArgb())
    }

    private companion object {
        const val ACTION = ClipboardScreens.REFUSED_ACTION + "_0"
    }
}
