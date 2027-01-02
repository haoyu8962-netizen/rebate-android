package com.couli.feature.trade

import com.couli.core.network.CallOwnership
import com.couli.core.network.SessionIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 没有页面等着的淘宝授权回跳归哪一次点击（BR-ID-10、BR-ID-17）：结果只动发起这次授权的那条购买待办；
 * 那条已经被新的点击盖掉时，新的不动，按没有有效待办提示。登录始终是同一次。断言只看待办、恢复票、提示与「授权变了」的通知。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WebCodeOrphanPurchaseTest {
    private val api = FakeTradeApi()
    private val attempts = TaggedMemoryAttempts()
    private val gate = FakeOrphanGate()
    private val ui = RecordingOrphanUi()
    private var changed = 0
    private val changes = BindingChanges().also { it.subscribe { changed += 1 } }
    private lateinit var pending: MemoryPurchasePending
    private lateinit var resume: ColdAuthResume
    private lateinit var handler: WebCodeOrphanHandler

    /** 待办、恢复票都跟着虚拟时钟走。 */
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
                gate = gate,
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

    private fun binds() = api.calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    /** 发起这次授权的那条待办。 */
    private fun registerPending() {
        val params = """{"kind":"auth","link_id":"link-old","platform":"taobao","client_owner":"page-9#1","product_key":"tb:c1"}"""
        pending.register(PurchasePendingOwner.stamp(obj(params), WHO))
    }

    /** 冷启动带回授权码，跑到绑定已经发出、还没有结果。 */
    private fun TestScope.submitCode() {
        deliver(WebCodeCallback.Code(CODE, STATE))
        assertEquals("前提：提交一次绑定：${api.ops()}", 1, binds().size)
    }

    /** 授权由此刻等着的那条待办发起。 */
    private fun TestScope.deliver(callback: WebCodeCallback) {
        attempts.record(STATE, COLD_AT, orphanSha(MEMBER), pending.peek()?.let(PurchasePendingOwner::purchaseOf))
        backgroundScope.launch { handler.handle(callback) }
        runCurrent()
    }

    /** 这次登录又登记了一条淘宝授权待办（新的一次点击），盖掉原来那条。 */
    private fun registerNewer(
        link: String,
        product: String,
    ): JsonObject {
        val params = """{"kind":"auth","link_id":"$link","platform":"taobao","client_owner":"page-10#1","product_key":"$product"}"""
        pending.register(PurchasePendingOwner.stamp(obj(params), WHO))
        return checkNotNull(pending.peek())
    }

    /** 盖掉原来那条的：另一件商品，或同一件商品的又一次点击。 */
    private val newer = listOf("另一件商品" to ("link-2" to "tb:c2"), "同一件商品又点了一次" to ("link-old" to "tb:c1"))

    /** 授权成了，原来那条待办却已经被盖掉：不续时、不出票，按没有有效待办只提示再点一次。 */
    @Test
    fun aBindingDoesNotTouchAPurchaseStartedWhileItWasSubmitted() =
        runTest {
            start()
            for ((name, product) in newer) {
                ui.events.clear()
                api.calls.clear()
                changed = 0
                registerPending()
                submitCode()
                val now = registerNewer(product.first, product.second)
                advanceTimeBy(60_000L)
                api.succeed(binds().single(), ACTIVE)
                runCurrent()
                assertNull("$name：不出票", resume.peek())
                assertEquals("$name：新的待办不动", now, pending.peek())
                assertEquals("$name：提示再点一次", listOf(WebCodeOrphanHandler.COMPLETED_TAP_AGAIN_KEY), ui.toasts)
                assertEquals("$name：授权状态照常更新", 1, changed)
                advanceTimeBy(9 * 60_000L + 1)
                assertNull("$name：没有给它续时", pending.peek())
            }
        }

    /** 授权在提交、还没出票的时候，本人已经自己买了同一件：不再替他接着买，只提示授权完成。 */
    @Test
    fun aBindingDoesNotBuyAgainWhatTheMemberAlreadyBought() =
        runTest {
            start()
            registerPending()
            val waiting = pending.peek()
            submitCode()
            assertFalse("还没有票：待办由发起它的授权处理", resume.takeOver(WHO, "link-new", "tb:c1", waiting))
            advanceTimeBy(60_000L)
            api.succeed(binds().single(), ACTIVE)
            runCurrent()
            assertNull("不出票", resume.peek())
            assertEquals("提示", listOf(WebCodeOrphanHandler.COMPLETED_TAP_AGAIN_KEY), ui.toasts)
            assertEquals("授权状态照常更新", 1, changed)
            advanceTimeBy(9 * 60_000L + 1)
            assertNull("没有续时", pending.peek())
        }

    /** 提交时没有待办，期间才登记的：不是这次授权的，同样不动。 */
    @Test
    fun aPurchaseRegisteredAfterTheSubmissionIsNotAdopted() =
        runTest {
            start()
            submitCode()
            val now = registerNewer("link-2", "tb:c2")
            api.succeed(binds().single(), ACTIVE)
            runCurrent()
            assertNull("不出票", resume.peek())
            assertEquals("新的待办不动", now, pending.peek())
            assertEquals(listOf(WebCodeOrphanHandler.COMPLETED_TAP_AGAIN_KEY), ui.toasts)
        }

    /** 授权没成：只删发起这次授权的那条，换上来的留着；提示不变。 */
    @Test
    fun aFailedBindingDoesNotDropANewerPurchase() =
        runTest {
            start()
            val failures =
                listOf<Pair<String, () -> Unit>>(
                    "error.20004" to { api.succeed(binds().single(), """{"platform":"taobao","status":"invalid"}""") },
                    "error.30104" to { api.fail(binds().single(), 30104) },
                    "error.30151" to { api.fail(binds().single(), 30151) },
                    "error.30101.auth_unavailable.auth_manage" to
                        { api.fail(binds().single(), 30101, """{"reason":"auth_unavailable"}""") },
                )
            for ((name, product) in newer) {
                for ((toast, fail) in failures) {
                    ui.events.clear()
                    api.calls.clear()
                    registerPending()
                    submitCode()
                    val now = registerNewer(product.first, product.second)
                    fail()
                    runCurrent()
                    assertEquals("$name，$toast：新的待办留着", now, pending.peek())
                    assertEquals("$name：提示", listOf(toast), ui.toasts)
                    assertNull("$name：不出票", resume.peek())
                }
            }
        }

    /** 等启动闸门（最多 5 秒，页面已经能点）的时候又点了别的购买：回跳是之前那次授权的，成功或没完成都不动新的。 */
    @Test
    fun aPurchaseStartedWhileWaitingForStartupIsNotTouched() =
        runTest {
            start()
            for (callback in listOf(WebCodeCallback.Code(CODE, STATE), WebCodeCallback.Incomplete(STATE))) {
                for ((name, product) in newer) {
                    ui.events.clear()
                    api.calls.clear()
                    registerPending()
                    val startup = CompletableDeferred<Unit>().also { gate.hold = it }
                    deliver(callback)
                    assertEquals("前提：还在等闸门", 0, binds().size)
                    val now = registerNewer(product.first, product.second)
                    startup.complete(Unit)
                    runCurrent()
                    binds().singleOrNull()?.let { api.succeed(it, ACTIVE) }
                    runCurrent()
                    assertEquals("$name：新的待办不动", now, pending.peek())
                    assertNull("$name：不出票", resume.peek())
                    val tapAgain = listOf(WebCodeOrphanHandler.COMPLETED_TAP_AGAIN_KEY)
                    val expected = if (callback is WebCodeCallback.Code) tapAgain else emptyList()
                    assertEquals("$name：提示", expected, ui.toasts)
                }
            }
        }

    private companion object {
        const val STATE = "st_cold_1"
        const val CODE = "c0de_cold_1"
        const val MEMBER = "fixture-member-a"
        const val PROCESS_START = 10_000L
        const val COLD_AT = 5_000L
        const val ACTIVE = """{"platform":"taobao","status":"active"}"""
        val WHO = SessionIdentity(known = true, account = MEMBER, loginEpoch = 3L, partition = "fixture-login-3")
    }
}
