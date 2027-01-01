package com.couli.app.share

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import com.couli.app.gallery.GalleryImage
import com.couli.app.gallery.GallerySave
import com.couli.app.gallery.GallerySaver
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.search.AppSearch
import com.couli.core.clientcore.ClientEvent
import com.couli.core.network.PageApi
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.UpdateCheck
import com.couli.feature.product.ProductShareActions
import com.couli.feature.product.ProductShareConfig
import com.couli.feature.product.ProductShareScreen
import com.couli.feature.product.ShareHandoff
import com.couli.feature.product.ShareImageFetcher
import com.couli.feature.product.ShareImageSaver
import com.couli.feature.product.ShareRequest
import com.couli.feature.trade.OpenPurchaseController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * App 侧的分享商品页（APP-13s；路由 ProductShare，契约 createShare）：
 * - 入口：商品详情底栏【分享赚】只在本构建的 Router 能打开 ProductShare 时出现（[entryAvailable]：routes.json since 有值，或 Debug / Staging 的
 *   路由可用性覆盖打开；Release 与内测包看不到入口，AC-S1-138）；跨页只经 Router（RouteSource.IN_APP），守卫负责登录与绑手机（auth=phone）。
 * - 路由参数只有 platform、product_key（可带来源 link_id）；详情卡的 item_ref 与卡片本身经进程内种子交给分享页（[seeds]，路由里没有 item_ref 这一项）。
 *   进程被回收后恢复的分享页没有种子：请求不带 item_ref（契约：缺 item_ref 不是错误，BR-PROD-11），摘要改用文案段。
 * - 页面世代：分享页所在的回退栈条目一离开回退栈（[followBackStack]），立即作废它的在途 createShare（同详情页的口径）。
 * - 图片：经 App 的图片客户端取原始字节（[images]，同一套 https、无凭据、环境 + 替身许可核对），页面自己持有、解码显示、交接时写临时文件。
 * - 保存图片：[gallery]，用本页已取到的同一份字节，换号后停止。分步埋点只在仍是进页时的账号时记，不会记到别人名下。
 * - 复制：经 App 写剪贴板的唯一入口（[copy] = ClipboardWriter.write，先记自写 hash，剪贴板识别不再提示）。
 * 只在主线程使用。
 */
