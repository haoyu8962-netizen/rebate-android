package com.couli.app.web

import com.couli.core.bridge.BridgeCallerState
import com.couli.core.bridge.BridgeHost
import com.couli.core.bridge.BridgeOutcome
import com.couli.core.bridge.BridgePrivacy
import com.couli.core.bridge.BridgeProtocol
import com.couli.core.bridge.BridgeServices
import com.couli.core.bridge.BridgeUi
import com.couli.core.bridge.BridgeUpdateState
import com.couli.core.router.GuardDecision
import com.couli.core.router.GuardState
import com.couli.core.router.MemoryPendingBackend
import com.couli.core.router.PendingActionStore
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteNavigator
import com.couli.core.router.RouteRequest
import com.couli.core.router.Router
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateState
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * trade.openProduct（bridge.schema.json、规划/03 §4.4、BR-PROD-11）：经真实 Router 打开原生商品详情，守卫与 nav.open 相同；item_ref 原样透传，
 * 不解析、不改写。商品详情在强更未知时的只读清单里，所以未知时只读打开，低于最低版本不打开。
 */
class BridgeOpenProductTest {
    private data class Opened(
        val route: String,
        val params: JsonObject,
        val readonly: Boolean,
    )

    private val opened = mutableListOf<Opened>()
    private val replies = mutableListOf<String>()
    private var live = guard(UpdateState.OK)
    private var caller = BridgeCallerState(BridgePrivacy.CONSENTED, accountKey = "account-A", update = BridgeUpdateState.SUPPORTED)

    private val navigator =
        object : RouteNavigator {
            override fun open(
                route: String,
                params: JsonObject,
                readonly: Boolean,
            ) {
                opened += Opened(route, params, readonly)
            }

            override fun showUpgradePrompt(request: RouteRequest) = Unit

            override fun requestConsent(request: RouteRequest) = error("桥来源不弹补同意")

            override fun blocked(
                request: RouteRequest,
                decision: GuardDecision,
            ) = Unit
        }

    private val router = Router({ live }, PendingActionStore(MemoryPendingBackend()) { 0L }, navigator)

    private val services =
        object : BridgeServices by unexpected<BridgeServices>() {
            override suspend fun navOpen(
                route: String,
                params: JsonObject,
                update: String,
            ): BridgeOutcome = BridgeRouting.open(router, { live }, route, params, update)

            override fun reportRejected(
                method: String,
                code: Int,
            ) = Unit
        }

