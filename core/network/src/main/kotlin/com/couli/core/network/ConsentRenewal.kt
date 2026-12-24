package com.couli.core.network

/**
 * 一次被 10004（data.consent_type=privacy）拦下的调用（BR-ID-11 细则「包内协议副本」②）：请求带了令牌，且收到响应那一刻仍归它所属的会话。
 * 只有身份与世代，没有令牌、请求体。
 * @property account 发起请求的账号。
 * @property loginEpoch 那次登录的世代（[SessionIdentity.loginEpoch]）：令牌刷新不变，退出、重新登录、换账号都会变。
 * @property epochs 调用开始时的隐私 / 环境世代。
 * @property startedAtMillis 调用开始的时刻：早于某次同意成功的，被拦时服务端还没有那条同意记录，不必再问。
 */
data class ConsentDemand(
    val account: String,
    val loginEpoch: Long,
    val epochs: CallEpochs,
    val startedAtMillis: Long,
)

/**
 * 10004（privacy）的补同意入口（App 实现；[NetworkHooks.consentRenewal]）。补同意自己的上报（recordConsent）不会再进这里。
 * [enabled] 为 false（界面还没接上）时网络层一次都不调它，行为与没有它时完全相同。
 */
interface ConsentRenewalGate {
    val enabled: Boolean

    /**
     * 普通操作：等用户同意并上报成功（true，网络层随后重放原请求 1 次），或拒绝、关闭、会话已变（false，原结果原样返回）。调用方被取消
     * （离开页面、桥调用到期）只结束这次等待，不关弹窗。
     */
    suspend fun awaitConsent(demand: ConsentDemand): Boolean

    /** 四个敏感操作与其前置步骤、作废请求、流式发送：只请用户补同意，不等待、不重放。任意线程调用，立即返回。 */
    fun prompt(demand: ConsentDemand)
}
