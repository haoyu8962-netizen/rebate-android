package com.couli.core.router

import com.couli.generated.RouteEntry
import com.couli.generated.Routes
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 负责人 2026-12-18 不做找回订单（规划变更记录 20261218 §1「找回页」行、§6；对照 iOS RouterRetiredRouteTests）：App 内（含运营配置）、推送、深链、
 * 桥、已登记的 pending_action 里的 FindOrder 都落到无参数的 Help，守卫、登记与执行都按 Help 走，不登记 FindOrder 的待办。
 */
class RouterRetiredRouteTest {
    private class Opened(
        val route: String,
        val params: JsonObject,
        val readonly: Boolean,
    )

    private val opened = mutableListOf<Opened>()
    private val others = mutableListOf<String>()
    private val navigator =
        object : RouteNavigator {
            override fun open(
                route: String,
                params: JsonObject,
                readonly: Boolean,
            ) {
                opened += Opened(route, params, readonly)
            }

            override fun showUpgradePrompt(request: RouteRequest) {
                others += "upgrade"
            }

            override fun requestConsent(request: RouteRequest) {
                others += "consent"
            }

            override fun blocked(
                request: RouteRequest,
                decision: GuardDecision,
            ) {
                others += "blocked:${decision.reason}"
            }
        }

    private var privacy = PrivacyState.CONSENTED
    private var update = UpdateState.OK
    private var session = SessionState.GUEST
    private val backend = MemoryPendingBackend()
    private val store = PendingActionStore(backend) { 0L }
    private val router = Router(::guard, store, navigator)

    private val none = JsonObject(emptyMap())
    private val legacyParams =
        JsonObject(mapOf("order_no" to JsonPrimitive("3712345678901234567"), "platform" to JsonPrimitive("taobao")))

    private fun guard() = GuardState(privacy, update, session, environmentSettled = true, appVersion = "1.0.0", isDebugBuild = false)

    private fun lastSource(): String? {
        val outcome = router.lastOutcome.value
        return outcome?.request?.source
    }

    private fun landedOnHelp(label: String) {
        assertEquals("$label：只打开 Help", listOf("Help"), opened.map { it.route })
        assertEquals("$label：参数丢弃", none, opened.single().params)
        assertTrue("$label：不进补同意、升级、拒绝", others.isEmpty())
        assertNull("$label：不留待办", backend.read())
        opened.clear()
    }

    private fun savePending(params: JsonObject?) {
        val payload = mutableMapOf<String, JsonElement>("route" to JsonPrimitive("FindOrder"))
        params?.let { payload["params"] = it }
        assertTrue(store.save(PendingActionStore.OPEN_ROUTE, JsonObject(payload), origin = RouteSource.PUSH.raw))
    }

    @Test
    fun tableMapsFindOrderToARouteThatIsNotRetiredItself() {
        assertEquals(mapOf("FindOrder" to "Help"), RetiredRoutes.all)
        assertNotNull("前提：契约仍登记 FindOrder", Routes.spec("FindOrder"))
        for ((old, new) in RetiredRoutes.all) {
            assertNotNull("$old 的新落点在路由表里", Routes.spec(new))
            assertFalse("$old 的新落点自己没有停用", new in RetiredRoutes.all)
        }
    }

    @Test
    fun everySourceLandsOnHelpWithoutParamsForEverySession() {
        val sources = listOf(RouteSource.IN_APP, RouteSource.PUSH, RouteSource.DEEPLINK, RouteSource.BRIDGE, RouteSource.PENDING_ACTION)
        for (state in listOf(SessionState.GUEST, SessionState.LOGGED_IN, SessionState.PHONE_BOUND)) {
            session = state
            for (source in sources) {
                for (params in listOf(none, legacyParams)) {
                    val decision = router.open(RouteRequest("FindOrder", params, source))
                    assertEquals("$state $source", GuardKind.OPEN, decision.kind)
                    assertEquals("$state $source：来源不变", source.raw, lastSource())
                    landedOnHelp("$state $source")
                }
            }
        }
    }

