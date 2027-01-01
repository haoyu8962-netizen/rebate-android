package com.couli.app.share

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.service.chooser.ChooserResult
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.couli.app.clipboard.ShareReceiverActivity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext

/** 系统分享面板的结果。 */
enum class SharePanelResult {
    /** 用户选了一个应用。 */
    CHOSEN,

    /** 用户关掉了面板，没有选。 */
    DISMISSED,

    /** 面板没能弹出来。 */
    UNAVAILABLE,
}

/** 弹出系统分享面板，等到用户选了应用或关掉面板才返回；[notice] 不为 null 时另提示一次这句话。 */
fun interface SharePanel {
    suspend fun show(
        send: Intent,
        notice: String?,
    ): SharePanelResult
}

/**
 * 用系统选择器做的分享面板；[activity] 是此刻的主页面，没有或不在前台时弹不出来。
 *
 * 选了应用由系统回调告知（04 §9「结果字段的语义」）。系统不告知「关掉了」：回到页面后等 [SETTLE_MILLIS] 仍没有选择回调就算关掉。各版本面板里的
 * 「复制」等按钮不一定回调，那时同样按关掉算，不误报成功。每次弹出用自己的一次性回调，上一次迟到的不会算到下一次。
 */
class AndroidSharePanel(
    private val activity: () -> Activity?,
) : SharePanel {
    /** 最近一次还没结束的面板走到哪一步；只在主线程读写。 */
    private var latest: MutableStateFlow<Step>? = null

    override suspend fun show(
        send: Intent,
        notice: String?,
    ): SharePanelResult =
        withContext(Dispatchers.Main.immediate) {
            val host = activity()?.takeIf { it.isInFront() }
            // 上一个还没盖上来（页面仍算在前台）时再点：不叠第二个
            val opening = latest?.value == Step.OPENING
            if (host == null || opening) SharePanelResult.UNAVAILABLE else track { step -> open(host, send, notice, step) }
        }

    /** [block] 期间它是最近一次；怎么结束都放手，出错也不挡住以后的分享。 */
    private suspend fun track(block: suspend (MutableStateFlow<Step>) -> SharePanelResult): SharePanelResult {
        val step = MutableStateFlow(Step.OPENING)
        latest = step
        return try {
            block(step)
        } finally {
            if (latest === step) latest = null
        }
    }

    private suspend fun open(
        host: Activity,
        send: Intent,
        notice: String?,
        step: MutableStateFlow<Step>,
    ): SharePanelResult {
        val callback = ChosenCallback(host) { step.value = Step.CHOSEN }
        val watcher =
            HostWatcher(host.javaClass) { next ->
                // 已经回来、又开了下一个面板：之后盖上、回来的是下一个，不影响这一次的结算
                val replaced = step.value == Step.BACK && latest !== step
                if (step.value != Step.CHOSEN && !replaced) step.value = next
            }
        host.application.registerActivityLifecycleCallbacks(watcher)
        return try {
            val own = ComponentName(host, ShareReceiverActivity::class.java)
            host.startActivity(ShareIntents.chooser(send, AppShare.chooserTitle(), own, callback.sender))
            notice?.let { Toast.makeText(host, it, Toast.LENGTH_LONG).show() }
            step.result()
        } catch (_: ActivityNotFoundException) {
            SharePanelResult.UNAVAILABLE
        } catch (_: SecurityException) {
            SharePanelResult.UNAVAILABLE
        } finally {
            host.application.unregisterActivityLifecycleCallbacks(watcher)
            callback.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun MutableStateFlow<Step>.result(): SharePanelResult =
        transformLatest { step ->
            when (step) {
                // 系统悄悄拦下启动时没有任何回调：不能让网页一直等
                Step.OPENING -> {
                    delay(OPEN_MILLIS)
                    emit(SharePanelResult.UNAVAILABLE)
                }

                Step.COVERED -> {
                    Unit
                }

                Step.BACK -> {
                    delay(SETTLE_MILLIS)
                    emit(SharePanelResult.DISMISSED)
                }

                Step.CHOSEN -> {
                    emit(SharePanelResult.CHOSEN)
                }
            }
        }.first()

    private enum class Step {
        /** 已交给系统，面板还没盖上来。 */
        OPENING,

        /** 面板（或选中的应用）盖在页面上。 */
        COVERED,

        /** 回到了页面。 */
        BACK,
        CHOSEN,
    }

    /** 页面有没有被盖住；旋转重建后是同一类的新实例，也认。 */
    private class HostWatcher(
        private val host: Class<out Activity>,
        private val onStep: (Step) -> Unit,
    ) : Application.ActivityLifecycleCallbacks {
        override fun onActivityPaused(activity: Activity) {
            if (activity.javaClass == host) onStep(Step.COVERED)
        }

        override fun onActivityResumed(activity: Activity) {
            if (activity.javaClass == host) onStep(Step.BACK)
        }

        override fun onActivityCreated(
            activity: Activity,
            savedInstanceState: Bundle?,
        ) = Unit

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(
            activity: Activity,
            outState: Bundle,
        ) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    /** 这一次面板的「选了哪个应用」回调：只收本 App 自己登记的广播，用完即注销、作废。不读选中的是哪个应用。 */
    private class ChosenCallback(
        host: Activity,
        onChosen: () -> Unit,
    ) {
        private val context = host.applicationContext
        private val action = "${context.packageName}.SHARE_CHOSEN.${UUID.randomUUID()}"
        private val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    if (intent.isSelection()) onChosen()
                }
            }

        // 系统把选择结果填进这个 Intent，所以必须可变；它限定在本 App 包内
        private val pending =
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(action).setPackage(context.packageName),
                PendingIntent.FLAG_ONE_SHOT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
            )
        val sender get() = pending.intentSender

        init {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        fun close() {
            context.unregisterReceiver(receiver)
            pending.cancel()
        }

        /** 选中了一个应用；Android 15 起另有「复制」「编辑」等类型，不算分享给了谁。 */
        private fun Intent.isSelection(): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && hasExtra(Intent.EXTRA_CHOOSER_RESULT)) {
                selectedComponent()
            } else {
                hasExtra(Intent.EXTRA_CHOSEN_COMPONENT)
            }

        @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
        private fun Intent.selectedComponent(): Boolean =
            getParcelableExtra(Intent.EXTRA_CHOOSER_RESULT, ChooserResult::class.java)?.type ==
                ChooserResult.CHOOSER_RESULT_SELECTED_COMPONENT
    }

    private companion object {
        /** 选择回调可能比回到页面晚一点到。 */
        const val SETTLE_MILLIS = 1_000L

        const val OPEN_MILLIS = 10_000L

        /** 必须在前台（RESUMED）：这样启动之后的「暂停」才说明面板盖上来了，[OPEN_MILLIS] 的时限才可以取消。 */
        fun Activity.isInFront(): Boolean = !isFinishing && (this as? LifecycleOwner)?.lifecycle?.currentState == Lifecycle.State.RESUMED
    }
}
