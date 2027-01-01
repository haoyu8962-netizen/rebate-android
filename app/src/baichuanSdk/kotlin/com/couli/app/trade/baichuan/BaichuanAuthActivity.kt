package com.couli.app.trade.baichuan

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import com.couli.app.trade.AuthOverlayHandoff
import com.couli.app.trade.AuthOverlayTimeline

/**
 * 一次授权浮层的请求（[AlibcSdkPort.showAuth] 交给 [BaichuanAuthActivity]）：[show] 在中转页上调起 TopAuth 浮层，弹之前先问 [permitted]；
 * 调起时抛了异常就经 [onShowFailed] 报失败；浮层弹出之前许可已作废（含还没弹就进了后台）就经 [onNotPermitted] 报（D10-3946 Z1）；
 * 看门狗到时浮层还没盖上来（含中转页根本没建起来）就经 [onNotLaunched] 报「本端没调起」（D10-3889 F9、评审 r2 N1）；
 * 中转页决定结束（浮层已消失）时调 [onGone]，由它通知适配层开始取消判定的计时（F1、N4）。只在主线程用。
 */
internal class AuthOverlayRequest(
    val show: (Activity) -> Unit,
    val permitted: () -> Boolean,
    val onShowFailed: (Throwable) -> Unit,
    val onNotPermitted: () -> Unit,
    val onNotLaunched: () -> Unit,
    val onGone: () -> Unit,
)

/**
 * 百川授权浮层的透明中转页（D10-3762 (1)、D10-3763 (2) 乙）。只在启用了 SDK 的 staging 编译，只在 `app/src/baichuanSdk` 的覆盖清单里
 * 声明：不导出、没有 intent-filter，入站面不变（CSB-09）。
 *
 * 为什么要它：TopAuth.showAuthDialog 的第一个参数是 `android.app.Activity`（不收 ContextThemeWrapper），浮层用 AppCompat 的
 * AlertDialog 建，要求宿主主题带 AppCompat 属性；MainActivity 的 Theme.Couli 是平台 Material 主题，不改它。所以浮层改挂在这个中转页上：
 * - 主题：清单里用 Theme.Couli.AuthOverlay（透明、不占动画，浅色基底、不许系统强制深色），[onCreate] 里只给本页自己的主题补 AppCompat 属性
 *   （`applyStyle(…, force = false)`：清单主题已有的属性一项不覆盖，所以两边必须同是浅色，弹窗的文字色才配得上底色）；系统栏照 MainActivity 一样 enableEdgeToEdge，透明盖在凑狸页面上，看不出多了一页；
 * - 时序照 [AuthOverlayTimeline]（纯逻辑，debug 单测覆盖）：本页窗口第一次拿到焦点才调起浮层 → 浮层盖上、本页失焦 → 浮层消失（取消、授权后
 *   SDK 自己关）、本页焦点回来 → 立刻 finish；SDK 回调到了也 finish（浮层还在也一起收掉）。系统重建本页（拿不回原来的浮层）或没有请求时直接 finish；
 * - 看门狗（D10-3889 F9；评审 r2 N1）：[launch] 发起启动时就挂（[AuthOverlayHandoff]），不等本页 onCreate：应用在后台时系统会静默拦掉这次
 *   启动，本页根本建不起来，到时由 companion 丢掉请求、回报「本端没调起」；本页取走了请求的，到时照时序表判，浮层没盖上来就回报并 finish；
 * - 许可作废（D10-3946 Z1，共性第 31 条）：浮层还没弹出就进了后台（onStop，不含配置变化重建），或弹之前问发起页许可已不在（本页还没建起来就
 *   进了后台、10 秒内回来才建起来的，onStop 拦不到，靠这一问），都不弹，按许可作废交回并结束；浮层已弹出之后的 onStop 不动；
 * - 取消判定（D10-3717 Q1）不在这里做，但计时由这里开始（D10-3889 F1，修正 D10-3772 (i)）：本页决定结束（onPause 时已 finishing，评审 r2 N4：
 *   不等 onDestroy，系统要等凑狸页面主线程空闲才派发它）时经请求的 onGone 通知适配层「浮层已消失」，onDestroy 兜底，每次拉起只报一次。这时凑狸页面
 *   还在 onPause 里，适配层等它 onResume 再计时。不靠凑狸页面拿回窗口焦点：购买页的 AuthSheet 是独立的 Dialog 窗口，焦点回到它，主窗口拿不到。
 */
