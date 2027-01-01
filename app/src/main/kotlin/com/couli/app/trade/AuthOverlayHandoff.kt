package com.couli.app.trade

/**
 * 透明中转页（`app/src/baichuanSdk` 的 BaichuanAuthActivity，只在启用了 SDK 的 staging 编译）的请求交接、看门狗与「浮层已消失」（D10-3889 F9 / F1；
 * 评审 r2 N1 / N4）。纯逻辑，放在 main 里由 debug 单测覆盖；中转页的 companion 持一份，[postDelayed] 用主线程 Handler。只在主线程用。
 * - [launch]：绑定层拉起中转页之前登记这次的请求，同时挂看门狗，从发起启动这一刻起计 [AuthOverlayTimeline.WATCHDOG_MILLIS]，不等中转页
 *   onCreate：应用这时若已在后台，Android 10 起的后台启动限制会静默拦掉这次启动，中转页根本建不起来；
 * - 看门狗到时，请求还没被中转页取走：丢掉请求，经 [notLaunched] 交回（绑定层按 CODE_NOT_LAUNCHED 报，适配层按 NotLaunched 结束、放开单飞）；
 *   之后中转页才建起来也取不到请求，直接结束。已被取走：交给中转页 [take] 时给的处理，由它照 [AuthOverlayTimeline] 判要不要放弃；
 * - [Launch.overlayGone]：中转页决定结束（onPause 时已 finishing）就报，onDestroy 再报一次兜底，经 [gone] 交回；每次拉起只交回一次；
 * - [Launch.release]：中转页 onDestroy（浮层弹出之前许可作废的，当场，D10-3946 Z1）摘掉这次拉起的看门狗；[abort]：startActivity 抛异常时丢掉请求、摘看门狗（异常照旧抛给适配层按 Failed）。
 * 每次拉起各有一份 [Launch]：上一次的中转页晚到的 onDestroy 只动它自己那份，不碰新拉起的那次。
 */
internal class AuthOverlayHandoff<R : Any>(
    /** 主线程延时执行，返回撤销函数。 */
    private val postDelayed: (delayMillis: Long, action: () -> Unit) -> () -> Unit,
    /** 看门狗到时请求还没被取走（中转页没建起来）：本端没调起。 */
    private val notLaunched: (R) -> Unit,
    /** 浮层已消失：开始取消判定的计时。 */
    private val gone: (R) -> Unit,
) {
    /** 已拉起、还没被中转页取走的那一次。 */
    private var waiting: Launch? = null

    /** 一次拉起。 */
    inner class Launch internal constructor(
        val request: R,
    ) {
        private var cancelWatchdog: () -> Unit = {}
        private var trampolineWatchdog: (() -> Unit)? = null
        private var ended = false
        private var goneReported = false

        internal fun arm() {
            cancelWatchdog = postDelayed(AuthOverlayTimeline.WATCHDOG_MILLIS) { expire() }
        }

        internal fun takenBy(onWatchdog: () -> Unit) {
            trampolineWatchdog = onWatchdog
        }

        /** 浮层已消失：经 gone 交回，每次拉起只交回一次（onPause 时已 finishing 报一次，onDestroy 兜底不再重复，免得把计时往后推）。 */
        fun overlayGone() {
            if (goneReported) return
            goneReported = true
            gone(request)
        }

        /** 中转页结束：摘掉这次的看门狗，之后到时什么都不做。 */
        fun release() {
            ended = true
            trampolineWatchdog = null
            cancelWatchdog()
        }

        private fun expire() {
            if (ended) return
            val trampoline = trampolineWatchdog
            if (trampoline != null) {
                trampoline()
                return
            }
            ended = true
            if (waiting === this) waiting = null
            notLaunched(request)
        }
    }

    /** 拉起中转页之前登记请求并挂看门狗。上一次一直没被取走的（适配层早已结束它）作废、摘掉它的看门狗，不再交回。 */
    fun launch(request: R) {
        waiting?.release()
        waiting = Launch(request).also { it.arm() }
    }

    /** startActivity 抛了异常：丢掉这次的请求、摘看门狗。 */
    fun abort(request: R) {
        val launch = waiting?.takeIf { it.request === request } ?: return
        waiting = null
        launch.release()
    }

    /** 中转页 onCreate 取走请求（没有就是 null：看门狗已放弃或从没拉起过）；[onWatchdog] 是看门狗到时中转页自己的处理。 */
    fun take(onWatchdog: () -> Unit): Launch? {
        val launch = waiting ?: return null
        waiting = null
        launch.takenBy(onWatchdog)
        return launch
    }
}
