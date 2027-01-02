package com.couli.core.tradejump

/**
 * 外跳：联盟 SDK 适配层（03 §3.1、§4.5；BR-ATTR-27 淘宝行）。执行器与 apps.json 判定在 feature:trade（APP-06b）。
 *
 * 这里只有接口与「不可用」实现；百川 SDK 只在启用了 SDK 的 staging 里由 [SdkBaichuanAdapter] 接上（TB-APP-AUTH-AND）。
 * 授权用的联盟 appkey 由调用方从服务端下发的数据里取（[BaichuanAdapter.authorize] 的参数，D10-3709），适配层不持有；百川自己的 AppKey
 * 在安全图片里，不进源码。
 */
object TradeJumpModule

/** 百川打开结果。 */
enum class BaichuanOpenResult {
    /** 已拉起淘宝 App。 */
    LAUNCHED,

    /** 没能拉起：没装淘宝、SDK 报错（含电商 SDK 未开通、安全初始化失败）、到时没有回调。 */
    FAILED,

    /** 初始化失败（重试 1 次后仍失败），与 [FAILED] 分开上报 sdk_init_failed（BR-ATTR-27 淘宝行）。 */
    INIT_FAILED,
}

/** 淘宝 sdk 步骤要打开什么（契约 BaichuanOpen）：服务端给什么就交给 SDK 什么，不改、不补、不丢（BR-ATTR-05）。 */
sealed interface BaichuanOpenTarget {
    /** `open_by=url`：我方推广链接。链接自带归属，不再另传推广位（SDK 不支持二次转链，BR-ATTR-27 淘宝行）。 */
    data class Url(
        val url: String,
    ) : BaichuanOpenTarget

    /** `open_by=code`：按商品编号打开详情，由 SDK 用 [pid]、[relationId] 转链。契约可选的 sku_id 服务端不下发，SDK 也没有对应参数。 */
    data class Detail(
        val itemId: String,
        val pid: String,
        val relationId: String?,
    ) : BaichuanOpenTarget
}

/** 百川授权结果（sdk_token，BR-ID-17 细则「授权方式」）。 */
sealed interface BaichuanAuthResult {
    /** SDK 返回的访问令牌与有效期（秒）：只交给 bindings，不落库、不进日志。 */
    class Token(
        val accessToken: String,
        val expiresIn: Long,
    ) : BaichuanAuthResult

    /** 用户取消。 */
    data object Cancelled : BaichuanAuthResult

    /** SDK 报的失败：SDK 回来的 onError、令牌有效期不合法、调起授权浮层时抛了异常（Q4：调用方本会话排除 sdk_token）。 */
    data object Failed : BaichuanAuthResult

    /**
     * 本端原因没拿到 SDK 的结果（D10-3889 F6，同 D10-3888）：SDK 不可用、没有前台 Activity、游客、已有一次授权在进行、换人先 logout 失败或
     * 超时、中转页看门狗到时、在途时会话结束或撤回同意。调用方照常按授权失败显示，但**不**排除 sdk_token（不是 SDK 报错）。
     */
    data object NotLaunched : BaichuanAuthResult

    /**
     * 真正拉起之前，用户点【去授权】发出的许可已作废（进过后台、页面离开；共性第 31 条，D10-3929）：没有拉起。调用方让按钮回到可点
     * （30104 恢复中则回前台查询，D10-3935），**不**显示授权失败、**不**排除 sdk_token。
     */
    data object NotPermitted : BaichuanAuthResult
}

/**
 * 百川适配层（BR-ATTR-27 淘宝行、03 §4.5）：
 * - [initialize] 只由 PrivacyGate.onConsented 的「联盟」步骤调用（BR-ID-11，硬规则 5）；失败时记下；
 * - 下一次执行淘宝 sdk 步骤之前 [retryInitIfFailed] 重试初始化 1 次，仍失败就跳过 sdk 步骤、按 fallbacks 继续；
 * - [open] 原样交出服务端下发的 sdk 步骤目标，不改不补参数（BR-ATTR-05）。
 */
interface BaichuanAdapter {
    /** SDK 当前可用（已初始化成功）。 */
    val ready: Boolean

    /** 同意隐私政策后初始化（只在 PrivacyGate.onConsented 里调）。返回是否成功。 */
    fun initialize(): Boolean

    /** 初始化曾失败时重试 1 次（下一次执行 sdk 步骤之前）；返回重试后是否可用。没失败过（或从未初始化）不重试，按当前结论返回。 */
    fun retryInitIfFailed(): Boolean

    /** 执行 sdk 步骤：直接打开淘宝 App，挂起到 SDK 回调（或到时）。 */
    suspend fun open(target: BaichuanOpenTarget): BaichuanOpenResult

    /** 能否执行 sdk_token 授权（AuthMethodPicker 的本端能力）。 */
    val supportsSdkToken: Boolean

    /**
     * sdk_token 授权（挂起直到 SDK 回调，或超时判取消）。[appKey] 是服务端在授权上下文里下发的联盟 appkey（`sdk_app_key`），原样交给 SDK；
     * 没有无参版本（D10-3717 Q11）。
     */
    suspend fun authorize(appKey: String): BaichuanAuthResult

    /** 退出登录、切换账号（TB-APP-AUTH-AND 计划 §4.10，D10-3717 Q5）：清掉 SDK 里的淘宝登录态。缺省什么都不做。 */
    fun onSessionReset() = Unit

    /** 撤回同意（BR-ID-13，D10-3717 Q5）：清掉 SDK 里的淘宝登录态，之后本进程不再用 SDK。缺省什么都不做。 */
    fun onConsentWithdrawn() = Unit
}

/**
 * 不可用实现（生产、debug、release 与没有注入 SDK 的 staging）：没有 SDK，初始化一律失败；sdk 步骤报 [BaichuanOpenResult.INIT_FAILED]，
 * 执行器据此跳过 sdk 步骤、按下发的 fallbacks 继续，没有后续步骤时提示 jump.taobao_sdk_unavailable、不外跳（BR-ATTR-27）。
 * sdk_token 授权不可用（[supportsSdkToken] = false）。
 */
class UnavailableBaichuan : BaichuanAdapter {
    @Volatile
    private var initFailed = false

    /** 初始化尝试次数（同意后 1 次 + 每次 sdk 步骤前的重试），只用于观察。 */
    @Volatile
    var initAttempts: Int = 0
        private set

    override val ready: Boolean get() = false

    override fun initialize(): Boolean {
        initAttempts += 1
        initFailed = true
        return false
    }

    override fun retryInitIfFailed(): Boolean {
        if (!initFailed) return ready
        initAttempts += 1
        return false
    }

    override suspend fun open(target: BaichuanOpenTarget): BaichuanOpenResult = BaichuanOpenResult.INIT_FAILED

    override val supportsSdkToken: Boolean get() = false

    override suspend fun authorize(appKey: String): BaichuanAuthResult = BaichuanAuthResult.Failed
}
