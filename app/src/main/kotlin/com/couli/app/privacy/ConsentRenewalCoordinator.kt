package com.couli.app.privacy

import com.couli.app.clientcore.ApiEventsSink
import com.couli.app.clientcore.gatewayRateLimited
import com.couli.app.shell.parseConsentArticle
import com.couli.core.me.shanghaiIso
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ConsentDemand
import com.couli.core.network.ConsentRenewalGate
import com.couli.core.network.IdentityVerdict
import com.couli.core.network.PageApi
import com.couli.core.network.RequestSigner
import com.couli.core.network.ResultSignals
import com.couli.core.network.SessionIdentity
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.PrivacyStore
import com.couli.generated.ConsentChannel
import com.couli.generated.ConsentType
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * 请用户同意的那一份线上隐私政策。
 * @property version 协议版本（GET /v1/agreements/privacy 的 version），同意与上报的就是它。
 * @property body 后台发布的 Tiptap 文档（与 [LegalCopy.body] 同一种），原文已核对过 text_sha256。
 */
data class ConsentRenewalDocument(
    val title: String,
    val version: Int,
    val body: JsonObject,
)

/** 补同意弹窗的状态：[Hidden] 不显示，其余都显示。 */
sealed interface ConsentRenewalState {
    data object Hidden : ConsentRenewalState

    /** 正在取线上当前版本：还不能同意，可以拒绝。 */
    data object Loading : ConsentRenewalState

    /** 可以同意、可以拒绝。 */
    data class Ready(
        val document: ConsentRenewalDocument,
    ) : ConsentRenewalState

    /** 已点同意，正在核对版本并上报：两个按钮都不可点。 */
    data class Submitting(
        val document: ConsentRenewalDocument,
    ) : ConsentRenewalState

    /**
     * 可以重试、可以拒绝，不能同意。
     * @property document 上报没成功时仍是用户点过同意的那一份；取不到正文或版本变了为 null，重试会重新取。
     * @property retryAfterMillis 被限流时【重试】要禁用多久，没有为 0。
     */
    data class Failed(
        val reason: ConsentRenewalFailure,
        val document: ConsentRenewalDocument?,
        val retryAfterMillis: Long,
    ) : ConsentRenewalState
}

enum class ConsentRenewalFailure {
    /** 取不到线上当前版本或正文，或内容与摘要不符。 */
    LOAD,

    /** 点同意之后发现线上又换了版本：没有上报，要看过新的一版再同意。 */
    VERSION_CHANGED,

    /** 版本没变，但上报没成功。 */
    SUBMIT,
}

/**
 * 10004（consent_type=privacy）的当场补同意（BR-ID-11 细则「包内协议副本」②、BR-ID-12）：线上隐私政策的最低版本提高后，已登录用户的请求被拒，
 * 请他看过线上当前版并同意，带令牌上报成功后网络层重放原请求 1 次。界面只读 [state] 与 [declining]，调 [agree] / [retry] / [decline] /
 * [backFromDecline] / [confirmDecline]。
 * - 独立于隐私闸门：同意只在上报成功后抬高本机记的版本（[raiseConsentedPrivacy]），不改闸门的结论；两次拒绝才由 [onDeclined] 进基本模式。
 * - 同一次登录只有一个弹窗，同时被拦的调用都等它；同意之前就已发出的调用后来才收到 10004，不再问。
 * - 他刚在首启弹窗里同意过、那条还没报完（[pendingFirstLaunch]）：先不弹，等它报成就算同意过；报不成、等过了时限或那一版已经低于最低版本才弹。
 * - 给人同意的只有线上当前版：版本、正文与摘要逐项对上才能同意，点了之后、上报之前再核一次没有换版。
 * - 换账号、退出、重新登录、撤回同意、切环境：关掉弹窗，不上报、不重放。[onSessionChanged] 是通知，点按钮与每个响应回来时自己再核一次。
 * - 等待的调用自己走了（离开页面、桥调用到期）不关弹窗，用户同意照样上报。
 * 状态只在 [scope] 的线程上改（生产为主线程）；动作在主线程调。
 * @param identity 此刻的会话身份；读不出时不当成换了人，但也不上报。
 * @param consented 本机仍是「已同意」，且没有撤回正在进行。任意线程调用。
 * @param onAccepted 上报成功之后、重放之前：写本机记录。写不进只少记一次，不影响这次同意。
 * @param onDeclined 二次说明里点了【仍不同意】、弹窗与等待的调用都已结束之后：进基本模式（负责人 2026-12-22）。只有用户拒绝才调，弹窗因别的原因关闭
 *   不调。
 * @param pendingFirstLaunch 这个账号在首启弹窗里同意过、还在报的隐私政策版本（[FirstLaunchConsentReport.pendingPrivacy]），没有为 null。它的结果由
 *   [onFirstLaunchSettled] 送来。
 */
