package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanOpenResult
import com.couli.core.tradejump.BaichuanOpenTarget
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 外跳的系统能力（App 给 Android 实现；测试给替身）。只在用户点击触发的流程里调用（BR-ATTR-21：无点击不外跳）。
 */
interface JumpPorts {
    /**
     * 目标 App 安装状态（BR-ATTR-27 ①）："true" / "false" / "unknown"。只查 apps.json 声明的包名；apps.json 的 Android 包名为空
     * （candidate，未给值）时一律 unknown，检测失败也是 unknown，不能当 false（G05，TODO(N-28)）。
     */
    fun installed(platform: String): String

    /** scheme / universal_link 步骤：只拉起目标 App（不交给浏览器）。返回是否拉起。 */
    fun launchApp(
        type: String,
        value: String,
    ): Boolean

    /** h5 步骤：交系统浏览器（不进本 App 的两类容器，03 §4.5、AuthJumpStep；不借 App Links 拉起别的 App）。返回是否打开。 */
    fun openBrowser(url: String): Boolean

    /** 用户点了【复制淘口令】：复制口令（App 自己写入的内容记 hash，剪贴板识别不再提示，03 §4.6）。返回是否复制成功。 */
    fun copy(text: String): Boolean
}

/** link_jump 上报口（App 接 Tracker 本地队列，再由 ApiEventsSink 批量上报）：参数是 [LinkJumpEvents.build] 的一条业务字段。 */
fun interface LinkJumpSink {
    fun report(fields: JsonObject)
}

/** 这次外跳属于哪一次购买（open 响应的 attempt_id 与替换后的 link_id）。auth_jump 为 null（不上报 link_jump）。 */
data class PurchaseIdentity(
    val attemptId: String,
    val linkId: String,
)

/** 执行结果：[run] 的 final 外加 sdk 步骤初始化失败（[sdkUnavailable]）等。 */
data class JumpOutcome(
    val run: JumpRun,
    /** 执行过淘宝 sdk 步骤且初始化 / 拉起失败（没有后续步骤时提示 jump.taobao_sdk_unavailable，BR-ATTR-27 淘宝行）。 */
    val sdkUnavailable: Boolean = false,
    /** 走到了复制口令这一步：方案里的淘口令，等用户点了才复制。 */
    val tpwd: String? = null,
    /**
     * 方案已过 expire_at（或 expire_at 缺失、无法解析，保守按过期）：从这一步起不再执行、不上报（A-R1-12，契约 JumpPlan.expire_at）；
     * 调用方提示重新点购买取新方案。
     */
    val expired: Boolean = false,
    /** 续执行许可已作废（进入后台、被覆盖、离开、用户再点）：从这一步起不再执行、不上报（A-R1-03，03 §4.5）。 */
    val stopped: Boolean = false,
)

/**
 * 给用户点的淘口令（BR-ATTR-27 淘宝行）：点了【复制淘口令】才写剪贴板。只属于要到它的那一次登录（[account] + [login]），方案过期后不再用它。
 * 每一份有自己的 [id]（进程内不重复，列表上要到的带进详情还是同一份）：按钮给的是哪一份，点了就只复制哪一份。
 */
@Suppress("LongParameterList") // 口令、方案、归属与要到它的那次登录逐项给
class TpwdOffer internal constructor(
    internal val code: String,
    internal val plan: JsonObject,
    internal val identity: PurchaseIdentity,
    internal val platform: String,
    internal val installed: String,
    internal val account: String,
    internal val login: Long,
) {
    internal val id: Long = SEQ.incrementAndGet()

    /** 已经登记过外跳：同一份口令再点只再复制一次。 */
    internal var jumped = false

    private companion object {
        val SEQ = AtomicLong()
    }
}

/**
 * 跳转方案执行器（03 §4.5、BR-ATTR-27）：购买外跳与授权跳转（AuthJumpPlan）共用。按 [JumpPlanRunner.run] 的同一个循环执行，
 * 每一步结果都上报 link_jump（[identity] 为 null 即授权跳转，不上报）；sdk 步骤先让百川按「失败过就重试 1 次」初始化（BR-ATTR-27），
 * 仍不可用记 sdk_init_failed 并继续下一步。h5 步骤直接交给系统浏览器（去向在点购买之前就说明）；淘口令的步骤停下来等用户点（[copyTpwd]）。
 */
