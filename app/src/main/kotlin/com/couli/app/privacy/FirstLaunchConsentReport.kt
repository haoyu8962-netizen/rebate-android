package com.couli.app.privacy

import com.couli.core.me.shanghaiIso
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.network.SessionIdentity
import com.couli.core.privacy.PrivacyGate
import com.couli.generated.ConsentChannel
import com.couli.generated.ErrorCodes
import com.couli.generated.RetryKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 首启同意的上报（BR-ID-11、BR-ID-12；契约 POST /v1/consents）：设备注册成功后，隐私政策与用户协议各发一条
 * （channel=first_launch，client_at=点击时间），成功一条清一条，失败按设备注册同一退避（1s、2s、4s…上限 60s）重试；每次冷启动注册步骤成功都会
 * 再触发一次，所以重启后续报。
 * - 记在谁名下（契约：带令牌记用户级，不带记设备级）：点的那一刻定下（[bindSubject]），之后不变。游客点的（含那一刻身份读不出）记设备级、
 *   不带令牌（[ApiCall.withoutSession]），不会因为后来登录而记到用户名下；登录用户点的只在他本人登录时带令牌发，换了人就留着等他——
 *   改记设备级的话，下一个人登录时会被复制到自己名下（login_merge）。身份未知时先不发。
 * - 契约表里标明「不重试」的错误（20001 等）：本次进程不再试，标记留着，下次冷启动再试一次。
 * - 撤回同意、进基本模式：标记当场清掉（撤回以确认那一刻为准，不等服务端结果），在途请求由隐私世代作废，迟到的结果按编号对不上、不写回；撤回请求在途时（[withdrawing]）不发。
 * 只在主线程使用。
 */
@Suppress("LongParameterList") // 各来源逐项注入
class FirstLaunchConsentReport(
    private val store: FirstLaunchConsentStore,
    private val api: () -> PageApi,
    private val identity: () -> SessionIdentity,
    private val accountTag: (String) -> String,
    private val consented: () -> Boolean,
    private val withdrawing: () -> Boolean,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null
    private var running: String? = null

    /** 本次进程不再试的（同意编号 + 类型）。 */
    private val stopped = mutableSetOf<Pair<String, String>>()

    /** 定下这次同意记在谁名下（只定一次）：读不出此刻是谁，按设备记，不猜。 */
    fun bindSubject() {
        val consent = store.read()?.takeIf { it.subject == null } ?: return
        store.bind(consent.id, identity().account?.let(accountTag).orEmpty())
    }

    /** 设备已注册（含冷启动时早已注册）：有没报完的就开始报；同一次同意正在报的不重复开。 */
    fun onDeviceRegistered() {
        val id = store.read()?.id ?: return
        if (running == id && job?.isActive == true) return
        job?.cancel()
        running = id
        job = scope.launch { report(id) }
    }

    private suspend fun report(id: String) {
        var failures = 0
        while (true) {
            var wait = 0L
            // 限流了就等，不接着发下一条
            for (type in remaining(id)) {
                wait = send(id, type)
                if (wait > 0L) break
            }
            if (remaining(id).isEmpty()) return
            failures += 1
            delay(maxOf(wait, PrivacyGate.retryDelayMillis(failures)))
        }
    }

    /** 还要报的类型；不再是已同意、已作废或换成了新的一次同意都为空。 */
    private fun remaining(id: String): List<String> {
        val consent = current(id) ?: return emptyList()
        return consent.versions.keys.filter { (id to it) !in stopped }
    }

    private fun current(id: String): FirstLaunchConsent? = store.read()?.takeIf { it.id == id && consented() }

    /** 发一条；返回服务端要求的最短等待（42901），没有为 0。 */
    @Suppress("ReturnCount") // 身份未知、已作废、不是本人逐条提前返回
    private suspend fun send(
        id: String,
        type: String,
    ): Long {
        val who = identity()
        if (!who.known) return 0L
        val consent = current(id) ?: return 0L
        val version = consent.versions[type] ?: return 0L
        val account = who.account?.takeIf { accountTag(it) == consent.subject }
        if (account == null && !consent.subject.isNullOrEmpty()) return 0L
        val result =
            api().send(
                ApiCall(
                    RECORD_CONSENT,
                    body = body(type, version, consent.atMillis).toString(),
                    ownership = CallOwnership(api().epochs(), sendAllowed = { !withdrawing() }) { store.read()?.id == id },
                    expectedAccount = account,
                    withoutSession = account == null,
                ),
            )
        if (result is ApiResult.Success) store.reported(id, type)
        if (result is ApiResult.Failure && ErrorCodes.info(result.code)?.retryKind == RetryKind.NEVER) stopped += id to type
        return ResultSignals.disableMillis(result)
    }

    private fun body(
        type: String,
        version: Int,
        atMillis: Long,
    ) = JsonObject(
        mapOf(
            "type" to JsonPrimitive(type),
            "version" to JsonPrimitive(version),
            "accepted" to JsonPrimitive(true),
            "channel" to JsonPrimitive(ConsentChannel.FIRST_LAUNCH.raw),
            "client_at" to JsonPrimitive(shanghaiIso(atMillis)),
        ),
    )

    companion object {
        /** 撤回同意清理名单里的名字。 */
        const val CLEANER = "first_launch_consent"
        private const val RECORD_CONSENT = "recordConsent"
    }
}