    /** 基本模式能到 Help：App 内不弹补同意，外部来源不拒绝；强更未知时外部来源只读打开。 */
    @Test
    fun basicModeAndUnknownUpdateReachHelp() {
        privacy = PrivacyState.BASIC_MODE
        for (source in listOf(RouteSource.IN_APP, RouteSource.PUSH, RouteSource.DEEPLINK, RouteSource.BRIDGE)) {
            router.open(RouteRequest("FindOrder", legacyParams, source))
            landedOnHelp("基本模式 $source")
        }
        privacy = PrivacyState.CONSENTED
        update = UpdateState.UNKNOWN
        assertEquals(GuardKind.OPEN_READONLY, router.open(RouteRequest("FindOrder", none, RouteSource.DEEPLINK)).kind)
        landedOnHelp("强更未知")
    }

    /** 深链：旧参数按旧路由校验会被判不合格，先换再校验；格式本身不合法的链接照旧不认。 */
    @Test
    fun deepLinksWithOldParamsParseToHelp() {
        assertFalse("前提：FindOrder 不声明 deeplink", RouteEntry.DEEPLINK in Routes.spec("FindOrder")!!.entries)
        val config = DeepLinkConfig(schemes = listOf("couli-test"), hosts = listOf("l.example.test"))
        val links = listOf("couli-test://r/FindOrder", "https://l.example.test/r/FindOrder?order_no=371234&platform=taobao")
        for (link in links) {
            val request = DeepLinkParser.parse(link, config)
            assertEquals(link, RouteRequest("Help", none, RouteSource.DEEPLINK), request)
            router.open(request!!)
            landedOnHelp(link)
        }
        assertNull("重复参数名照旧不认", DeepLinkParser.parse("couli-test://r/FindOrder?a=1&a=2", config))
    }

    @Test
    fun pushLookupReturningFindOrderLandsOnHelp() {
        session = SessionState.PHONE_BOUND
        val landing = PushLanding(lookup = { PushLookupResult.Found("FindOrder", legacyParams) })
        val resolved = runBlocking { landing.resolve("m-1", SessionState.PHONE_BOUND) }
        assertEquals(PushLandingResult.Open(RouteRequest("Help", none, RouteSource.PUSH)), resolved)
        runBlocking { router.openPush("m-1", landing) }
        landedOnHelp("推送回查")
    }

    /** 升级前登记的 FindOrder 待办：登录后（或仍是游客时）恢复都落到 Help，执行一次后删除。 */
    @Test
    fun legacyPendingRecordsResumeAsHelp() {
        for (state in listOf(SessionState.GUEST, SessionState.PHONE_BOUND)) {
            session = state
            for (params in listOf(null, legacyParams)) {
                savePending(params)
                assertEquals(GuardKind.OPEN, router.resumePending()?.kind)
                landedOnHelp("$state 待办 $params")
                assertNull("只执行一次", router.resumePending())
                assertTrue(opened.isEmpty())
            }
        }
    }

    /** 恢复前的额外核对（手机号级路由）看到的也是新落点。 */
    @Test
    fun resumeGateSeesTheReplacedRequest() {
        session = SessionState.PHONE_BOUND
        savePending(legacyParams)
        val seen = mutableListOf<RouteRequest>()
        router.resumeGate = { request ->
            seen += request
            true
        }
        router.resumePending()
        assertEquals(listOf(RouteRequest("Help", none, RouteSource.PENDING_ACTION)), seen)
    }

    @Test
    fun helpKeepsItsOwnParams() {
        val params = JsonObject(mapOf("article_id" to JsonPrimitive("price-compare")))
        router.open(RouteRequest("Help", params, RouteSource.IN_APP))
        assertEquals(params, opened.single().params)
    }
}
