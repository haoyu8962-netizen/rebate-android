package com.couli.feature.trade

import com.couli.core.network.CallOwnership
import com.couli.core.network.SessionIdentity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * App 重启后回来的淘宝网页授权，只接着走发起它的那一次购买（BR-ID-10、BR-ID-17：授权绑定发起它的 link，从授权管理页发起的成功后不重放 open）。
 * 回来时等着的是别的购买、或说不出是谁发起的：授权照常完成，只提示再点一次购买，等着的那条不续时、不出票、不删。登录始终是同一次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WebCodeOrphanStarterTest {
    private val api = FakeTradeApi()
    private val attempts = TaggedMemoryAttempts()
    private val ui = RecordingOrphanUi()
    private var changed = 0
    private val changes = BindingChanges().also { it.subscribe { changed += 1 } }
    private lateinit var pending: MemoryPurchasePending
    private lateinit var resume: ColdAuthResume
    private lateinit var handler: WebCodeOrphanHandler

    private fun TestScope.start() {
        val clock = { testScheduler.currentTime }
        pending = MemoryPurchasePending(clock)
        resume = ColdAuthResume(clock)
        handler =
            WebCodeOrphanHandler(
                flow = { account ->
                    TaobaoAuthFlow(
                        api = api,
                        webCode = FakeWebCode(available = false),
                        baichuan = FakeBaichuan(),
                        keyGenerator = { "orphan-key" },
                        owner = { CallOwnership(api.epochs()) { true } },
                        alive = { true },
                        installed = { "unknown" },
                        account = account,
                    )
                },
                attempts = attempts,
                pending = pending,
                gate = FakeOrphanGate(),
                resume = resume,
                bindingChanges = changes,
                ui = ui,
                scope = backgroundScope,
                processStartedAtMillis = PROCESS_START,
                clock = clock,
                identity = { WHO },
            )
    }

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun bind() = api.calls.single { it.call.operationId == TradeOperations.BIND_UNION }

    /** 点一次购买、被要求授权淘宝登记的待办；每个进程的页面从头编号，[params] 完全一样也是另一次点击。 */
    private fun purchase(
        link: String = "link-a",
        product: String = "tb:a",
    ): JsonObject {
        val params = """{"kind":"auth","link_id":"$link","platform":"taobao","client_owner":"page-1#1","product_key":"$product"}"""
        return PurchasePendingOwner.stamp(obj(params), WHO)
    }

    private fun blank() = JsonObject(purchase() + ("client_purchase" to JsonPrimitive("")))

    /** 存下 [purchase]，交回读出来的那条。 */
    private fun register(purchase: JsonObject): JsonObject {
        pending.register(purchase)
        return checkNotNull(pending.peek())
    }

    /** 重启之前由 [starter] 发起的网页授权（null：没记下是谁发起的）现在回来了。 */
    private fun TestScope.comeBack(
        callback: WebCodeCallback,
        starter: JsonObject?,
    ) {
        attempts.record(STATE, COLD_AT, orphanSha(MEMBER), starter?.let(PurchasePendingOwner::purchaseOf))
        backgroundScope.launch { handler.handle(callback) }
        runCurrent()
    }

    /** [waiting]：授权回来时等着的待办，不是 [starter] 那一次登记的。 */
    private class Case(
        val name: String,
        val starter: JsonObject?,
        val waiting: JsonObject,
    )

    private fun unrelated() =
        listOf(
            Case("另一件商品", purchase(), purchase("link-b", "tb:b")),
            Case("同一件商品又点了一次", purchase(), purchase()),
            Case("授权没记下是谁发起的", null, purchase()),
            Case("两边都是旧版本留下的", null, JsonObject(purchase() - "client_purchase")),
            Case("等着的是旧版本留下的", purchase(), JsonObject(purchase() - "client_purchase")),
            Case("两边的标识都是空的", blank(), blank()),
        )

    private fun reset() {
        ui.events.clear()
        api.calls.clear()
        changed = 0
    }

    private fun assertLeftAlone(
        name: String,
        waiting: JsonObject,
    ) {
        assertNull("$name：不出票", resume.peek())
        assertEquals("$name：等着的那条原样留着", waiting, pending.peek())
    }

    @Test
    fun aSuccessfulAuthorisationDoesNotBuyAnotherPurchase() =
        runTest {
            start()
            for (case in unrelated()) {
                reset()
                val waiting = register(case.waiting)
                comeBack(WebCodeCallback.Code(CODE, STATE), case.starter)
                api.succeed(bind(), ACTIVE)
                runCurrent()
                assertLeftAlone(case.name, waiting)
                assertEquals("${case.name}：提示再点一次", listOf(WebCodeOrphanHandler.COMPLETED_TAP_AGAIN_KEY), ui.toasts)
                assertEquals("${case.name}：授权状态照常更新", 1, changed)
                assertEquals("${case.name}：只有绑定", listOf(TradeOperations.BIND_UNION), api.ops())
                advanceTimeBy(TTL_MILLIS + 1)
                assertNull("${case.name}：没有给它续时", pending.peek())
            }
        }

    /** 没授权完就回来了：说的不是等着的这次购买，不删它，也不提示。 */
    @Test
    fun anIncompleteAuthorisationDoesNotDropAnotherPurchase() =
        runTest {
            start()
            for (case in unrelated()) {
                reset()
                val waiting = register(case.waiting)
                comeBack(WebCodeCallback.Incomplete(STATE), case.starter)
                assertLeftAlone(case.name, waiting)
                assertEquals("${case.name}：不提示", emptyList<String>(), ui.events)
                assertEquals("${case.name}：不发请求", emptyList<String>(), api.ops())
            }
        }

    /** 绑定没成：照常说原因，不删等着的这次购买。 */
    @Test
    fun aFailedAuthorisationDoesNotDropAnotherPurchase() =
        runTest {
            start()
            val unavailable = """{"reason":"auth_unavailable"}"""
            val failures =
                listOf<Pair<String, () -> Unit>>(
                    "error.20004" to { api.succeed(bind(), """{"platform":"taobao","status":"invalid"}""") },
                    "error.30104" to { api.fail(bind(), 30104) },
                    "error.30104" to { api.fail(bind(), 20001) },
                    "error.30151" to { api.fail(bind(), 30151) },
                    "error.30153" to { api.fail(bind(), 30153) },
                    "error.30101.auth_unavailable.auth_manage" to { api.fail(bind(), 30101, unavailable) },
                    "error.30102.auth_unavailable.auth_manage" to { api.fail(bind(), 30102, unavailable) },
                )
            for ((toast, answer) in failures) {
                for (case in unrelated()) {
                    reset()
                    val waiting = register(case.waiting)
                    comeBack(WebCodeCallback.Code(CODE, STATE), case.starter)
                    answer()
                    runCurrent()
                    assertLeftAlone("${case.name}，$toast", waiting)
                    assertEquals("${case.name}：提示", listOf(toast), ui.toasts)
                }
            }
        }

    /** 等着的就是发起授权的那条：续时、出票，接着买它；续时不改它的内容。 */
    @Test
    fun theSamePurchaseGoesOn() =
        runTest {
            start()
            val waiting = register(purchase())
            advanceTimeBy(TTL_MILLIS / 2)
            comeBack(WebCodeCallback.Code(CODE, STATE), waiting)
            api.succeed(bind(), ACTIVE)
            runCurrent()
            assertEquals("出票", "link-a", resume.peek()?.linkId)
            assertEquals("交给页面接着买，不提示", emptyList<String>(), ui.toasts)
            advanceTimeBy(TTL_MILLIS - 1)
            assertEquals("续了时，还是那一条", waiting, pending.peek())
        }

    /** 发起授权的那条已经没有了或过期了：只提示再点一次。 */
    @Test
    fun aPurchaseThatIsGoneIsNotBroughtBack() =
        runTest {
            start()
            val gone =
                listOf<Pair<String, TestScope.() -> Unit>>(
                    "没有了" to { pending.clear() },
                    "过期了" to { advanceTimeBy(TTL_MILLIS + 1) },
                )
            for ((name, leave) in gone) {
                reset()
                val starter = register(purchase())
                leave()
                comeBack(WebCodeCallback.Code(CODE, STATE), starter)
                api.succeed(bind(), ACTIVE)
                runCurrent()
                assertNull("$name：不出票", resume.peek())
                assertNull("$name：待办不回来", pending.peek())
                assertEquals("$name：提示再点一次", listOf(WebCodeOrphanHandler.COMPLETED_TAP_AGAIN_KEY), ui.toasts)
            }
        }

    private companion object {
        const val STATE = "st_cold_1"
        const val CODE = "c0de_cold_1"
        const val MEMBER = "fixture-member-a"
        const val PROCESS_START = 10_000L
        const val COLD_AT = 5_000L
        const val TTL_MILLIS = 10 * 60_000L
        const val ACTIVE = """{"platform":"taobao","status":"active"}"""
        val WHO = SessionIdentity(known = true, account = MEMBER, loginEpoch = 3L, partition = "fixture-login-3")
    }
}
