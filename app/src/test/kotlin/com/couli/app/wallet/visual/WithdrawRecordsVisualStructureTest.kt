package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.productPixels
import com.couli.app.product.textLayout
import com.couli.core.wallet.WalletDraftTexts
import com.couli.feature.wallet.WalletTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WithdrawRecordsVisualStructureTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawRecordsVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun w18ListStartsEightDpBelowNavAndSixteenFromSides() {
        host.launch("same_month")
        val list = rule.onNodeWithTag(WalletTags.RECORDS_LIST).fetchSemanticsNode()
        val month = rule.onNodeWithText("2026 年 10 月", useUnmergedTree = true).fetchSemanticsNode()
        val d = month.layoutInfo.density.density
        assertEquals(8f, (month.boundsInRoot.top - list.boundsInRoot.top) / d, 1f)
        assertEquals(
            16f,
            (
                rule
                    .record("PENDING")
                    .fetchSemanticsNode()
                    .boundsInRoot.left - list.boundsInRoot.left
            ) / d,
            1f,
        )
    }

    @Test fun w19MonthIsTwelveRegularSecondaryAndInsetFour() {
        host.launch("same_month")
        val month = rule.onNodeWithText("2026 年 10 月", useUnmergedTree = true)
        val layout = month.textLayout()
        assertEquals(12f, layout.layoutInput.style.fontSize.value, .01f)
        assertEquals(
            400,
            layout.layoutInput.style.fontWeight
                ?.weight ?: 400,
        )
        assertEquals(host.colors.getValue("text.secondary"), layout.layoutInput.style.color)
        val node = month.fetchSemanticsNode()
        assertTrue(node.config.contains(SemanticsProperties.Heading))
        assertEquals(
            4f,
            (
                node.boundsInRoot.left -
                    rule
                        .record("PENDING")
                        .fetchSemanticsNode()
                        .boundsInRoot.left
            ) /
                node.layoutInfo.density.density,
            1f,
        )
    }

    @Test fun w20EachRecordIsItsOwnCardTwelveDpApartUnderOneMonthTitle() {
        host.launch("same_month")
        val a = rule.record("PENDING").fetchSemanticsNode()
        val b = rule.record("FAILED").fetchSemanticsNode()
        assertEquals("同月只写一次月份", 1, rule.drawnTexts().count { it == "2026 年 10 月" })
        val d = a.layoutInfo.density.density
        assertEquals("每笔一张卡，卡间留白 12", 12f, (b.boundsInRoot.top - a.boundsInRoot.bottom) / d, 1f)
        val title = rule.recordText("提现 ¥10", "PENDING").fetchSemanticsNode()
        assertEquals("收起行上留白12", 12f, (title.boundsInRoot.top - a.boundsInRoot.top) / d, 1f)
        val x = a.boundsInRoot.left + 20 * d
        val gap = Rect(x, a.boundsInRoot.bottom, x + 30 * d, b.boundsInRoot.top)
        val canvas = rule.productPixels().recordColorCount(gap, host.colors.getValue("background.canvas").toArgb())
        assertTrue("两张卡之间露出画布色", canvas > gap.width * gap.height * .5f)
    }

    @Test fun w20MonthBoundaryIsShanghaiAndRowsHaveUniqueIds() {
        host.launch("boundary")
        rule.onNodeWithText("2026 年 10 月", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(
            listOf("BOUNDARY"),
            host.controller.state.value.items
                .map { it.withdrawalId },
        )
        host.assertCalls("listWithdrawals")
    }

    @Test fun w22CollapsedOnlyFirstLineButSpokenNameRetainsFrozenAmount() {
        host.launch("pending")
        val item =
            host.controller.state.value.items
                .single()
        val lines =
            com.couli.core.wallet.WithdrawalText
                .render(
                    com.couli.core.wallet.WithdrawalText
                        .of(item, null, WalletDraftTexts, WithdrawRecordsVisualFixtures.now),
                    WalletDraftTexts,
                )
        assertEquals("预计 10-15 10:00 前完成审核", lines.first())
        rule.recordText(lines.first(), "PENDING").assertIsDisplayed()
        listOf(WalletDraftTexts.text("withdraw.sla_default"), "¥10 已冻结").forEach { note ->
            assertTrue("前置：$note 仍在完整副文案里", note in lines)
            assertTrue("$note 只进读屏或展开", rule.drawnTexts().none { it.contains(note) })
            listOf(false, true).forEach { unmerged ->
                val names =
                    rule
                        .onAllNodes(
                            androidx.compose.ui.test
                                .hasContentDescription(note, substring = true),
                            unmerged,
                        ).fetchSemanticsNodes()
                assertEquals("整行完整读屏且不重复：$note", 1, names.size)
            }
        }
    }

    @Test fun w22CollapsedFailureKeepsFirstRenderedSentenceIncludingSemicolon() {
        host.launch("failed")
        rule.recordText("收款支付宝账号状态异常；¥8 已退回可提现余额，可修改收款账号后重新提现", "FAILED").assertIsDisplayed()
        assertEquals(
            host.colors.getValue("text.primary"),
            rule
                .recordText(
                    "收款支付宝账号状态异常；¥8 已退回可提现余额，可修改收款账号后重新提现",
                    "FAILED",
                ).textLayout()
                .layoutInput.style.color,
        )
    }

    @Test fun w23ExpandedHeaderKeepsTheCollapsedTitleAndNeverRepeatsTheAmount() {
        host.launch("same_month")
        val before =
            rule
                .recordText("提现 ¥8", "FAILED")
                .textLayout()
                .layoutInput.style
        host.toggle("FAILED")
        val card = rule.record("FAILED").fetchSemanticsNode()
        val previous = rule.record("PENDING").fetchSemanticsNode()
        val d = card.layoutInfo.density.density
        assertEquals("展开后仍与上一张卡隔 12", 12f, (card.boundsInRoot.top - previous.boundsInRoot.bottom) / d, 1f)
        val title = rule.recordText("提现 ¥8", "FAILED")
        assertEquals("展开不换标题样式", before, title.textLayout().layoutInput.style)
        assertTrue(before.fontFeatureSettings.orEmpty().contains("tnum"))
        rule.recordText("申请金额", "FAILED").assertDoesNotExist()
        rule.recordText("¥8", "FAILED").assertDoesNotExist()
        // 三步进度里没成功的一步也写状态标题；这里只看卡头那一个
        val inProgress = hasAnyAncestor(hasTestTag("record_progress"))
        val inCard = hasAnyAncestor(hasTestTag(WalletTags.RECORD_PREFIX + "FAILED"))
        val pill = rule.onNode(hasText("打款未成功") and inCard and !inProgress, useUnmergedTree = true)
        assertEquals("状态标签紧跟在金额后面", title.fetchSemanticsNode().boundsInRoot.right, pill.fetchSemanticsNode().boundsInRoot.left, 40 * d)
    }

    @Test fun w30EndLabelIsCenteredInList() {
        host.launch("pending")
        val end = rule.onNodeWithTag(WalletTags.RECORDS_END, useUnmergedTree = true).textLayout()
        assertEquals(androidx.compose.ui.text.style.TextAlign.Center, end.layoutInput.style.textAlign)
    }
}
