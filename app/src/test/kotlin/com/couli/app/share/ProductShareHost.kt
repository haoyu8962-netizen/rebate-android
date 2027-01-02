package com.couli.app.share

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.SemanticsNodeInteractionCollection
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.couli.app.gallery.GalleryAlbum
import com.couli.app.gallery.GallerySaver
import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.RouteDestination
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.app.trade.AppTrade
import com.couli.app.trade.AuthManageVisualEntry
import com.couli.app.trade.AuthManageVisualPorts
import com.couli.app.trade.OriginalImage
import com.couli.core.designsystem.CouliAnnouncer
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.core.network.SessionIdentity
import com.couli.feature.product.ShareTags
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.TradeTags
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf

/**
 * 分享商品页的真实页面宿主：正式的 ProductShareRoute（真实栈项）+ 真 AppShare + 真 AppTrade。替换的只有接口、授权与外跳端口、会话身份，
 * 都在本机，不发真实请求，也不打开任何外部页面。
 */
@Suppress("TooManyFunctions") // 一个页面的量具
internal class ProductShareHost(
    private val rule: ComposeContentTestRule,
) : AutoCloseable {
    val server = ShareServer()
    val ports = AuthManageVisualPorts()
    val base = PromotionFixture(rule)
    val copied = mutableListOf<String>()

    /** 本机存着的停用记录；App 进程没了它还在。 */
    val stopDisk = StopDisk()

    /** 写剪贴板成不成功。 */
    var copies = true

    /** 分享素材的取图；缺省一张都取不到。 */
    var pictures: suspend (String) -> ByteArray? = { null }

    /** 系统相册；缺省没有，页面上也就没有【保存图片】。在 [open] 之前给。 */
    var album: GalleryAlbum? = null

    /** 存图时另外去下载的地址（页面已经取到的不用再下）。 */
    val downloads = mutableListOf<String>()

    /** 交给系统分享的内容，按先后；不真的打开面板。 */
    val panels = mutableListOf<Intent>()

    /** 给了就让系统分享停在写临时文件那一步，放行后才继续。 */
    @Volatile var preparing: CountDownLatch? = null
    val contacts = mutableListOf<String>()
    var account: String? = "u1"
    var epoch = 1L
    var backs = 0

    /** 敏感浮层出现的通知次数（剪贴板靠它作废）。 */
    var overlays = 0

    /** 主动读给读屏用户的话，按先后。 */
    val spoken = mutableListOf<String>()
    private var focus: FocusManager? = null
    private val lifecycle by lazy { AuthManageVisualEntry() }
    private var screen by mutableStateOf<RouteDestination?>(null)

    /** 最近显示的那一页的回退栈条目。 */
    var entryId: String? = null
        private set
    private var nav: NavHostController? = null
    lateinit var trade: AppTrade
        private set
    lateinit var share: AppShare
        private set

    /** 装好依赖，还没有页面。 */
    private fun prepare() {
        base.start(HUB)
        rule.runOnUiThread {
            val routing = base.clipboard.routing
            trade =
                AppTrade(
                    api = server,
                    store = null,
                    routing = routing,
                    tracker = Provider { error("分享页的授权不记外跳埋点") },
                    baichuan = ports,
                    webCode = ports,
                    ports = ports,
                    sessionAccount = { account },
                    sessionIdentity = { SessionIdentity(known = true, account = account, loginEpoch = epoch, partition = null) },
                ).also {
                    it.customerService = { from -> contacts += from }
                    it.onSensitiveOverlay = { overlays += 1 }
                }
            share = newShare()
        }
    }

    /** 又一份 AppShare；已经 [open] 过的再要一份，相当于 App 进程重启之后的那一份：停用记录从本机重新读。 */
    fun newShare(stopRecords: SharedPreferences = stopDisk.open()) =
        AppShare(
            server,
            base.clipboard.routing,
            { account },
            { pictures(it) },
            {
                copied += it
                copies
            },
            sessionEpoch = { epoch },
            available = { true },
            gallery = album?.let { GallerySaver(it, ::download) },
            trade = trade,
            stopRecords = stopRecords,
        )

    private suspend fun download(
        url: String,
        @Suppress("UNUSED_PARAMETER") maxBytes: Long,
    ): OriginalImage {
        downloads += url
        return OriginalImage.Failed(OriginalImage.Reason.UNAVAILABLE)
    }

    /** 打开分享页；[product] 是从详情带过来的那张卡。 */
    fun open(
        platform: String = "taobao",
        product: JsonObject? = null,
    ) {
        prepare()
        if (product != null) rule.runOnUiThread { share.openFromDetail(platform, KEY, product) }
        screen = page(platform)
        show()
    }

    /** 在现在这一页上面再开一个分享页；下面那一页留在回退栈里。 */
    fun push(
        platform: String,
        productKey: String = "$platform:8",
    ) {
        rule.runOnUiThread { checkNotNull(nav).navigate(page(platform, productKey)) }
        settle()
    }

    /** 退掉最上面的分享页，回到下面那一页。 */
    fun back() {
        rule.runOnUiThread {
            val controller = checkNotNull(nav)
            assertTrue("下面还有一页", controller.popBackStack())

            @Suppress("RestrictedApi")
            share.followBackStackIds(controller.currentBackStack.value.mapTo(mutableSetOf()) { it.id })
        }
        settle()
    }

    /** 先停在分享赚入口页，收藏里是 [rows]。 */
    fun openHub(vararg rows: String) {
        prepare()
        base.api.reply = { MeVisualFixtures.ok(PromotionFixture.favorites(*rows)) }
        show()
    }

    /** 分享赚入口页已经点了【去分享】：换成分享页。 */
    fun enterFromHub(
        platform: String,
        productKey: String,
    ) {
        rule.runOnUiThread { screen = page(platform, productKey) }
        settle()
    }

    fun page(
        platform: String,
        productKey: String = KEY,
    ) = RouteDestination("ProductShare", """{"platform":"$platform","product_key":"$productKey"}""", false)

    private fun show() {
        base.show {
            focus = LocalFocusManager.current
            val target = screen
            if (target == null) {
                ShareHubRoute(base.access, base.clipboard.clipboard, share) {}
            } else {
                val context = LocalContext.current
                CompositionLocalProvider(
                    LocalContext provides remember(context) { PanelContext(context) },
                    LocalLifecycleOwner provides lifecycle,
                    LocalCouliAnnouncer provides CouliAnnouncer { spoken += it },
                ) {
                    NavHost(rememberNavController().also { nav = it }, startDestination = target) {
                        composable<RouteDestination> { entry ->
                            entryId = (LocalLifecycleOwner.current as NavBackStackEntry).id
                            ProductShareRoute(share, entry.toRoute<RouteDestination>(), { backs += 1 }, base.access)
                        }
                    }
                }
            }
        }
        settle()
    }

    /** 页面用的上下文：系统分享只记下来，不打开；[preparing] 没放行时停在写临时文件那一步（在后台线程上）。 */
    private inner class PanelContext(
        base: Context,
    ) : ContextWrapper(base) {
        override fun getCacheDir(): File {
            if (Looper.myLooper() != Looper.getMainLooper()) preparing?.await(WAIT_SECONDS, TimeUnit.SECONDS)
            return super.getCacheDir()
        }

        override fun startActivity(intent: Intent) {
            panels += intent
        }
    }

    /** 这一页离开回退栈。 */
    fun pop() {
        val id = checkNotNull(entryId)
        rule.runOnUiThread { share.followBackStackIds(setOf("other-than-$id")) }
        settle()
    }

    /** 去了别的 App 又回来。 */
    fun awayAndBack() {
        rule.runOnUiThread {
            lifecycle.stop()
            trade.onAppBackground()
        }
        settle()
        rule.runOnUiThread {
            trade.onAppForeground()
            lifecycle.start()
        }
        settle()
    }

    /** 页面上的焦点先拿走（弹层开着时焦点不在页面上）。 */
    fun clearFocus() {
        rule.runOnUiThread { checkNotNull(focus).clearFocus(force = true) }
        settle()
    }

    /** 主线程上的时间过去 [millis] 毫秒。 */
    fun idleFor(millis: Long) {
        rule.mainClock.advanceTimeBy(millis)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        settle()
    }

    /** 同一个人退出又登录。 */
    fun signInAgain() {
        epoch += 1
    }

    fun settle() {
        repeat(SETTLE_ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    /** 取图、解码、写文件在别的线程上：等到 [done]，最多十秒。 */
    fun waitUntil(
        what: String,
        done: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (!done() && System.nanoTime() < deadline) {
            Thread.sleep(ROUND_MILLIS)
            settle()
        }
        assertTrue(what, done())
    }

    /** 给别的线程留够时间，好确认「什么都没发生」。 */
    fun linger() =
        repeat(LINGER_ROUNDS) {
            Thread.sleep(ROUND_MILLIS)
            settle()
        }

    // ---------------------------------------------------------------- 看到什么

    fun creates(): List<ApiCall> = server.calls.filter { it.operationId == CREATE }

    fun textCount(
        text: String,
        substring: Boolean = false,
    ): Int = rule.onAllNodes(textMatcher(text, substring = substring)).fetchSemanticsNodes().size

    /** 页面上写着 [text] 的按钮（授权说明半屏里的那个不算）。 */
    fun buttons(text: String): SemanticsNodeInteractionCollection =
        rule.onAllNodes(textMatcher(text) and hasClickAction() and hasTestTag(TradeTags.AUTHORIZE).not())

    fun buttonCount(text: String): Int = buttons(text).fetchSemanticsNodes().size

    fun tap(text: String) {
        buttons(text).onFirst().performClick()
        settle()
    }

    private fun tagged(tag: String): Int = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    /** 失败写在页面里：说明是 [message]，出路按钮恰好是 [actions]，没有弹窗，也没有任何分享物料。 */
    fun assertFailure(
        message: String,
        vararg actions: String,
    ) {
        assertEquals("说明写在页面上", 1, textCount(message))
        assertEquals("出路", actions.toSet(), EXITS.filter { buttonCount(it) > 0 }.toSet())
        assertEquals("不用弹窗", 0, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        assertNothingToShare()
    }

    /** 页面上没有收益、口令、链接，也没有复制、保存、分享。 */
    fun assertNothingToShare() {
        val parts = listOf(ShareTags.CONTENT, ShareTags.EST_PROMO, ShareTags.COPY_BOX, ShareTags.COPY_ONLY, ShareTags.COPY_TEXT)
        assertEquals(emptyList<String>(), (parts + ShareTags.SAVE_IMAGES + ShareTags.SHARE).filter { tagged(it) > 0 })
        listOf(PROMO, TPWD, SHARE_URL, "收益").forEach { assertEquals("页面上没有「$it」", 0, textCount(it, substring = true)) }
    }

    /** 分享内容出来了，文案里有这个平台下单要用的那一段：淘宝是口令，京东、拼多多是链接。 */
    fun assertReady(platform: String = "taobao") {
        assertTrue("分享内容已经出来", tagged(ShareTags.CONTENT) > 0)
        val order = if (platform == "taobao") TPWD else SHARE_URL
        assertTrue("$platform 下单要用的「$order」在文案里", textCount(order, substring = true) > 0)
    }

    // ---------------------------------------------------------------- 授权说明半屏

    fun sheetShown(): Boolean = tagged(TradeTags.AUTHORIZE) > 0

    /** 页面上点【去授权】，说明半屏出来（这时还没有发起授权）。 */
    fun openSheet() {
        assertEquals("页面上有一个【去授权】", 1, buttonCount(AUTHORIZE))
        tap(AUTHORIZE)
        assertTrue("先出授权说明半屏", sheetShown())
        assertEquals("还没同意就不发起授权", 0, ports.launches)
    }

    /** 半屏里的【去授权】。 */
    fun consent() {
        rule.onNodeWithTag(TradeTags.AUTHORIZE).performClick()
        settle()
    }

    override fun close() {
        rule.runOnUiThread { lifecycle.destroy() }
        preparing?.countDown()
        server.releaseAll()
        base.close()
    }

    companion object {
        const val CREATE = "createShare"
        const val BIND = TradeOperations.BIND_UNION
        const val AUTH_URL = TradeOperations.GET_UNION_AUTH_URL
        const val LIST = TradeOperations.LIST_UNION_BINDINGS
        const val KEY = "tb:7"
        const val AUTHORIZE = "去授权"
        const val RETRY = "重试"
        const val TO_PRODUCT = "返回商品"
        const val CONTACT = "联系客服"
        const val DISMISS = "知道了"
        const val GENERATE_FAILED = "分享链接生成失败，请稍后重试"
        val EXITS = listOf(RETRY, AUTHORIZE, TO_PRODUCT, "返回", CONTACT, DISMISS, "取消", "仍去购买（无返利）")

        /** 分享者自己的预估推广收益：76.54 元，页面别处不会有这个数。 */
        const val PROMO = "76.54"
        const val TPWD = "￥AbCd123￥"
        const val SHARE_URL = "https://share.example.test/s/1"
        private const val SETTLE_ROUNDS = 4
        private const val WAIT_SECONDS = 10L
        private const val ROUND_MILLIS = 20L
        private const val LINGER_ROUNDS = 25

        fun failure(
            code: Int,
            reason: String? = null,
            waitMillis: Long? = null,
            data: String = "{}",
        ): ApiResult {
            val kind = if (waitMillis != null) ErrorEffectKind.DISABLE_BUTTON else ErrorEffectKind.PAGE_ACTION
            val effect = ErrorEffect(code, kind, ReplayMode.NONE, registerPending = false, disableMillis = waitMillis)
            val fields = json(data) + listOfNotNull(reason?.let { "reason" to JsonPrimitive(it) })
            return ApiResult.Failure(code, "", JsonObject(fields), MeVisualFixtures.TRACE, effect, null)
        }

        fun offline() = MeVisualFixtures.offline()

        fun ok(data: String): ApiResult = MeVisualFixtures.ok(json(data))

        /** 没授权：淘宝带授权地址，拼多多带授权跳转（契约 createShare）。 */
        fun unauthorized(code: Int = 30101): ApiResult = failure(code, data = if (code == 30111) PDD_AUTH else TAOBAO_AUTH)

        const val TAOBAO_AUTH = """{"auth_url":"https://auth.example.test/a","state":"state-1","auth_methods":["web_code"]}"""
        const val PDD_AUTH =
            """{"auth_jump":{"primary":{"type":"scheme","value":"demo-app://auth"},"fallbacks":[],
            "expire_at":"2099-01-01T00:00:00+08:00"}}"""

        /** 一次生成的完整物料（契约 createShare）：淘宝带口令，京东、拼多多带下单链接、没有口令。 */
        fun materials(
            promo: String? = """{"rebate_min_fen":7654,"rebate_max_fen":7654,"rebate_basis":"normal"}""",
            platform: String = "taobao",
            images: List<String> = emptyList(),
            poster: String? = null,
        ): String {
            val taobao = platform == "taobao"
            val part = if (taobao) "tpwd_line" else "link_line"
            val line = if (taobao) "复制 $TPWD 打开淘宝" else "下单链接 $SHARE_URL"
            return """{"link_id":"link-1","share_url":"$SHARE_URL","tpwd":${if (taobao) "\"$TPWD\"" else "null"},
            "poster_url":${poster?.let { "\"$it\"" }},"images":[${images.joinToString(",") { """{"url":"$it"}""" }}],
            "copy":{"default_text":"复古蓝牙音箱\n券后 ¥79.00 · 12-17 取价\n$line\n价格以下单页为准",
            "parts":{"title":"复古蓝牙音箱","price_line":"券后 ¥79.00 · 12-17 取价","$part":"$line"},
            "include_default":["title","price_line","$part"]},
            ${promo?.let { "\"est_promo\":$it," }.orEmpty()}"quoted_at":"2026-12-17T09:30:00+08:00"}"""
        }

        /** 同一份物料，其中几项换成 [values]：物料本身的字段直接换，其余当作文案段。 */
        fun changed(
            platform: String,
            vararg values: Pair<String, JsonElement>,
        ): ApiResult {
            val whole = json(materials(platform = platform))
            val copy = whole.getValue("copy").jsonObject
            val (fields, parts) = values.partition { it.first in whole }
            val text = JsonObject(copy + ("parts" to JsonObject(copy.getValue("parts").jsonObject + parts)))
            return MeVisualFixtures.ok(JsonObject(whole + fields + ("copy" to text)))
        }
    }
}

/** 本机假服务：记下每次请求；有排好的应答先用排好的，没有就按此刻的绑定状态回答。 */
internal class ShareServer : PageApi {
    val calls = mutableListOf<ApiCall>()

    /** 服务端记着的绑定状态；绑定请求成功后变成 active。 */
    var binding = "unbound"
    private val queued = mutableMapOf<String, ArrayDeque<CompletableDeferred<ApiResult>>>()
    private val handed = mutableListOf<CompletableDeferred<ApiResult>>()
    private val lost = mutableMapOf<String, ApiResult>()
    private val kept = mutableMapOf<String, ApiResult>()

    /** 幂等键 → 服务端存下的结果。 */
    private val stored = mutableMapOf<String?, ApiResult>()

    fun reply(
        operation: String,
        vararg results: ApiResult,
    ) {
        results.forEach { hold(operation).complete(it) }
    }

    /** 下一次 [operation] 先不回，由测试放行。 */
    fun hold(operation: String): CompletableDeferred<ApiResult> =
        CompletableDeferred<ApiResult>().also {
            queued.getOrPut(operation) { ArrayDeque() }.addLast(it)
            handed += it
        }

    /** 下一次 [operation] 服务端其实做成了 [result]，回包却丢了；同一个幂等键再来，原样重放 [result]。 */
    fun lose(
        operation: String,
        result: ApiResult,
    ) {
        lost[operation] = result
    }

    /** 下一次 [operation] 答 [result] 并存下（契约 createShare：成功与 3xxxx 都存）；同一个幂等键再来，原样重放 [result]。 */
    fun keep(
        operation: String,
        result: ApiResult,
    ) {
        kept[operation] = result
    }

    fun releaseAll() = handed.forEach { it.cancel() }

    override suspend fun send(call: ApiCall): ApiResult {
        calls += call
        val result = replayed(call) ?: queued[call.operationId]?.removeFirstOrNull()?.await() ?: standing(call)
        val active = ((result as? ApiResult.Success)?.data as? JsonObject)?.get("status") == JsonPrimitive("active")
        if (call.operationId == ProductShareHost.BIND && active) binding = "active"
        return result
    }

    private fun replayed(call: ApiCall): ApiResult? =
        stored[call.idempotencyKey] ?: kept.remove(call.operationId)?.also {
            stored[checkNotNull(call.idempotencyKey)] = it
        } ?: lost.remove(call.operationId)?.let {
            stored[checkNotNull(call.idempotencyKey)] = it
            ProductShareHost.offline()
        }

    private fun standing(call: ApiCall): ApiResult =
        when (call.operationId) {
            ProductShareHost.CREATE -> {
                val platform = json(checkNotNull(call.body)).getValue("platform").jsonPrimitive.content
                ProductShareHost.ok(ProductShareHost.materials(platform = platform))
            }

            ProductShareHost.AUTH_URL -> {
                ProductShareHost.ok(if (call.pathParams["platform"] == "pdd") ProductShareHost.PDD_AUTH else ProductShareHost.TAOBAO_AUTH)
            }

            ProductShareHost.BIND -> {
                ProductShareHost.ok("""{"platform":"taobao","status":"active"}""")
            }

            ProductShareHost.LIST -> {
                val rows = listOf("taobao", "pdd").joinToString(",") { """{"platform":"$it","status":"$binding"}""" }
                ProductShareHost.ok("""{"items":[$rows]}""")
            }

            else -> {
                ProductShareHost.ok("{}")
            }
        }

    override fun cancelOwned(owner: CallOwnership) = Unit // 不替页面丢掉迟到的回包

    override fun epochs() = CallEpochs(0, 0)
}
