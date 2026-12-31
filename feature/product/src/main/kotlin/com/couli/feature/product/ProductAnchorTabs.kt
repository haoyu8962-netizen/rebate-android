package com.couli.feature.product

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.TopTabItem
import com.couli.core.designsystem.TopTabs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 详情页可跳到的三段，顺序就是页面上的顺序。同类推荐还没有接口，不放空标签。 */
internal enum class DetailSection(
    val labelKey: String,
) {
    PRODUCT("product.tab.product"),
    TREND("product.tab.price_trend"),
    SHOP("product.tab.shop"),
}

/** 各段在滚动内容里的位置，以及由滚动位置得出的选中项。 */
internal class DetailAnchors(
    val scroll: ScrollState,
) {
    private var content: LayoutCoordinates? = null
    private val tops = mutableStateMapOf<DetailSection, Int>()

    /** 点标签去的那一段。后面的内容不够长、滚不到顶时，选中项仍是用户点的那个，直到页面再被滚动。 */
    private var pinned by mutableStateOf<DetailSection?>(null)
    private var pinnedAt by mutableStateOf<Int?>(null)

    val contentModifier: Modifier = Modifier.onPlaced { content = it }

    fun Modifier.section(section: DetailSection): Modifier =
        onGloballyPositioned { place ->
            content?.takeIf { it.isAttached }?.let { tops[section] = it.localPositionOf(place, Offset.Zero).y.roundToInt() }
        }

    fun selected(
        sections: List<DetailSection>,
        slack: Int,
    ): DetailSection {
        val held = pinned?.takeIf { it in sections && (pinnedAt == null || pinnedAt == scroll.value) }
        return when {
            held != null -> held

            // 滚到底时最后一段可能还没到顶
            scroll.maxValue in 1..scroll.value -> sections.last()

            else -> sections.lastOrNull { (tops[it] ?: Int.MAX_VALUE) <= scroll.value + slack } ?: sections.first()
        }
    }

    suspend fun scrollTo(
        section: DetailSection,
        gap: Int,
    ) {
        pinned = section
        pinnedAt = null
        val target = if (section == DetailSection.PRODUCT) 0 else ((tops[section] ?: 0) - gap).coerceAtLeast(0)
        try {
            scroll.animateScrollTo(target)
        } finally {
            // 用户中途拖动会取消动画：记下停住的位置，再一动选中项就跟着滚动走
            if (pinned == section) pinnedAt = scroll.value
        }
    }
}

/** 顶栏下固定的一行标签。大字号放不下时改成可横滑，不折断标签文字。 */
@Composable
internal fun ProductAnchorTabs(
    anchors: DetailAnchors,
    sections: List<DetailSection>,
    texts: ProductTexts,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val gap = with(density) { CouliSpacing.space3.roundToPx() }
    val selected by remember(anchors, sections, gap) { derivedStateOf { anchors.selected(sections, gap * 2) } }
    val labels = sections.map { texts.text(it.labelKey) }
    val measurer = rememberTextMeasurer()
    val widest = labels.maxOf { measurer.measure(it, CouliTextStyles.bodySemibold, maxLines = 1).size.width }
    val needed = with(density) { widest.toDp() } + CouliSpacing.space4 * 2
    Box(Modifier.fillMaxWidth().background(CouliColors.backgroundSurface), contentAlignment = Alignment.TopCenter) {
        BoxWithConstraints(Modifier.widthIn(max = CONTENT_MAX_WIDTH.dp).fillMaxWidth().windowInsetsPadding(horizontalSafeArea)) {
            TopTabs(
                items = labels.map { TopTabItem(it) },
                selectedIndex = sections.indexOf(selected),
                onSelect = { index -> scope.launch { anchors.scrollTo(sections[index], gap) } },
                modifier = Modifier.fillMaxWidth().testTag(ProductTags.ANCHORS),
                scrollable = needed * sections.size > maxWidth,
            )
        }
    }
}
