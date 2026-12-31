package com.couli.feature.me

import com.couli.core.network.ApiResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 某个身份的「服务类推送」开关。 */
data class ServicePush(
    val identity: MeIdentity,
    val on: Boolean,
)

/**
 * 当前账号的「服务类推送」开关（BR-ID-13 细则「服务类推送关着时」）：待跟单卡的【开启通知】与「我的」通知引导条共用一份，只读不改。
 * 值绑定读取时的身份，换号、退出、撤回同意、切换环境后旧值与在途结果都不作数；读不到时保持原样，从没读到过就是 null，两处引导都不出。
 * 只在主线程使用。
 */
class ServicePushFeed(
    private val deps: MeDeps,
) {
    private val mutable = MutableStateFlow<ServicePush?>(null)
    val state: StateFlow<ServicePush?> = mutable.asStateFlow()

    /** 正在读的身份：同一身份不重复发。 */
    private var loading: MeIdentity? = null
    private var seq = 0L

    /** [identity] 的开关；还没读到为 null。 */
    fun of(identity: MeIdentity): Boolean? = mutable.value?.takeIf { it.identity == identity }?.on

    /** 读一次。失败不提示（用户没有主动操作），下次进入「我的」或拉到待跟单卡时再读。 */
    @Suppress("ReturnCount") // 接口、账号、身份与限流逐项拦截
    fun load(identity: MeIdentity) {
        val backend = deps.notify ?: return
        val account = identity.account ?: return
        if (!identity.member || !identity.current(deps.env) || loading == identity) return
        val gate = deps.gates.read
        if (!deps.env.allowsMessageBadge() || gate.active) return
        val request = ++seq
        loading = identity
        val probe = gate.probe()
        val identities = deps.env.identityFlow
        deps.service.launch {
            val result = backend.get(account) { probe.allowed() && identities.value == identity }
            if (seq != request) return@launch
            loading = null
            if (!identity.current(deps.env)) return@launch
            val read = NotifySwitches.of((result as? ApiResult.Success)?.data)
            if (read != null) {
                mutable.value = ServicePush(identity, read.service)
            } else {
                MeReadFailure.handle(result, probe, gate, deps.env) { 0L }
            }
        }
    }

    /** 通知设置页刚读到或保存成功的值；比它早发出的读取作废。 */
    fun accept(
        identity: MeIdentity,
        on: Boolean,
    ) {
        if (!identity.current(deps.env)) return
        drop()
        mutable.value = ServicePush(identity, on)
    }

    /** 会话清理：不是 [identity] 的值与在途读取都丢掉。 */
    fun keepOnly(identity: MeIdentity?) {
        if (loading != identity) drop()
        if (mutable.value?.identity != identity) mutable.value = null
    }

    private fun drop() {
        seq += 1
        loading = null
    }
}
