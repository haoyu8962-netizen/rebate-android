package com.couli.app.clientcore

import android.util.Log
import com.couli.app.BuildConfig
import com.couli.core.bridge.BridgeOriginsVerdict
import com.couli.core.bridge.BridgeOriginsVerifier
import com.couli.core.bridge.ConfigSignKeys
import com.couli.core.clientcore.BridgeOriginsLastGood
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clientcore.DeliveredTexts
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TextDictionary
import com.couli.core.router.PrivacyState
import com.couli.core.router.UpdateCheck
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.JsonObject

/**
 * 配置的启动接线（03 §4.1 F、§4.3）：环境闸门就绪后冷启动一次（读 LKG → 后台拉 /v1/config，基本模式也拉：getConfig 在白名单内）；
 * 回前台带 If-None-Match 再拉。环境闸门阻断时不拉（闸门【重试】成功后由 MainActivity 补冷启动）。
 * 文字字典（[dictionary]，BR-TEXT-12）：配置每被确认一次，按其中的 dict_version 对一次。
 * 没有可用的配置（第一次打开没网、存着的过期了）时不能购买，所以不等下次回前台：隔一会儿再拉，间隔逐次加倍，拉到为止（[ConfigRetry]）。
 */
class AppConfig(
    val store: ConfigStore,
    private val dictionary: TextDictionary?,
    private val environmentSettled: () -> Boolean,
    /** 过多少毫秒在主线程执行一次；缺省不重试。 */
    retryLater: (delayMillis: Long, task: () -> Unit) -> Unit = { _, _ -> },
) {
    /** 不接文字字典。 */
    constructor(store: ConfigStore, environmentSettled: () -> Boolean) : this(store, null, environmentSettled)

    private val started = AtomicBoolean(false)

    private val retry = ConfigRetry(store, environmentSettled, retryLater)

    /** 后台下发的文字：配置的 texts 在前，字典在后。取字时现查，拿到新字不刷新已经显示的页面。 */
    val deliveredTexts = DeliveredTexts({ store.deliveredTexts }, { dictionary?.texts.orEmpty() })

    init {
        store.subscribe { if (started.get()) retry.startIfNeeded() }
        if (dictionary != null) store.subscribe(::syncDictionary)
    }

    /** 按生效配置的 dict_version 对字典；刚同意隐私政策时也要补一次（同意之前不请求 /v1/dict）。 */
    fun syncDictionary() {
        if (environmentSettled()) dictionary?.sync(store.dictVersion)
    }

    /** 切换环境：删掉旧环境的字典与在途结果；删不掉时抛给清理入口重试。 */
    fun clearDictionary() {
        dictionary?.clear()
    }

    /** 只读回上次成功的配置、不联网（Application.onCreate，隐私冷启动之前）：协议版本先比完，拉取再出发。 */
    fun loadLocalIfReady() {
        if (environmentSettled() && !started.get()) {
            dictionary?.loadLocal()
            store.loadLocal()
        }
    }

    /** 冷启动（Application.onCreate、闸门【重试】成功后各调一次；只生效一次）。 */
    fun startIfReady() {
        if (environmentSettled() && started.compareAndSet(false, true)) coldStart()
    }

    private fun coldStart() {
        dictionary?.loadLocal()
        retry.startWith(store::onColdStart)
    }

    /**
     * 运行中切换环境、新环境已提交（APP-03b R1-05）：旧环境的 LKG 已由清理删除，这里按冷启动重新读（包内配置）并在新环境拉取。
     * 环境闸门未打开时不拉（之后由 [startIfReady] / [onForeground] 补）。
     */
    fun onEnvironmentSwitched() {
        if (!environmentSettled()) {
            started.set(false)
            return
        }
        started.set(true)
        coldStart()
    }

    /** 回前台（MainActivity.onStart，冷启动那次除外）。 */
    fun onForeground() {
        retry.resume()
        if (!environmentSettled()) return
        if (started.compareAndSet(false, true)) coldStart() else retry.startWith(store::onForeground)
    }

    /** 进后台（MainActivity.onStop，旋转等重建除外）：停掉自动重拉，回前台会重新拉、重新起一轮。 */
    fun onBackground() = retry.stop()

    companion object {
        /** 本应用的 app_id（X-App-Id 与 bridge_origins payload.app_id 同源；TODO(N-19) 契约未登记取值，先用占位 couli）。 */
        const val APP_ID: String = "couli"

        /**
         * 随包的配置签名公钥表（N-22，D10-2539）：构建配置 BuildConfig.CONFIG_SIGN_KEYS（app/build.gradle.kts）经 [ConfigSignKeys.parse]。
         * debug / staging 内置 staging 钥；release 只有生产钥（目前为空 → 生产可信白名单为空，WebPage 不开）。
         */
        val bundledSignKeys: ConfigSignKeys by lazy { ConfigSignKeys.parse(BuildConfig.CONFIG_SIGN_KEYS) }

        /**
         * ConfigStore 的 bridge_origins 验签闭包（N-22）：每次调用现取 [environmentId]（切换环境后用新环境），用 [keys] 与 [appId] 经
         * BridgeOriginsVerifier.verify(config = …) 判定；通过返回白名单，不通过返回 null 并记一条 warn（reason + kid + env，同一版只记一次）。
         * 测试注入测试钥时传 [keys]。
         */
        fun bridgeOriginsVerifier(
            environmentId: () -> String,
            keys: ConfigSignKeys = bundledSignKeys,
            appId: String = APP_ID,
        ): (config: JsonObject, lastGoodVersion: Long?) -> BridgeOriginsLastGood? {
            val warnedFor = AtomicReference<String?>(null)
            return { config, lastGoodVersion ->
                val env = environmentId()
                when (val verdict = BridgeOriginsVerifier.verify(config, appId, env, lastGoodVersion, keys)) {
                    is BridgeOriginsVerdict.Accepted -> {
                        BridgeOriginsLastGood(verdict.allowlist.version, verdict.allowlist.origins)
                    }

                    is BridgeOriginsVerdict.Rejected -> {
                        warnRejected(warnedFor, config, verdict.reason, env)
                        null
                    }
                }
            }
        }

        private const val BRIDGE_ORIGINS_TAG = "CouliConfig"
        private const val KID_LOG_MAX = 64
        private val KID_LOG_UNSAFE = Regex("[^A-Za-z0-9._-]")

        /**
         * 验签失败的系统日志：只写 reason、header.kid（未验签原值，只留 `A-Za-z0-9._-` 并截断）与运行环境 id，不写 jws 与 origins。
         * 同一版只记一次：按 (env, reason, 这份 bridge_origins 原值) 去重，同一份坏文档每次 200 都来也只记一条；换了文档或环境再记。
         * Release 照写（与 AppWeb「invalid config key」、CtaKeyLog 同一出口）；纯 JVM 单测里 android.util.Log 不可用，静默跳过。
         */
        private fun warnRejected(
            warnedFor: AtomicReference<String?>,
            config: JsonObject,
            reason: String,
            env: String,
        ) {
            val key = env + "\n" + reason + "\n" + config["bridge_origins"]
            if (warnedFor.getAndSet(key) == key) return
            val kid = BridgeOriginsVerifier.headerKidIn(config)?.replace(KID_LOG_UNSAFE, "")?.take(KID_LOG_MAX) ?: "-"
            runCatching { Log.w(BRIDGE_ORIGINS_TAG, "bridge_origins rejected: reason=$reason kid=$kid env=$env") }
        }
    }
}

