package com.couli.app

import android.app.Application
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.ShareIntake
import com.couli.app.clipboard.ShareIntakeProvider
import com.couli.app.inbound.WebCodeCallbackSinkProvider
import com.couli.app.trade.AppTrade
import com.couli.app.trade.WebCodeInboundDispatcher
import com.couli.feature.trade.WebCodeCallbackSink
import com.couli.feature.trade.WebCodeInbox
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import javax.inject.Provider

/** Application。第三方 SDK 不在这里初始化，只经 PrivacyGate.onConsented()（03 §4.1）。启动顺序见 [AppStartup]；只在主进程跑（[isMainProcess]）。 */
@HiltAndroidApp
class CouliApplication :
    Application(),
    ShareIntakeProvider,
    WebCodeCallbackSinkProvider {
    /**
     * 启动流程（[AppStartup]）：用 Provider，只在主进程、判断之后才构造（D10-3889 F8）。百川 SDK 的子进程也会走 [onCreate]，直接注入会在每个子进程
     * 里构造整张启动依赖图（环境闸门、配置、隐私、更新、Tracker），哪怕不调 onApplicationCreate。
     */
    @Inject
    lateinit var appStartup: Provider<AppStartup>

    /** 系统分享导入（FU-CLIP C6）：专用接收 Activity 经它把分享交给剪贴板模块（用到时才构造）。 */
    @Inject
    lateinit var clipboard: Provider<AppClipboard>

    override fun shareIntake(): ShareIntake = ShareIntake { mime, text -> clipboard.get().receiveShare(mime, text) }

    /** 淘宝 web_code 授权回跳（FU-AND-TB-WEBCODE-A）：入站中转 Activity 经它把回跳交给进程内收件箱（只在内存）。 */
    @Inject
    lateinit var webCodeInbox: Provider<WebCodeInbox>

    /** 下一轮主线程循环仍没人认领的回跳交给购买接线的 orphan 处理器（FU-AND-TB-WEBCODE-B，设计稿 §6.4；用到时才构造）。 */
    @Inject
    lateinit var trade: Provider<AppTrade>

    private val webCodeDispatcher: WebCodeCallbackSink by lazy {
        WebCodeInboundDispatcher(webCodeInbox.get(), orphans = { trade.get().onUnclaimedWebCode(it) })
    }

    override fun webCodeCallbackSink(): WebCodeCallbackSink = webCodeDispatcher

    override fun onCreate() {
        super.onCreate()
        // 百川 SDK 的子进程（:channel、:wml1 等）也会跑到这里：只有主进程才跑启动（TB-APP-AUTH-AND 计划 §4.5、R10）
        if (!isMainProcess(currentProcessName(), packageName)) return
        val startup = appStartup.get()
        startup.onApplicationCreate()
    }
}
