package com.couli.app.privacy

import com.couli.app.clientcore.ApiEventsSink
import com.couli.app.clientcore.gatewayRateLimited
import com.couli.core.me.shanghaiIso
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.network.ResultSignals
import com.couli.core.network.SessionIdentity
import com.couli.core.privacy.PrivacyGate
import com.couli.generated.ConsentChannel
import com.couli.generated.ConsentType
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
 * - 记在谁名下（契约：带令牌记用户级，不带记设备级）：点的那一刻定下（[bindSubject]），之后不变。游客点的记设备级、不带令牌
 *   （[ApiCall.withoutSession]），不会因为后来登录而记到用户名下；登录用户点的只在他本人登录时带令牌发——改记设备级的话，下一个人登录时
 *   会被复制到自己名下（login_merge）。此刻登录的不是他就结束这一轮、不再读会话，下次冷启动再看。身份未知时先不发，按退避再看。
 * - 契约表里标明「不重试」的错误（20001 等）：本次进程不再试，标记留着，下次冷启动再试一次。
 * - 撤回同意、进基本模式：标记当场清掉（撤回以确认那一刻为准，不等服务端结果），在途请求由隐私世代作废，迟到的结果按编号对不上、不写回；撤回请求在途时（[withdrawing]）不发。
 * 只在主线程使用。
 */
@Suppress("LongParameterList", "TooManyFunctions") // 各来源逐项注入；归属、上报、供补同意查询各一个入口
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

    /** 点的那一刻身份读不出：同意编号与那时的登录世代，世代没变才能补定成读出来的账号。 */
    private var undetermined: Pair<String, Long>? = null

    /** 本次进程不再试的（同意编号 + 类型）。 */
    private val stopped = mutableSetOf<Pair<String, String>>()

    /**
     * 记在 account 名下的隐私政策那条有了结果：version 版报成了（true），或本次进程不再试了（false）。会接着重试的失败、已经作废的同意都不通知。
     * 补同意的协调器据此决定还要不要弹窗（[ConsentRenewalCoordinator.onFirstLaunchSettled]）。
     */
    var onPrivacySettled: (account: String, version: Int, reported: Boolean) -> Unit = { _, _, _ -> }

    /** 定下这次同意记在谁名下（只定一次）。读不出此刻是谁就先不定，每轮上报前再看；期间换过登录的不猜，按设备记。 */
    fun bindSubject() = bindTo(identity())

    private fun bindTo(who: SessionIdentity) {
        val consent = store.read()?.takeIf { it.subject == null } ?: return
        val tappedEpoch = undetermined?.takeIf { it.first == consent.id }?.second
        when {
            tappedEpoch != null && tappedEpoch != who.loginEpoch -> store.bind(consent.id, DEVICE_SUBJECT)
            who.known -> store.bind(consent.id, who.account?.let(accountTag) ?: DEVICE_SUBJECT)
            else -> undetermined = consent.id to who.loginEpoch
        }
    }

    /**
     * [account] 刚当场同意了隐私政策 [version] 版并报成功（补同意）：首启那条还没报成功的隐私政策若是他的、版本又不更高，就不再报——服务端按最后收到的一条算，
     * 补报旧版会把新的盖掉，用户又会被拦一次。在途的那条随之作废（见 [send]）。是不是他的见 [belongsTo]，确认不了就不动。
     */
    fun supersedePrivacy(
        account: String,
        version: Int,
    ) {
        val consent = store.read() ?: return
        val old = consent.versions[ConsentType.PRIVACY.raw] ?: return
        if (consent.belongsTo(account) && old <= version) store.reported(consent.id, ConsentType.PRIVACY.raw)
    }

    /**
     * [account] 在首启弹窗里同意过、还没报成功而且还在报（或等设备注册完就报）的隐私政策版本；没有、不是他的（[belongsTo]）、本次进程不会再报的都为 null。
     */
    fun pendingPrivacy(account: String): Int? {
        val consent = store.read()?.takeIf { consented() && it.belongsTo(account) } ?: return null
        val givenUp = (consent.id to ConsentType.PRIVACY.raw) in stopped || (running == consent.id && job?.isActive == false)
        return consent.versions[ConsentType.PRIVACY.raw].takeUnless { givenUp }
    }

    /** 这次同意是不是 [account] 点的：还没定记在谁名下的，只有点的那次登录就是现在这次、账号对得上才算他的。 */
    private fun FirstLaunchConsent.belongsTo(account: String): Boolean {
        if (subject != null) return subject == accountTag(account)
        val who = identity()
        return who.account == account && undetermined == id to who.loginEpoch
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
        while (remaining(id).isNotEmpty()) {
            val who = identity()
            bindTo(who)
            val subject = current(id)?.subject
            if (who.known && !subject.isNullOrEmpty() && subject != who.account?.let(accountTag)) return
            val wait = if (who.known) sendRemaining(id, account = who.account.takeUnless { subject.isNullOrEmpty() }) else 0L
            if (remaining(id).isEmpty()) return
            failures += 1
            delay(maxOf(wait, PrivacyGate.retryDelayMillis(failures)))
        }
    }

    /** 逐条发；被限流了就到此为止，不接着发下一条，返回最短等待。 */
    private suspend fun sendRemaining(
        id: String,
        account: String?,
    ): Long {
        for (type in remaining(id)) {
            val wait = send(id, type, account)
            if (wait > 0L) return wait
        }
        return 0L
    }

    /** 还要报的类型；不再是已同意、已作废或换成了新的一次同意都为空。 */
    private fun remaining(id: String): List<String> {
        val consent = current(id) ?: return emptyList()
        return consent.versions.keys.filter { (id to it) !in stopped }
    }

    private fun current(id: String): FirstLaunchConsent? = store.read()?.takeIf { it.id == id && consented() }

    /**
     * 发一条，[account] 为 null 记设备级；这一轮里换了人由网络层按 expectedAccount 拒发。返回被限流时的最短等待（服务端 42901 按
     * Retry-After；网关直接回的 429 没有统一外壳，固定等），没有为 0。
     */
    private suspend fun send(
        id: String,
        type: String,
        account: String?,
    ): Long {
        val consent = current(id)
        val version = consent?.versions?.get(type) ?: return 0L
        val result =
            api().send(
                ApiCall(
                    RECORD_CONSENT,
                    body = body(type, version, consent.atMillis).toString(),
                    // 这一类还在待报清单里才写出：作废、换成新的一次同意、被补同意取代（[supersedePrivacy]）之后，在途的也不再写出
                    ownership =
                        CallOwnership(api().epochs(), sendAllowed = { !withdrawing() }) {
                            store.read()?.let { it.id == id && type in it.versions } == true
                        },
                    expectedAccount = account,
                    withoutSession = account == null,
                ),
            )
        val reported = result is ApiResult.Success
        val refused = result is ApiResult.Failure && ErrorCodes.info(result.code)?.retryKind == RetryKind.NEVER
        val settled = (reported || refused) && current(id)?.versions?.containsKey(type) == true
        if (reported) store.reported(id, type)
        if (refused) stopped += id to type
        if (settled && account != null && type == ConsentType.PRIVACY.raw) onPrivacySettled(account, version, reported)
        return if (gatewayRateLimited(result)) ApiEventsSink.RATE_LIMIT_PAUSE_MILLIS else ResultSignals.disableMillis(result)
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

        /** [FirstLaunchConsent.subject]：记在设备名下。 */
        private const val DEVICE_SUBJECT = ""
    }
}
