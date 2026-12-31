package com.couli.app.orders

import android.app.Application
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.readableText
import com.couli.app.product.textLayout
import com.couli.core.orders.OrderDraftTexts
import com.couli.feature.orders.OrderTags
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** O13/O14/O18：真实文字属性与像素，不以“节点存在”替代胶囊、占位和骨架结构。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderListVisualDecorationTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { OrderListVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun everyStatusHasABoldLabelAndAnIconInItsOwnToneLight() = statusLines(false)

    @Test fun everyStatusHasABoldLabelAndAnIconInItsOwnToneDark() = statusLines(true)

    @Test fun otherProductUsesDocumentPlaceholderWithoutImageLabelOrRawTitle() {
        host.launch(OrderListVisualFixtures.one("B"))
        rule.cardText("商品图", "B").assertIsDisplayed()
        host.refresh(OrderListVisualFixtures.one("OTHER"))
        val title = rule.cardTitle("OTHER").assertIsDisplayed().fetchSemanticsNode()
        assertTrue(title.readableText().contains("好友购买的其他商品"))
        rule.cardText("商品图", "OTHER").assertDoesNotExist()
        rule.onNodeWithTag(OrderTags.COPY_PREFIX + "OTHER").assertDoesNotExist()
        val card = rule.onNodeWithTag(OrderTags.CARD_PREFIX + "OTHER").fetchSemanticsNode()
        val d = card.layoutInfo.density.density
        val thumb = Rect(card.boundsInRoot.left, title.boundsInRoot.top, card.boundsInRoot.left + 64 * d, title.boundsInRoot.top + 64 * d)
        rule.withOrderPixels(card) { bitmap ->
            assertTrue("无商品图的方块内仍应有文档图标", bitmap.colorCount(thumb.insetBy(8 * d), host.secondary.toArgb()) > 20 * d)
        }
    }

    @Test fun loadingHasNewCardSkeletonGeometryAndNoFakeMoneyOrVisibleLoadingText() {
        host.api.hold = CompletableDeferred()
        host.launch()
        val skeletons = rule.onAllNodesWithTag(OrderTags.SKELETON).fetchSemanticsNodes()
        assertTrue(skeletons.isNotEmpty())
        val first = skeletons.first()
        assertEquals(listOf("加载中"), first.config[SemanticsProperties.ContentDescription])
        rule.onAllNodes(hasText("加载中"), useUnmergedTree = true).fetchSemanticsNodes().forEach {
            assertFalse("加载中只供读屏，不画文字", it.config.contains(SemanticsProperties.Text))
        }
        rule.onNodeWithTag(OrderTags.CARD_PREFIX + "A").assertDoesNotExist()
        val d = first.layoutInfo.density.density
        rule.withOrderPixels(first) { bitmap ->
            val blocks = orderSkeletonBlocks(bitmap, first.boundsInRoot, host.muted.toArgb(), d.toInt())
            assertTrue("状态、64图、右列4行、金额：$blocks", blocks.size >= 7)
            assertTrue("64×64缩略图", blocks.any { abs(it.width / d - 64) < 2 && abs(it.height / d - 64) < 2 })
            val thumb = blocks.first { abs(it.width / d - 64) < 2 && abs(it.height / d - 64) < 2 }
            assertEquals("状态在图片上面", 1, blocks.count { it.bottom <= thumb.top })
            val beside = blocks.filter { it.left >= thumb.right }
            assertEquals("图片右侧：标题两行、时间与件数、订单号", 4, beside.size)
            assertTrue("金额在商品下面", blocks.any { it.top >= beside.maxOf { row -> row.bottom } && it.left < thumb.right })
        }
    }

    private fun statusLines(dark: Boolean) {
        host.launch(OrderListVisualFixtures.statusPage("PAID"), dark = dark)
        val estimating = listOf("PAID", "WAITING", "CREDITING", "RIGHTS_PENDING", "REVIEWING")
        val tones =
            estimating.associateWith { host.rebate } +
                listOf("CREDITED", "CREDITED_PART_CLAWED").associateWith { host.successText } +
                mapOf("CLAWED_BACK" to host.errorText)
        val statuses =
            OrderListVisualFixtures.group
                .getValue("statusPages")
                .jsonObject.keys
        assertEquals(12, statuses.size)
        statuses.forEach { status ->
            host.refresh(OrderListVisualFixtures.statusPage(status))
            val normalized = if (status == "FUTURE_STATUS") "UNKNOWN" else status
            val label = OrderDraftTexts.format("order_status.$normalized.label", mapOf("z" to ""))
            val text =
                rule.onAllNodes(
                    hasText(label) and hasAnyAncestor(hasTestTag(OrderTags.CARD_PREFIX + "STATUS_$status")),
                    useUnmergedTree = true,
                )[0]
            val style = text.textLayout().layoutInput.style
            assertEquals("$status 的字号", 14f, style.fontSize.value, .01f)
            assertEquals(600, style.fontWeight?.weight)
            assertEquals("状态字不靠颜色区分：$status", host.primary, style.color)
            val card = rule.onNodeWithTag(OrderTags.CARD_PREFIX + "STATUS_$status").fetchSemanticsNode()
            val line = text.fetchSemanticsNode().boundsInRoot
            val d = card.layoutInfo.density.density
            val icon = Rect(card.boundsInRoot.left, line.center.y - 8 * d, line.left, line.center.y + 8 * d)
            rule.withOrderPixels(card) { bitmap ->
                val tone = tones[status] ?: host.secondary
                assertTrue("$status 的图标颜色", bitmap.colorCount(icon, tone.toArgb()) > 8 * d)
            }
        }
    }
}
