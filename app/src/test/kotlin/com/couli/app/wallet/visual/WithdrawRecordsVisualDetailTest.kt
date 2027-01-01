package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.productPixels
import com.couli.app.product.textLayout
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
class WithdrawRecordsVisualDetailTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { WithdrawRecordsVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun w24FailureReasonAndReturnAreTwoBodyLinesInsideOneMutedBlock() {
        host.launch("failed", focus = "FAILED")
        val reason = rule.recordText("收款支付宝账号状态异常", "FAILED").assertIsDisplayed()
        val returned = rule.recordText("¥8 已退回可提现余额，可修改收款账号后重新提现", "FAILED").assertIsDisplayed()
        listOf(reason, returned).forEach {
            val style = it.textLayout().layoutInput.style
            assertEquals(14f, style.fontSize.value, .01f)
            assertEquals(host.colors.getValue("text.primary"), style.color)
        }
        val first = reason.fetchSemanticsNode().boundsInRoot
        val second = returned.fetchSemanticsNode().boundsInRoot
        assertTrue(first.bottom <= second.top)
        val between = Rect(first.left, first.bottom, first.right, second.top)
        val muted = rule.productPixels().recordColorCount(between, host.colors.getValue("background.muted").toArgb())
        assertTrue("两句在同一块浅灰底里", muted > between.width * between.height * .8f)
    }

    @Test fun w24FrozenSupplementIsTwelveSecondary() {
        host.launch("pending", focus = "PENDING")
        val frozen = rule.recordText("¥10 已冻结", "PENDING").textLayout()
        assertEquals(12f, frozen.layoutInput.style.fontSize.value, .01f)
        assertEquals(host.colors.getValue("text.secondary"), frozen.layoutInput.style.color)
    }

    /** 从上到下：卡头、一条分隔线、三步进度、说明、明细、小字、【修改收款账号】、【联系客服】。 */
    @Test fun w25ExpandedCardRunsHeaderProgressSentenceDetailsNoteThenButtons() {
        host.launch("failed", focus = "FAILED")
        val blocks =
            listOf(
                rule.recordText("提现 ¥8", "FAILED"),
                rule.onNodeWithTag("record_progress"),
                rule.recordText("收款支付宝账号状态异常", "FAILED"),
                rule.onNodeWithTag(WalletTags.RECORD_DETAIL_PREFIX + "FAILED"),
                rule.recordText("对结果有疑问可以联系客服", "FAILED"),
                rule.onNodeWithTag(WalletTags.RECORD_CHANGE_ACCOUNT),
                rule.onNodeWithTag(WalletTags.RECORD_CS),
            ).map { it.fetchSemanticsNode() }
        blocks.zipWithNext().forEach { (a, b) -> assertTrue("顺序不对：$a / $b", a.boundsInRoot.bottom <= b.boundsInRoot.top) }
        val d =
            blocks
                .first()
                .layoutInfo.density.density
        val card = rule.record("FAILED").fetchSemanticsNode().boundsInRoot
        val rect = Rect(card.left + 16 * d, blocks[0].boundsInRoot.bottom, card.right - 16 * d, blocks[1].boundsInRoot.top)
        val line = rule.productPixels().recordColorCount(rect, host.colors.getValue("border.subtle").toArgb())
        assertTrue("卡头与进度之间有一条分隔线", line >= rect.width * d * .75f && line <= rect.width * d * 1.5f)
    }

    @Test fun w26ValuesAreEndAlignedTabularWithEightDpRowGaps() {
        host.launch("independent", focus = "INDEPENDENT")
        val detailTag = WalletTags.RECORD_DETAIL_PREFIX + "INDEPENDENT"
        val values = listOf("¥1.23", "¥4.56", "¥98.76")
        val nodes = values.map { value -> rule.onNode(hasText(value) and hasAnyAncestor(hasTestTag(detailTag)), true) }
        nodes.forEach {
            val style = it.textLayout().layoutInput.style
            assertEquals(androidx.compose.ui.text.style.TextAlign.End, style.textAlign)
            assertTrue("明细等宽数字", style.fontFeatureSettings.orEmpty().contains("tnum"))
        }
        val first = nodes[0].fetchSemanticsNode()
        val second = nodes[1].fetchSemanticsNode()
        assertEquals(8f, (second.boundsInRoot.top - first.boundsInRoot.bottom) / first.layoutInfo.density.density, 1f)
    }

