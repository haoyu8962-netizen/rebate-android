package com.couli.feature.product

/** 分享页一次【去授权】的结局。有没有授权只看服务端的绑定结果（BR-ID-17 细则「授权结果只以服务端响应为准」）。 */
sealed interface ShareAuthOutcome {
    /** 服务端确认这个平台已授权。 */
    data object Authorized : ShareAuthOutcome

    /** 用户关掉说明、在授权页取消，或者没完成就回来。 */
    data object Cancelled : ShareAuthOutcome

    /** 授权没有成功，可以再来一次。 */
    data object Failed : ShareAuthOutcome

    /** 查不到结果（断网、服务出错）。 */
    data object Unknown : ShareAuthOutcome

    /** 被限流（42901），[waitMillis] 毫秒后才能再来一次。 */
    data class RateLimited(
        val waitMillis: Long,
    ) : ShareAuthOutcome

    /** 服务端说明了为什么不行，再授权一次也没用（授权服务不可用、返利已停用、这个账号不能用）：按码换成页面上的说明和出路。 */
    data class Refused(
        val code: Int,
        val reason: String? = null,
    ) : ShareAuthOutcome
}

/** 【去授权】的执行（App 给）：先出授权说明，用户同意后发起授权，等服务端结果回来才返回。[authorize] 的 expired：原来的授权已失效（30102）。 */
fun interface ShareAuthorizer {
    suspend fun authorize(
        platform: String,
        expired: Boolean,
    ): ShareAuthOutcome
}
