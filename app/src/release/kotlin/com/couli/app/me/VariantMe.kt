package com.couli.app.me

import android.content.Context
import com.couli.core.push.NoPushTokenSource
import com.couli.core.push.PushTokenSource
import com.couli.feature.me.NicknameBackend
import com.couli.feature.me.NotifyBackend

/** Release：改昵称走真实接口（契约 updateMe 经 ApiClient）；没有本机假数据。 */
@Suppress("UnusedParameter") // 与 debug / staging 源码集同一签名
internal fun variantNicknameBackend(
    context: Context,
    real: NicknameBackend,
): NicknameBackend = real

/** Release：通知设置走真实接口（契约 getNotificationSettings / updateNotificationSettings 经 ApiClient）；没有本机假数据。 */
@Suppress("UnusedParameter") // 与 debug / staging 源码集同一签名
internal fun variantNotifyBackend(
    context: Context,
    real: NotifyBackend,
): NotifyBackend = real

/** Release：推送 SDK 与凭据未就绪（G17）：恒为无令牌，不初始化任何推送 SDK、不上报。TODO(N-33) */
@Suppress("UnusedParameter")
internal fun variantPushTokenSource(context: Context): PushTokenSource = NoPushTokenSource()

/** Release：没有覆盖（微信已装检测一律按生成物，现为 unknown）。 */
@Suppress("UnusedParameter", "FunctionOnlyReturningConstant")
internal fun variantWechatInstalled(context: Context): String? = null

@Suppress("UnusedParameter", "FunctionOnlyReturningConstant")
internal fun variantOpenExternalFails(context: Context): Boolean = false

/** Release：没有覆盖（通知被拒时刻只来自 PermissionRequester 的记录）。 */
@Suppress("UnusedParameter", "FunctionOnlyReturningConstant")
internal fun variantPushDeniedAt(context: Context): Long? = null
