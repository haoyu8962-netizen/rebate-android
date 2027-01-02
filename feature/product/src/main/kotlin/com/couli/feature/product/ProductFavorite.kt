package com.couli.feature.product

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.SnackbarAnchor
import com.couli.core.network.ResultSignals
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

data class ProductFavoriteState(
    val saved: Boolean = false,
    val enabled: Boolean = false,
)

data class FavoriteNotice(
    val key: String,
    val success: Boolean = false,
    val traceId: String? = null,
)

/** 详情页不持有身份、路由待办或收藏夹。外壳按页面创建实例，登录恢复时也能通知回退栈内的同一件商品。 */
interface ProductFavoriteControl {
    val state: StateFlow<ProductFavoriteState>
    val notices: Flow<FavoriteNotice>

    fun sync(snapshot: ProductSnapshot)

    fun toggle()

    fun leave()
}

/** 与未选中态使用同一星形路径、描边和尺寸，选中时补上填充，深浅色均可辨认。 */
private val filledStar: ImageVector by lazy {
    val star = CouliIcons.star
    val path = star.root[0] as VectorPath
    ImageVector
        .Builder("Favorite", star.defaultWidth, star.defaultHeight, star.viewportWidth, star.viewportHeight)
        .addPath(
            pathData = path.pathData,
            fill = path.stroke,
            stroke = path.stroke,
            strokeLineWidth = path.strokeLineWidth,
            strokeLineJoin = path.strokeLineJoin,
        ).build()
}

@Composable
internal fun FavoriteEntry(
    control: ProductFavoriteControl,
    texts: ProductTexts,
) {
    val state by control.state.collectAsStateWithLifecycle()
    val color = if (state.saved) CouliColors.brandEmphasis else CouliColors.textPrimary
    Column(
        modifier =
            Modifier
                .testTag("product_favorite")
                .sizeIn(minWidth = CouliSizes.touchTarget, minHeight = CouliSizes.touchTarget)
                .clip(RoundedCornerShape(CouliRadius.small))
                .toggleable(value = state.saved, enabled = state.enabled, role = Role.Checkbox) { control.toggle() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(if (state.saved) filledStar else CouliIcons.star, null, Modifier.size(CouliSizes.iconLarge), tint = color)
        Text(
            text = texts.text(if (state.saved) "favorite.added.label" else "favorite.add"),
            style = CouliTypography.caption,
            color = if (state.saved) color else CouliColors.textSecondary,
        )
    }
}

/** 一条轻提示；同一句再来一次也是新的一条，会再播报。 */
private class DetailNotice(
    val message: String,
    val success: Boolean,
    val fromFavorite: Boolean,
)

/** 详情页自己的轻提示（收藏、反馈）：两种共用 [anchor] 上方的一个位置，后来的换掉前面的；约 2 秒后收起。 */
@Composable
internal fun DetailNotices(
    favorite: ProductFavoriteControl?,
    feedback: ProductFeedbackController,
    texts: ProductTexts,
    anchor: SnackbarAnchor,
) {
    val haptics = LocalHapticFeedback.current
    val manager = LocalAccessibilityManager.current
    var shown by remember(favorite, feedback) { mutableStateOf<DetailNotice?>(null) }
    LaunchedEffect(favorite, feedback) {
        val saved = favorite?.notices?.map { favoriteNotice(it, texts) } ?: emptyFlow()
        val sent = feedback.notices.map { DetailNotice(texts.text(it), success = it == FEEDBACK_SENT, fromFavorite = false) }
        merge(saved, sent).collectLatest { notice ->
            shown = notice
            if (notice.success && notice.fromFavorite) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            delay(manager?.calculateRecommendedTimeoutMillis(NOTICE_MILLIS, containsText = true) ?: NOTICE_MILLIS)
            shown = null
        }
    }
    shown?.let { notice ->
        CouliSnackbarHost(anchor = anchor) {
            CouliSnackbar(
                message = notice.message,
                icon = CouliIcons.check.takeIf { notice.success },
                announcementId = notice,
                modifier = Modifier.testTag("product_notice"),
            )
        }
    }
}

private fun favoriteNotice(
    notice: FavoriteNotice,
    texts: ProductTexts,
): DetailNotice {
    val vars = mapOf("trace6" to ResultSignals.trace6(notice.traceId))
    val message = texts.format(notice.key, vars).ifBlank { texts.format(ProductDetailController.GENERIC_ERROR_KEY, vars) }
    return DetailNotice(ResultSignals.withTrace6(message, notice.traceId), notice.success, fromFavorite = true)
}

private const val FEEDBACK_SENT = "feedback.sent"
private const val NOTICE_MILLIS = 2_000L
