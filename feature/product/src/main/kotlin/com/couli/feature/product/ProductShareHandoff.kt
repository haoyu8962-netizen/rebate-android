package com.couli.feature.product

/**
 * 交给系统分享的内容（APP-13s F6）：[images] 是本页显示的同一份原始字节，按分享顺序（勾选先后，F5）；[text] 是当前文案（含编辑）。
 * 没有选图时 [images] 为空，只交文字。
 */
class SharePayload(
    val images: List<ByteArray>,
    val text: String,
)

/**
 * 系统分享交接（App 给：Android 为 ACTION_SEND_MULTIPLE + FileProvider，经系统选择器）。返回是否已拉起系统分享面板；拉起不代表已送达，
 * 用户取消、关闭面板都不回传、不改本页状态（F6 推荐默认）。
 */
fun interface ShareHandoff {
    suspend fun handOff(payload: SharePayload): Boolean
}

/** 一次【分享】的结局。 */
enum class ShareHandoffOutcome {
    /** 已交给系统分享面板（之后用户发没发、取没取消不再追踪）。 */
    HANDED_OFF,

    /** 拉不起系统分享面板（没有可用的接收方、写临时文件失败）。 */
    UNAVAILABLE,

    /** 有选中的图片没能取到字节（失败、页面已离开）：不交接，提示用户重试或取消勾选。 */
    IMAGES_NOT_READY,

    /** 文案不可用（编辑中、口令与链接都没勾）或页面不在就绪态：不交接。 */
    NOT_READY,

    /** 上一次交接还在准备中：合并为一次。 */
    BUSY,
}

/**
 * 【分享】的执行（F6）：只在用户点【分享】时运行——按 [ProductShareController.handoffPlan] 取图片顺序与当前文案，从本页素材缓存取同一份字节，
 * 交给 [ShareHandoff]。不复制文案、不改页面状态、不发任何业务请求；交接准备期间的重复点击合并。
 */
class ShareHandoffRunner(
    private val controller: ProductShareController,
    private val store: ShareImageStore<*>,
    private val handoff: () -> ShareHandoff,
) {
    /** 正在准备交接（取图、写临时文件）。 */
    var busy = false
        private set

    @Suppress("ReturnCount") // 合并、未就绪、交接结果三个出口
    suspend fun run(basis: String): ShareHandoffOutcome {
        if (busy) return ShareHandoffOutcome.BUSY
        val plan = controller.handoffPlan(basis) ?: return ShareHandoffOutcome.NOT_READY
        busy = true
        try {
            val bytes = store.await(plan.urls)
            val images = bytes.filterNotNull()
            return when {
                images.size != plan.urls.size -> ShareHandoffOutcome.IMAGES_NOT_READY
                handoff().handOff(SharePayload(images, plan.text)) -> ShareHandoffOutcome.HANDED_OFF
                else -> ShareHandoffOutcome.UNAVAILABLE
            }
        } finally {
            busy = false
        }
    }
}
