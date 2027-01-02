package com.couli.feature.trade

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.core.network.SessionIdentity
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanOpenResult
import com.couli.core.tradejump.BaichuanOpenTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** 本地假服务（[PageApi] 替身）：记下每次调用，由测试逐个回答；归属失效的调用记为已取消。 */
internal class FakeTradeApi : PageApi {
    class Pending(
        val call: ApiCall,
        val result: CompletableDeferred<ApiResult>,
    )

    val calls = mutableListOf<Pending>()
    val cancelled = mutableListOf<CallOwnership>()

    override suspend fun send(call: ApiCall): ApiResult {
        val pending = Pending(call, CompletableDeferred())
        calls += pending
        return pending.result.await()
    }

    override fun cancelOwned(owner: CallOwnership) {
        cancelled += owner
    }

    override fun epochs(): CallEpochs = CallEpochs(0, 0)

    fun ops(): List<String> = calls.map { it.call.operationId }

    fun last(op: String): Pending = calls.last { it.call.operationId == op }

    fun succeed(
        pending: Pending,
        data: String,
    ) {
        pending.result.complete(ApiResult.Success(Json.parseToJsonElement(data), TRACE, pending.call.idempotencyKey))
    }

    fun fail(
        pending: Pending,
        code: Int,
        data: String = "{}",
        disableMillis: Long? = null,
    ) {
        val kind = if (disableMillis != null) ErrorEffectKind.DISABLE_BUTTON else ErrorEffectKind.PAGE_ACTION
        val effect = ErrorEffect(code, kind, ReplayMode.NONE, registerPending = false, disableMillis = disableMillis)
        pending.result.complete(
            ApiResult.Failure(code, "", Json.parseToJsonElement(data).jsonObject, TRACE, effect, pending.call.idempotencyKey),
        )
    }

    companion object {
        const val TRACE = "trace-000321"
    }
}

/** 外跳端口替身：记下每次拉起，按设定返回。 */
internal class FakePorts(
    var installed: String = "unknown",
    var appLaunches: Boolean = false,
    var browserOpens: Boolean = true,
) : JumpPorts {
    val launched = mutableListOf<String>()

    /** 系统收不收这次剪贴板写入。 */
    var copySucceeds = true

    /** 请求写进剪贴板的内容（按顺序）。 */
    val copied: List<String> get() = launched.filter { it.startsWith("copy:") }.map { it.removePrefix("copy:") }

    override fun installed(platform: String): String = installed

    override fun launchApp(
        type: String,
        value: String,
    ): Boolean {
        launched += "$type:$value"
        return appLaunches
    }

    override fun openBrowser(url: String): Boolean {
        launched += "browser:$url"
        return browserOpens
    }

    override fun copy(text: String): Boolean {
        launched += "copy:$text"
        return copySucceeds
    }
}

/** 百川替身：默认不可用（与生产的不可用实现同样，初始化失败）；[sdkToken] 时支持换令牌，[auth] 为授权结果。 */
internal class FakeBaichuan(
    var available: Boolean = false,
    var sdkToken: Boolean = false,
    var auth: BaichuanAuthResult = BaichuanAuthResult.Failed,
) : BaichuanAdapter {
    var authorizations = 0

    /** 每次 sdk_token 授权交进来的 appKey（按调用顺序；D10-3717 Q11）。 */
    val appKeys = mutableListOf<String>()

    var retries = 0

    override val ready: Boolean get() = available

    override fun initialize(): Boolean = available

    override fun retryInitIfFailed(): Boolean {
        retries += 1
        return available
    }

    override suspend fun open(target: BaichuanOpenTarget): BaichuanOpenResult =
        if (available) BaichuanOpenResult.LAUNCHED else BaichuanOpenResult.INIT_FAILED

    override val supportsSdkToken: Boolean get() = sdkToken

    override suspend fun authorize(appKey: String): BaichuanAuthResult {
        authorizations += 1
        appKeys += appKey
        return auth
    }
}

/** web_code 授权替身。 */
internal class FakeWebCode(
    override var available: Boolean = true,
    var result: AuthStepResult = AuthStepResult.Credential(AuthCredential.WebCode("fixture-web-code")),
) : WebCodeAuthorizer {
    val urls = mutableListOf<String>()

    override suspend fun authorize(
        authUrl: String,
        state: String,
    ): AuthStepResult {
        urls += authUrl
        return result
    }
}