    @Test fun w27TradeNumberLabelAboveNumberAndCopyHasFourteenMediumLinkText() {
        host.launch("paid", focus = "PAID")
        val label = rule.recordText("交易流水号", "PAID").performScrollTo().fetchSemanticsNode()
        val number = rule.recordText("20260928200040011100", "PAID").fetchSemanticsNode()
        assertTrue("标签和号码分两行", label.boundsInRoot.bottom <= number.boundsInRoot.top)
        val copy = rule.recordText("复制", "PAID").textLayout()
        assertEquals(14f, copy.layoutInput.style.fontSize.value, .01f)
        assertEquals(
            500,
            copy.layoutInput.style.fontWeight
                ?.weight,
        )
        assertEquals(host.colors.getValue("text.link"), copy.layoutInput.style.color)
    }

    @Test fun w28ChangeAccountIsAFullWidthPrimaryButtonBetweenDetailsAndService() {
        host.launch("failed", focus = "FAILED")
        val button = rule.onNodeWithTag(WalletTags.RECORD_CHANGE_ACCOUNT).fetchSemanticsNode()
        val label = rule.recordText("修改收款账号", "FAILED")
        val d = button.layoutInfo.density.density
        val card = rule.record("FAILED").fetchSemanticsNode().boundsInRoot
        val detail = rule.onNodeWithTag(WalletTags.RECORD_DETAIL_PREFIX + "FAILED").fetchSemanticsNode()
        val service = rule.onNodeWithTag(WalletTags.RECORD_CS).fetchSemanticsNode()
        assertTrue("修改账号在明细之后", button.boundsInRoot.top >= detail.boundsInRoot.bottom)
        assertTrue("修改账号在联系客服之上", button.boundsInRoot.bottom <= service.boundsInRoot.top)
        assertEquals(card.width - 32 * d, button.boundsInRoot.width, d)
        assertTrue(button.touchBoundsInRoot.height >= 48 * d)
        assertEquals(
            14f,
            label
                .textLayout()
                .layoutInput.style.fontSize.value,
            .01f,
        )
        assertEquals(
            500,
            label
                .textLayout()
                .layoutInput.style.fontWeight
                ?.weight,
        )
        val interior =
            Rect(
                button.boundsInRoot.left + 8 * d,
                button.boundsInRoot.top + 8 * d,
                button.boundsInRoot.right - 8 * d,
                button.boundsInRoot.bottom - 8 * d,
            )
        assertTrue(
            "主按钮实底",
            rule.productPixels().recordColorCount(
                interior,
                host.colors.getValue("button.primary.default.background").toArgb(),
            ) > interior.width * interior.height * .65f,
        )
    }

    @Test fun w29ServiceHasLinkToneAndMediumWeightAfterDetails() {
        host.launch("pending", focus = "PENDING")
        val service = rule.recordText("联系客服", "PENDING").performScrollTo()
        assertEquals(
            host.colors.getValue("text.link"),
            service
                .textLayout()
                .layoutInput.style.color,
        )
        assertEquals(
            14f,
            service
                .textLayout()
                .layoutInput.style.fontSize.value,
            .01f,
        )
        assertEquals(
            500,
            service
                .textLayout()
                .layoutInput.style.fontWeight
                ?.weight,
        )
        assertTrue(
            service.fetchSemanticsNode().boundsInRoot.top >=
                rule
                    .recordText("2026-10-12 10:00", "PENDING")
                    .fetchSemanticsNode()
                    .boundsInRoot.bottom,
        )
    }
}
