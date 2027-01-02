// 错误码是契约取值（contracts/error-codes.yaml），按码直接写
@file:Suppress("MagicNumber")

package com.couli.feature.trade

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.network.percentEncode
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanLaunchPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** 一次淘宝授权（含 30104 恢复）的结局。 */
sealed interface TaobaoAuthOutcome {
    /** bindings 返回 active。 */
    data object Bound : TaobaoAuthOutcome

    /** 用户在授权页 / SDK 里取消。 */
    data object Cancelled : TaobaoAuthOutcome

    /** 授权失败（BR-ID-18）：本端执行不了下发的任何方式、授权步骤失败，或 30104 之后没有可换的方式。 */
    data object Failed : TaobaoAuthOutcome

    /** 请求失败（bindings、auth-url 的其它业务码、42901、5xxxx、传输失败）：调用方按码处理，不能当成用户没授权（A-R2-06）。 */
    class RequestFailed(
        val result: ApiResult,
    ) : TaobaoAuthOutcome

    /**
     * 页面已离开，或第一次拉起授权前授权许可已不在（不在前台，没有外跳过；含适配层真正拉起之前才发现的 [BaichuanAuthResult.NotPermitted]，
     * D10-3929）：什么都不做 / 按钮复原。
     */
    data object Abandoned : TaobaoAuthOutcome

    /**
     * 已拉起过授权、30104 恢复后要再次拉起时，用户点击发出的授权许可已撤销（进过后台、被覆盖；APP-06b 共性第 31 条；含适配层真正拉起之前才
     * 发现的 [BaichuanAuthResult.NotPermitted]，D10-3935）：不再自动拉起，
     * 调用方回到前台后向服务端查询授权状态，没授权就交用户再点。
     */
    data object Interrupted : TaobaoAuthOutcome
}

/**
 * 淘宝授权的执行与 30104 恢复（BR-ID-17 细则「凭证无效」「幂等键」、契约 30104 action；A-R2-05，APP-06b 共性第 18 条）。购买流程的 AuthSheet
 * 与授权管理页共用：
 * - 按下发的 auth_methods 取本端能执行的第一种（web_code 要有 auth_url；sdk_token 要百川支持换令牌、并且下发了非空白的 [SDK_APP_KEY]），
 *   执行后用 state + 凭证调 bindings，每次绑定尝试一个新的幂等键；SDK 报错之后，同一个 [TaobaoAuthSession] 的授权先排除 sdk_token（Q4；
 *   本端原因没拉起的 [BaichuanAuthResult.NotLaunched] 不算，D10-3889 F6）；
 * - bindings 返回 30104：重新调 auth-url 取新的 state 与方式列表，这是一次新的绑定尝试（新 state、新凭证、新幂等键）：
 *   - reason=credential_invalid：这种方式记为失效，改用新列表里下一种本端可执行、没失效过的方式；没有就按授权失败；
 *   - reason=method_not_allowed：只按新下发的 auth_methods 执行（仍排除已失效的方式）；
 *   - 没有 reason（state 过期或已用）：按新列表重新发起；
 *   恢复最多 [MAX_RECOVERIES] 次（服务端反复返回 30104 时不无限循环），之后按授权失败；[canRecover] 为 false 时不恢复，30104 原样交给调用方；
 * - 其它失败（bindings、auth-url 的业务码、42901、5xxxx、传输失败）原样交给调用方（[TaobaoAuthOutcome.RequestFailed]）。
 * 每次等待之后复核 [alive]（页面离开即 [TaobaoAuthOutcome.Abandoned]）。每次拉起授权（含 30104 恢复后的再次授权）之前复核 [canJump]：
 * 用户点击发出的授权许可仍有效、页面在前台（进过后台即撤销，回前台也不恢复，APP-06b 共性第 25、31 条）；不满足就不拉起——还没拉起过
 * 返回 [TaobaoAuthOutcome.Abandoned]，30104 恢复中返回 [TaobaoAuthOutcome.Interrupted]。
 */
