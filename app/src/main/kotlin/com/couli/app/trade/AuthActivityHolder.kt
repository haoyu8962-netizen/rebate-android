package com.couli.app.trade

import android.app.Activity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference

/**
 * 百川 sdk_token 授权的前台 Activity 来源（TB-APP-AUTH-AND 计划 §4.5）：MainActivity 在 onCreate / onDestroy 时 [attach] / [detach]（紧挨着
 * CustomTabAuthBrowserLauncher 的挂上 / 摘下），只持弱引用；不复用 CustomTabAuthBrowserLauncher 的私有字段。
 *
 * 取消判定（D10-3717 Q1）要的三个事件经它转给 [listen] 接上的一方（SDK 版 variantBaichuanAdapter 接到 SdkBaichuanAdapter；桩版不接，什么都不发生）：
 * - [overlayGone]：透明中转页 BaichuanAuthActivity 结束（浮层已消失）时由中转页调，开始计时（D10-3889 F1，修正 D10-3772 (i)）。不再听窗口焦点：
 *   购买页的 AuthSheet 是 M3 ModalBottomSheet，独立的 Dialog 窗口，中转页结束后焦点回到它，主窗口拿不到；
 * - ON_PAUSE / ON_RESUME：走挂着的 Activity 的 Lifecycle（不受 Dialog 窗口影响），跳淘宝、登录页时停表，回来重新计时；拉起请求到达时没有前台
 *   Activity 的，也等这里的 ON_RESUME 再拉起（D10-3917）。
 * Lifecycle 监听挂在 Activity 自己身上，随它销毁；只转当前挂着的那个 Activity 的事件。主线程使用。
 */
class AuthActivityHolder {
    @Volatile
    private var host: WeakReference<Activity>? = null

    @Volatile
    private var goneListener: (() -> Unit)? = null

    @Volatile
    private var pauseListener: (() -> Unit)? = null

    @Volatile
    private var resumeListener: (() -> Unit)? = null

    fun attach(activity: Activity) {
        host = WeakReference(activity)
        (activity as? LifecycleOwner)?.lifecycle?.addObserver(
            LifecycleEventObserver { _, event ->
                if (isCurrent(activity)) {
                    when (event) {
                        Lifecycle.Event.ON_PAUSE -> pauseListener?.invoke()
                        Lifecycle.Event.ON_RESUME -> resumeListener?.invoke()
                        else -> Unit
                    }
                }
            },
        )
    }

    fun detach(activity: Activity) {
        if (isCurrent(activity)) host = null
    }

    /**
     * 此刻可用的前台 Activity：没挂、已 finishing 或已销毁、Lifecycle 不到 RESUMED（进了后台、锁屏，或不是 LifecycleOwner 看不出来）都为 null。
     * 评审 r2 N1：换人先 logout 的那几秒里用户按 Home 或锁屏，logout 回来时这里给 null，适配层就不拉起中转页（后台启动会被系统静默拦掉，
     * 或者把凑狸拉回前台）；适配层一次性等下一次 onResume（至多 2 秒，D10-3917），没等到按本端没调起（NotLaunched）结束、放开单飞。
     */
    fun current(): Activity? = host?.get()?.takeUnless { it.isFinishing || it.isDestroyed || !it.atLeastResumed() }

    /** 授权浮层已消失（透明中转页结束时调，主线程）：转给 [listen] 接上的一方开始取消判定的计时。 */
    fun overlayGone() {
        goneListener?.invoke()
    }

    /** 接上「浮层已消失」与 onPause / onResume 的监听（进程里一份，后接的覆盖先接的）。 */
    fun listen(
        onOverlayGone: () -> Unit,
        onPaused: () -> Unit,
        onResumed: () -> Unit,
    ) {
        goneListener = onOverlayGone
        pauseListener = onPaused
        resumeListener = onResumed
    }

    private fun isCurrent(activity: Activity): Boolean = host?.get() === activity

    private fun Activity.atLeastResumed(): Boolean =
        (this as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
}