internal class BaichuanAuthActivity : ComponentActivity() {
    private val timeline = AuthOverlayTimeline()

    /** 本页取走的那一次拉起（看门狗、「浮层已消失」只报一次都在它身上）。 */
    private var taken: AuthOverlayHandoff<AuthOverlayRequest>.Launch? = null
    private var request: AuthOverlayRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // 只补本页主题缺的 AppCompat 属性（force = false），透明、无标题等清单主题已有的属性不动
        theme.applyStyle(androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar, false)
        super.onCreate(savedInstanceState)
        // 系统栏底色由本窗口自己画，再走与 MainActivity 同一句 enableEdgeToEdge：系统栏透明、图标深浅一致
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        enableEdgeToEdge()
        // 看门狗在拉起时已挂上（N1）；取走请求时把「到时怎么办」交过去
        taken = if (savedInstanceState == null) handoff.take(onWatchdog = ::onWatchdog) else null
        request = taken?.request
        if (request == null) finish()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val pending = request ?: return
        when (timeline.onFocus(hasFocus)) {
            AuthOverlayTimeline.Step.SHOW -> showOverlay(pending)
            AuthOverlayTimeline.Step.FINISH -> finish()
            else -> Unit
        }
    }

    override fun onPause() {
        super.onPause()
        // N4：决定结束的这一刻就报「浮层已消失」（浮层消失、SDK 回调、看门狗、调起抛异常都是 finish），不等 onDestroy
        if (isFinishing) taken?.overlayGone()
    }

    override fun onStop() {
        super.onStop()
        val pending = request ?: return
        // 配置变化重建照现状（onDestroy 兜底），不当成进后台
        if (!isChangingConfigurations && timeline.onStop() == AuthOverlayTimeline.Step.REVOKED) revoked(pending)
    }

    override fun onDestroy() {
        // F1 兜底：没经过 finishing 的 onPause 就结束的（配置变化重建等）在这里报；同一次拉起已报过的不再报
        taken?.overlayGone()
        taken?.release()
        taken = null
        request = null
        super.onDestroy()
    }

    private fun showOverlay(pending: AuthOverlayRequest) {
        if (timeline.beforeShow(pending.permitted()) == AuthOverlayTimeline.Step.REVOKED) return revoked(pending)
        runCatching { pending.show(this) }.onFailure { error ->
            timeline.onShowFailed()
            pending.onShowFailed(error)
            finish()
        }
    }

    /** Z1：浮层没弹就作废。当场报「浮层已消失」、摘看门狗（onDestroy 的兜底不再重复，晚到也不会碰下一次授权），再结束本页。 */
    private fun revoked(pending: AuthOverlayRequest) {
        pending.onNotPermitted()
        taken?.overlayGone()
        taken?.release()
        finish()
    }

    private fun onWatchdog() {
        val pending = request ?: return
        if (timeline.onWatchdog() == AuthOverlayTimeline.Step.GIVE_UP) {
            pending.onNotLaunched()
            finish()
        }
    }

    companion object {
        private val handler = Handler(Looper.getMainLooper())

        /** 等中转页取走的请求与它的看门狗（适配层保证同一时刻至多一次授权在进行；只在主线程用）。 */
        private val handoff =
            AuthOverlayHandoff<AuthOverlayRequest>(
                postDelayed = { delayMillis, action ->
                    val watchdog = Runnable { action() }
                    handler.postDelayed(watchdog, delayMillis)
                    val cancel: () -> Unit = { handler.removeCallbacks(watchdog) }
                    cancel
                },
                notLaunched = { it.onNotLaunched() },
                gone = { it.onGone() },
            )

        /**
         * 从凑狸页面 [host] 拉起中转页：先登记请求、挂看门狗（N1：从这一刻起计时，本页没建起来也能收掉这次授权），再 startActivity；拉不起来
         * （抛异常）就丢掉请求、摘看门狗，原样抛给适配层按 Failed 处理。
         */
        internal fun launch(
            host: Activity,
            request: AuthOverlayRequest,
        ) {
            handoff.launch(request)
            val intent = Intent(host, BaichuanAuthActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            val started = runCatching { host.startActivity(intent) }
            if (started.isFailure) handoff.abort(request)
            started.getOrThrow()
        }
    }
}
