package com.couli.feature.web

/**
 * 网页容器（可信页与第三方页）主文档的加载提示：从请求发出（[begin]）到加载完成（[finished]）之间显示，最长 [MAX_MS]。WebView 的 onPageStarted 是新文档提交
 * 时才来的，慢网时在它之前就已白屏，所以不能只靠它。
 * - 失败、取消、切号隔离用 [close] 收起；同一次加载之后的提交（HTTP 错误的正文、超时后才到的文档）不再把它带回来，下一次 [begin] 才会。
 * - 到时仍没有新文档提交的（[stalledUrl]）交给 [onStalled] 按加载失败处理；已经提交的只收起，页面内容照常露出来。
 * 页内 pushState 没有请求也不提交文档，不经过这里。只在主线程使用。
 */
internal class DocumentLoading(
    private val onChanged: (Boolean) -> Unit,
    private val onStalled: () -> Unit,
    private val startTimer: (Runnable, Long) -> Unit,
    private val stopTimer: (Runnable) -> Unit,
) {
    private enum class Phase { IDLE, REQUESTED, COMMITTED, CLOSED, STALLED }

    private var phase = Phase.IDLE

    /** 正在等的主文档地址（还没提交时用来认完成回调）。 */
    private var target: String? = null
    private val timeout = Runnable(::expire)

    val visible: Boolean get() = phase == Phase.REQUESTED || phase == Phase.COMMITTED

    /** 等到时限也没有提交的那次加载的地址：这时 WebView 里没有它的历史条目，reload 不会再请求它，重试要重新加载这个地址。 */
    val stalledUrl: String? get() = target.takeIf { phase == Phase.STALLED }

    /** 已发出、还没有新文档提交的那次加载的地址。 */
    val pendingUrl: String? get() = target.takeIf { phase == Phase.REQUESTED }

    /** 主文档请求发出。加载入口与拦截入口会先后报同一次请求，只算一次。 */
    fun begin(url: String?) {
        if (phase == Phase.REQUESTED && same(url)) return
        target = url
        stopTimer(timeout)
        startTimer(timeout, MAX_MS)
        moveTo(Phase.REQUESTED)
    }

    /** 服务器重定向：接着等新地址。 */
    fun redirected(url: String) {
        if (phase == Phase.REQUESTED) target = url
    }

    /** 新文档已提交。 */
    fun committed(url: String?) {
        if (phase == Phase.IDLE) begin(url)
        if (phase == Phase.REQUESTED) moveTo(Phase.COMMITTED)
        if (phase == Phase.STALLED) moveTo(Phase.CLOSED)
    }

    /** 加载完成。新请求还没提交时，被它打断的旧文档也会报一次完成，那次不算。 */
    fun finished(url: String?) {
        val replaced = phase == Phase.REQUESTED && url != null && !same(url)
        if (!visible || replaced) return
        stopTimer(timeout)
        moveTo(Phase.IDLE)
    }

    /** 立即收起（失败、取消、隔离、拆除）。 */
    fun close() {
        stopTimer(timeout)
        if (phase != Phase.STALLED) moveTo(Phase.CLOSED)
    }

    private fun expire() {
        val stalled = phase == Phase.REQUESTED
        moveTo(if (stalled) Phase.STALLED else Phase.CLOSED)
        if (stalled) onStalled()
    }

    private fun moveTo(next: Phase) {
        val before = visible
        phase = next
        if (visible != before) onChanged(visible)
    }

    private fun same(url: String?): Boolean = sameDocument(url, target)

    companion object {
        /** 状态目录 UIS-01 的加载时限。 */
        private const val MAX_MS = 21_000L

        /** 片段与末尾的「/」不影响是不是同一份文档（WebView 会补上根路径的「/」）。 */
        fun sameDocument(
            first: String?,
            second: String?,
        ): Boolean = first?.let(::key) == second?.let(::key)

        private fun key(url: String): String = url.substringBefore('#').trimEnd('/')
    }
}