/**
 * 没有可用的配置时自动重拉：同一时刻只有一轮，间隔逐次加倍，拉到为止。冷启动、回前台各重新起一轮（旧的作废）；这一轮停了以后配置才过期的
 * （请求发出时还有效，结算时判出过期），由配置变化的通知再起一轮。进后台停掉。
 */
private class ConfigRetry(
    private val store: ConfigStore,
    private val environmentSettled: () -> Boolean,
    private val later: (delayMillis: Long, task: () -> Unit) -> Unit,
) {
    /** 下面三项都在这把锁里改；锁里只另读 [ConfigStore.expired]。 */
    private val lock = Any()
    private var round = 0

    /** 当前这一轮还没停。 */
    private var running = false
    private var inBackground = false

    /** 拉一次（[fetch]），并重新起一轮。 */
    fun startWith(fetch: () -> Unit) {
        val id =
            synchronized(lock) {
                running = true
                ++round
            }
        fetch()
        schedule(id, FIRST_DELAY_MILLIS)
    }

    /** 配置变了就看一眼：此刻不能用、又没有在跑的一轮，就起一轮。 */
    fun startIfNeeded() {
        val id =
            synchronized(lock) {
                if (running) return
                ++round
            }
        schedule(id, FIRST_DELAY_MILLIS)
    }

    fun stop() {
        synchronized(lock) {
            inBackground = true
            running = false
            round += 1
        }
    }

    fun resume() {
        synchronized(lock) { inBackground = false }
    }

    private fun schedule(
        id: Int,
        delayMillis: Long,
    ) {
        if (!goesOn(id)) return
        later(delayMillis) {
            if (goesOn(id)) {
                store.onForeground()
                schedule(id, minOf(delayMillis * 2, MAX_DELAY_MILLIS))
            }
        }
    }

    /** 第 [id] 轮还要不要接着拉；不用了就记下停了。 */
    private fun goesOn(id: Int): Boolean {
        val settled = environmentSettled()
        return synchronized(lock) {
            if (id != round) return false
            running = settled && !inBackground && store.expired
            running
        }
    }

    private companion object {
        const val FIRST_DELAY_MILLIS = 5_000L
        const val MAX_DELAY_MILLIS = 300_000L
    }
}

/**
 * 设备注册与 Tracker 用的隐私状态：已同意且撤回清理已完成才是 consented（BR-ID-11：同意前不读设备标识、不注册；基本模式与未同意不采集、不上报）。
 */
fun clientPrivacyRaw(
    conclusion: PrivacyState,
    cleanupPending: Boolean,
): String =
    when {
        conclusion == PrivacyState.CONSENTED && !cleanupPending -> PrivacyStateRaw.CONSENTED
        conclusion == PrivacyState.BASIC_MODE -> PrivacyStateRaw.BASIC_MODE
        else -> PrivacyStateRaw.NOT_DECIDED
    }

/** text_var_missing（BR-TEXT-12）：有一句文字因为缺变量没有显示。契约 events 还没有这个事件，先写系统日志（只写键与变量名）。 */
fun logMissingTextVariable(
    key: String,
    variable: String,
) {
    runCatching { Log.w("CouliTexts", "text_var_missing key=$key var=$variable") }
}

/** 强更检查有了结果才上报埋点（检查中、未知只入队，03 §4.7）；低于最低版本时不上报（上报接口同样受版本闸门约束）。 */
fun trackerCanUpload(update: UpdateCheck): Boolean = update == UpdateCheck.OK || update == UpdateCheck.BELOW_RECOMMENDED