    private val host =
        BridgeHost(
            protocol = { BridgeProtocol(setOf(ORIGIN), JsonObject(emptyMap()), emptySet()) },
            caller = { caller },
            services = services,
            ui = unexpected<BridgeUi>(),
            awaitUpdate = { BridgeUpdateState.UNKNOWN },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

    private fun product(itemRef: String? = ITEM_REF): JsonObject =
        buildJsonObject {
            put("platform", "taobao")
            put("product_key", PRODUCT_KEY)
            itemRef?.let { put("item_ref", it) }
        }

    private fun call(
        params: JsonObject,
        deliver: ((String, (Boolean) -> Unit) -> Unit)? = null,
    ): JsonObject {
        val raw =
            buildJsonObject {
                put("v", 1)
                put("id", "id-${replies.size}")
                put("method", METHOD)
                put("params", params)
            }.toString()
        host.handle(raw, ORIGIN, isMainFrame = true, userGesture = false, deliver = deliver) { replies += it }
        return Json.parseToJsonElement(replies.last()).jsonObject
    }

    private fun JsonObject.code(): Int = getValue("code").jsonPrimitive.int

    @Test
    fun opensTheNativeProductPageWithTheReferenceUntouched() {
        assertTrue(METHOD in host.declaredMethods)
        val reply = call(product())
        assertEquals(0, reply.code())
        assertEquals("""{"opened":true}""", reply.getValue("data").toString())
        assertEquals(listOf(Opened("ProductDetail", product(), readonly = false)), opened)
        assertEquals(
            ITEM_REF,
            opened
                .single()
                .params
                .getValue("item_ref")
                .jsonPrimitive.content,
        )
    }

    @Test
    fun aMissingReferenceIsNotInvented() {
        assertEquals(0, call(product(itemRef = null)).code())
        assertEquals(product(itemRef = null), opened.single().params)
    }

    @Test
    fun guestsCanOpenAProduct() {
        caller = caller.copy(accountKey = null)
        live = guard(UpdateState.OK, SessionState.GUEST)
        assertEquals(0, call(product()).code())
        assertEquals("ProductDetail", opened.single().route)
    }

    @Test
    fun withoutAVersionResultTheProductOpensReadOnly() {
        for (update in listOf(BridgeUpdateState.UNKNOWN, BridgeUpdateState.CHECKING)) {
            opened.clear()
            caller = caller.copy(update = update)
            live = guard(if (update == BridgeUpdateState.UNKNOWN) UpdateState.UNKNOWN else UpdateState.CHECKING)
            assertEquals(update, 0, call(product()).code())
            assertEquals(update, listOf(Opened("ProductDetail", product(), readonly = true)), opened)
        }
    }

    @Test
    fun belowTheMinimumVersionNothingOpens() {
        caller = caller.copy(update = BridgeUpdateState.BELOW)
        live = guard(UpdateState.BELOW_MIN)
        assertEquals(90500, call(product()).code())
        assertTrue(opened.isEmpty())
    }

    @Test
    fun malformedProductsAreRefused() {
        val good = product()
        val bad =
            listOf(
                JsonObject(good - "product_key"),
                JsonObject(good - "platform"),
                JsonObject(good + ("platform" to JsonPrimitive("unknown_shop"))),
                JsonObject(good + ("product_key" to JsonPrimitive("tb"))),
                JsonObject(good + ("item_ref" to JsonPrimitive(""))),
                JsonObject(good + ("item_ref" to JsonPrimitive("r".repeat(1025)))),
                JsonObject(good + ("route" to JsonPrimitive("Withdraw"))),
            )
        for (params in bad) assertEquals(params.toString().take(120), 90002, call(params).code())
        assertTrue(opened.isEmpty())
    }

    /** 与 nav.open 相同：回复在页面里执行完再打开；这之间换了账号、或回复没有执行，就不打开。 */
    @Test
    fun theProductDoesNotOpenIfTheAccountChangedOrThePageNeverGotTheReply() {
        var settle: ((Boolean) -> Unit)? = null
        val hold: (String, (Boolean) -> Unit) -> Unit = { text, settled ->
            replies += text
            settle = settled
        }
        call(product(), hold)
        assertTrue("回复还没执行完，先不打开", opened.isEmpty())
        caller = caller.copy(accountKey = "account-B", sessionEpoch = 1L)
        assertNotNull("等页面执行完回复才打开", settle)
        settle?.invoke(true)
        assertTrue("换了账号", opened.isEmpty())

        settle = null
        call(product(), hold)
        settle?.invoke(false)
        assertTrue("回复没有执行", opened.isEmpty())

        settle = null
        call(product(), hold)
        settle?.invoke(true)
        assertEquals(1, opened.size)
    }

    private fun guard(
        update: UpdateState,
        session: SessionState = SessionState.PHONE_BOUND,
    ) = GuardState(PrivacyState.CONSENTED, update, session, environmentSettled = true, appVersion = "9.9.9", isDebugBuild = false)

    private companion object {
        const val ORIGIN = "https://h5.example.test"
        const val METHOD = "trade.openProduct"
        const val PRODUCT_KEY = "tb:AbC-123_~!"

        /** 不透明的引用：大小写、百分号编码、首尾空格、中文和符号都不能动。 */
        const val ITEM_REF = " v1.AbC%2Fd+e/=?&#~引用\"\\ "

        inline fun <reified T> unexpected(): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
                error("不该执行：${method.name}")
            } as T
    }
}