@Suppress("LongParameterList", "TooManyFunctions") // 各来源逐项注入；状态机的每个动作一个入口
class ConsentRenewalCoordinator(
    private val api: () -> PageApi,
    private val identity: () -> SessionIdentity,
    private val consented: () -> Boolean,
    private val onAccepted: (account: String, version: Int) -> Unit,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onDeclined: (account: String) -> Unit,
    private val pendingFirstLaunch: (account: String) -> Int? = { null },
) : ConsentRenewalGate {
    /** 问的是哪一次登录、哪一代隐私与环境。 */
    private data class Subject(
        val account: String,
        val loginEpoch: Long,
        val epochs: CallEpochs,
    )

    private enum class Standing { SAME, UNKNOWN, CHANGED }

    /** 首启弹窗里同意的那一版，与它报没报成（还在报就没有结果）。 */
    private class FirstLaunch(
        val version: Int,
        val reported: CompletableDeferred<Boolean>,
    )

    /** 首启那条报成了：是谁、什么时刻、哪一版。 */
    private data class FirstLaunchReported(
        val subject: Subject,
        val atMillis: Long,
        val version: Int,
    )

    /** 一个弹窗，从打开到关闭；[firstLaunch] 非 null 时先等它，等的时候不显示（[state] 仍是 Hidden）。 */
    private inner class Flight(
        val subject: Subject,
        val firstLaunch: FirstLaunch?,
    ) {
        @Volatile var active = true
        val outcome = CompletableDeferred<Boolean>()

        /** 这个弹窗发的请求：关掉之后不再写出。 */
        val ownership = CallOwnership(subject.epochs, sendAllowed = consented) { active }
        var job: Job? = null
        var policy: OnlinePolicy? = null

        /** 点【同意】的时刻（client_at）；上报重试不变，换版后重新点才更新。 */
        var tappedAt = 0L

        /** 被限流时，这个时刻之前不能重试。 */
        var retryAt = 0L
    }

    private val mutableState = MutableStateFlow<ConsentRenewalState>(ConsentRenewalState.Hidden)
    val state: StateFlow<ConsentRenewalState> = mutableState.asStateFlow()

    private val mutableDeclining = MutableStateFlow(false)

    /** 正在显示二次说明（点过一次【不同意】）。[state] 照常变化：取正文不因为它停下，能不能【同意】仍只看 [state]。弹窗关闭即为 false。 */
    val declining: StateFlow<Boolean> = mutableDeclining.asStateFlow()

    /** 界面已接上。缺省不启用：没有人显示弹窗时网络层照旧只交回错误，不会让请求一直等着。 */
    @Volatile
    override var enabled: Boolean = false
        private set

    private var flight: Flight? = null

    /** 最近一次同意成功：是谁、什么时刻。 */
    private var accepted: Pair<Subject, Long>? = null

    /** 最近一次首启同意报成功；够不够最低版本要到被拦时才核对（[awaitFirstLaunch]）。 */
    private var firstLaunchReported: FirstLaunchReported? = null

    /** 此刻有几个界面能显示弹窗：新旧两个 Activity 会重叠，旧的后销毁。 */
    private var hosts = 0

    /** 能显示弹窗的界面准备好之后调（主线程），与 [disable] 成对。 */
    fun enable() {
        hosts++
        enabled = true
    }

    /** 界面不在了：最后一个走了才停用，关掉弹窗，等待的调用按原来的 10004 结束。 */
    fun disable() {
        hosts = (hosts - 1).coerceAtLeast(0)
        if (hosts > 0) return
        enabled = false
        close()
    }

    override suspend fun awaitConsent(demand: ConsentDemand): Boolean =
        withContext(checkNotNull(scope.coroutineContext[ContinuationInterceptor])) { ask(demand)?.await() ?: false }

    /** 首启那条还在报：不弹，原来的 10004 交回页面就够了，由用户重新发起。 */
    override fun prompt(demand: ConsentDemand) {
        scope.launch { if (pendingFirstLaunch(demand.account) == null) ask(demand) }
    }

    /** 首启弹窗里同意的 [version] 版有了结果（主线程）：[reported] 为 true 是报成了，false 是不会再报了。 */
    fun onFirstLaunchSettled(
        account: String,
        version: Int,
        reported: Boolean,
    ) {
        val who = identity()
        if (reported && who.account == account) {
            firstLaunchReported = FirstLaunchReported(Subject(account, who.loginEpoch, api().epochs()), clock(), version)
        }
        flight
            ?.takeIf { it.subject.account == account }
            ?.firstLaunch
            ?.reported
            ?.complete(reported)
    }

    /** 【同意】（弹窗里与二次说明里是同一个）：只在 [ConsentRenewalState.Ready] 有效。 */
    fun agree() {
        val current = flight?.takeIf { mutableState.value is ConsentRenewalState.Ready } ?: return
        mutableDeclining.value = false
        current.tappedAt = clock()
        submit(current)
    }

    /** 【不同意】：先给 1 次二次说明，弹窗不关。上报正在途中的不能反悔，等它有结果。 */
    fun decline() {
        if (declinable() != null) mutableDeclining.value = true
    }

    /** 二次说明里返回弹窗。 */
    fun backFromDecline() {
        mutableDeclining.value = false
    }

    /**
     * 二次说明里的【仍不同意】：弹窗与等待的调用先结束，再进基本模式。
     * 上次上报结果未知（超时、断线）的也允许：服务端可能已有那条同意，但不能把断网的用户困在弹窗里；他以后开启完整功能时会重新请他同意。
     */
    fun confirmDecline() {
        val current = declinable()?.takeIf { mutableDeclining.value } ?: return
        if (closeIfChanged(current)) return
        finish(current, renewed = false)
        onDeclined(current.subject.account)
    }

    private fun declinable(): Flight? =
        flight?.takeIf { mutableState.value !is ConsentRenewalState.Submitting && mutableState.value != ConsentRenewalState.Hidden }

    /** 【重试】：取不到或换了版就重新取，上报没成功就再报一次。只在 [ConsentRenewalState.Failed] 且过了限流时间有效。 */
    fun retry() {
        val current = flight?.takeIf { mutableState.value is ConsentRenewalState.Failed && clock() >= it.retryAt } ?: return
        mutableDeclining.value = false
        if (current.policy == null) load(current) else submit(current)
    }

    /** 会话、隐私结论可能变了（主线程）：不再是弹窗问的那个人就关掉。 */
    fun onSessionChanged() {
        flight?.let(::closeIfChanged)
    }

    /** 确认撤回同意、切换环境：关掉弹窗，等待的调用不重放。 */
    fun close() {
        flight?.let { finish(it, renewed = false) }
    }

    /** 加入正在问的，或开一个新的；不该问返回 null，已经同意过返回已完成的 true。 */
    private fun ask(demand: ConsentDemand): Deferred<Boolean>? {
        val subject = Subject(demand.account, demand.loginEpoch, demand.epochs)
        flight?.let(::closeIfChanged)
        val agreedBefore = accepted?.let { (who, at) -> who == subject && demand.startedAtMillis <= at } == true
        return when {
            !enabled || standing(subject) != Standing.SAME -> null
            agreedBefore -> CompletableDeferred(true)
            else -> (flight ?: Flight(subject, firstLaunch(subject, demand.startedAtMillis)).also(::open)).outcome
        }
    }

    /** 还在报的，或这个调用发出之后才报成的首启同意；都没有为 null。 */
    private fun firstLaunch(
        subject: Subject,
        startedAtMillis: Long,
    ): FirstLaunch? {
        val done = firstLaunchReported?.takeIf { it.subject == subject && startedAtMillis <= it.atMillis }
        return pendingFirstLaunch(subject.account)?.let { FirstLaunch(it, CompletableDeferred()) }
            ?: done?.let { FirstLaunch(it.version, CompletableDeferred(true)) }
    }

    private fun open(opened: Flight) {
        flight = opened
        if (opened.firstLaunch == null) load(opened) else awaitFirstLaunch(opened, opened.firstLaunch)
    }

    /** 首启那条报成了、又不低于线上最低版本：就是同意过了，不弹窗。最低版本取不到时以报成为准：不够的话重放还会被拦，下一次再问。 */
    private fun awaitFirstLaunch(
        current: Flight,
        first: FirstLaunch,
    ) {
        current.job =
            scope.launch {
                // 单独取：网络层的调用取消不了等待，时限到了不能再等它
                val minimum = scope.async { minimumVersion(api().send(pointerCall(current))) }
                val enough =
                    withTimeoutOrNull(FIRST_LAUNCH_WAIT_MILLIS) { first.version >= (minimum.await() ?: 0) && first.reported.await() }
                        ?: (first.reported.isCompleted && first.reported.await())
                if (closeIfChanged(current)) return@launch
                if (enough) {
                    accepted = current.subject to clock()
                    finish(current, renewed = true)
                } else {
                    load(current)
                }
            }
    }

    private fun load(current: Flight) {
        current.policy = null
        mutableState.value = ConsentRenewalState.Loading
        current.job =
            scope.launch {
                val pointer = api().send(pointerCall(current))
                if (closeIfChanged(current)) return@launch
                val known = (pointer as? ApiResult.Success)?.let(::policyPointer)
                val article = known?.let { api().send(articleCall(current, it)) }
                if (closeIfChanged(current)) return@launch
                val document = (article as? ApiResult.Success)?.let { verifiedDocument(known, it) }
                if (document == null) {
                    fail(current, ConsentRenewalFailure.LOAD, article ?: pointer)
                } else {
                    current.policy = OnlinePolicy(known, document)
                    mutableState.value = ConsentRenewalState.Ready(document)
                }
            }
    }

    private fun submit(current: Flight) {
        val policy = current.policy ?: return
        if (closeIfChanged(current)) return
        mutableState.value = ConsentRenewalState.Submitting(policy.document)
        current.job =
            scope.launch {
                val pointer = api().send(pointerCall(current))
                if (closeIfChanged(current)) return@launch
                val latest = (pointer as? ApiResult.Success)?.let(::policyPointer)
                if (latest != null && latest != policy.pointer) {
                    // 用户看的已经不是当前版：没看过的不能替他同意
                    current.policy = null
                    fail(current, ConsentRenewalFailure.VERSION_CHANGED, pointer)
                } else if (latest == null || standing(current.subject) != Standing.SAME) {
                    fail(current, ConsentRenewalFailure.SUBMIT, pointer)
                } else {
                    report(current, policy)
                }
            }
    }

    private suspend fun report(
        current: Flight,
        policy: OnlinePolicy,
    ) {
        val result = api().send(reportCall(current, policy))
        if (closeIfChanged(current)) return
        if (result !is ApiResult.Success) return fail(current, ConsentRenewalFailure.SUBMIT, result)
        accepted = current.subject to clock()
        runCatching { onAccepted(current.subject.account, policy.document.version) }
        finish(current, renewed = true)
    }

    private fun fail(
        current: Flight,
        reason: ConsentRenewalFailure,
        result: ApiResult,
    ) {
        val wait = if (gatewayRateLimited(result)) ApiEventsSink.RATE_LIMIT_PAUSE_MILLIS else ResultSignals.disableMillis(result)
        current.retryAt = clock() + wait
        mutableState.value = ConsentRenewalState.Failed(reason, current.policy?.document, wait)
    }

    private fun finish(
        current: Flight,
        renewed: Boolean,
    ) {
        current.active = false
        flight = null
        mutableDeclining.value = false
        mutableState.value = ConsentRenewalState.Hidden
        current.outcome.complete(renewed)
        current.job?.cancel()
        if (!renewed) api().cancelOwned(current.ownership)
    }

    /** 不再是这个弹窗问的那次登录：关掉并返回 true。身份暂时读不出不算。 */
    private fun closeIfChanged(current: Flight): Boolean {
        val changed = standing(current.subject) == Standing.CHANGED
        if (changed && current.active) finish(current, renewed = false)
        return changed || !current.active
    }

    private fun standing(subject: Subject): Standing {
        if (!consented() || api().epochs() != subject.epochs) return Standing.CHANGED
        return when (identity().verdictFor(subject.account, subject.loginEpoch, partition = null, trackPartition = false)) {
            IdentityVerdict.SAME -> Standing.SAME
            IdentityVerdict.UNKNOWN -> Standing.UNKNOWN
            else -> Standing.CHANGED
        }
    }

    private fun pointerCall(current: Flight) =
        ApiCall("getAgreementVersion", mapOf("type" to ConsentType.PRIVACY.raw), ownership = current.ownership)

    private fun articleCall(
        current: Flight,
        pointer: PolicyPointer,
    ) = ApiCall(
        "getArticle",
        mapOf("article_id" to pointer.articleId),
        query = "version=${pointer.articleVersion}",
        ownership = current.ownership,
    )

    /** 只记在弹窗问的那个账号名下：会话已不是他、或此刻没有会话，网络层都不发（不会记成设备级）。 */
    private fun reportCall(
        current: Flight,
        policy: OnlinePolicy,
    ) = ApiCall(
        "recordConsent",
        body =
            JsonObject(
                mapOf(
                    "type" to JsonPrimitive(ConsentType.PRIVACY.raw),
                    "version" to JsonPrimitive(policy.document.version),
                    "accepted" to JsonPrimitive(true),
                    "channel" to JsonPrimitive(ConsentChannel.PRIVACY_CENTER.raw),
                    "client_at" to JsonPrimitive(shanghaiIso(current.tappedAt)),
                ),
            ).toString(),
        ownership = current.ownership,
        expectedAccount = current.subject.account,
        requiresSession = true,
    )
}

