package com.couli.feature.trade

import com.couli.generated.JumpType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 契约 f0fd67dd6 的 jump_type 新增预留值 mini_program（规划/04 §8.4，默认关）。安卓没有接微信小程序，方案里出现这一步时
 * 跳过、走下一个方案（JumpStep 说明；BR-ATTR-27）：不拉起、不复制、不弹提示、不上报这一步；后面的步骤照常。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class JumpPlanMiniProgramSkippedTest {
    private val ports = FakePorts(installed = "true")
    private val events = mutableListOf<JsonObject>()

    private fun TestScope.executor(): TradeJumpExecutor =
        TradeJumpExecutor(ports, FakeBaichuan(), { events += it }, { testScheduler.currentTime }, { TradeFixtures.NOW })

    private fun plan(vararg steps: String): String =
        """{"primary":${steps.first()},"fallbacks":[${steps.drop(1).joinToString(",")}],"expire_at":"2026-10-02T09:45:00+08:00"}"""

    private suspend fun TestScope.execute(vararg steps: String): JumpOutcome =
        executor().execute(
            Json.parseToJsonElement(plan(*steps)).jsonObject,
            "jd",
            "true",
            PurchaseIdentity("attempt-1", "link-1"),
        )

    private fun reportedSteps(): List<String> = events.map { (it.getValue("step") as JsonPrimitive).content }

    @Test
    fun theContractValueIsTheOneThisTestUses() {
        assertEquals(JumpType.MINI_PROGRAM, JumpType.fromRaw(MINI_PROGRAM_RAW))
    }

    @Test
    fun aLeadingMiniProgramStepFallsThroughToTheApp() =
        runTest {
            ports.appLaunches = true
            val outcome = execute(MINI_PROGRAM, SCHEME, WEB)
            assertEquals("只拉起下一个方案，后面的不再执行", listOf("scheme:demo-app://item"), ports.launched)
            assertEquals(JumpTypes.FINAL_OPENED, outcome.run.final)
            assertEquals("跳过的步骤不上报", listOf(JumpTypes.SCHEME), reportedSteps())
        }

    @Test
    fun aMiniProgramStepInTheMiddleFallsThroughToTheBrowser() =
        runTest {
            val outcome = execute(SCHEME, MINI_PROGRAM, WEB)
            assertEquals(listOf("scheme:demo-app://item", "browser:https://h5.example.test/i"), ports.launched)
            assertEquals(JumpTypes.FINAL_BROWSER, outcome.run.final)
            assertEquals(listOf(JumpTypes.SCHEME, JumpTypes.H5), reportedSteps())
        }

    /** 整条购买链路：小程序在最前也照常打开网页、算成功外跳；只有小程序一步时提示跳转失败，不算外跳。 */
    @Test
    fun thePurchaseFlowUsesTheNextStepAndOnlyFailsWhenThereIsNone() =
        runTest {
            assertEquals(listOf("jd") to emptyList<String>(), buy(MINI_PROGRAM, WEB))
            assertEquals(listOf("browser:https://h5.example.test/i"), ports.launched)
            ports.launched.clear()

            val (jumps, toasts) = buy(MINI_PROGRAM)
            assertTrue("没有打开任何页面：不算外跳", jumps.isEmpty())
            assertTrue(ports.launched.isEmpty())
            assertEquals("给一次跳转失败提示", 1, toasts.size)
        }

    /** 点一次购买，服务端回这些步骤；返回（算成功外跳的平台、提示键）。 */
    private fun TestScope.buy(vararg steps: String): Pair<List<String>, List<String>> {
        val api = FakeTradeApi()
        val base = FakeEnv()
        val jumps = mutableListOf<String>()
        val env =
            object : PurchaseEnv by base {
                override fun jumped(platform: String) {
                    jumps += platform
                }
            }
        val controller =
            OpenPurchaseController(
                api = api,
                executor = executor(),
                ports = ports,
                env = env,
                pending = MemoryPurchasePending(),
                counter = AuthSheetCounter(),
                tips = JumpTipService(api) { "session" },
                webCode = FakeWebCode(),
                baichuan = FakeBaichuan(),
                scope = backgroundScope,
                clock = { testScheduler.currentTime },
                keyGenerator = { "key-1" },
                browserNoticeMillis = 0L,
            )
        val card = TradeFixtures.card(platform = "jd")
        base.card = card
        controller.buy(card, null)
        runCurrent()
        api.succeed(api.last(TradeOperations.OPEN_LINK), TradeFixtures.openResult(plan = plan(*steps)))
        runCurrent()
        val tips = api.calls.lastOrNull { it.call.operationId == TradeOperations.GET_TIPS && !it.result.isCompleted }
        if (tips != null) api.succeed(tips, """{"jump_tip":{"jd":"2026-10-01T00:00:00+08:00"},"inviter_before_buy":null}""")
        runCurrent()
        val state = controller.state.value
        assertFalse(state.notInstalled)
        return jumps to listOfNotNull(state.toast?.key)
    }

    private companion object {
        const val MINI_PROGRAM_RAW = "mini_program"
        const val MINI_PROGRAM =
            """{"type":"mini_program","value":"gh_demo","mini_program":{"user_name":"gh_demo","path":"pages/item"}}"""
        const val SCHEME = """{"type":"scheme","value":"demo-app://item"}"""
        const val WEB = """{"type":"h5","value":"https://h5.example.test/i"}"""
    }
}
