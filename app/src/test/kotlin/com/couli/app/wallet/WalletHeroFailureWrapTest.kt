package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 余额取不到时主卡里的【重试】与【提现】（BR-TEXT-10 细则「金额缺失」；规格 app-wallet §2、§6 大字号与窄屏）：字都在一行里完整显示，
 * 触控高度不少于 48，不超出卡片；放得下时并排，放不下时换行。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletHeroFailureWrapTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WalletVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun bothButtonsStaySideBySideAtTheUsualSize() {
        launch(fontScale = 1f)
        assertSideBySide(RETRY)
        startRetry()
        assertSideBySide(LOADING)
    }

    /** 最窄的常规屏加最大字号：两种字都还放得下，仍然并排。 */
    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun bothButtonsStaySideBySideOnANarrowScreenWithLargeText() {
        launch(fontScale = 2f)
        assertSideBySide(RETRY)
        startRetry()
        assertSideBySide(LOADING)
    }

    /** 更窄的窗口（折叠屏外屏、分屏）：按钮字变长后一行放不下，两个按钮仍各自完整。 */
    @Test
    @Config(qualifiers = "w280dp-h844dp-xhdpi")
    fun bothButtonsStayWholeWhenTheyNoLongerFitOneLine() {
        launch(fontScale = 2f)
        assertWhole(RETRY)
        startRetry()
        assertWhole(LOADING)
    }

    private fun launch(fontScale: Float) {
        host.api.answer = WalletVisualFixtures.ok(JsonObject(WalletVisualFixtures.summary() - "withdrawable_fen"))
        host.launch(fontScale = fontScale)
    }

    /** 点【重试】，请求挂着：按钮字变「加载中」。 */
    private fun startRetry() {
        host.api.hold = CompletableDeferred()
        rule.walletText(RETRY).performClick()
        rule.waitForIdle()
    }

    private fun button(label: String): Rect =
        rule
            .onNode(
                SemanticsMatcher("按钮 $label") { node ->
                    SemanticsActions.OnClick in node.config && node.walletDescendants().any { it.walletRenderedText() == label }
                },
                useUnmergedTree = true,
            ).walletBounds()

    private fun assertWhole(retryLabel: String) {
        val card = rule.walletTag(WalletTags.WALLET_HERO)
        val density = card.walletDp()
        listOf(retryLabel, WITHDRAW).forEach { label ->
            val text = rule.walletText(label)
            assertEquals("「$label」不折行", 1, text.walletTextLayout().lineCount)
            text.assertWalletTextWhole()
            val bounds = button(label)
            assertTrue("「$label」触控高度 ${bounds.height / density}", bounds.height / density >= MIN_TOUCH)
            val inside = card.walletBounds()
            assertTrue(
                "「$label」$bounds 在卡片 $inside 里",
                bounds.left >= inside.left && bounds.right <= inside.right && bounds.bottom <= inside.bottom,
            )
        }
        assertFalse("两个按钮不重叠", button(retryLabel).overlaps(button(WITHDRAW)))
    }

    private fun assertSideBySide(retryLabel: String) {
        assertWhole(retryLabel)
        val retry = button(retryLabel)
        val withdraw = button(WITHDRAW)
        assertEquals("同一行", retry.center.y, withdraw.center.y, 1f)
        assertTrue("【重试】在【提现】左边", retry.right < withdraw.left)
    }

    private companion object {
        const val RETRY = "重试"
        const val LOADING = "加载中"
        const val WITHDRAW = "提现"
        const val MIN_TOUCH = 47.5f
    }
}
