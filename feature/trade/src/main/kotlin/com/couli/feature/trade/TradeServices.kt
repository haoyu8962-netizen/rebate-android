package com.couli.feature.trade

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.IdentityVerdict
import com.couli.core.network.PageApi
import com.couli.core.network.SessionIdentity
import java.util.UUID
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 契约 operationId（ApiOperations）。 */
object TradeOperations {
    const val OPEN_LINK = "openLink"
    const val GET_UNION_AUTH_URL = "getUnionAuthUrl"
    const val BIND_UNION = "bindUnion"
    const val LIST_UNION_BINDINGS = "listUnionBindings"
    const val GET_TIPS = "getTips"
    const val MARK_TIP_READ = "markTipRead"
}

/**
 * 购买的 pending_action（BR-ID-10）：App 用 Router 的同一份本地记录（只存 1 条、10 分钟、完成一步重新计时、退出登录清除）实现。
 * 动作名 [ACTION]；params 不含令牌、验证码（只有 link_id、平台、商品键与本次的幂等键）。
 */
interface PurchasePending {
    /** 登记（新的覆盖旧的）；失败返回 false。 */
    fun register(params: JsonObject): Boolean

    /** 有效的购买待办（未过期、动作名对）；没有为 null。不删除。 */
    fun peek(): JsonObject?

    /** 完成了一个前置步骤（登录、授权）：重新计时。 */
    fun stepDone()

    /** 删除（执行前、放弃、页面出栈）。 */
    fun clear()

    /**
     * 待办此刻被暂缓（APP-05b 共性第 3、9 条：第三方新号登录后、phone_bound 查清前）：自动恢复入口只保留记录、不读不清不重放，
     * 等明确释放后再核对恢复（FU-AND-0716 ①，iOS R1-01）。没有暂缓概念的实现恒为 false。
     */
    val held: Boolean get() = false

    companion object {
        const val ACTION = "open_link"
    }
}

/**
 * 购买待办归哪一次登录（BR-ID-10「退出登录、切换账号时清除」）：登记时记下账号标签（[webCodeAccountTag]，不落用户 id 原文）、持久化登录世代、
 * 本进程的登录序号与进程标记；登记时没有会员的，另记是确认的游客还是读不出是谁。取用时与此刻的身份比，证明不了归属的记录谁都不给。字段只在本机，不上送。
 */
object PurchasePendingOwner {
    private const val ACCOUNT = "client_owner_account"
    private const val LOGIN = "client_owner_login"
    private const val LOGIN_SEQ = "client_owner_login_seq"
    private const val PROCESS = "client_owner_process"

    /** 这一次登记的标识。 */
    private const val PURCHASE = "client_purchase"

    /** 登记时没有会员：[GUEST] 或 [UNREAD]。 */
    private const val NO_MEMBER = "client_owner_no_member"
    private const val GUEST = "guest"
    private const val UNREAD = "unread"

    /** 登录序号每个进程从头数，只在登记它的进程里能比。 */
    private val process = UUID.randomUUID().toString()

    /** 登记前给待办 [params] 记上这一次登记的新标识（[purchaseOf]）与它归 [who] 这一次登录；没有会员时记下是游客还是暂时读不出是谁。 */
    fun stamp(
        params: JsonObject,
        who: SessionIdentity,
    ): JsonObject {
        val fields = LinkedHashMap<String, JsonElement>(params)
        fields[PURCHASE] = JsonPrimitive(UUID.randomUUID().toString())
        fields[PROCESS] = JsonPrimitive(process)
        fields[LOGIN_SEQ] = JsonPrimitive(who.loginEpoch)
        val account = who.account
        if (account != null) {
            fields[ACCOUNT] = JsonPrimitive(webCodeAccountTag(account))
        } else {
            fields[NO_MEMBER] = JsonPrimitive(if (who.known) GUEST else UNREAD)
        }
        who.partition?.let { fields[LOGIN] = JsonPrimitive(it) }
        return JsonObject(fields)
    }

    /** 待办 [params] 的标识：每次登记各是各的，续时不变；没有或是空白为 null。只在本机，不上送、不写日志。 */
    fun purchaseOf(params: JsonObject): String? = params.text(PURCHASE)?.takeIf { it.isNotBlank() }

    /**
     * 待办 [params] 与此刻的身份 [now] 比（[SessionIdentity.verdictFor]）：UNKNOWN 不取也不丢，CHANGED 丢弃，SAME 是登记它的那一次登录。ADOPT：
     * 登记时确认是游客，由同一进程里此刻的人继续；或同一次登录此刻才读得出是谁、读得出持久化世代。两边都有持久化世代时以它为准，
     * 否则只认同一进程里的同一个登录序号。
     */
    @Suppress("ReturnCount") // 身份未知、登记时没有会员、不是这个账号、世代比不了四个出口
    fun verdict(
        params: JsonObject,
        now: SessionIdentity,
    ): IdentityVerdict {
        if (!now.known) return IdentityVerdict.UNKNOWN
        val sameProcess = params.text(PROCESS) == process
        val tag = params.text(ACCOUNT) ?: return if (sameProcess) withoutMember(params, now) else IdentityVerdict.CHANGED
        val account = now.account?.takeIf { webCodeAccountTag(it) == tag } ?: return IdentityVerdict.CHANGED
        val partition = params.text(LOGIN)
        val seq =
            when {
                partition != null && now.partition != null -> now.loginEpoch
                sameProcess -> params.fen(LOGIN_SEQ)
                else -> null
            } ?: return IdentityVerdict.CHANGED
        return now.verdictFor(account, seq, partition)
    }

