package com.couli.app.trade.baichuan

import android.app.Activity
import android.app.Application
import com.alibaba.alibclogin.AlibcLogin
import com.alibaba.alibcprotocol.callback.AlibcLoginCallback
import com.alibaba.alibcprotocol.callback.AlibcTradeCallback
import com.alibaba.alibcprotocol.param.AlibcBizParams
import com.alibaba.alibcprotocol.param.AlibcDegradeType
import com.alibaba.alibcprotocol.param.AlibcShowParams
import com.alibaba.alibcprotocol.param.AlibcTaokeParams
import com.alibaba.alibcprotocol.param.OpenType
import com.baichuan.nb_trade.AlibcTrade
import com.baichuan.nb_trade.callback.AlibcTradeInitCallback
import com.baichuan.nb_trade.core.AlibcTradeSDK
import com.couli.app.R
import com.couli.core.tradejump.BaichuanOpenTarget
import com.couli.core.tradejump.BaichuanSdkPort
import com.randy.alibcextend.auth.AuthCallback
import com.randy.alibcextend.auth.TopAuth

/**
 * 百川 Android 5.0.2.6 的 SDK 绑定（TB-APP-AUTH-AND 计划 §4.3；只用公开接口）。只做转接，不做判断：
 * 线程切换、超时判取消、换人先 logout、令牌映射都在 core:tradejump 的 SdkBaichuanAdapter。授权和登出由适配层包着异常，回调可能在任意线程，
 * 原样交回；初始化自己接住异常、同步交回结果（见 [init]）。
 *
 * - 授权浮层挂在透明中转页 [BaichuanAuthActivity] 上（D10-3762 (1)、D10-3763 (2) 乙）：[showAuth] 只拉起中转页，浮层由中转页拿到焦点后调起，
 *   调起时的异常由中转页接住、按 [CODE_OVERLAY_FAILED] 交回；中转页看门狗到时（浮层没盖上来）按 [BaichuanSdkPort.CODE_NOT_LAUNCHED] 交回
 *   （D10-3889 F9，适配层按本端没调起处理）；浮层弹出之前许可已作废按 [BaichuanSdkPort.CODE_NOT_PERMITTED] 交回（D10-3946 Z1）；
 *   中转页结束时调 [onOverlayGone]（AuthActivityHolder.overlayGone，F1：开始取消判定的计时）；
 *   SDK 回调到了先收掉中转页再交回；
 * - 初始化只在 [init] 里这一处（D10-3717 Q2 甲：源码规则对这个文件单独放行，提交 4 加；接线测试证明只从隐私同意后的「联盟」步骤可达）；
 *   写法由 app 单测 BaichuanSdkEntryGuardTest 钉住（策略只能是 BEFORE_CALL_API，本源码集只许用点名的百川符号，D10-3799）；
 * - 打开淘宝（[open]）只拉起淘宝 App：不用 SDK 自带的网页容器和小程序容器（jsengine 已从包里排除），打不开时由执行器走服务端给的下一步；
 * - 授权浮层的应用名写「凑狸」（D10-3717 Q10：用户授权的是凑狸联盟应用，不写 staging 的「凑狸测试」；与 brand.config.json 的 identity.name
 *   一致，不进 texts 契约），图标先用 ic_launcher（SDK 画不了再换 PNG，实验定）；
 * - 不记任何日志里的令牌、msg 原文和 logout 回调带回的账号信息。
 */
