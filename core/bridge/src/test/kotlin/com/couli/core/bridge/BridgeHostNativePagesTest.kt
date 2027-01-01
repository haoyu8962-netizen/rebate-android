package com.couli.core.bridge

import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 宿主这一层：客服只在同意后声明（规划/03 §5.2）；media.previewImage 与 share.open 的准入、强更守卫和归属（bridge.schema.json、03 §4.4、04 §9）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BridgeHostNativePagesTest {
    private data class Share(
        val channel: String?,
        val content: JsonObject,
        val validity: BridgeCallValidity,
    )

    private val scope = TestScope(StandardTestDispatcher())
    private val replies = mutableListOf<String>()
    private val rejected = mutableListOf<Pair<String, Int>>()
    private val previews = mutableListOf<Pair<List<String>, Int>>()
    private val shares = mutableListOf<Share>()
    private var shareAnswer = CompletableDeferred<BridgeOutcome>()
    private val privacyChanges = MutableStateFlow(0)
    private var state = BridgeCallerState(BridgePrivacy.CONSENTED, accountKey = "account-A", update = BridgeUpdateState.SUPPORTED)

    /** 只接分享与埋点；别的能力被执行都是错。 */
    private val services =
        object : BridgeServices by unexpected<BridgeServices>() {
            override suspend fun share(
                channel: String?,
                content: JsonObject,
                validity: BridgeCallValidity,
            ): BridgeOutcome {
                shares += Share(channel, content, validity)
                return shareAnswer.await()
            }

            override fun reportRejected(
                method: String,
                code: Int,
            ) {
                rejected += method to code
            }
        }

    private val ui =
        object : BridgeUi by unexpected<BridgeUi>() {
            override fun previewImages(
                urls: List<String>,
                index: Int,
            ) {
                previews += urls to index
            }
        }

    private val host =
        BridgeHost(
            protocol = { BridgeProtocol(setOf(ORIGIN), LINK_PATTERNS, setOf(SHARE_DOMAIN)) },
            caller = { state },
            services = services,
            ui = ui,
            awaitUpdate = { BridgeUpdateState.UNKNOWN },
            scope = scope,
            configChanges = privacyChanges,
        )

    private fun call(
        method: String,
        params: String,
        mainFrame: Boolean = true,
        origin: String = ORIGIN,
    ): JsonObject? {
        val before = replies.size
        val raw = """{"v":1,"id":"id-$before-${previews.size}-${shares.size}","method":"$method","params":$params}"""
        host.handle(raw, origin, mainFrame, userGesture = false) { replies += it }
        scope.runCurrent()
        return replies.drop(before).lastOrNull()?.let { Json.parseToJsonElement(it).jsonObject }
    }

    private fun JsonObject?.code(): Int? =
        this
            ?.getValue("code")
            ?.jsonPrimitive
            ?.int

    @Test
    fun customerServiceIsOfferedOnlyAfterConsentAndNothingElseChanges() {
        val consented = host.declaredMethods
        assertTrue("前提：同意后有客服", CS_OPEN in consented)
        for (privacy in listOf(BridgePrivacy.BASIC_MODE, BridgePrivacy.NOT_DECIDED)) {
            state = state.copy(privacy = privacy, accountKey = null)
            assertEquals(privacy, consented - CS_OPEN, host.declaredMethods)
        }
        state = state.copy(privacy = BridgePrivacy.CONSENTED)
        assertEquals("游客也能联系客服", consented, host.declaredMethods)
    }

    @Test
    fun aConsentChangeSendsTheNewListToTheOpenPage() {
        val pushed = mutableListOf<List<String>>()
        host.watchDeclaredMethods { pushed += it }
        scope.runCurrent()
        assertTrue(CS_OPEN in pushed.last())
        state = state.copy(privacy = BridgePrivacy.BASIC_MODE)
        privacyChanges.value += 1
        scope.runCurrent()
        assertFalse("撤回同意：开着的页面收起客服", CS_OPEN in pushed.last())
        state = state.copy(privacy = BridgePrivacy.CONSENTED)
        privacyChanges.value += 1
        scope.runCurrent()
        assertTrue("重新同意：开着的页面又能联系客服", CS_OPEN in pushed.last())
    }

    @Test
    fun previewImageShowsTheSameLinksFromTheAskedPosition() {
        assertTrue(PREVIEW in host.declaredMethods)
        assertEquals(0, call(PREVIEW, """{"urls":["$IMAGE_A","$IMAGE_B"],"index":1}""").code())
        assertEquals(0, call(PREVIEW, """{"urls":["$IMAGE_A"]}""").code())
        assertEquals("没说从第几张开始就从第一张", listOf(listOf(IMAGE_A, IMAGE_B) to 1, listOf(IMAGE_A) to 0), previews)
    }

    /** L0、只读：游客、基本模式、版本检查没结果时都能看图。 */
    @Test
    fun previewImageWorksWithoutLoginConsentOrAVersionResult() {
        val states =
            listOf(
                state.copy(accountKey = null),
                state.copy(accountKey = null, privacy = BridgePrivacy.BASIC_MODE),
                state.copy(update = BridgeUpdateState.UNKNOWN),
            )
        for (each in states) {
            state = each
            assertEquals("$each", 0, call(PREVIEW, """{"urls":["$IMAGE_A"]}""").code())
        }
        assertEquals(states.size, previews.size)
    }

    @Test
    fun previewImageRefusesAnythingButHttpsAndMalformedLists() {
        val tooMany = List(21) { "\"$IMAGE_A\"" }.joinToString(",")
        val bad =
            listOf(
                """{"urls":["http://img.example.test/a.png"]}""",
                """{"urls":["$IMAGE_A","http://img.example.test/b.png"]}""",
                """{"urls":["file:///sdcard/a.png"]}""",
                """{"urls":["data:image/png;base64,AAAA"]}""",
                """{"urls":["content://media/1"]}""",
                """{"urls":[]}""",
                """{"urls":[$tooMany]}""",
                """{"urls":["$IMAGE_A"],"index":-1}""",
                """{"urls":["$IMAGE_A"],"index":0.5}""",
                """{"urls":["$IMAGE_A"],"index":"0"}""",
                """{"urls":["$IMAGE_A"],"title":"x"}""",
                "{}",
            )
        for (params in bad) assertEquals(params.take(80), 90002, call(PREVIEW, params).code())
        assertEquals(90403, call(PREVIEW, """{"urls":["$IMAGE_A"]}""", mainFrame = false).code())
        assertEquals(90403, call(PREVIEW, """{"urls":["$IMAGE_A"]}""", origin = "https://foreign.example.test").code())
        assertTrue("有一张不合规就整次不打开", previews.isEmpty())
    }

    @Test
    fun belowTheMinimumVersionNothingOpens() {
        state = state.copy(update = BridgeUpdateState.BELOW)
        assertEquals(90500, call(PREVIEW, """{"urls":["$IMAGE_A"]}""").code())
        assertEquals(90500, call(SHARE, SHARE_LINK).code())
        assertTrue(previews.isEmpty() && shares.isEmpty())
    }

    @Test
    fun shareHandsOverTheContentUnchangedAndWaitsAsLongAsThePanelIsOpen() {
        assertTrue(SHARE in host.declaredMethods)
        assertEquals("面板还开着，不回也不超时", null, call(SHARE, """{"channel":"system","content":$LINK_CONTENT}"""))
        scope.advanceTimeBy(LONG_WAIT_MS)
        scope.runCurrent()
        assertTrue(replies.isEmpty())
        assertEquals("system", shares.single().channel)
        assertEquals(Json.parseToJsonElement(LINK_CONTENT).jsonObject, shares.single().content)
        shareAnswer.complete(BridgeOutcome.Ok(JsonObject(mapOf("shared" to JsonPrimitive(true)))))
        scope.runCurrent()
        assertEquals(1, replies.size)
        assertEquals("""{"shared":true}""", reply().getValue("data").toString())
    }

    @Test
    fun shareWithoutAChannelSaysSo() {
        call(SHARE, SHARE_LINK)
        assertEquals(listOf<String?>(null), shares.map { it.channel })
    }

    @Test
    fun closingThePanelIsReportedAsCancelledAndTheUserCanTryAgain() {
        shareAnswer.complete(BridgeOutcome.Fail(BridgeCode.CANCELLED))
        assertEquals(90004, call(SHARE, SHARE_LINK).code())
        shareAnswer = CompletableDeferred(BridgeOutcome.Ok(JsonObject(mapOf("shared" to JsonPrimitive(true)))))
        assertEquals(0, call(SHARE, SHARE_LINK).code())
        assertEquals(2, shares.size)
    }

    @Test
    fun shareNeverStartsForGuestsWithoutConsentOrWithoutAVersionResult() {
        val signedIn = state
        state = signedIn.copy(accountKey = null)
        assertEquals(90401, call(SHARE, SHARE_LINK).code())
        state = signedIn.copy(privacy = BridgePrivacy.BASIC_MODE, accountKey = null)
        assertEquals(90403, call(SHARE, SHARE_LINK).code())
        state = signedIn.copy(update = BridgeUpdateState.UNKNOWN)
        assertEquals(90500, call(SHARE, SHARE_LINK).code())
        state = signedIn
        assertEquals(90403, call(SHARE, SHARE_LINK, origin = "https://foreign.example.test").code())
        assertEquals(90403, call(SHARE, SHARE_LINK, mainFrame = false).code())
        assertTrue(shares.isEmpty())
    }

    @Test
    fun aResultThatArrivesAfterTheAccountOrPageChangedIsNotDelivered() {
        val shared = BridgeOutcome.Ok(JsonObject(mapOf("shared" to JsonPrimitive(true))))
        val changes =
            listOf<Pair<String, () -> Unit>>(
                "换了账号" to { state = state.copy(accountKey = "account-B", sessionEpoch = state.sessionEpoch + 1) },
                // App 撤回同意时同时作废全部宿主的在途调用
                "撤回同意" to {
                    state = state.copy(privacy = BridgePrivacy.BASIC_MODE)
                    host.invalidate()
                },
                "页面关闭" to { host.invalidate() },
            )
        for ((name, change) in changes) {
            state = state.copy(privacy = BridgePrivacy.CONSENTED)
            shareAnswer = CompletableDeferred()
            replies.clear()
            shares.clear()
            call(SHARE, SHARE_LINK)
            assertEquals("$name：前提是已经开始分享", 1, shares.size)
            assertTrue("$name：开始时有效", shares.single().validity.stillValid())
            change()
            assertFalse("$name：实现据此停下", shares.single().validity.stillValid())
            shareAnswer.complete(shared)
            scope.runCurrent()
            assertEquals(name, 90500, reply().code())
            assertFalse("$name：不告诉旧页面已分享", "shared" in replies.single())
        }
    }

    private fun reply(): JsonObject = Json.parseToJsonElement(replies.last()).jsonObject

    private companion object {
        const val ORIGIN = "https://h5.example.test"
        const val SHARE_DOMAIN = "s.example.test"
        const val CS_OPEN = "cs.open"
        const val PREVIEW = "media.previewImage"
        const val SHARE = "share.open"
        const val IMAGE_A = "https://img.example.test/a.png"
        const val IMAGE_B = "https://img.example.test/b.png"
        const val LINK_CONTENT = """{"type":"link","url":"https://$SHARE_DOMAIN/i/ABC234","title":"invite","desc":"hello"}"""
        const val SHARE_LINK = """{"content":$LINK_CONTENT}"""
        const val LONG_WAIT_MS = 600_000L

        val LINK_PATTERNS: JsonObject =
            Json
                .parseToJsonElement(
                    """{"version":"t","rules":[{"platform":"taobao","category":"union_host",""" +
                        """"hosts":["taobao.example.test"],"path_patterns":[]}]}""",
                ).jsonObject

        inline fun <reified T> unexpected(): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
                error("不该执行：${method.name}")
            } as T
    }
}