/** 线上当前版的指针（GET /v1/agreements/privacy）：版本、正文文章、摘要有一项不同就不是同一份。 */
private data class PolicyPointer(
    val version: Int,
    val articleId: String,
    val articleVersion: Int,
    val sha256: String,
)

/** 线上隐私政策的最低版本；没取到为 null。 */
private fun minimumVersion(result: ApiResult): Int? = ((result as? ApiResult.Success)?.data as? JsonObject)?.int("min_version")

private class OnlinePolicy(
    val pointer: PolicyPointer,
    val document: ConsentRenewalDocument,
)

/** 不是隐私政策、缺字段或版本低于它自己的最低版本都为 null。 */
@Suppress("ReturnCount") // 逐项核对，缺一项就不成立
private fun policyPointer(result: ApiResult.Success): PolicyPointer? {
    val data = (result.data as? JsonObject)?.takeIf { it.text("type") == ConsentType.PRIVACY.raw } ?: return null
    val minimum = data.int("min_version") ?: return null
    val version = data.int("version")?.takeIf { it >= maxOf(minimum, 1) } ?: return null
    val articleId = data.text("article_id")?.takeIf { it.isNotBlank() } ?: return null
    val articleVersion = data.int("article_version") ?: return null
    val sha256 = data.text("text_sha256") ?: return null
    return PolicyPointer(version, articleId, articleVersion, sha256)
}