/** 页面环境替身。 */
internal class FakeEnv(
    var loggedIn: Boolean = true,
    var status: String? = "on",
    var basic: Boolean = false,
) : PurchaseEnv {
    val opened = mutableListOf<Pair<String, JsonObject>>()
    var card: JsonObject? = null

    /** 其它卡（同页的别的商品）。 */
    val others = mutableListOf<JsonObject>()

    /** 重取过的卡（按调用顺序）。 */
    val refetchedCards = mutableListOf<JsonObject>()
    val refetched: Int get() = refetchedCards.size

    /** 每次重取给的落卡方式（补齐 / 重新加载）。 */
    val merges = mutableListOf<(JsonObject, JsonObject) -> JsonObject>()

    /** 模拟重取结果到达：按那次重取给的落卡方式把 [fresh] 落到页面上的卡。 */
    fun answerRefetch(
        fresh: JsonObject,
        index: Int = merges.lastIndex,
    ) {
        val target = refetchedCards[index]
        val merge = merges[index]
        card = card?.let { if (CardPatch.sameCard(it, target)) merge(it, fresh) else it }
        others.replaceAll { if (CardPatch.sameCard(it, target)) merge(it, fresh) else it }
    }

    /** 点击结果确认的平台状态（50301）。 */
    val marked = mutableMapOf<String, String>()
    var consentRequests = 0

    /** 此刻的会员账号（缺省 null，与接口缺省相同）。 */
    var member: String? = null

    /** 此刻能不能确认会话身份；false 时账号读不出（与生产的会话读取相同）。 */
    var identityKnown: Boolean = true

    override fun loggedIn(): Boolean = loggedIn

    override fun account(): String? = member.takeIf { identityKnown }

    /** 第几次登录（同一个人退出再登录也会变）。 */
    var loginEpoch: Long = 0

    override fun identity(): SessionIdentity = SessionIdentity(identityKnown, account(), loginEpoch = loginEpoch, partition = null)

    override fun basicMode(): Boolean = basic

    override fun requestConsent() {
        consentRequests += 1
    }

    override fun platformStatus(platform: String): String? = marked[platform] ?: status

    override fun markPlatformStatus(
        platform: String,
        status: String,
    ) {
        marked[platform] = status
    }

    override fun updateCard(
        target: JsonObject,
        transform: (JsonObject) -> JsonObject,
    ) {
        card = card?.let { if (CardPatch.sameCard(it, target)) transform(it) else it }
        others.replaceAll { if (CardPatch.sameCard(it, target)) transform(it) else it }
    }

    override fun open(
        route: String,
        params: JsonObject,
    ) {
        opened += route to params
    }

    override fun refetchCard(
        target: JsonObject,
        merge: (JsonObject, JsonObject) -> JsonObject,
    ) {
        refetchedCards += target
        merges += merge
    }

    /** 交给发起页的「买不了」结论：商品与错误码（按到达顺序）。 */
    val cannotBuy = mutableListOf<Pair<JsonObject, Int>>()

    /** 每次交结论时要不要提示（与 [cannotBuy] 一一对应）。 */
    val silences = mutableListOf<Boolean>()

    /** 别的页面已经知道这件商品买不了。 */
    var unbuyable = false

    override fun unbuyable(card: JsonObject): Boolean = unbuyable

    override fun cannotBuy(
        card: JsonObject,
        code: Int,
        silent: Boolean,
    ) {
        cannotBuy += card to code
        silences += silent
    }

    /** 发起页是列表（先打开详情再说原因）；缺省是详情页。 */
    var listPage = false
    val stops = mutableListOf<Pair<JsonObject, PurchaseStop>>()

    override fun explainInDetail(
        card: JsonObject,
        stop: PurchaseStop,
    ): Boolean {
        if (listPage) stops += card to stop
        return listPage
    }

    /** 登记过的外跳（按调用顺序）。 */
    val jumps = mutableListOf<String>()

    override fun jumped(platform: String) {
        jumps += platform
    }
}

/** 测试数据。 */
internal object TradeFixtures {
    fun card(
        platform: String = "taobao",
        linkId: String = "link-1",
        rebateMax: Long = 234,
        id: String = "c1",
    ): JsonObject =
        Json
            .parseToJsonElement(
                """{"card_id":"$id","product_key":"tb:$id","item_ref":"v1.r","platform":"$platform","title":"milk","price_fen":5678,""" +
                    """"coupon_fen":1000,"final_price_fen":4678,"est_net_price_fen":4555,""" +
                    """"rebate_min_fen":123,"rebate_max_fen":$rebateMax,""" +
                    """"rebate_basis":"normal","link_id":"$linkId","cta":{"text_key":"btn.buy.coupon"},"benefit_tags":["有券"],""" +
                    """"disclaimer_keys":["price_basis","rebate_estimate"],"availability":"ok"}""",
            ).jsonObject

    /** 方案；[expireAt] 缺省为测试时钟（[NOW]）之后很久。 */
    fun plan(
        vararg steps: Pair<String, String>,
        expireAt: String = "2026-10-02T09:45:00+08:00",
    ): String {
        val all = steps.map { (type, value) -> """{"type":"$type","value":"$value"${if (type == "sdk") sdkUrl(value) else ""}}""" }
        return """{"primary":${all.first()},"fallbacks":[${all.drop(1).joinToString(",")}],"expire_at":"$expireAt"}"""
    }

    /** sdk 步骤必带的打开指令（契约 JumpStep.sdk，BaichuanOpen 的 url 分支）。 */
    private fun sdkUrl(url: String) = ""","sdk":{"provider":"baichuan","open_by":"url","url":"$url"}"""

    /** 测试墙上时钟：2026-10-02T09:30:00+08:00（方案 expire_at 09:45 之前）。 */
    val NOW: Long =
        java.time.OffsetDateTime
            .parse("2026-10-02T09:30:00+08:00")
            .toInstant()
            .toEpochMilli()

    @Suppress("LongParameterList") // open 响应的字段逐项
    fun openResult(
        attempt: String = "attempt-1",
        plan: String = plan("scheme" to "demo-app://item"),
        priceChanged: Boolean = false,
        newFinal: Long = 4678,
        newLink: String? = null,
        newMax: Long = 234,
        newMin: Long = 123,
        cause: String? = null,
        availability: String = "ok",
        requoteFailed: Boolean = false,
    ): String {
        val link = newLink?.let { "\"$it\"" } ?: "null"
        val c = cause?.let { "\"$it\"" } ?: "null"
        return """{"attempt_id":"$attempt","jump":$plan,"price_changed":$priceChanged,"old_final_price_fen":4678,""" +
            """"new_final_price_fen":$newFinal,"new_link_id":$link,"requote_failed":$requoteFailed,"new_rebate_min_fen":$newMin,""" +
            """"new_rebate_max_fen":$newMax,"no_rebate_cause":$c,"availability":"$availability","quoted_at":"2026-10-02T09:30:05+08:00"}"""
    }
}
