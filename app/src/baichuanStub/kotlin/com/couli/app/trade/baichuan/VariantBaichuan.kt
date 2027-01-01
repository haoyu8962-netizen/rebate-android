package com.couli.app.trade.baichuan

import android.content.Context
import com.couli.app.trade.AuthActivityHolder
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.UnavailableBaichuan

/**
 * 百川适配层（桩，TB-APP-AUTH-AND 计划 §4.4）：debug、release、没有注入 SDK 的 staging 都用它。签名与 `app/src/baichuanSdk` 的同名函数逐字
 * 相同；返回不可用实现：初始化一律失败，sdk 步骤跳过、按 fallbacks 继续，sdk_token 不可用（客户端自动走 web_code）。不监听 Activity 的焦点。
 */
@Suppress("UnusedParameter") // 与 SDK 版同一签名；桩用不到这些来源
internal fun variantBaichuanAdapter(
    context: Context,
    activity: AuthActivityHolder,
    currentUserId: () -> String?,
    onInitFailed: () -> Unit,
): BaichuanAdapter = UnavailableBaichuan()
