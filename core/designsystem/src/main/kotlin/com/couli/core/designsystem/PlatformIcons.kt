package com.couli.core.designsystem

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 平台内置图标（F-X-05a；规划/08 BR-TEXT-24）。图是负责人提供的官方原图，逐字节放在 assets/platform/
 * （来源提交与 SHA-256 见同目录 manifest.json），只当图片解码显示：不着色、不反色、不放大文件。
 * 暂缺官方图的平台（天猫、微信、微信支付、支付宝、企业微信等）返回 null，由调用方只显示文字，不画占位方块。
 */
private val PLATFORM_ICON_FILES: Map<String, String> =
    mapOf(
        "taobao" to "taobao",
        "jd" to "jd",
        // 平台编码 pdd ↔ 标识键 pinduoduo（BR-TEXT-24 表）
        "pdd" to "pinduoduo",
        "vip" to "vip",
        "douyin" to "douyin",
        "meituan" to "meituan",
        "eleme" to "eleme",
        "fliggy" to "fliggy",
        "didi" to "didi",
    )

/**
 * 只给旧调用（仅传平台中文名、没给编码）兼容取图用；中文名本身仍由调用方从文案字典传入（BR-TEXT-12）。
 * 显式给了编码（含空串、未知编码）时不走这里，不拿名字猜图。
 */
private val LEGACY_NAME_CODES: Map<String, String> =
    mapOf(
        "淘宝" to "taobao",
        "京东" to "jd",
        "拼多多" to "pdd",
        "唯品会" to "vip",
        "抖音" to "douyin",
        "美团" to "meituan",
        "饿了么" to "eleme",
        "飞猪" to "fliggy",
        "滴滴" to "didi",
    )

private const val PLATFORM_ASSET_DIR = "platform"

/** 平台编码 → 包内图片路径（AssetManager 相对路径，如 `platform/pinduoduo.png`）；未知或暂缺返回 null。 */
fun platformIconAssetPath(platformCode: String): String? = PLATFORM_ICON_FILES[platformCode]?.let { "$PLATFORM_ASSET_DIR/$it.png" }

/**
 * 平台图标各档：徽标 14、筛选胶囊 16、选择列表 20（订单平台半屏，APP-08v）、首页金刚区平台格 44（APP-11v A7）。同一张原图按尺寸缩小显示。
 */
enum class PlatformIconSize(
    val dp: Dp,
) {
    BADGE(CouliComponentTokens.iconSmall),
    FILTER(CouliComponentTokens.iconInline),
    SELECT(CouliComponentTokens.iconMedium),

    /** 授权半屏标题前（ProductAuthSheet-v2，G-D14）：同一张内置原图缩放，不新增素材。 */
    SHEET(32.dp),
    HOME(44.dp),
}

/** 徽标实际取图用的编码：显式编码优先；只有没给编码的旧调用才按中文名兼容。 */
internal fun badgeIconCode(
    name: String,
    platformCode: String?,
): String = platformCode ?: LEGACY_NAME_CODES[name].orEmpty()

/**
 * 后台发布过的替换图（BR-TEXT-24）：平台编码 → 已经核对过摘要、解码好的图。App 在最外层给；没给、没有这个平台、还没取到，都画包内图。
 */
val LocalPlatformIconImages = compositionLocalOf<Map<String, ImageBitmap>> { emptyMap() }

/** 这个平台有没有图可画：后台替换图或包内图有一张就算。调用方据此决定留不留图标的位置。 */
@Composable
@ReadOnlyComposable
fun hasPlatformIcon(platformCode: String): Boolean =
    platformCode in LocalPlatformIconImages.current || platformIconAssetPath(platformCode) != null

/**
 * 按平台编码画平台图标（装饰性，读屏不可见，不单独可聚焦）：有后台替换图（[LocalPlatformIconImages]）画替换图，否则画包内官方图，
 * 大小相同；两张都没有就什么都不画。[remoteUrl] 是旧签名，不使用：组件不下载，替换图只从 [LocalPlatformIconImages] 来。
 */
@Composable
fun PlatformIcon(
    platformCode: String,
    modifier: Modifier = Modifier,
    size: PlatformIconSize = PlatformIconSize.BADGE,
    @Suppress("UnusedParameter") remoteUrl: String? = null,
) {
    val assets = LocalContext.current.assets
    val path = platformIconAssetPath(platformCode)
    val bitmap =
        LocalPlatformIconImages.current[platformCode]
            ?: remember(path) { path?.let { PlatformIconCache.load(assets, it) } }
            ?: return
    Image(bitmap = bitmap, contentDescription = null, modifier = modifier.size(size.dp))
}

/** 解码后的原图按路径缓存（9 张 224 方图），列表滚动不重复解码；读不到时返回 null 而不是崩溃。 */
private object PlatformIconCache {
    private val bitmaps = ConcurrentHashMap<String, ImageBitmap>()

    fun load(
        assets: AssetManager,
        path: String,
    ): ImageBitmap? =
        bitmaps[path] ?: try {
            assets
                .open(path)
                .use { stream -> BitmapFactory.decodeStream(stream) }
                ?.asImageBitmap()
                ?.also { bitmaps[path] = it }
        } catch (_: IOException) {
            null
        }
}
