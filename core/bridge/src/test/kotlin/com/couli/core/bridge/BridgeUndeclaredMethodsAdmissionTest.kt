package com.couli.core.bridge

import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本端没实现（[BridgeHost.NOT_IMPLEMENTED_TASKS]）或这台设备做不了、因此不声明的方法的原生协议准入：H5 SDK 看不到声明就自己回 90001，请求不再到原生，
 * 一致性页（feature:web 的 ConformancePageTest）也就验不到这里。绕开 SDK 直接发消息的页面仍会到原生，判定要照契约：登录 90401 → 手势 90404 →
 * 参数 90002 → 方法自身白名单 90403，全部通过才是「本端没有」90001。用例与参数照锁定的一致性页逐条抄（id 相同），能力实现一个都不得执行。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BridgeUndeclaredMethodsAdmissionTest {
    /** [id] 是一致性页的用例 id（方法名/类别/变体）；缺省是已登录、刚点击过。 */
    private data class Case(
        val id: String,
        val params: String,
        val code: Int,
        val loggedIn: Boolean = true,
        val gesture: Boolean = true,
    ) {
        val method: String get() = id.substringBefore('/')
    }

    private val rejected = mutableListOf<Pair<String, Int>>()

    /** 能力替身：除了记被拒的调用，任何能力被执行都是错。 */
    private val services =
        Proxy.newProxyInstance(BridgeServices::class.java.classLoader, arrayOf(BridgeServices::class.java)) { _, method, args ->
            check(method.name == "reportRejected") { "没实现的方法不得执行能力：${method.name}" }
            rejected += args[0] as String to args[1] as Int
            Unit
        } as BridgeServices

    private val ui =
        Proxy.newProxyInstance(BridgeUi::class.java.classLoader, arrayOf(BridgeUi::class.java)) { _, method, _ ->
            error("没实现的方法不得动界面：${method.name}")
        } as BridgeUi

    private fun answer(case: Case): Int {
        val replies = mutableListOf<String>()
        val scope = TestScope(StandardTestDispatcher())
        val account = if (case.loggedIn) "account-A" else null
        val host =
            BridgeHost(
                protocol = { BridgeProtocol(setOf(ORIGIN), LINK_PATTERNS, setOf(SHARE_DOMAIN)) },
                caller = { BridgeCallerState(BridgePrivacy.CONSENTED, accountKey = account, update = BridgeUpdateState.SUPPORTED) },
                services = services,
                ui = ui,
                awaitUpdate = { BridgeUpdateState.SUPPORTED },
                scope = scope,
                unavailable = UNAVAILABLE,
            )
        assertTrue("${case.id}：前提是没有声明给 H5", case.method !in host.declaredMethods)
        val raw = """{"v":1,"id":"id-1","method":"${case.method}","params":${case.params}}"""
        host.handle(raw, ORIGIN, isMainFrame = true, userGesture = case.gesture) { replies += it }
        scope.runCurrent()
        return Json
            .parseToJsonElement(replies.single())
            .jsonObject
            .getValue("code")
            .jsonPrimitive.int
    }

    @Test
    fun undeclaredMethodsAreStillJudgedByTheContractWhenTheyReachNative() {
        // UNAVAILABLE 里的方法这里按「这台设备做不了」判：准入照旧，通过后也是 90001
        assertEquals("名单里的每个方法都有用例", BridgeHost.NOT_IMPLEMENTED_TASKS.keys + UNAVAILABLE, CASES.map { it.method }.toSet())
        assertEquals("用例 id 不重复", CASES.size, CASES.map { it.id }.toSet().size)
        assertEquals(CASES.associate { it.id to it.code }, CASES.associate { it.id to answer(it) })
        assertEquals("被拒的每一次都记 bridge_call", CASES.map { it.method to it.code }, rejected)
    }

    private companion object {
        const val ORIGIN = "https://h5.example.test"
        val UNAVAILABLE = setOf("media.saveImage", "media.previewImage", "share.open", "trade.openProduct")
        const val SHARE_DOMAIN = "s.example.test"
        const val PRODUCT = """{"platform":"taobao","product_key":"conformance-probe"}"""
        const val AUTHORIZE = """{"platform":"taobao"}"""
        const val IMAGES = """{"urls":["https://example.com/conformance.png"]}"""
        const val SHARE_IMAGE = """{"content":{"type":"image","images":["https://example.com/conformance.png"]}}"""

        /** 与一致性页测试用的示例规则相同（契约 openapi GET /v1/config 的示例）。 */
        val LINK_PATTERNS: JsonObject =
            Json
                .parseToJsonElement(
                    """{"version":"2026100401","rules":[{"platform":"taobao","category":"union_host",""" +
                        """"hosts":["taobao.example.test"],"path_patterns":[]}]}""",
                ).jsonObject

        fun openApp(target: String) = """{"target":"$target","url":"https://example.com/conformance"}"""

        fun shareLink(url: String) = """{"content":{"type":"link","url":"$url","title":"conformance"}}"""

        val TRADE =
            listOf(
                Case("trade.openProduct/normal", PRODUCT, BridgeCode.NOT_SUPPORTED),
                Case("trade.openProduct/bad_params", """{"product_key":"conformance-probe"}""", BridgeCode.INVALID_PARAMS),
                Case("trade.convertAndOpen/normal", PRODUCT, BridgeCode.NOT_SUPPORTED),
                Case("trade.convertAndOpen/bad_params", """{"platform":0,"product_key":"p"}""", BridgeCode.INVALID_PARAMS),
                Case("trade.convertAndOpen/no_gesture", PRODUCT, BridgeCode.GESTURE_MISSING, gesture = false),
                Case("trade.convertAndOpen/negative/logged_out", PRODUCT, BridgeCode.NOT_LOGGED_IN, loggedIn = false),
                Case("trade.authorize/normal", AUTHORIZE, BridgeCode.NOT_SUPPORTED),
                Case("trade.authorize/bad_params", "{}", BridgeCode.INVALID_PARAMS),
                Case("trade.authorize/no_gesture", AUTHORIZE, BridgeCode.GESTURE_MISSING, gesture = false),
                Case("trade.authorize/negative/logged_out", AUTHORIZE, BridgeCode.NOT_LOGGED_IN, loggedIn = false),
            )

        /** ext.openApp 没有 normal：契约 apps.json 的目标全是 trade_only，一律 90403（页面的 timeout 用例也是 taobao 目标，同样先判 90403）。 */
        val OPEN_APP =
            listOf(
                Case("ext.openApp/bad_params", """{"url":"https://example.com/conformance"}""", BridgeCode.INVALID_PARAMS),
                Case("ext.openApp/timeout", openApp("taobao"), BridgeCode.NOT_ALLOWED),
                Case("ext.openApp/negative/logged_out", openApp("taobao"), BridgeCode.NOT_LOGGED_IN, loggedIn = false),
                Case("ext.openApp/negative/trade_only/taobao", openApp("taobao"), BridgeCode.NOT_ALLOWED, gesture = false),
                Case("ext.openApp/negative/trade_only/jd", openApp("jd"), BridgeCode.NOT_ALLOWED, gesture = false),
                Case("ext.openApp/negative/trade_only/pdd", openApp("pdd"), BridgeCode.NOT_ALLOWED, gesture = false),
            )

        val MEDIA_AND_SHARE =
            listOf(
                Case("media.saveImage/normal", IMAGES, BridgeCode.NOT_SUPPORTED),
                Case("media.saveImage/bad_params", "{}", BridgeCode.INVALID_PARAMS),
                Case("media.saveImage/negative/logged_out", IMAGES, BridgeCode.NOT_LOGGED_IN, loggedIn = false),
                Case("media.previewImage/normal", IMAGES, BridgeCode.NOT_SUPPORTED),
                Case("media.previewImage/bad_params", "{}", BridgeCode.INVALID_PARAMS),
                Case("share.open/normal", SHARE_IMAGE, BridgeCode.NOT_SUPPORTED),
                Case("share.open/bad_params", "{}", BridgeCode.INVALID_PARAMS),
                Case("share.open/negative/logged_out", SHARE_IMAGE, BridgeCode.NOT_LOGGED_IN, loggedIn = false),
            )

        val SHARE_LINKS =
            listOf(
                "platform_link/taobao.example.test/base" to "https://taobao.example.test/",
                "platform_link/taobao.example.test/host_case" to "https://TAOBAO.EXAMPLE.TEST/",
                "platform_link/taobao.example.test/trailing_dot" to "https://taobao.example.test./",
                "platform_link/taobao.example.test/default_port" to "https://taobao.example.test:443/",
                "platform_link/taobao.example.test/percent_host" to "https://%74aobao.example.test/",
                "platform_link/taobao.example.test/percent_path" to "https://taobao.example.test/%70roduct",
                "share_domain/s.example.test/not_share_page" to "https://s.example.test/__conformance_not_a_share_page__",
            ).map { (id, url) -> Case("share.open/negative/$id", shareLink(url), BridgeCode.NOT_ALLOWED, gesture = false) }

        val CASES: List<Case> = TRADE + OPEN_APP + MEDIA_AND_SHARE + SHARE_LINKS
    }
}