/** 正文确实是 [pointer] 指的那一份：文章、版本、类别、摘要都对上，且是一份 Tiptap 文档；否则 null。 */
@Suppress("ReturnCount") // 逐项核对，缺一项就不成立
private fun verifiedDocument(
    pointer: PolicyPointer,
    result: ApiResult.Success,
): ConsentRenewalDocument? {
    val data = (result.data as? JsonObject)?.takeIf { it.text("category") == ARTICLE_CATEGORY } ?: return null
    if (data.text("article_id") != pointer.articleId || data.int("version") != pointer.articleVersion) return null
    val title = data.text("title")?.takeIf { it.isNotBlank() } ?: return null
    val raw = data.text("body")?.takeIf { RequestSigner.sha256Hex(it.encodeToByteArray()) == pointer.sha256 } ?: return null
    // 读不出文字的正文等于没取到：不能请人同意看不到的内容
    val body = (runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject)?.takeIf { parseConsentArticle(it) != null }
    return body?.let { ConsentRenewalDocument(title, pointer.version, it) }
}

private const val ARTICLE_CATEGORY = "agreement"

/** 等首启同意报完的时限：过了就弹窗，不让被拦的调用一直等。 */
private const val FIRST_LAUNCH_WAIT_MILLIS = 10_000L

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

/**
 * 本机记的已同意隐私政策版本抬到 [version]（BR-ID-12），只升不降。决定、时间都不动；已经不是「已同意」（撤回、基本模式、清理没做完）时不写。
 * 要用落盘的那份存储：[ConsentRecordingStore] 只在点首启【同意】时才把版本写下去。
 */
fun raiseConsentedPrivacy(
    store: PrivacyStore,
    version: Int,
) {
    val standing = store.decisionRaw == PrivacyDecision.CONSENTED.raw && !store.basicMode && !store.withdrawalCleanupPending
    if (standing && version > (store.consentedVersion?.toIntOrNull() ?: 0)) store.consentedVersion = version.toString()
}
