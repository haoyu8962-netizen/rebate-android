package com.couli.feature.product

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.Skeleton
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget

private const val BAR_LONG = 0.9f
private const val BAR_MIDDLE = 0.6f
private const val BAR_SHORT = 0.35f
private const val SKELETON_TILES = 3

/** 生成中、生成失败共用的页面骨架：可滚动，内容列居中限宽。 */
@Composable
private fun ColumnScope.ShareColumn(
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier =
                Modifier
                    .widthIn(max = CONTENT_MAX_WIDTH.dp)
                    .fillMaxWidth()
                    .windowInsetsPadding(horizontalSafeArea)
                    .detailContentPadding(),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
            content = content,
        )
    }
}

/** 生成中：分享页自己的骨架，读屏读「正在生成你的分享链接」。[visible] 为 false 时先留空，很快就回来的不闪一下。返回即放弃。 */
@Composable
internal fun ColumnScope.ShareGenerating(
    visible: Boolean,
    texts: ProductTexts,
) {
    val spoken = Modifier.testTag(ShareTags.GENERATING).semantics { contentDescription = texts.text(ShareKeys.GENERATING) }
    if (!visible) {
        Box(Modifier.weight(1f).fillMaxWidth().then(spoken))
        return
    }
    ShareColumn(spoken) {
        SkeletonCard {
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                Skeleton(Modifier.size(SUMMARY_THUMBNAIL))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                    Bar(BAR_LONG)
                    Bar(BAR_MIDDLE)
                    Bar(BAR_SHORT)
                }
            }
        }
        SkeletonCard {
            Bar(BAR_SHORT)
            Skeleton(Modifier.fillMaxWidth().height(CouliSpacing.space16 * 2))
        }
        SkeletonCard {
            Bar(BAR_SHORT)
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                repeat(SKELETON_TILES) { Skeleton(Modifier.weight(1f).aspectRatio(1f)) }
            }
        }
    }
    BottomBarFrame { inner -> Skeleton(inner.height(CouliSizes.touchTarget + CouliSpacing.space6)) }
}

@Composable
private fun SkeletonCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        content = content,
    )
}

@Composable
private fun Bar(fraction: Float) = Skeleton(Modifier.fillMaxWidth(fraction).height(CouliSpacing.space4))

/** 失败页上的一个按钮。 */
private class ShareExit(
    val key: String,
    val tag: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * 生成失败（F-SHARE-10）：商品摘要留着（不出返利、收益和口令），原因写在页面里，每种原因只给它自己的出路：一般失败【重试】（42901 到时间前置灰），
 * 没授权【去授权】（授权时被限流同样置灰）【返回商品】，授权服务不可用与不能重试的【知道了】，返利停用、这个淘宝账号不能用的【联系客服】【返回商品】。
 */
@Composable
internal fun ColumnScope.ShareFailed(
    failure: ShareFailure,
    model: ProductShareViewModel,
    texts: ProductTexts,
) {
    val config = model.config
    val vars = mapOf("platform_name" to texts.text(ProductCardKeys.platform(config.request.platform)))
    val message = texts.format(failure.textKey, vars).ifEmpty { texts.text(ShareKeys.GENERATE_FAILED) }
    val exits = exits(failure, model)
    val own = remember { FocusRequester() }
    val focus = config.actions.authorizeFocus?.takeIf { failure.kind == ShareFailureKind.AUTH } ?: own
    // 授权时被限流另有轻提示，这一句不因为置灰再念一遍
    val ready = failure.kind == ShareFailureKind.AUTH || exits.firstOrNull()?.enabled == true
    ErrorAnnouncement(message, focus.takeIf { ready })
    ShareColumn(Modifier.testTag(ShareTags.FAILED)) {
        if (config.product != null) {
            Column(Modifier.fillMaxWidth().couliCard()) { ShareSummary(null, config, texts) }
        }
        Column(
            modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        ) {
            Icon(
                CouliIcons.alert,
                contentDescription = null,
                tint = CouliColors.statusWarningText,
                modifier = Modifier.size(CouliSizes.iconLarge),
            )
            Text(text = message, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary, textAlign = TextAlign.Center)
            exits.forEachIndexed { index, exit ->
                CouliButton(
                    text = texts.text(exit.key),
                    onClick = exit.onClick,
                    enabled = exit.enabled,
                    variant = if (index == 0) CouliButtonVariant.PRIMARY else CouliButtonVariant.SECONDARY,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .then(if (index == 0) Modifier.couliFocusTarget(focus) else Modifier)
                            .testTag(exit.tag),
                )
            }
        }
    }
}

private fun exits(
    failure: ShareFailure,
    model: ProductShareViewModel,
): List<ShareExit> {
    val config = model.config
    val back =
        ShareExit(
            key = if (config.fromProduct) ShareKeys.BACK_TO_PRODUCT else ShareKeys.GO_BACK,
            tag = ShareTags.LEAVE,
            onClick = config.actions.onBack,
        )
    return when (failure.kind) {
        ShareFailureKind.RETRY -> {
            listOf(ShareExit(ShareKeys.RETRY, ShareTags.RETRY, enabled = !failure.retryBlocked, onClick = model::retry))
        }

        ShareFailureKind.AUTH -> {
            listOf(ShareExit(ShareKeys.AUTHORIZE, ShareTags.AUTHORIZE, enabled = !failure.retryBlocked, onClick = model::authorize), back)
        }

        ShareFailureKind.BLOCKED, ShareFailureKind.ACCOUNT_REFUSED -> {
            listOfNotNull(config.actions.onContact?.let { ShareExit(ShareKeys.CONTACT, ShareTags.CONTACT, onClick = it) }, back)
        }

        ShareFailureKind.FINAL, ShareFailureKind.UNAVAILABLE -> {
            listOf(ShareExit(ShareKeys.FAILED_DISMISS, ShareTags.DISMISS, onClick = config.actions.onBack))
        }
    }
}
