package com.couli.feature.search

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.StateAction
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/** 移走买不了的卡之后的一句原因 +【搜相似商品】（BR-PRICE-14、BR-PRICE-08）：每张卡给一次，离开本页就不再补。 */
@Composable
internal fun RefusedNotice(
    model: SearchViewModel,
    texts: SearchTexts,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val refused = state.refused?.takeUnless { it.noticed } ?: return
    val manager = LocalAccessibilityManager.current
    LaunchedEffect(refused.serial) {
        try {
            delay(
                manager?.calculateRecommendedTimeoutMillis(NOTICE_MILLIS, containsText = true, containsControls = true) ?: NOTICE_MILLIS,
            )
        } finally {
            model.controller.noticeShown(refused.serial)
        }
    }
    CouliSnackbarHost {
        CouliSnackbar(
            message = texts.text(SearchKeys.refused(refused.code)),
            modifier = Modifier.testTag(SearchTags.REFUSED),
            icon = null,
            announcementId = refused.serial,
            action =
                StateAction(texts.text(SearchKeys.SIMILAR)) {
                    model.controller.noticeShown(refused.serial)
                    model.config.actions.onSimilar(refused.card)
                },
        )
    }
}

/**
 * 卡移走后空出来的那一段（列表坐标，像素）：下一张补上来时它先不接点击，免得连点到下一张。没有移走、移走的不在视口里、时间过了都为 null。
 * 位置取移走之前最后一次布局；[cards]、[columns] 用来认双列里这张卡在哪一行。
 */
@Composable
internal fun freedPlace(
    refused: RefusedCard?,
    listState: LazyListState,
    cards: List<Pair<JsonObject, *>>,
    columns: Int,
): ClosedFloatingPointRange<Float>? {
    val rowOf = remember { mutableMapOf<String, String>() }
    var place by remember(refused?.serial) { mutableStateOf(refused?.let { placeOf(rowOf[it.key], listState) }) }
    SideEffect {
        rowOf.clear()
        cards.chunked(columns).forEach { row ->
            val first = cardKey(row.first().first)
            row.forEach { rowOf[cardKey(it.first)] = first }
        }
    }
    LaunchedEffect(refused?.serial) {
        if (place == null) return@LaunchedEffect
        delay(FADE_MILLIS + COLLAPSE_MILLIS + FREED_MILLIS)
        place = null
    }
    return place
}

private fun placeOf(
    row: String?,
    listState: LazyListState,
): ClosedFloatingPointRange<Float>? =
    Snapshot.withoutReadObservation {
        val info = listState.layoutInfo
        info.visibleItemsInfo.firstOrNull { row != null && it.key == row }?.let { item ->
            val top = (item.offset - info.viewportStartOffset).toFloat()
            top..top + item.size
        }
    }

/** 这一段里新按下的手指不算点击；滚动照常。 */
internal fun Modifier.ignoreTapsIn(place: ClosedFloatingPointRange<Float>?): Modifier =
    if (place == null) {
        this
    } else {
        pointerInput(place) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                        .changes
                        .filter { it.changedToDown() && it.position.y in place }
                        .forEach { it.consume() }
                }
            }
        }
    }

/** 卡先淡出，再收起（app-search「买不了的卡」）。系统关闭动画时由 Compose 按动画时长倍率处理。 */
internal const val FADE_MILLIS = 150
internal const val COLLAPSE_MILLIS = 250

/** 收起之后这个位置还要再等多久才接点击。 */
private const val FREED_MILLIS = 1_000L

private const val NOTICE_MILLIS = 4_000L