    /** 同一进程里登记、那时没有会员的待办：游客的给此刻的人；读不出是谁的只给登录序号没变的；没说是哪一种的谁都不给。 */
    private fun withoutMember(
        params: JsonObject,
        now: SessionIdentity,
    ): IdentityVerdict =
        when (params.text(NO_MEMBER)) {
            GUEST -> IdentityVerdict.ADOPT
            UNREAD -> params.fen(LOGIN_SEQ)?.let { now.verdictFor(account = null, loginEpoch = it, partition = null) }
            else -> null
        } ?: IdentityVerdict.CHANGED
}

/** 内存实现（测试、没有持久化的场合）。 */
class MemoryPurchasePending(
    private val clock: () -> Long = System::currentTimeMillis,
) : PurchasePending {
    private var params: JsonObject? = null
    private var startedAt = 0L

    override fun register(params: JsonObject): Boolean {
        this.params = params
        startedAt = clock()
        return true
    }

    override fun peek(): JsonObject? = params?.takeIf { clock() - startedAt in 0..TTL_MILLIS }.also { if (it == null) params = null }

    override fun stepDone() {
        if (peek() != null) startedAt = clock()
    }

    override fun clear() {
        params = null
    }

    private companion object {
        const val TTL_MILLIS = 10 * 60 * 1000L
    }
}

/**
 * AuthSheet 自动弹出计数（BR-ID-18）：每次因 30101 / 30102 / 30111 自动弹出记 1 次，按平台存在内存；同一会话每个平台最多 2 次，第 3 次起
 * 点击购买直接给「未授权将无法获得返利」二选一。进程冷启动或在后台停留 ≥ 1800 秒后回前台时清零。App 里一个进程一份。
 */
class AuthSheetCounter(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val counts = mutableMapOf<String, Int>()
    private var backgroundAt: Long? = null

    /** 这次还能自动弹出：能就记 1 次并返回 true。 */
    @Synchronized
    fun tryAutoPop(platform: String): Boolean {
        val n = counts[platform] ?: 0
        if (n >= MAX_AUTO_POPS) return false
        counts[platform] = n + 1
        return true
    }

    @Synchronized
    fun count(platform: String): Int = counts[platform] ?: 0

    @Synchronized
    fun onBackground() {
        backgroundAt = clock()
    }

    @Synchronized
    fun onForeground() {
        val since = backgroundAt ?: return
        backgroundAt = null
        if (clock() - since >= RESET_AFTER_MILLIS) counts.clear()
    }

    companion object {
        const val MAX_AUTO_POPS = 2
        const val RESET_AFTER_MILLIS = 1_800_000L
    }
}

/**
 * JumpTip 已读（BR-ATTR-21：每个用户、每个平台首次外跳前展示一次，服务端记已读；getTips / markTipRead）。已读状态按会话缓存在内存，
 * 读取失败时按「未读」保守展示（多看一次须知不影响归属）。[sessionKey] 变了（换账号、退出）就重新读。
 */
class JumpTipService(
    private val api: PageApi,
    private val sessionKey: () -> Any?,
) {
    private var cachedFor: Any? = null
    private var read: MutableSet<String>? = null

    /** 已读缓存的世代（APP-12「重新显示下单须知」，鸿蒙 R1-10）：[invalidate] 推进它，之前发出的 getTips 结果不再写回缓存。 */
    private var generation = 0L

    /** 设置页「重新显示下单须知」成功（resetTip jump_tip）：清掉已读缓存并推进世代；在途的旧 getTips 不得恢复已读。 */
    fun invalidate() {
        generation += 1
        cachedFor = null
        read = null
    }

    @Suppress("ReturnCount") // 没有会话、缓存被作废、按缓存三个出口
    suspend fun shouldShow(
        platform: String,
        owner: CallOwnership,
    ): Boolean {
        val key = sessionKey() ?: return false
        if (cachedFor != key || read == null) {
            val gen = generation
            val result = api.send(ApiCall(TradeOperations.GET_TIPS, ownership = owner))
            // 发出之后缓存被作废（重新显示下单须知）：这次结果不写回，按未读展示
            if (gen != generation) return true
            val tips = ((result as? ApiResult.Success)?.data as? JsonObject)?.get("jump_tip") as? JsonObject
            cachedFor = key
            read = tips?.filterValues { it is JsonPrimitive && it.isString }?.keys?.toMutableSet()
            if (result !is ApiResult.Success) read = null
        }
        return read?.contains(platform) != true
    }

    /** 用户点了【知道了，去X】：先本地记已读，再告诉服务端（失败不影响外跳）。 */
    suspend fun markRead(
        platform: String,
        owner: CallOwnership,
    ) {
        (read ?: mutableSetOf<String>().also { read = it }).add(platform)
        cachedFor = sessionKey()
        val body = JsonObject(mapOf("platform" to JsonPrimitive(platform))).toString()
        api.send(ApiCall(TradeOperations.MARK_TIP_READ, pathParams = mapOf("tip_key" to JUMP_TIP), body = body, ownership = owner))
    }

    private companion object {
        const val JUMP_TIP = "jump_tip"
    }
}

