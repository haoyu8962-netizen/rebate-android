package com.couli.app.orders

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.couli.feature.orders.OrderTags
import org.junit.Assert.assertTrue

internal const val FIND_PINNED = "orders_find_pinned"

/** 搜索框里可编辑的那个节点（[OrderTags.SEARCH] 标在外层）。 */
internal fun ComposeContentTestRule.searchInput(): SemanticsNodeInteraction =
    onNode(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText) and hasAnyAncestor(hasTestTag(OrderTags.SEARCH)),
        useUnmergedTree = true,
    )

/** 子 Tab「自购订单 / 分享订单」。 */
internal fun ComposeContentTestRule.scopeTab(label: String): SemanticsNodeInteraction =
    onNode(hasText(label) and hasAnyAncestor(hasTestTag(OrderTags.TABS)) and hasClickAction())

/** 经状态半屏选一组（all / estimating / credited / no_rebate）。 */
internal fun ComposeContentTestRule.chooseStatus(group: String) {
    onNodeWithTag(OrderTags.FILTER_STATUS).performClick()
    onNodeWithTag(OrderTags.GROUP_PREFIX + group).performScrollTo().performClick()
    waitForIdle()
}

internal fun ComposeContentTestRule.cardText(
    text: String,
    id: String = "A",
): SemanticsNodeInteraction = onNode(hasText(text) and hasAnyAncestor(hasTestTag(OrderTags.CARD_PREFIX + id)), useUnmergedTree = true)

/** 商品标题（带平台标签的两行）。 */
internal fun ComposeContentTestRule.cardTitle(id: String = "A"): SemanticsNodeInteraction =
    onNodeWithTag(OrderTags.TITLE_PREFIX + id, useUnmergedTree = true)

/** 金额行里以 [label] 开头的那一段（「预估返 ¥1.23」）。 */
internal fun ComposeContentTestRule.cardAmount(
    label: String,
    id: String = "A",
): SemanticsNodeInteraction =
    onNode(
        SemanticsMatcher("以「$label 」开头") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("$label ") } == true
        } and hasAnyAncestor(hasTestTag(OrderTags.AMOUNTS_PREFIX + id)),
        useUnmergedTree = true,
    )

internal fun SemanticsNode.assertTouch48() {
    val density = layoutInfo.density.density
    assertTrue("实际命中区至少48×48dp：$touchBoundsInRoot", touchBoundsInRoot.width >= 48 * density - 1)
    assertTrue("实际命中区至少48×48dp：$touchBoundsInRoot", touchBoundsInRoot.height >= 48 * density - 1)
}

internal fun ComposeContentTestRule.touch(point: Offset) {
    val page = onNodeWithTag(OrderTags.LIST_PAGE)
    val origin = page.fetchSemanticsNode().boundsInRoot.topLeft
    page.performTouchInput { click(point - origin) }
    waitForIdle()
}

/** O3/O6/O11/O13/O18：通过实际 View.draw 取像素；不能用 Robolectric 的 captureToImage。 */
internal fun ComposeContentTestRule.withOrderPixels(
    node: SemanticsNode,
    block: (Bitmap) -> Unit,
) {
    val view = (node.root as ViewRootForTest).view
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    try {
        runOnUiThread { view.draw(Canvas(bitmap)) }
        block(bitmap)
    } finally {
        bitmap.recycle()
    }
}

internal fun Bitmap.colorCount(
    rect: Rect,
    color: Int,
): Int =
    (rect.left.toInt().coerceAtLeast(0) until rect.right.toInt().coerceAtMost(width)).sumOf { x ->
        (rect.top.toInt().coerceAtLeast(0) until rect.bottom.toInt().coerceAtMost(height)).count { y -> getPixel(x, y) == color }
    }

internal fun Rect.insetBy(value: Float): Rect = Rect(left + value, top + value, right - value, bottom - value)