internal class AlibcSdkPort(
    private val application: Application,
    private val diagnostics: (String) -> Unit,
    /** 中转页结束（浮层已消失）：交给 AuthActivityHolder.overlayGone，由它转给适配层开始取消判定的计时（D10-3889 F1）。 */
    private val onOverlayGone: () -> Unit,
) : BaichuanSdkPort {
    /**
     * 初始化用 BEFORE_CALL_API（D10-3805）：调用没抛异常就**同步**回报成功，抛了就同步回报失败（[CODE_INIT_THREW]），不等 SDK 回调——
     * 这个策略下 SDK 不保证回调，等它的话适配层会一直停在「初始化中」。授权和登出不需要先完整初始化。
     *
     * 不换别的策略。小程序容器关掉（[INIT_TRIVER_KEY]）：它要用到的组件已从带 SDK 的 staging 包里排除（D10-3793 / D10-3799），而第一次打开淘宝
     * 会触发完整初始化，不关就会去装它。官方文档没写这个参数，来源是 5.0.2.6 的 AlibcTRiverContainer.initContainer（真机核过），升级 SDK 要重核。
     *
     * 传给 SDK 的回调只记一行诊断，来了也不再交回（结果已经同步给过）。适配层「异步初始化、失败最多重试 1 次」的逻辑不变：
     * 回报经它自己的主线程投递生效，重试时再调一次本方法。
     */
    override fun init(
        onSuccess: () -> Unit,
        onFailure: (code: Int, msg: String?) -> Unit,
    ) {
        val threw =
            runCatching {
                AlibcTradeSDK.init(
                    application,
                    hashMapOf<String, Any>(INIT_TIMEOUT_KEY to INIT_TIMEOUT_MILLIS, INIT_TRIVER_KEY to false),
                    object : AlibcTradeInitCallback {
                        override fun onSuccess() = diagnostics("init sdk callback success ignored")

                        override fun onFailure(
                            code: Int,
                            msg: String?,
                        ) = diagnostics("init sdk callback failure code=$code ignored")
                    },
                    AlibcTradeSDK.InitStrategy.BEFORE_CALL_API,
                )
            }.exceptionOrNull()
        if (threw == null) {
            onSuccess()
        } else {
            // 只记异常类名（x86 模拟器上可能因为缺 so 抛 Error），不记异常消息
            diagnostics("init threw=${threw.javaClass.simpleName}")
            onFailure(CODE_INIT_THREW, null)
        }
    }

    override fun showAuth(
        activity: Any,
        appKey: String,
        onSuccess: (token: String, expire: String?) -> Unit,
        onError: (code: Int, msg: String?) -> Unit,
    ) = showAuth(activity, appKey, permitted = { true }, onSuccess = onSuccess, onError = onError)

    override fun showAuth(
        activity: Any,
        appKey: String,
        permitted: () -> Boolean,
        onSuccess: (token: String, expire: String?) -> Unit,
        onError: (code: Int, msg: String?) -> Unit,
    ) {
        val host = activity as? Activity
        if (host == null) {
            // 本端原因，不算 SDK 报错（D10-3889 F6）
            diagnostics("auth not an activity: not launched")
            onError(BaichuanSdkPort.CODE_NOT_LAUNCHED, null)
            return
        }
        // 浮层挂在透明中转页上（D10-3763 (2) 乙：TopAuth 只收 Activity，宿主主题要有 AppCompat 属性，MainActivity 不改）
        BaichuanAuthActivity.launch(
            host,
            AuthOverlayRequest(
                show = { trampoline -> showDialog(trampoline, appKey, authCallback(trampoline, onSuccess, onError)) },
                permitted = permitted,
                onShowFailed = { error ->
                    diagnostics("auth overlay threw=${error.javaClass.simpleName}")
                    onError(CODE_OVERLAY_FAILED, null)
                },
                onNotPermitted = {
                    diagnostics("auth overlay not shown: permit revoked")
                    onError(BaichuanSdkPort.CODE_NOT_PERMITTED, null)
                },
                onNotLaunched = {
                    diagnostics("auth overlay watchdog: not shown, not launched")
                    onError(BaichuanSdkPort.CODE_NOT_LAUNCHED, null)
                },
                onGone = onOverlayGone,
            ),
        )
    }

    /** 在中转页 [trampoline] 上调起 TopAuth 浮层（中转页的主题已补齐 AppCompat 属性）。 */
    private fun showDialog(
        trampoline: Activity,
        appKey: String,
        callback: AuthCallback,
    ) {
        TopAuth.showAuthDialog(trampoline, R.mipmap.ic_launcher, AUTH_APP_NAME, appKey, callback)
    }

    /** SDK 的回调：先收掉中转页（浮层还在就一起收掉），再原样交回适配层。 */
    private fun authCallback(
        trampoline: Activity,
        succeeded: (token: String, expire: String?) -> Unit,
        failed: (code: Int, msg: String?) -> Unit,
    ): AuthCallback =
        object : AuthCallback {
            override fun onSuccess(
                accessToken: String?,
                expireTime: String?,
            ) {
                trampoline.finishOnMain()
                if (accessToken.isNullOrEmpty()) failed(CODE_EMPTY_TOKEN, null) else succeeded(accessToken, expireTime)
            }

            override fun onError(
                code: String?,
                msg: String?,
            ) {
                trampoline.finishOnMain()
                // SDK 的错误码是字符串：数字码原样交回；不是数字的只记清洗后的码（不含 msg），交回 CODE_NOT_NUMERIC
                val numeric = code?.trim()?.toIntOrNull()
                if (numeric == null) diagnostics("auth onError raw_code=${safeCode(code)}")
                failed(numeric ?: CODE_NOT_NUMERIC, msg)
            }
        }

    /**
     * 只拉起淘宝 App（OpenType.Native + 不降级）。没装淘宝的先自己判掉：SDK 在不降级时拉不起来不回调。
     * - 链接：不传推广位（SDK 不支持二次转链，BR-ATTR-27 淘宝行）；
     * - 商品编号：官方 Demo 的详情套件，pid、relationId 原样交给 SDK 转链；套件没在百川后台开通时 SDK 回 2000。
     */
    override fun open(
        activity: Any,
        target: BaichuanOpenTarget,
        onSuccess: (code: Int) -> Unit,
        onFailure: (code: Int) -> Unit,
    ) {
        val host = activity as? Activity ?: return onFailure(BaichuanSdkPort.CODE_NOT_LAUNCHED)
        if (application.packageManager.getLaunchIntentForPackage(TAOBAO_PACKAGE) == null) return onFailure(CODE_NOT_INSTALLED)
        val succeeded = onSuccess
        val failed = onFailure
        val callback =
            object : AlibcTradeCallback {
                override fun onSuccess(
                    code: Int,
                    data: Any?,
                ) = succeeded(code)

                override fun onFailure(
                    code: Int,
                    msg: String?,
                ) = failed(code)
            }
        val show =
            AlibcShowParams().apply {
                openType = OpenType.Native
                degradeType = AlibcDegradeType.NONE
            }
        when (target) {
            is BaichuanOpenTarget.Url -> {
                AlibcTrade.openByUrl(host, target.url, show, null, hashMapOf(), callback)
            }

            is BaichuanOpenTarget.Detail -> {
                val item = AlibcBizParams().apply { id = target.itemId }
                val taoke = AlibcTaokeParams(target.pid).apply { relationId = target.relationId }
                AlibcTrade.openByCode(host, DETAIL_SUITE, item, show, taoke, hashMapOf(), callback)
            }
        }
    }

    override fun logout(onDone: (succeeded: Boolean) -> Unit) {
        val done = onDone
        AlibcLogin.getInstance().logout(
            object : AlibcLoginCallback {
                // 回调带回的两个参数是账号信息，不读、不记
                override fun onSuccess(
                    first: String?,
                    second: String?,
                ) = done(true)

                override fun onFailure(
                    code: Int,
                    msg: String?,
                ) {
                    diagnostics("logout failure code=$code")
                    done(false)
                }
            },
        )
    }

    /** 只留字母、数字和 `_-.`，最多 32 个字符。 */
    private fun safeCode(code: String?): String =
        code
            ?.take(MAX_CODE_LENGTH)
            ?.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
            ?: "null"

    /** 回调可能在任意线程：切到主线程收掉中转页（已经在结束的不再收）。 */
    private fun Activity.finishOnMain() = runOnUiThread { if (!isFinishing) finish() }

    private companion object {
        /** 授权浮层上的应用名（D10-3717 Q10）。 */
        const val AUTH_APP_NAME = "凑狸"

        /** 初始化参数（计划 §4.3、plan B2）。 */
        const val INIT_TIMEOUT_KEY = "timeout"
        const val INIT_TIMEOUT_MILLIS = 5000
        const val INIT_TRIVER_KEY = "initTriver"

        /** 淘宝 App 的包名：只用来查装没装（查得到要在本源码集的清单里声明 queries）。 */
        const val TAOBAO_PACKAGE = "com.taobao.taobao"

        /** 百川「商品详情」套件（官方旗舰版 Demo 5.0.2.5 的写法）。 */
        const val DETAIL_SUITE = "suite://bc.suite.basic/bc.template.detail"

        /** 绑定层自己判出来的错误（不与 SDK 的数字码冲突的负数；-106 / -107 是 BaichuanSdkPort 的 CODE_NOT_LAUNCHED / CODE_NOT_PERMITTED）。 */
        const val CODE_EMPTY_TOKEN = -102
        const val CODE_NOT_NUMERIC = -103
        const val CODE_OVERLAY_FAILED = -104
        const val CODE_INIT_THREW = -105
        const val CODE_NOT_INSTALLED = -108
        const val MAX_CODE_LENGTH = 32
    }
}
