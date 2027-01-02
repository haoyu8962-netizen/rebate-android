package com.couli.app.clientcore

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.scale
import com.couli.app.privacy.AppPrivacy
import com.couli.core.clientcore.ConfigStore
import com.couli.core.me.MoreServiceIcon
import com.couli.core.me.MoreServices
import com.couli.core.router.PrivacyState
import com.couli.generated.PlatformIconKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 平台图标的后台替换图（BR-TEXT-24，`/v1/config` 的 platform_icons）：[images] 里只有已经取到、核对过摘要、解码好的，界面据此替换包内图；
 * 没有的一律画包内图，所以加载中和失败都不留空白、不提示。
 * - 下载、核对、按摘要缓存都由 [load]（AppProductImages.loadVerified）做；
 * - 配置去掉某个平台（后台「恢复内置」）或换了摘要，旧图当场撤下；
 * - 取不到的等下次拿到配置再试，不自己重试；
 * - 只在同意隐私政策之后取；撤回一确认就停下并撤掉。
 * [sync] 只在主线程跑。
 */
class PlatformIconImages(
    private val config: ConfigStore,
    private val privacy: () -> PrivacyState,
    private val load: suspend (url: String, sha256: String, owner: () -> Any?) -> ImageBitmap?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private class Loading(
        val icon: MoreServiceIcon,
        val job: Job,
    )

    private val loading = mutableMapOf<String, Loading>()

    /** [images] 里每一张对应的地址和摘要。 */
    private val shown = mutableMapOf<String, MoreServiceIcon>()
    private val mutable = MutableStateFlow(emptyMap<String, ImageBitmap>())

    /** 平台编码（即标识键）→ 替换图。 */
    val images: StateFlow<Map<String, ImageBitmap>> = mutable.asStateFlow()

    /** 停过几次：停下之前开始的下载不再交出，也不写缓存（加载器在后台线程读）。 */
    @Volatile
    private var stops = 0

    fun connect(gate: AppPrivacy) {
        // 配置可能在任意线程换；换内容、304 确认、切换环境都会通知，拉取失败不会
        config.subscribe { scope.launch { sync() } }
        gate.onConclusionChanged { sync() }
        gate.onWithdrawConfirmed(::sync)
        scope.launch { sync() }
    }

    internal fun sync() {
        val consented = privacy() == PrivacyState.CONSENTED
        if (!consented) stops++
        val wanted = if (consented) wanted(config.snapshots.value.data) else emptyMap()
        loading.filter { (key, entry) -> wanted[key] != entry.icon }.forEach { (key, entry) ->
            loading -= key
            entry.job.cancel()
        }
        shown.entries.removeAll { (key, icon) -> wanted[key] != icon }
        mutable.update { it.filterKeys(shown::containsKey) }
        wanted.filterKeys { it !in shown && it !in loading }.forEach { (key, icon) -> start(key, icon) }
    }

    private fun start(
        key: String,
        icon: MoreServiceIcon,
    ) {
        val owner = { if (privacy() == PrivacyState.CONSENTED) stops else Any() }
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val image = runCatching { load(icon.url, icon.sha256, owner)?.let { fitted(it) } }.getOrNull()
                // 被 [sync] 取消的到此为止：这一格可能已经在取别的图
                ensureActive()
                loading -= key
                if (image == null) return@launch
                shown[key] = icon
                mutable.update { it + (key to image) }
            }
        loading[key] = Loading(icon, job)
        job.start()
    }

    private fun wanted(data: JsonObject): Map<String, MoreServiceIcon> {
        val icons = data["platform_icons"] as? JsonObject ?: return emptyMap()
        return PlatformIconKey.known
            .mapNotNull { key ->
                val icon = icons[key.raw] as? JsonObject
                MoreServices.image(icon.text("url"), icon.text("sha256"))?.let { key.raw to it }
            }.toMap()
    }

    private fun JsonObject?.text(name: String): String? = (this?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** 缩到和包内图一样大：上传的图至少 512，直接缩到 14dp 边缘会有锯齿。每次最多缩一半。 */
    private suspend fun fitted(image: ImageBitmap): ImageBitmap =
        withContext(Dispatchers.Default) {
            var bitmap: Bitmap = image.asAndroidBitmap()
            while (maxOf(bitmap.width, bitmap.height) > EDGE) {
                val ratio = maxOf(HALF, EDGE / maxOf(bitmap.width, bitmap.height).toFloat())
                bitmap = bitmap.scale((bitmap.width * ratio).toInt().coerceAtLeast(1), (bitmap.height * ratio).toInt().coerceAtLeast(1))
            }
            bitmap.asImageBitmap()
        }

    private companion object {
        /** 包内图的边长。 */
        const val EDGE = 224
        const val HALF = 0.5f
    }
}
