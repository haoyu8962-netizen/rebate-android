package com.couli.app.web

import com.couli.app.clipboard.AppClipboard
import com.couli.app.routing.AppRouting
import com.couli.core.clipboard.ParseAction
import com.couli.core.clipboard.ParseInputService
import com.couli.core.clipboard.ParseResultAction
import com.couli.core.network.SessionIdentity
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.feature.web.ExternalProducts
import com.couli.feature.web.ProductOpening
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 第三方页里点到的平台商品（BR-ATTR-29 细则 ②(a)）：把去掉片段的商品页 URL 交 parseInput，识别成功才打开原生商品详情。
 * - 只替命中那一刻的人和页面识别（[pin] 当场记下）：发请求前和打开详情前各核对一次，页面已关或不在栈顶、有敏感浮层或弹窗盖着、
 *   登录世代变了、同意撤回或环境换过，都当没发生；命中时说不准是谁（既不能确认是游客，也不能确认是哪个会员）也不发。
 *   会员的请求固定那一刻的账号；
 * - 请求的归属借剪贴板那份识别提交（[AppClipboard.beginSearchSubmit]）：离页、换号、撤回同意、切换环境、敏感浮层出现都会作废并取消它。
 *   同时只有一次识别，再点另一个商品顶掉前一次；同一个 URL 没识别完不重复请求；
 * - 打开详情只用服务端给的 platform、product_key、item_ref，缺哪个必填项都不拿本地命中的平台或网址去补；
 * - 42901 的禁用期全 App 一份（[AppClipboard.blocked]）：在这里被限流，别的识别入口一起等，反过来也一样；关掉页面重开也不提前再发；
 * - 请求没发出去，或服务端说版本过低（10405，转去强制更新），都不算识别失败。
 * 除 [pin] 外只在主线程使用。
 */
internal class ExternalProductLookup(
    private val board: AppClipboard,
    private val parser: ParseInputService,
    private val routing: AppRouting,
    private val identity: () -> SessionIdentity,
    /** 页面所在的回退栈条目；不在导航栈里时为 null，不看栈顶。 */
    private val entryId: String?,
) : ExternalProducts {
    private var running: Running? = null

    /** [cancel] 一次加 1；[pin] 可能在后台线程读。 */
    @Volatile
    private var visit = 0

    override fun pin(): ExternalProducts = Pinned(hit())

    override suspend fun open(
        url: String,
        onStarted: () -> Unit,
    ): ProductOpening = open(url, hit(), onStarted)

    /** 先记世代、再读账号：两次读取之间换了人，世代就对不上。 */
    private fun hit(): Hit {
        val unchanged = board.searchSubmitIdentity()
        return Hit(visit, unchanged, identity())
    }

    /** 还是命中时的那个人、那一页，页面在栈顶、没有被浮层盖着，同意还在。 */
    private fun current(hit: Hit): Boolean {
        val onTop = (entryId == null || board.currentOrigin() == entryId) && !board.covered()
        return onTop && hit.who.known && hit.visit == visit && hit.unchanged()
    }

    @Suppress("ReturnCount") // 命中已作废、重复点击、禁用期、识别的结局
    private suspend fun open(
        url: String,
        hit: Hit,
        onStarted: () -> Unit,
    ): ProductOpening {
        if (!current(hit)) return ProductOpening.Dropped
        if (running?.let { it.url == url && board.stillOwned(it.id) } == true) return ProductOpening.Dropped
        if (board.blocked.value) return ProductOpening.Failed(RATE_LIMITED_TEXT)
        val id = board.beginSearchSubmit(board.currentOrigin())
        running = Running(url, id)
        onStarted()
        try {
            // TODO(契约)：parseInput 的 scene 还没有「第三方页」取值，先记在 clipboard
            val outcome = parser.parse(url, board.searchSubmitOwnership(id, hit.unchanged), expectedAccount = hit.who.account)
            val settled = !outcome.dropped && board.stillOwned(id) && current(hit)
            return if (settled) settle(outcome.action) else ProductOpening.Dropped
        } finally {
            finish(id)
        }
    }

    override fun limited(): Flow<Boolean> = board.blocked

    override fun cancel() {
        visit += 1
        running?.let { finish(it.id) }
    }

    private fun finish(id: Long) {
        board.dropSearchSubmit(id)
        if (running?.id == id) running = null
    }

    /** 多条结果时任一条版本过低先去强制更新，其次任一条被限流就进禁用期；其余只认单张卡。 */
    private fun settle(action: ParseAction?): ProductOpening {
        val kind = action?.actionRaw
        val failures = action?.rows.orEmpty().mapNotNull { it.errorCode }
        return when {
            kind == ParseResultAction.FORCE_UPDATE || ParseResultAction.FORCE_UPDATE_CODE in failures -> {
                board.onForceUpdate()
                ProductOpening.Dropped
            }

            kind == ParseResultAction.RETRY_AFTER || ParseResultAction.RATE_LIMITED in failures -> {
                board.onRateLimited(action?.disableMs)
                ProductOpening.Failed(RATE_LIMITED_TEXT)
            }

            kind == ParseResultAction.OPEN_DETAIL && openDetail(action.card) -> {
                ProductOpening.Opened
            }

            else -> {
                ProductOpening.Failed(UNRESOLVED_TEXT)
            }
        }
    }

    /** 参数不全或不合 ProductDetail 的形状时 Router 拒绝，返回 false。 */
    private fun openDetail(card: JsonObject?): Boolean {
        val params =
            DETAIL_PARAMS
                .mapNotNull { name ->
                    (card?.get(name) as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.let {
                        name to
                            it
                    }
                }.toMap()
        return routing.router.open(RouteRequest(PRODUCT_DETAIL, JsonObject(params), RouteSource.IN_APP.raw)).opensPage
    }

    /** 命中的那一刻：第几次进页面、登录与同意的世代有没有变、是谁。 */
    private class Hit(
        val visit: Int,
        val unchanged: () -> Boolean,
        val who: SessionIdentity,
    )

    /** 只替 [hit] 那一刻识别的入口。 */
    private inner class Pinned(
        private val hit: Hit,
    ) : ExternalProducts by this@ExternalProductLookup {
        override fun pin(): ExternalProducts = this

        override suspend fun open(
            url: String,
            onStarted: () -> Unit,
        ): ProductOpening = this@ExternalProductLookup.open(url, hit, onStarted)
    }

    private class Running(
        val url: String,
        val id: Long,
    )

    private companion object {
        const val PRODUCT_DETAIL = "ProductDetail"
        const val UNRESOLVED_TEXT = "external_page.product_unresolved"
        const val RATE_LIMITED_TEXT = "error.42901"
        val DETAIL_PARAMS = listOf("platform", "product_key", "item_ref")
    }
}