@Suppress("LongParameterList") // 依赖逐项注入
class TaobaoAuthFlow(
    private val api: PageApi,
    private val webCode: WebCodeAuthorizer,
    private val baichuan: BaichuanAdapter,
    private val keyGenerator: () -> String,
    private val owner: () -> CallOwnership,
    private val alive: () -> Boolean,
    private val installed: (String) -> String,
    private val canJump: () -> Boolean = { true },
    /**
     * 拿到授权凭证之后、调 bindings 之前回调一次（每个凭证一次；FU-AND-TB-WEBCODE-B，设计稿 §3.2 ①、§6.1「确认中」）：购买页据此把 AuthSheet
     * 设成「正在确认授权结果」。取消、失败不调。
     */
    private val onCredential: () -> Unit = {},
    /**
     * bindings 返回 30104、开始恢复（重新取授权上下文，之后可能再次拉起授权页）时回调一次（每次恢复一次；D10-3690 口径 (6)）：这个凭证的服务端
     * 结果已到，购买页据此把 AuthSheet 从「确认中」回到「等待授权」。恢复次数用完（按授权失败）时不调。
     */
    private val onRecovery: () -> Unit = {},
    /**
     * 发起页的授权会话（plan B6，D10-3717 Q4）：同一个控制器实例的每次授权传同一份，SDK 报错之后本会话的授权先排除 sdk_token。缺省是只属于
     * 这一次的新会话（冷启动回跳的 submit、旧测试不受影响）。
     */
    private val session: TaobaoAuthSession = TaobaoAuthSession(),
    /** 发起授权的会员账号：bindings、auth-url 只以它的身份发出，网络层取会话时已经换了人就不发（[ApiCall.expectedAccount]）。null 为不核。 */
    private val account: String? = null,
    /** bindings 返回 30104 时核一次：false 就不再重新取授权上下文、不再拉起授权，这个结果按 [TaobaoAuthOutcome.RequestFailed] 交给调用方。 */
    private val canRecover: () -> Boolean = { true },
    /**
     * 等到请求结果时 [alive] 已经为 false：true 仍把失败按 [TaobaoAuthOutcome.RequestFailed] 带回去，调用方好记下限流与停用；这次授权照样停在这里，
     * 不恢复、不再发请求。成功不带回去。缺省一律 [TaobaoAuthOutcome.Abandoned]。
     */
    private val reportsLateFailure: Boolean = false,
) {
    /**
     * 最近一次拉起授权时用的授权上下文（D10-3889 F2）：没经过 30104 恢复就是 [run] 的 initial，恢复过就是最后刷新回来的那份（新 state、新
     * [SDK_APP_KEY]）。[run] 以 [TaobaoAuthOutcome.Cancelled] 结束时，它就是判取消那次授权的上下文，晚到的令牌要配它的 state 提交。只在 [run]
     * 所在的线程读写。
     */
    internal var lastAttemptData: JsonObject? = null
        private set

    /**
     * 本端对 [data] 能执行的方式（按本端能力，不看下发顺序）。sdk_token 还要 [data] 里有非空白的 [SDK_APP_KEY]（D10-3711 定一）：没有就当
     * 本端不能执行，按下发顺序退到下一种（CT-TBAPP 落地前服务端不下发它，所以一律走 web_code，行为不变）。
     */
    private fun supported(data: JsonObject): List<String> =
        listOfNotNull(
            AuthMethodPicker.WEB_CODE.takeIf { webCode.available },
            AuthMethodPicker.SDK_TOKEN.takeIf { baichuan.supportsSdkToken && !data.text(SDK_APP_KEY).isNullOrBlank() },
        )

    /**
     * [data] 里本端此刻能执行的第一种方式（排除 [excluded] 与本会话已排除的方式）；state、auth_url 不全也算不能执行，sdk_token 没有
     * sdk_app_key 时退到下一种。
     */
    fun pick(
        platform: String,
        data: JsonObject,
        excluded: Set<String> = emptySet(),
    ): String? {
        val skipped = excluded + session.excluded
        val methods = data.texts("auth_methods").filter { it !in skipped }
        val method = AuthMethodPicker.pick(platform, methods, supported(data)) ?: return null
        val ready = data.text("state") != null && (method != AuthMethodPicker.WEB_CODE || data.text("auth_url") != null)
        return method.takeIf { ready }
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LoopWithTooManyJumpStatements") // 每一步等待后的出口逐项
    suspend fun run(
        platform: String,
        initial: JsonObject,
    ): TaobaoAuthOutcome {
        var data = initial
        val invalid = mutableSetOf<String>()
        var recoveries = 0
        var jumped = false
        while (true) {
            if (!alive()) return TaobaoAuthOutcome.Abandoned
            val method = pick(platform, data, invalid) ?: return TaobaoAuthOutcome.Failed
            val state = data.text("state") ?: return TaobaoAuthOutcome.Failed
            // 许可只认用户那一下（共性第 31 条）：已拉起过授权（30104 恢复中）就交调用方回前台查询，不凭「此刻在前台」再拉起
            if (!canJump()) return if (jumped) TaobaoAuthOutcome.Interrupted else TaobaoAuthOutcome.Abandoned
            jumped = true
            lastAttemptData = data
            val step = authorizeWith(method, data.text("auth_url").orEmpty(), state, data.text(SDK_APP_KEY).orEmpty())
            if (!alive()) return TaobaoAuthOutcome.Abandoned
            // 许可作废（null），没有拉起：第一轮按钮回到可点，用户在前台再点（D10-3929，同鸿蒙）；30104 恢复中照上面 canJump 的口径交调用方回前台
            // 查询（D10-3935）
            if (step == null) return if (recoveries > 0) TaobaoAuthOutcome.Interrupted else TaobaoAuthOutcome.Abandoned
            val credential =
                when (step) {
                    is AuthStepResult.Credential -> step.value
                    AuthStepResult.Cancelled -> return TaobaoAuthOutcome.Cancelled
                    AuthStepResult.Failed -> return TaobaoAuthOutcome.Failed
                }
            onCredential()
            val result = bind(platform, state, credential)
            if (!alive()) return stopped(result)
            if (result is ApiResult.Success) {
                val status = (result.data as? JsonObject)?.text("status")
                return if (status == ACTIVE) TaobaoAuthOutcome.Bound else TaobaoAuthOutcome.Failed
            }
            if (result !is ApiResult.Failure || result.code != STATE_OR_CREDENTIAL) return TaobaoAuthOutcome.RequestFailed(result)
            if (!canRecover()) return TaobaoAuthOutcome.RequestFailed(result)
            // 30104：重新取授权上下文，一次新的绑定尝试（BR-ID-17 细则、契约 30104 action）
            recoveries += 1
            if (recoveries > MAX_RECOVERIES) return TaobaoAuthOutcome.Failed
            if (result.data.text("reason") == CREDENTIAL_INVALID) invalid += method
            onRecovery()
            val refreshed = authUrl(platform)
            if (!alive()) return stopped(refreshed)
            data = (refreshed as? ApiResult.Success)?.data as? JsonObject ?: return TaobaoAuthOutcome.RequestFailed(refreshed)
        }
    }

    /** [alive] 已经为 false 时才等到 [result]：见 [reportsLateFailure]。 */
    private fun stopped(result: ApiResult): TaobaoAuthOutcome =
        if (reportsLateFailure && result !is ApiResult.Success) TaobaoAuthOutcome.RequestFailed(result) else TaobaoAuthOutcome.Abandoned

    /** [appKey]：下发的 [SDK_APP_KEY] 原样（不 trim），只给 sdk_token 用；pick 已保证 sdk_token 时它不是空白。返回 null：许可已作废，没有拉起。 */
    private suspend fun authorizeWith(
        method: String,
        authUrl: String,
        state: String,
        appKey: String,
    ): AuthStepResult? =
        if (method == AuthMethodPicker.WEB_CODE) {
            webCode.authorize(authUrl, state)
        } else {
            // D10-3917：适配层可能要等凑狸页面 onResume 才拉起，真正拉起之前再按 canJump 核一次许可（共性第 31 条）
            when (val r = withContext(BaichuanLaunchPermit(canJump)) { baichuan.authorize(appKey) }) {
                is BaichuanAuthResult.Token -> {
                    AuthStepResult.Credential(AuthCredential.SdkToken(r.accessToken, r.expiresIn))
                }

                BaichuanAuthResult.Cancelled -> {
                    AuthStepResult.Cancelled
                }

                BaichuanAuthResult.Failed -> {
                    // plan B6、Q4：SDK 报错之后，本会话（同一个发起页）的下一次授权先排除 sdk_token；用户取消不算
                    session.exclude(AuthMethodPicker.SDK_TOKEN)
                    AuthStepResult.Failed
                }

                BaichuanAuthResult.NotLaunched -> {
                    // D10-3889 F6（同 D10-3888）：本端原因没拿到 SDK 的结果，照常按授权失败，但不排除 sdk_token，同页再点仍走 sdk_token
                    AuthStepResult.Failed
                }

                BaichuanAuthResult.NotPermitted -> {
                    // D10-3929：许可作废不算授权失败，也不排除 sdk_token
                    null
                }
            }
        }

    /** bindings：每次绑定尝试一个新的幂等键（BR-ID-17 细则「幂等键」）。 */
    private suspend fun bind(
        platform: String,
        state: String,
        credential: AuthCredential,
    ): ApiResult =
        api.send(
            ApiCall(
                TradeOperations.BIND_UNION,
                pathParams = mapOf("platform" to platform),
                body = bindBody(state, credential),
                idempotencyKey = keyGenerator(),
                ownership = owner(),
                expectedAccount = account,
            ),
        )

    /**
     * 只提交 bindings（FU-AND-TB-WEBCODE-B，设计稿 §3.2 ②、§6.4 第 4 步；冷启动 / 晚到回跳的 WebCodeOrphanHandler 复用，不复制请求体规则）：
     * 请求体只有 state、auth_method 与凭证字段（[bindBody]），每次一个新的幂等键，不取 auth-url、不拉起授权、不做 30104 恢复，结果原样返回。
     * 不调 [onCredential]（确认浮层由调用方管）。
     */
    internal suspend fun submit(
        platform: String,
        state: String,
        credential: AuthCredential,
    ): ApiResult = bind(platform, state, credential)

    /** auth-url：重新取 state 与方式列表。 */
    suspend fun authUrl(platform: String): ApiResult =
        api.send(
            ApiCall(
                TradeOperations.GET_UNION_AUTH_URL,
                pathParams = mapOf("platform" to platform),
                query = "installed=${percentEncode(installed(platform))}",
                ownership = owner(),
                expectedAccount = account,
            ),
        )

    companion object {
        /** 30104 之后重新发起的上限（每次都要用户重新完成授权；服务端反复返回 30104 时停下按授权失败）。 */
        const val MAX_RECOVERIES = 3
        const val STATE_OR_CREDENTIAL = 30104
        const val CREDENTIAL_INVALID = "credential_invalid"
        const val METHOD_NOT_ALLOWED = "method_not_allowed"

        /** 授权上下文里的联盟 appkey（D10-3711 定一）：sdk_token 要有它才算本端能执行，原样交给 [BaichuanAdapter.authorize]。 */
        const val SDK_APP_KEY = "sdk_app_key"
        private const val ACTIVE = "active"
    }
}

/**
 * 一个发起页（控制器实例）里的淘宝授权会话（plan B6，D10-3717 Q4）：本会话里 SDK 报过错（[BaichuanAuthResult.Failed]），之后的授权先排除
 * sdk_token、按下发列表改走下一种；用户取消、本端原因没拉起（[BaichuanAuthResult.NotLaunched]）不算。控制器各持一份、每次授权交给新建的
 * [TaobaoAuthFlow]；换一个页面（新的控制器实例）即新会话。
 */
class TaobaoAuthSession {
    private val excludedMethods = linkedSetOf<String>()

    /** 本会话已排除的方式（快照）。只在主线程改。 */
    val excluded: Set<String> get() = excludedMethods.toSet()

    internal fun exclude(method: String) {
        excludedMethods += method
    }
}