@Suppress("LongParameterList", "TooManyFunctions") // 网络、路由、账号、图片、剪贴板逐项注入；每个出口一个入口
class AppShare(
    private val api: PageApi,
    private val routing: AppRouting,
    /** 此刻的会员账号（会话 user_id）。 */
    private val account: () -> String?,
    private val images: suspend (String) -> ByteArray?,
    private val copy: (String) -> Boolean,
    /** 本构建能不能打开 ProductShare（缺省按 Router 的可用路由；单测替换）。 */
    private val sessionEpoch: () -> Long = { 0L },
    private val available: () -> Boolean = { PRODUCT_SHARE_ROUTE in routing.availableRoutes() },
    /** 存图到系统相册；没给或本机存不了时分享页不显示【保存图片】。 */
    private val gallery: GallerySaver? = null,
    /** 埋点队列（没有同意隐私时由它丢弃）。 */
    private val track: (ClientEvent) -> Unit = {},
    /** [images] 取回的字节解不出图：丢掉缓存里的那份。 */
    private val dropImage: suspend (String) -> Unit = {},
) {
    private val imageFetcher =
        object : ShareImageFetcher {
            override suspend fun fetch(url: String): ByteArray? = images(url)

            override suspend fun discard(url: String) = dropImage(url)
        }

    /** 进程内种子：product_key → 详情那一刻的卡（含 item_ref）。打开分享页时登记，分享页第一次组合时认领。 */
    private data class SeedKey(
        val platform: String,
        val product: String,
        val owner: String?,
        val epoch: Long,
    )

    private val seeds = LinkedHashMap<SeedKey, JsonObject>()

    /** 回退栈条目 id → 认领到的种子（没有为 null）；条目出栈时删除。 */
    private val claimed = mutableMapOf<String, Pair<SeedKey, JsonObject?>>()

    /** 回退栈条目 id → 该页的作废入口。 */
    private val leaves = mutableMapOf<String, () -> Unit>()

    /** 详情底栏【分享赚】此刻是否出现（Router 能打开 ProductShare）。 */
    fun entryAvailable(): Boolean = runCatching(available).getOrDefault(false)

    /**
     * 详情【分享赚】：登记种子（这张卡，含 item_ref），经 Router 以 App 内来源打开 ProductShare(platform, product_key)。守卫负责登录、绑手机与
     * 可用性；被拦下时种子留着，等下一次打开覆盖。
     */
    fun openFromDetail(
        platform: String,
        productKey: String,
        product: JsonObject,
    ): Boolean {
        if (!entryAvailable()) return false
        val key = SeedKey(platform, productKey, account(), sessionEpoch())
        seeds.remove(key)
        seeds[key] = product
        while (seeds.size > MAX_SEEDS) seeds.remove(seeds.keys.first())
        val params = linkedMapOf<String, JsonElement>("platform" to JsonPrimitive(platform), "product_key" to JsonPrimitive(productKey))
        return routing.router.open(RouteRequest(PRODUCT_SHARE_ROUTE, JsonObject(params), RouteSource.IN_APP)).opensPage
    }

    /** 分享赚里没法分享的那一件：带着标题和平台去搜索，缺哪样就不带哪样；带着商品编号时，搜索结果里去掉它自己。 */
    internal fun openSearch(product: JsonObject): Boolean {
        val params = OpenPurchaseController.similarParams(product)
        routing.similarOrigins.put(product, params)
        return routing.router.open(RouteRequest(AppSearch.SEARCH_ROUTE, params, RouteSource.IN_APP)).opensPage
    }

    /** 回退栈变了（主线程、同一条消息里）：已登记的分享页不在栈里了 → 立即作废它的在途请求，丢掉它认领的种子。 */
    fun followBackStack(entries: List<NavBackStackEntry>) {
        if (entries.isEmpty()) return
        followBackStackIds(entries.map { it.id }.toSet())
    }

    internal fun followBackStackIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        leaves.keys.filter { it !in ids }.forEach { id -> leaves.remove(id)?.invoke() }
        claimed.keys.retainAll(ids)
    }

    /** 分享页配置；路由参数不全（Router 已校验，这里兜底）为 null。 */
    @Suppress("ReturnCount") // 参数不全即 null
    fun config(
        destination: RouteDestination,
        entryId: String?,
        handoff: ShareHandoff,
        onBack: () -> Unit,
        rules: (() -> Unit)? = null,
        onFailure: (Int) -> Unit = {},
    ): ProductShareConfig? {
        val params = params(destination)
        val platform = params.text("platform") ?: return null
        val productKey = params.text("product_key") ?: return null
        val key = SeedKey(platform, productKey, account(), sessionEpoch())
        if (entryId != null && claimed[entryId]?.first?.let { it != key } == true) {
            leaves.remove(entryId)?.invoke()
            return null
        }
        val seed = claim(entryId, key)
        val current = { key.owner != null && account() == key.owner && sessionEpoch() == key.epoch }
        return ProductShareConfig(
            api = api,
            texts = ShareDraftTexts,
            request =
                ShareRequest(
                    platform = platform,
                    productKey = productKey,
                    itemRef = seed?.text("item_ref"),
                    sourceLinkId = params.text("link_id"),
                ),
            product = seed,
            account = account,
            images = imageFetcher,
            copy = { current() && copy(it) },
            handoff = ShareHandoff { current() && handoff.handOff(it) },
            actions =
                ProductShareActions(
                    onBack = onBack,
                    onRules = rules,
                    onFailure = { if (current()) onFailure(it) },
                    // 30101 / 30111：经 Router 打开授权管理（需要登录，守卫负责）；回来后弹窗给【重试】，重试用新键
                    onAuthorize = { routing.router.open(RouteRequest(AUTH_MANAGE_ROUTE, JsonObject(emptyMap()), RouteSource.IN_APP)) },
                ),
            bindLeave = { leave -> if (entryId != null) leaves[entryId] = leave },
            restoreGate = ::awaitUpdateCheck,
            saver = gallery?.takeIf { it.supported }?.let { saver(it, current) },
            track = { if (current()) track(it) },
        )
    }

    private fun saver(
        gallery: GallerySaver,
        current: () -> Boolean,
    ) = ShareImageSaver { images, onResult ->
        val originals = images.map { GalleryImage(it.url, it.bytes) }
        gallery.save(originals, current) { index, result -> onResult(index, result is GallerySave.Saved) }
    }

    /** 同一条目只认领一次（重组反复调用 [config] 拿到同一个种子）。 */
    private fun claim(
        entryId: String?,
        key: SeedKey,
    ): JsonObject? {
        if (entryId == null) return null
        val entry = claimed.getOrPut(entryId) { key to seeds.remove(key) }
        return entry.second.takeIf { key == entry.first }
    }

    /** 自动恢复本页（进程被回收后重开）先等本轮版本检查结果，最长 5 秒（03 §4.4，同详情页）。 */
    private suspend fun awaitUpdateCheck() {
        withTimeoutOrNull(UPDATE_WAIT_MILLIS) { routing.update.first { it != UpdateCheck.CHECKING } }
    }

    private fun params(destination: RouteDestination): JsonObject =
        runCatching { Json.parseToJsonElement(destination.paramsJson).jsonObject }.getOrNull() ?: JsonObject(emptyMap())

    private fun JsonObject.text(key: String): String? =
        (get(key) as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.takeIf(String::isNotEmpty)

    companion object {
        const val PRODUCT_SHARE_ROUTE = "ProductShare"
        private const val AUTH_MANAGE_ROUTE = "AuthManage"
        private const val UPDATE_WAIT_MILLIS = 5_000L
        private const val MAX_SEEDS = 8
        private const val CHOOSER_TITLE = "share.chooser.title"

        /** 系统选择器的标题（草稿表 share.chooser.title）。 */
        internal fun chooserTitle(): String = ShareDraftTexts.text(CHOOSER_TITLE)
    }
}

/** ProductShare 路由：分享商品页（APP-13s）。参数不全（Router 已校验，这里兜底）时返回。 */
@Composable
internal fun ProductShareRoute(
    share: AppShare,
    destination: RouteDestination,
    onBack: () -> Unit,
    access: PromotionAccess,
) {
    val entryId = (LocalLifecycleOwner.current as? NavBackStackEntry)?.id
    val context = LocalContext.current
    // 系统分享从当前 Activity 拉起（随宿主更新）
    val handoff =
        remember(context, access) {
            AndroidShareHandoff(context, AppShare.chooserTitle()) { access.allows(AppShare.PRODUCT_SHARE_ROUTE) }
        }
    val config =
        share.config(destination, entryId, handoff, onBack, access.help("share_rules")) { code ->
            if (code == PROMOTION_RESTRICTED) access.restricted()
        }
    if (config == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    ProductShareScreen(config)
}
