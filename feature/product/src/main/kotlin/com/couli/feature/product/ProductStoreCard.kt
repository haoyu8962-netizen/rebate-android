package com.couli.feature.product

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.PlatformIcon
import com.couli.core.designsystem.PlatformIconSize
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.platformIconAssetPath
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 店铺卡（app-product-detail「店铺块」）。现在只展示，整块点不动。
 * [enter]：【进店】的位置，入口放行后由 App 给，缺省不画。
 */
@Composable
internal fun ProductStoreCard(
    product: JsonObject,
    texts: ProductTexts,
    modifier: Modifier = Modifier,
    enter: (@Composable () -> Unit)? = null,
) {
    val platform = product.textOf("platform").orEmpty()
    val mark = if (product.textOf("shop_type") == TMALL) TMALL else platform
    val shop = product.textOf("shop_name")?.takeIf(String::isNotBlank)
    val name = shop ?: texts.text("shop.name.fallback")
    val spoken = texts.format("shop.a11y", mapOf("platform_name" to texts.text("platform.tag.$mark"), "shop_name" to name))
    val scores = shopScores(platform, product, texts)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .couliCard()
                .padding(CouliSpacing.space4)
                .testTag(ProductTags.STORE),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        StoreMark(mark, product.textOf("shop_logo")?.takeIf { platform == PDD && it.startsWith("https://") })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Text(
                text = name,
                style = CouliTextStyles.bodySemibold,
                color = CouliColors.textPrimary,
                modifier = Modifier.semantics { contentDescription = spoken },
            )
            if (shop == null) StoreNote(texts.text("product.shop.unavailable"))
            if (scores.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) { scores.forEach { StoreNote(it) } }
            }
        }
        enter?.invoke()
    }
}

@Composable
private fun StoreNote(text: String) {
    Text(text, style = CouliTypography.caption, color = CouliColors.textSecondary)
}

/** 拼多多用店铺自己的头像，取不到用平台图；天猫没有登记过的标识图，与不认识的平台一样用通用店铺图标。 */
@Composable
private fun StoreMark(
    mark: String,
    logo: String?,
) {
    val loader = LocalProductImageLoader.current
    val picture by produceState<ImageBitmap?>(null, logo, loader) {
        value =
            if (logo == null || loader == null) {
                null
            } else {
                runCatching { loader.load(logo) }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            }
    }
    val shape = RoundedCornerShape(CouliRadius.small)
    val loaded = picture
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(PlatformIconSize.SHEET.dp).clip(shape),
        )
    } else if (platformIconAssetPath(mark) != null) {
        PlatformIcon(mark, size = PlatformIconSize.SHEET)
    } else {
        Box(
            Modifier.size(PlatformIconSize.SHEET.dp).clip(shape).background(CouliColors.backgroundMuted),
            contentAlignment = Alignment.Center,
        ) {
            Icon(storefront, contentDescription = null, tint = CouliColors.textSecondary, modifier = Modifier.size(CouliSizes.iconMedium))
        }
    }
}

/** 拼多多三项、京东等级，淘宝不放。值照接口原样，空的不画，不认识的键跳过。 */
private fun shopScores(
    platform: String,
    product: JsonObject,
    texts: ProductTexts,
): List<String> {
    val shown =
        when (platform) {
            PDD -> listOf("desc", "serv", "lgst")
            JD -> listOf("level")
            else -> emptyList()
        }
    val given =
        (product["shop_scores"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.associate { score ->
            score.textOf("key") to (score["value"] as? JsonPrimitive)?.takeIf { it != JsonNull }?.content
        }
    return shown.mapNotNull { key -> given[key]?.takeIf(String::isNotBlank)?.let { "${texts.text("shop.score.$key")} $it" } }
}

/** 通用店铺图标，线宽和端点沿用图标库的画法。 */
private val storefront: ImageVector by lazy {
    val base = CouliIcons.star
    val line = base.root[0] as VectorPath
    ImageVector
        .Builder("Storefront", base.defaultWidth, base.defaultHeight, base.viewportWidth, base.viewportHeight)
        .apply {
            listOf(
                "M5 4.5h14l1.5 5a2.8 2.8 0 0 1-5.6 0a2.9 2.9 0 0 1-5.8 0a2.8 2.8 0 0 1-5.6 0Z",
                "M5 12.5v7h14v-7M10 19.5v-4h4v4",
            ).forEach { data ->
                addPath(
                    pathData = PathParser().parsePathString(data).toNodes(),
                    stroke = line.stroke ?: SolidColor(CouliColors.all.getValue("text.primary")),
                    strokeLineWidth = line.strokeLineWidth,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
}

private const val TMALL = "tmall"