@Suppress("TooManyFunctions") // 执行、启动上报、有效期与各步骤
class TradeJumpExecutor(
    private val ports: JumpPorts,
    private val baichuan: BaichuanAdapter,
    private val sink: LinkJumpSink,
    private val elapsedMillis: () -> Long = System::currentTimeMillis,
    /** 墙上时钟（判 expire_at 用，A-R1-12）；测试注入。 */
    private val now: () -> Long = System::currentTimeMillis,
) {
    /**
     * 执行方案。每一步执行前（含 sdk 初始化这些等待之后）都复核：[allowed]（「允许开始下一步」：本次点击的续执行许可仍有效、
     * 页面在前台，购买外跳还要平台此刻仍可购买）与 expire_at（[now] 已到或无法判定即停；淘宝按商品编号打开的一步没有链接，不受它限制，
     * 契约 JumpPlan.expire_at）；不满足即停止，这一步与之后的步骤不执行、不上报。
     * 已执行步骤的上报只看 [reportable]（「允许上报已执行步骤」：尝试仍是当前的、没被取消；进入后台、平台此刻关闭都照常上报，APP-06b
     * 共性第 40 条），缺省与 [allowed] 相同。
     */
    @Suppress("LongParameterList", "CyclomaticComplexMethod", "LongMethod") // 方案、平台、安装状态、归属与许可逐项给
    suspend fun execute(
        plan: JsonObject,
        platform: String,
        installed: String,
        identity: PurchaseIdentity?,
        allowed: () -> Boolean = { true },
        reportable: () -> Boolean = allowed,
    ): JumpOutcome {
        var sdkFailed = false
        var tpwd: String? = null
        var expired = false
        var stopped = false
        val app = installed.toBooleanStrictOrNull()
        val expireAt = expireAtMillis(plan)

        fun halted(step: JsonObject): Boolean {
            if (expired || stopped) return true
            if (!allowed()) {
                stopped = true
            } else if (!opensByCode(step) && (expireAt == null || now() >= expireAt)) {
                expired = true
            }
            return stopped || expired
        }
        val run =
            JumpPlanRunner.run(JumpPlanRunner.steps(plan), app) { _, step ->
                if (halted(step)) return@run JumpTypes.FAILED
                val type = step.text("type").orEmpty()
                val value = step.text("value").orEmpty()
                if (offersTpwd(step, platform, identity)) {
                    tpwd = value
                    return@run JumpTypes.WAITS_FOR_TAP
                }
                val started = elapsedMillis()
                val result =
                    when (type) {
                        JumpTypes.SDK -> {
                            sdk(step).also {
                                if (it != JumpTypes.LAUNCHED) {
                                    sdkFailed = true
                                    // 等 SDK 回调期间许可已作废（进了后台、离开）：到此为止，不在后台走后备步骤，也不提示打不开
                                    if (!allowed()) stopped = true
                                }
                            }
                        }

                        JumpTypes.SCHEME, JumpTypes.UNIVERSAL_LINK -> {
                            if (value.isNotEmpty() && ports.launchApp(type, value)) JumpTypes.LAUNCHED else JumpTypes.FAILED
                        }

                        JumpTypes.H5 -> {
                            if (value.isNotEmpty() && ports.openBrowser(value)) JumpTypes.LAUNCHED else JumpTypes.FAILED
                        }

                        // 空口令、淘宝以外的口令，以及契约枚举以外的步骤：不执行（不臆造执行方式，G14），按失败继续
                        else -> {
                            JumpTypes.FAILED
                        }
                    }
                // 上报前再复核：尝试仍是当前的、没被取消（等待之后被取消的不上报；03 §4.5、共性第 40 条）
                if (identity != null && type in LAUNCH_TYPES && reportable()) {
                    val openBy = if (type == JumpTypes.SDK) (step["sdk"] as? JsonObject)?.text("open_by") else null
                    report(identity, platform, type, result, elapsedMillis() - started, installed, openBy)
                }
                result
            }
        return JumpOutcome(
            run,
            sdkUnavailable = sdkFailed,
            tpwd = tpwd,
            expired = expired,
            stopped = stopped,
        )
    }

    /** 方案第一步就是给用户点的淘口令：不外跳，不用先看下单须知（BR-ATTR-21 细则，D-20）。 */
    fun startsWithTpwd(
        plan: JsonObject,
        platform: String,
        identity: PurchaseIdentity,
    ): Boolean = JumpPlanRunner.steps(plan).firstOrNull()?.let { offersTpwd(it, platform, identity) } == true

    /** 购买方案里能给用户点的淘口令：只有淘宝有，空的不算。 */
    private fun offersTpwd(
        step: JsonObject,
        platform: String,
        identity: PurchaseIdentity?,
    ): Boolean = identity != null && platform == TAOBAO && step.text("type") == JumpTypes.COPY_TPWD && !step.text("value").isNullOrEmpty()

    /** 用户点了【复制淘口令】：写一次剪贴板并上报这一步，返回是否复制成功。 */
    fun copyTpwd(offer: TpwdOffer): Boolean {
        val started = elapsedMillis()
        val copied = ports.copy(offer.code)
        val result = if (copied) JumpTypes.COPIED else JumpTypes.FAILED
        report(offer.identity, offer.platform, JumpTypes.COPY_TPWD, result, elapsedMillis() - started, offer.installed, sdkOpenBy = null)
        return copied
    }

    /** 方案此刻是否已过期（expire_at 缺失、无法解析按已过期，保守不外跳）。 */
    fun expired(plan: JsonObject): Boolean = expireAtMillis(plan)?.let { now() >= it } ?: true

    private fun expireAtMillis(plan: JsonObject): Long? =
        plan.text("expire_at")?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }

    /** 百川初始化失败（同意隐私后的那次）：phase=startup 上报 sdk_init_failed（events.yaml link_jump，BR-ATTR-27 淘宝行）。 */
    fun reportStartupInitFailed() {
        LinkJumpEvents
            .build(
                attemptId = null,
                linkId = null,
                steps =
                    listOf(
                        JsonObject(
                            mapOf(
                                "phase" to JsonPrimitive(LinkJumpEvents.PHASE_STARTUP),
                                "union_platform" to JsonPrimitive(TAOBAO),
                                "step" to JsonPrimitive(JumpTypes.SDK),
                                "result" to JsonPrimitive(JumpTypes.SDK_INIT_FAILED),
                            ),
                        ),
                    ),
                isAuthJump = false,
            ).forEach(sink::report)
    }

    private suspend fun sdk(step: JsonObject): String {
        // 下一次执行 sdk 步骤之前重试初始化 1 次（BR-ATTR-27 淘宝行）；仍不可用就跳过、记 sdk_init_failed
        if (!baichuan.ready && !baichuan.retryInitIfFailed()) return JumpTypes.SDK_INIT_FAILED
        // 只按 sdk 对象执行；缺参数、不认识的写法不臆造（03 §4.5），按失败走下一步
        val target = (step["sdk"] as? JsonObject)?.let(::openTarget)
        return when (target?.let { baichuan.open(it) }) {
            BaichuanOpenResult.LAUNCHED -> JumpTypes.LAUNCHED
            BaichuanOpenResult.INIT_FAILED -> JumpTypes.SDK_INIT_FAILED
            BaichuanOpenResult.FAILED, null -> JumpTypes.FAILED
        }
    }

    /** 淘宝按商品编号打开的 sdk 步骤。 */
    private fun opensByCode(step: JsonObject): Boolean =
        step.text("type") == JumpTypes.SDK && (step["sdk"] as? JsonObject)?.text("open_by") == OPEN_BY_CODE

    /** 契约 BaichuanOpen → 交给百川的目标，字段原样（BR-ATTR-05）；按商品编号打开必须有合格的推广位，没有就不打开（订单会没有归属）。 */
    private fun openTarget(sdk: JsonObject): BaichuanOpenTarget? {
        fun JsonObject.filled(key: String) = text(key)?.takeIf { it.isNotEmpty() }
        if (sdk.text("provider") != "baichuan") return null
        return when (sdk.text("open_by")) {
            "url" -> {
                sdk.filled("url")?.let(BaichuanOpenTarget::Url)
            }

            OPEN_BY_CODE -> {
                val item = sdk.filled("item_id")?.takeIf { sdk.text("page") == "detail" }
                val taoke = sdk["taoke"] as? JsonObject
                val pid = taoke?.text("pid")?.takeIf(TAOBAO_PID::matches)
                if (item != null && pid != null) BaichuanOpenTarget.Detail(item, pid, taoke.filled("relation_id")) else null
            }

            else -> {
                null
            }
        }
    }

    @Suppress("LongParameterList") // link_jump 的字段逐项
    private fun report(
        identity: PurchaseIdentity,
        platform: String,
        type: String,
        result: String,
        duration: Long,
        installed: String,
        sdkOpenBy: String?,
    ) {
        val step =
            JsonObject(
                listOfNotNull(
                    "phase" to JsonPrimitive(LinkJumpEvents.PHASE_PURCHASE),
                    "union_platform" to JsonPrimitive(platform),
                    "step" to JsonPrimitive(type),
                    "result" to JsonPrimitive(result),
                    "duration_ms" to JsonPrimitive(duration.coerceAtLeast(0L)),
                    "installed" to JsonPrimitive(installed),
                    // open 响应 JumpStep.sdk.open_by 的原值；淘宝购买的 sdk 步骤缺它，服务端整条丢弃
                    sdkOpenBy?.let { "sdk_open_by" to JsonPrimitive(it) },
                ).toMap(),
            )
        LinkJumpEvents.build(identity.attemptId, identity.linkId, listOf(step), isAuthJump = false).forEach(sink::report)
    }

    private companion object {
        const val TAOBAO = "taobao"
        const val OPEN_BY_CODE = "code"

        /** 契约 BaichuanTaoke.pid 的格式。 */
        val TAOBAO_PID = Regex("""mm_\d+_\d+_\d+""")

        /** 执行器真的会去做的步骤；口令的那一步在用户点了之后另行上报。 */
        val LAUNCH_TYPES = setOf(JumpTypes.SDK, JumpTypes.SCHEME, JumpTypes.UNIVERSAL_LINK, JumpTypes.H5)
    }
}
