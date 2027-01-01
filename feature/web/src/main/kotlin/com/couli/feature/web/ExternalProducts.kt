package com.couli.feature.web

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * 网页要去平台商品页，导航已取消：[url] 已去掉片段，[platform] 是命中规则的平台（只作参考，商品以服务端识别为准），[frame] 是发生的层。
 * [products] 是命中那一刻记下的识别入口（[ExternalProducts.pin]），没有就不识别。
 * 识别有了结论后调 [report]（true = 打开了详情）记下这次命中的结果；识别作废的不调。
 */
class ProductIntent(
    val url: String,
    val platform: String?,
    val frame: NavFrame,
    val products: ExternalProducts?,
    val report: (opened: Boolean) -> Unit,
)

/** 识别并打开商品详情的结局。 */
sealed interface ProductOpening {
    /** 详情已压在容器之上。 */
    data object Opened : ProductOpening

    /** 留在原页面，提示 [textKey]。 */
    data class Failed(
        val textKey: String,
    ) : ProductOpening

    /**
     * 已作废（页面暂停或离开、被浮层盖住、换号、撤回同意、被下一次顶掉）、不知道此刻是谁、同一个商品还在识别、请求没发出去，
     * 或已转去强制更新：什么都不提示。
     */
    data object Dropped : ProductOpening
}

/** 商品页的识别与打开（App 接线）；除 [pin] 外只在主线程调用。 */
interface ExternalProducts {
    /** 命中的那一刻调（可能在后台线程）：记下此刻是谁、在哪一页。经返回的入口识别时，人或页面对不上就作废。 */
    fun pin(): ExternalProducts = this

    /** 识别 [url] 并打开详情。真的开始识别时先调一次 [onStarted]。 */
    suspend fun open(
        url: String,
        onStarted: () -> Unit,
    ): ProductOpening

    /** 42901 的禁用期：此刻在不在，以及之后的变化。 */
    fun limited(): Flow<Boolean> = flowOf(false)

    /** 页面暂停、离开或关闭：作废在途的识别和还没轮到的命中。 */
    fun cancel()
}

/** 页面此刻的识别入口。网页比组合活得久：页面移出组合后它还可能去商品页，那时这里没有入口可用。 */
internal class ProductsSlot {
    /** 命中可能在后台线程，从那里读。 */
    @Volatile
    var current: ExternalProducts? = null

    /** 命中的那一刻取入口。取的同时入口被摘下或换掉的，当没有。 */
    fun pin(): ExternalProducts? {
        val seen = current
        return seen?.pin()?.takeIf { current === seen }
    }

    /** 页面移出组合，或换了入口：先摘下 [gone] 再作废它，不牵连已经换上的新入口。 */
    fun release(gone: ExternalProducts) {
        if (current === gone) current = null
        gone.cancel()
    }
}