/** 授权凭证（bindings 请求体的一种，BR-ID-17 细则「授权方式」）。只交给 bindings，不保存、不进日志。 */
sealed interface AuthCredential {
    class WebCode(
        val code: String,
    ) : AuthCredential

    class SdkToken(
        val accessToken: String,
        val expiresIn: Long,
    ) : AuthCredential
}

/** 一次授权步骤（拉起授权页 / SDK）的结果。 */
sealed interface AuthStepResult {
    class Credential(
        val value: AuthCredential,
    ) : AuthStepResult

    data object Cancelled : AuthStepResult

    data object Failed : AuthStepResult
}

/**
 * 淘宝 web_code 授权的本端能力（App 给）：用 Custom Tab（没有就用系统浏览器）打开 auth_url，等本 App 自己的回跳
 * `couli://auth/taobao`（apps.json inbound 的 couli，由生成器登记）带回授权码。生产实现是 App 的 BrowserWebCodeAuthorizer
 * （FU-AND-TB-WEBCODE-A，D10-2717）。
 */
interface WebCodeAuthorizer {
    val available: Boolean

    suspend fun authorize(
        authUrl: String,
        state: String,
    ): AuthStepResult

    /** 由购买发起的授权：[purchase] 是发起它的那条购买待办的标识（[PurchasePendingOwner.purchaseOf]）。缺省实现丢掉标识。 */
    suspend fun authorize(
        authUrl: String,
        state: String,
        purchase: String?,
    ): AuthStepResult = authorize(authUrl, state)
}

/** 不可执行的 web_code 授权（测试与兜底用；生产装配用 App 的真实授权器）。 */
object UnavailableWebCodeAuthorizer : WebCodeAuthorizer {
    override val available: Boolean get() = false

    override suspend fun authorize(
        authUrl: String,
        state: String,
    ): AuthStepResult = AuthStepResult.Failed
}

/** bindings 请求体（BR-ID-17：只有 state、auth_method 与凭证字段）。 */
internal fun bindBody(
    state: String,
    credential: AuthCredential,
): String {
    val fields =
        linkedMapOf<String, JsonElement>("state" to JsonPrimitive(state))
    when (credential) {
        is AuthCredential.WebCode -> {
            fields["auth_method"] = JsonPrimitive(AuthMethodPicker.WEB_CODE)
            fields["code"] = JsonPrimitive(credential.code)
        }

        is AuthCredential.SdkToken -> {
            fields["auth_method"] = JsonPrimitive(AuthMethodPicker.SDK_TOKEN)
            fields["access_token"] = JsonPrimitive(credential.accessToken)
            fields["expires_in"] = JsonPrimitive(credential.expiresIn)
        }
    }
    return JsonObject(fields).toString()
}

/**
 * 点击结果确认的平台购买状态（50301 maintenance / not_launched；03 §7.4「点击时以响应为准」，A-R1-05 / 06）：按平台记下，进程里一份
 * （App 的 AppTrade），列表、详情的卡片映射与点击前核对都先读它。记下时取配置拉取的分界（[issuedMark]）；分界之后发出、已生效的配置
 * （[appliedMark] 超过分界）到达后以新配置为准，这条记录作废。只在主线程使用。
 */
class PlatformStatusOverrides(
    private val issuedMark: () -> Long,
    private val appliedMark: () -> Long,
) {
    private val marks = mutableMapOf<String, Pair<String, Long>>()
    private val listeners = mutableListOf<() -> Unit>()

    fun mark(
        platform: String,
        status: String,
    ) {
        marks[platform] = status to issuedMark()
        listeners.toList().forEach { it() }
    }

    /** 仍有效的记录；没有或已被新配置覆盖为 null。 */
    @Suppress("ReturnCount") // 没有记录、已被覆盖两个出口
    fun status(platform: String): String? {
        val (status, mark) = marks[platform] ?: return null
        if (appliedMark() > mark) {
            marks.remove(platform)
            return null
        }
        return status
    }

    /** 记录变化时通知（主线程）；返回取消订阅。 */
    fun subscribe(listener: () -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }
}
