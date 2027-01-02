package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanOpenResult
import com.couli.core.tradejump.BaichuanOpenTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 点购买直接打开淘宝（契约 BaichuanOpen、BR-ATTR-27 淘宝行）：
 * - 执行器按 `sdk` 对象把目标原样交给百川，不看 value，缺参数、不认识的写法不臆造、按失败走下一步；
 * - 打开要等 SDK 回调（约一秒）：这段时间外跳仍算在途、再点不重复发起；淘宝已经拉起、凑狸进了后台再回来，不补走后备步骤、不报失败；
 *   等待期间离开或退到后台而 SDK 又报失败的，也不在后台打开浏览器。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SdkStepExecutionTest {
    /** 结果由测试给（[answers] 里一次打开一个）。 */
    private class SlowBaichuan : BaichuanAdapter {
        val targets = mutableListOf<BaichuanOpenTarget>()
        val answers = mutableListOf<CompletableDeferred<BaichuanOpenResult>>()
        override val ready = true
        override val supportsSdkToken = false

        override fun initialize() = true

        override fun retryInitIfFailed() = true

        override suspend fun open(target: BaichuanOpenTarget): BaichuanOpenResult {
            targets += target
            return CompletableDeferred<BaichuanOpenResult>().also { answers += it }.await()
        }

        override suspend fun authorize(appKey: String): BaichuanAuthResult = BaichuanAuthResult.Failed
    }

    private val baichuan = SlowBaichuan()
    private val ports = FakePorts(installed = "unknown")
    private val api = FakeTradeApi()
    private val env = FakeEnv().apply { member = "u-1001" }
    private val events = mutableListOf<JsonObject>()
    private var keys = 0

    private fun TestScope.page(): OpenPurchaseController {
        val executor = TradeJumpExecutor(ports, baichuan, { events += it }, { testScheduler.currentTime }, { TradeFixtures.NOW })
        return OpenPurchaseController(
            api = api,
            executor = executor,
            ports = ports,
            env = env,
            pending = MemoryPurchasePending(),
            counter = AuthSheetCounter(),
            tips = JumpTipService(api) { "session" },
            webCode = FakeWebCode(),
            baichuan = baichuan,
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            keyGenerator = {
                keys += 1
                "key-$keys"
            },
        )
    }

    private fun opens() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }

    /** 点购买，open 成功下发 [plan]，下单须知已看过，停在等 SDK 回调。 */
    private fun TestScope.waitingForSdk(plan: String): OpenPurchaseController {
        val page = page()
        env.card = TradeFixtures.card()
        page.buy(env.card!!, null)
        runCurrent()
        api.succeed(opens().single(), TradeFixtures.openResult(plan = plan))
        runCurrent()
        api.calls.lastOrNull { it.call.operationId == TradeOperations.GET_TIPS }?.let { api.succeed(it, TIPS_READ) }
        runCurrent()
        assertEquals("已交给百川", 1, baichuan.answers.size)
        return page
    }

    /** 只有一步 sdk 的方案在 [now] 执行，交回给了百川什么；[final] 为 null 表示方案已过期、没执行。 */
    private suspend fun target(
        sdk: String?,
        now: Long = TradeFixtures.NOW,
        final: String? = "",
    ): List<BaichuanOpenTarget> {
        val fake = FakeBaichuanTargets()
        val step = """{"type":"sdk","value":"V"${sdk?.let { ""","sdk":$it""" }.orEmpty()}}"""
        val plan = Json.parseToJsonElement("""{"primary":$step,"fallbacks":[],"expire_at":"2026-10-02T09:45:00+08:00"}""").jsonObject
        val outcome = TradeJumpExecutor(ports, fake, {}, { 0L }, { now }).execute(plan, "taobao", "unknown", identity = null)
        assertEquals(final == null, outcome.expired)
        if (final == null) return fake.targets
        assertEquals("没交给 SDK 的算失败", if (fake.targets.isEmpty()) "failed" else "opened", outcome.run.final)
        assertEquals(fake.targets.isEmpty(), outcome.sdkUnavailable)
        return fake.targets
    }

    private class FakeBaichuanTargets(
        private val base: FakeBaichuan = FakeBaichuan(available = true),
    ) : BaichuanAdapter by base {
        val targets = mutableListOf<BaichuanOpenTarget>()

        override suspend fun open(target: BaichuanOpenTarget): BaichuanOpenResult {
            targets += target
            return BaichuanOpenResult.LAUNCHED
        }
    }

    @Test
    fun s01_theSdkObjectIsHandedOverFieldByField() =
        runTest {
            assertEquals(
                listOf<BaichuanOpenTarget>(BaichuanOpenTarget.Url(LINK)),
                target("""{"provider":"baichuan","open_by":"url","url":"$LINK"}"""),
            )
            assertEquals(
                listOf<BaichuanOpenTarget>(BaichuanOpenTarget.Detail("abc-XY1", "mm_1_2_3", "77")),
                target(
                    """{"provider":"baichuan","open_by":"code","page":"detail","item_id":"abc-XY1",""" +
                        """"taoke":{"pid":"mm_1_2_3","relation_id":"77"}}""",
                ),
            )
            assertEquals(
                "不要返利：只有推广位、没有渠道号",
                listOf<BaichuanOpenTarget>(BaichuanOpenTarget.Detail("1", "mm_1_2_3", null)),
                target("""{"provider":"baichuan","open_by":"code","page":"detail","item_id":"1","taoke":{"pid":"mm_1_2_3"}}"""),
            )
        }

    @Test
    fun s02_anIncompleteOrUnknownInstructionIsNotGuessed() =
        runTest {
            for (sdk in listOf(
                null,
                "{}",
                """{"provider":"other","open_by":"url","url":"$LINK"}""",
                """{"provider":"baichuan","open_by":"url"}""",
                """{"provider":"baichuan","open_by":"url","url":""}""",
                """{"provider":"baichuan","open_by":"code","page":"cart","item_id":"1"}""",
                """{"provider":"baichuan","open_by":"code","page":"detail"}""",
                // 没有合格的推广位就不打开：订单会没有归属
                """{"provider":"baichuan","open_by":"code","page":"detail","item_id":"1"}""",
                """{"provider":"baichuan","open_by":"code","page":"detail","item_id":"1","taoke":{"pid":""}}""",
                """{"provider":"baichuan","open_by":"code","page":"detail","item_id":"1","taoke":{"pid":" "}}""",
                """{"provider":"baichuan","open_by":"code","page":"detail","item_id":"1","taoke":{"pid":"mm_1_2"}}""",
                """{"provider":"baichuan","open_by":"code","page":"detail","item_id":"1","taoke":{"relation_id":"77"}}""",
                """{"provider":"baichuan","open_by":"scan","url":"$LINK"}""",
            )) {
                assertEquals("$sdk 不交给 SDK", emptyList<BaichuanOpenTarget>(), target(sdk))
            }
        }

    @Test
    fun s03_whileTaobaoIsOpeningAnotherTapDoesNothing() =
        runTest {
            val page = waitingForSdk(PLAN)
            assertTrue("外跳在途", page.jumping.value)
            page.buy(env.card!!, null)
            runCurrent()
            assertEquals("不再发 open", 1, opens().size)
            assertEquals(listOf<BaichuanOpenTarget>(BaichuanOpenTarget.Url(LINK)), baichuan.targets)
            baichuan.answers.single().complete(BaichuanOpenResult.LAUNCHED)
            runCurrent()
            assertFalse(page.jumping.value)
            page.buy(env.card!!, null)
            runCurrent()
            assertEquals("打开之后可以再点", 2, opens().size)
        }

    @Test
    fun s04_taobaoInFrontThenTheCallbackReportsOnceAndOpensNothingElse() =
        runTest {
            val page = waitingForSdk(PLAN)
            // 淘宝盖上来，凑狸先进后台，SDK 的成功回调后到
            page.onBackground()
            baichuan.answers.single().complete(BaichuanOpenResult.LAUNCHED)
            runCurrent()
            assertEquals("不再开浏览器", emptyList<String>(), ports.launched)
            assertEquals(listOf("sdk"), events.map { it["step"]!!.jsonPrimitive.content })
            assertEquals(listOf("launched"), events.map { it["result"]!!.jsonPrimitive.content })
            page.onForeground()
            runCurrent()
            assertTrue("回来出「已回到凑狸」", page.state.value.returned)
            assertEquals(null, page.state.value.dialog)
        }

    @Test
    fun s05_aFailedSdkStepFallsBackToTheBrowser() =
        runTest {
            waitingForSdk(PLAN)
            baichuan.answers.single().complete(BaichuanOpenResult.FAILED)
            runCurrent()
            assertEquals(listOf("browser:$LINK"), ports.launched)
            assertEquals(listOf("failed", "launched"), events.map { it["result"]!!.jsonPrimitive.content })
        }

    @Test
    fun s06_aFailureAfterGoingToTheBackgroundStopsQuietly() =
        runTest {
            // 有后备步骤、只有 sdk 一步两种：都不在后台开浏览器，回来也不弹「打不开淘宝」
            for (plan in listOf(PLAN, SDK_ONLY)) {
                baichuan.answers.clear()
                api.calls.clear()
                val page = waitingForSdk(plan)
                page.onBackground()
                baichuan.answers.single().complete(BaichuanOpenResult.FAILED)
                runCurrent()
                page.onForeground()
                runCurrent()
                assertEquals(emptyList<String>(), ports.launched)
                assertEquals(null, page.state.value.dialog)
                page.leave()
            }
        }

    @Test
    fun s07_onlyAnSdkStepThatFailsInFrontExplainsItself() =
        runTest {
            val page = waitingForSdk(SDK_ONLY)
            baichuan.answers.single().complete(BaichuanOpenResult.FAILED)
            runCurrent()
            assertEquals(PurchaseDialog.SdkFailed, page.state.value.dialog)
            assertEquals(emptyList<String>(), ports.launched)
        }

    @Test
    fun s08_theLinkExpiresButOpeningByItemDoesNot() =
        runTest {
            // 契约 JumpPlan.expire_at：只限制链接，按商品编号打开的一步没有链接
            val later = TradeFixtures.NOW + DAY_MILLIS
            val link = target("""{"provider":"baichuan","open_by":"url","url":"$LINK"}""", now = later, final = null)
            assertEquals("链接过期不打开", emptyList<BaichuanOpenTarget>(), link)
            assertEquals(
                listOf<BaichuanOpenTarget>(BaichuanOpenTarget.Detail("1", "mm_1_2_3", null)),
                target(
                    """{"provider":"baichuan","open_by":"code","page":"detail","item_id":"1","taoke":{"pid":"mm_1_2_3"}}""",
                    now = later,
                ),
            )
        }

    @Test
    fun s09_anotherMemberNeverInheritsTheJump() =
        runTest {
            // 换成别人、同一个人退出又登录、退成游客：结果不上报、不登记外跳、不出提示
            val changes =
                listOf<() -> Unit>({ env.member = "u-2002" }, { env.loginEpoch += 1 }, { env.member = null })
            for (result in listOf(BaichuanOpenResult.LAUNCHED, BaichuanOpenResult.FAILED)) {
                for (change in changes) {
                    env.member = "u-1001"
                    baichuan.answers.clear()
                    api.calls.clear()
                    val page = waitingForSdk(SDK_ONLY)
                    change()
                    baichuan.answers.single().complete(result)
                    runCurrent()
                    assertEquals(emptyList<JsonObject>(), events)
                    assertEquals(emptyList<String>(), env.jumps)
                    assertEquals(null, page.state.value.dialog)
                    assertFalse(page.jumping.value)
                    page.leave()
                }
            }
        }

    private companion object {
        const val DAY_MILLIS = 86_400_000L
        const val LINK = "https://s.click.example.test/t?e=abc"
        val PLAN = TradeFixtures.plan("sdk" to LINK, "h5" to LINK)
        val SDK_ONLY = TradeFixtures.plan("sdk" to LINK)
        const val TIPS_READ = """{"jump_tip":{"taobao":"2026-10-01T00:00:00+08:00"},"inviter_before_buy":null}"""
    }
}
