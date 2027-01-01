package com.couli.app.wallet

import android.app.Application
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.wallet.visual.WithdrawRecordsVisualFixtures
import com.couli.app.wallet.visual.WithdrawRecordsVisualTestHost
import com.couli.feature.wallet.WalletTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 钱包首页、提现记录滚到底时，最后一行停在系统导航栏（手势条、三键）上方，不被挡住（规格 app-wallet §6、app-withdraw-records §6）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletBottomInsetTest {
    @get:Rule val rule = createComposeRule()
    private var closing: AutoCloseable? = null

    @After fun close() {
        closing?.close()
    }

    @Test fun theLastWalletRowStaysAboveTheNavigationBar() {
        val host = WalletVisualTestHost(rule).also { closing = it }
        host.env.rulesArticle = "withdraw-rules"
        host.launch()
        navigationBar()
        scrollToEnd(WalletTags.ENTRY_HELP)
        assertAboveTheBar(WalletTags.ENTRY_HELP)
    }

    @Test fun theEndOfTheRecordsStaysAboveTheNavigationBar() {
        records("list")
        assertAboveTheBar(WalletTags.RECORDS_END)
    }

    /** 翻页失败时底部的【重试】也要点得到；只有一笔记录，屏幕取矮一些才滚得动。 */
    @Config(qualifiers = "w390dp-h360dp-xhdpi")
    @Test
    fun theRecordsRetryStaysAboveTheNavigationBar() {
        val host = recordsHost()
        host.api.nextHold = null
        host.api.nextAnswer = WithdrawRecordsVisualFixtures.failure()
        host.launch("pagination", fontScale = 2f)
        navigationBar()
        scrollToEnd(WalletTags.RECORDS_LOAD_MORE)
        assertAboveTheBar(WalletTags.RECORDS_LOAD_MORE)
    }

    private fun recordsHost() = WithdrawRecordsVisualTestHost(rule).also { closing = it }

    private fun records(name: String) {
        recordsHost().launch(name, fontScale = 2f)
        navigationBar()
        scrollToEnd(WalletTags.RECORDS_END)
    }

    /** 底部有 48dp 的系统导航栏。 */
    private fun navigationBar() {
        val node = rule.onRoot().fetchSemanticsNode()
        val root: RootForTest? = node.root
        val insets =
            WindowInsetsCompat
                .Builder()
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, (BAR * density()).toInt()))
                .setVisible(WindowInsetsCompat.Type.navigationBars(), true)
                .build()
        rule.runOnUiThread { (root as ViewRootForTest).view.rootView.dispatchApplyWindowInsets(checkNotNull(insets.toWindowInsets())) }
        rule.waitForIdle()
    }

    /** 把页面一直往下滚，直到滚不动。 */
    private fun scrollToEnd(last: String) {
        val scrollable = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy)
        repeat(SCROLLS) {
            rule.onNode(scrollable, useUnmergedTree = true).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, FAR) }
            rule.waitForIdle()
        }
        val range = rule.onNode(scrollable, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("前提：内容比屏幕长，滚动过", range.value() > 0f)
        assertEquals("前提：滚到了最后一行", 1, rule.onAllNodes(hasTestTag(last), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertTrue(
            "前提：最后一行在滚动区里",
            rule.onAllNodes(scrollable and hasAnyDescendant(hasTestTag(last)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    private fun assertAboveTheBar(tag: String) {
        val screen = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val node = rule.walletTag(tag).fetchSemanticsNode()
        val bottom = node.positionInRoot.y + node.size.height
        val limit = screen.bottom - BAR * density()
        assertTrue("$tag 的下沿 $bottom 应在导航栏上沿 $limit 之上", bottom <= limit + 1f)
    }

    private fun density(): Float =
        rule
            .onRoot()
            .fetchSemanticsNode()
            .layoutInfo
            .density
            .density

    private companion object {
        const val BAR = 48
        const val SCROLLS = 6
        const val FAR = 20_000f
    }
}
