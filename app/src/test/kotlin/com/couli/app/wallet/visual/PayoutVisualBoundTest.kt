package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.font.FontWeight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.productPixels
import com.couli.core.wallet.WalletDraftTexts
import com.couli.feature.wallet.WalletTags
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 已绑定卡（改进稿 cashForm.payee）与 W78 / W86：更换按钮置灰只加拒绝（G-W21），change(shownVersion, account) 票据与零写由真实点击守住。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PayoutVisualBoundTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PayoutIdentityVisualHost(rule) }
    private val p by lazy { PayoutIdentityProbe(rule) }

    @After fun close() = host.close()

    @Test fun w69BoundCardStartsEightBelowNavbar() {
        bound("boundAlipay")
        val d = density()
        val card = p.tag(WalletTags.PAYOUT_BOUND).fetchSemanticsNode().boundsInRoot
        assertEquals(8f, (card.top - p.navBottom(t("payout.title"))) / d, 1f)
        assertEquals(16f, card.left / d, 1f)
    }

    @Test fun boundCardTitleIsSemiboldHeadingWithoutMethodChip() {
        bound("boundAlipay")
        val title = t("payout.current")
        val style = p.style(title)
        assertEquals(17f, style.fontSize.value, .01f)
        assertEquals(FontWeight.W600, style.fontWeight)
        assertEquals(host.color("text.primary"), style.color)
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        assertEquals("「当前收款账号」是标题", 1, rule.onAllNodes(hasText(title) and heading).fetchSemanticsNodes().size)
        assertTrue("方式在标题下面一行，不再是标题右侧的标签", p.bounds(t("payout.channel.alipay")).top >= p.bounds(title).bottom)
    }

    @Test fun alipayRowIsMethodThenMaskedAccount() = accountRow("boundAlipay", t("payout.channel.alipay"), "138****5678")

    @Test fun bankRowIsMethodThenBankAndServerMaskedTail() = accountRow("boundBank", t("payout.channel.bank_card"), "招商银行 尾号 1234")

    /** 不认识的方式：只显示脱敏串，标签写「收款账号」，不出【更换收款账号】。 */
    @Test fun unknownMethodShowsMaskedAccountWithoutChange() {
        val account = PayoutIdentityVisualFixtures.payout("boundAlipay").jsonObject
        host.api.payout = PayoutIdentityVisualFixtures.ok(JsonObject(account + ("payout_method" to JsonPrimitive("future_channel"))))
        host.launch(PayoutIdentityPage.PAYOUT)
        val shown = p.bounds("138****5678")
        val label = rule.onAllNodes(hasText(t("payout.title")), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        assertTrue("同一行的标签是「收款账号」：$label", label.any { kotlin.math.abs(it.center.y - shown.center.y) <= 2 * density() })
        p.tag(WalletTags.PAYOUT_CHANGE).assertDoesNotExist()
    }

    @Test fun w77DetailRowsAreJustifiedWithTabularValuesOnTheRight() {
        bound("boundAlipay")
        val d = density()
        assertEquals("标签靠左（卡 16 + 内距 16）", 32f, p.glyphLeft(t("payout.payee_label")) / d, 1f)
        listOf("**三", WalletDraftTexts.format("payout.remaining", mapOf("n" to "2"))).forEach {
            assertEquals("W77 值靠右：$it", 358f, p.glyphRight(it) / d, 1.5f)
            assertTrue(
                "W77 值等宽：$it",
                p
                    .style(it)
                    .fontFeatureSettings
                    .orEmpty()
                    .contains("tnum"),
            )
            assertEquals(host.color("text.primary"), p.style(it).color)
        }
        assertEquals(host.color("text.secondary"), p.style(t("payout.payee_label")).color)
        assertEquals(14f, p.style(t("payout.remaining_label")).fontSize.value, .01f)
    }

    @Test fun changeIsATonalButtonBelowTheCard() {
        bound("boundAlipay")
        val d = density()
        val node = p.tag(WalletTags.PAYOUT_CHANGE).fetchSemanticsNode()
        val button = node.boundsInRoot
        val card = p.tag(WalletTags.PAYOUT_BOUND).fetchSemanticsNode().boundsInRoot
        assertEquals(Role.Button, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals("在卡外，离卡底 12", 12f, (button.top - card.bottom) / d, 1f)
        assertEquals("与卡同宽", card.width, button.width, d)
        assertTrue("按钮高 ≥48", button.height >= 48 * d - 1f)
        val pixels = rule.productPixels()
        assertTrue("浅品牌色底", near(pixels.pixel(button.left + 24 * d, button.center.y), host.color("brand.subtle").argb(), 4))
        assertEquals("深品牌色字", host.color("brand.emphasis"), p.style(t("payout.change")).color)
    }

    @Test fun w77CannotUnbindNoteIsInfoBarBelowTheCard() {
        bound("boundAlipay")
        val d = density()
        val note = t("payout.bound_note")
        val button = p.tag(WalletTags.PAYOUT_CHANGE).fetchSemanticsNode().boundsInRoot
        assertTrue("说明条在按钮下面，块间距 12 + 条内距 12", p.bounds(note).top - button.bottom >= 20 * d)
        val style = p.style(note)
        assertEquals(14f, style.fontSize.value, .01f)
        assertEquals(host.color("text.primary"), style.color)
        val pixels = rule.productPixels()
        assertTrue("INFO 浅灰底", near(pixels.pixel(18 * d, p.bounds(note).center.y), host.color("background.muted").argb(), 2))
        val left = p.glyphLeft(note)
        val top = p.bounds(note).top
        assertTrue(
            "INFO 次文字色图标",
            pixels.countNear(Rect(left - 30 * d, top, left - 4 * d, top + 22 * d), host.color("text.secondary").argb(), 40) > 12 * d,
        )
        pixels.assertInfoIconInk(Rect(left - 30 * d, top, left - 4 * d, top + 22 * d), host, "W77 INFO 图标")
    }

    @Test fun w78ExhaustedChangeIsDisabledReadsReasonAndRealTouchWritesNothing() {
        bound("boundExhausted")
        val change = p.tag(WalletTags.PAYOUT_CHANGE)
        change.assertIsNotEnabled()
        val config = change.fetchSemanticsNode().config
        val spoken =
            (
                config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                    config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            ).joinToString(" ")
        val reason = WalletDraftTexts.format("payout.remaining", mapOf("n" to "0"))
        assertTrue("G-W21 置灰时读出原因（本月还能变更 0 次）：$spoken", spoken.contains(reason))
        change.performTouchInput { click(center) }
        rule.waitForIdle()
        p.tag(WalletTags.PAYOUT_LOGON).assertDoesNotExist()
        assertEquals(0, host.api.writes().size)
        assertEquals(0, host.keys)
    }

    @Test fun w78RemainingChangeOpensFormWithZeroWrites() {
        bound("boundAlipay")
        p.tag(WalletTags.PAYOUT_CHANGE).assertIsEnabled().performTouchInput { click(center) }
        rule.waitForIdle()
        p.tag(WalletTags.PAYOUT_LOGON).assertExists()
        assertEquals("更换只进表单，不发请求", 0, host.api.writes().size)
        assertEquals(0, host.keys)
        assertEquals(1, host.api.calls.count { it.operationId == "getPayoutAccount" })
    }

    @Test fun w86PendingKeepsBoundCardBelowWithChangeDisabled() {
        host.api.pending = WithdrawVisualFixtures.pending(payout = true)
        bound("boundAlipay")
        val pending = p.tag(WalletTags.PENDING_CONFIRM).fetchSemanticsNode().boundsInRoot
        val card = p.tag(WalletTags.PAYOUT_BOUND).fetchSemanticsNode().boundsInRoot
        assertTrue("待确认卡在已绑定卡之上", pending.bottom <= card.top)
        p.tag(WalletTags.PAYOUT_CHANGE).assertIsNotEnabled().performTouchInput { click(center) }
        rule.waitForIdle()
        p.tag(WalletTags.PAYOUT_LOGON).assertDoesNotExist()
        assertEquals(0, host.api.writes().size)
    }

    /** 方式与脱敏账号一行：标签左 14 次文字，值右 14 主文字等宽数字；服务端给的脱敏串原样显示。 */
    private fun accountRow(
        fixture: String,
        method: String,
        value: String,
    ) {
        bound(fixture)
        val d = density()
        assertEquals("同一行", p.bounds(method).center.y, p.bounds(value).center.y, 2 * d)
        assertEquals("标签靠左（卡 16 + 内距 16）", 32f, p.glyphLeft(method) / d, 1f)
        assertEquals("值靠右", 358f, p.glyphRight(value) / d, 1.5f)
        val label = p.style(method)
        assertEquals(14f, label.fontSize.value, .01f)
        assertEquals(host.color("text.secondary"), label.color)
        val style = p.style(value)
        assertEquals(14f, style.fontSize.value, .01f)
        assertEquals(host.color("text.primary"), style.color)
        assertTrue("等宽数字", style.fontFeatureSettings.orEmpty().contains("tnum"))
        assertTrue("账号在收款人之上", p.bounds(value).bottom <= p.bounds(t("payout.payee_label")).top)
    }

    private fun bound(fixture: String) {
        host.api.payout = PayoutIdentityVisualFixtures.ok(PayoutIdentityVisualFixtures.payout(fixture))
        host.launch(PayoutIdentityPage.PAYOUT)
    }

    private fun density(): Float = p.layoutOf(WalletTags.PAYOUT_PAGE).density.density

    private fun t(key: String) = WalletDraftTexts.text(key)
}
