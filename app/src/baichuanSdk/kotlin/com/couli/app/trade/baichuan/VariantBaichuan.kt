package com.couli.app.trade.baichuan

import android.app.Application
import android.content.Context
import android.util.Log
import com.couli.app.trade.AuthActivityHolder
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.SdkBaichuanAdapter

/**
 * 百川适配层（SDK 版，TB-APP-AUTH-AND 计划 §4.3）：只在启用了 SDK 的 staging 编译（build-logic VendorSdk）。签名与 `app/src/baichuanStub` 的
 * 同名函数逐字相同。逻辑全在 core:tradejump 的 SdkBaichuanAdapter（debug 单测覆盖），这里只装上 SDK 绑定 [AlibcSdkPort]、前台 Activity、
 * 「浮层已消失」与 onPause / onResume、诊断日志（标签 TBAPPAUTH，只收事件、长度与格式，不收令牌与 msg 原文）。
 */
internal fun variantBaichuanAdapter(
    context: Context,
    activity: AuthActivityHolder,
    currentUserId: () -> String?,
    onInitFailed: () -> Unit,
): BaichuanAdapter {
    val diagnostics: (String) -> Unit = { line -> Log.i(TAG, line) }
    val adapter =
        SdkBaichuanAdapter(
            port = AlibcSdkPort(context.applicationContext as Application, diagnostics, onOverlayGone = activity::overlayGone),
            activity = activity::current,
            currentUserId = currentUserId,
            onInitFailed = onInitFailed,
            diagnostics = diagnostics,
        )
    // 取消判定（D10-3717 Q1；D10-3889 F1 修正 D10-3772 (i)）：透明中转页 BaichuanAuthActivity 结束（浮层已消失）时经 AuthActivityHolder
    // 开始计时，MainActivity 进 onPause 停表、onResume 重新计时；不看窗口焦点（购买页 AuthSheet 的 Dialog 窗口会拿走焦点）
    activity.listen(
        onOverlayGone = adapter::onOverlayGone,
        onPaused = adapter::onActivityPaused,
        onResumed = adapter::onActivityResumed,
    )
    return adapter
}

/** 诊断日志标签（计划 §4.3、§8.2：`adb logcat -s TBAPPAUTH`）；只在本目录出现。 */
private const val TAG = "TBAPPAUTH"
