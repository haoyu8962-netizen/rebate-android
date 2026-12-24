package com.couli.feature.trade

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FU-APP-PDD-INSTALLED：拼多多已装检测有了确定结果之后，购买的两条路（BR-ATTR-27 拼多多行，方案由服务端按 installed 下发）。
 * - 已装：先 scheme，拉起就停，不经过浏览器；
 * - 未装：方案只有网页步，照常开系统浏览器、算成功外跳，不弹安装提示；浏览器也打不开才提示安装。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PddInstalledPurchaseTest {
    private val api = FakeTradeApi()
    private val ports = FakePorts()
    private val base = FakeEnv()
    private val jumps = mutableListOf<String>()
    private val env =
        object : PurchaseEnv by base {
            override fun jumped(platform: String) {
                jumps += platform
            }
        }

    private fun TestScope.controller(): OpenPurchaseController {
        val executor = TradeJumpExecutor(ports, FakeBaichuan(), { }, { testScheduler.currentTime }, { TradeFixtures.NOW })
        return OpenPurchaseController(
            api = api,
            executor = executor,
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
    }

    /** 点一次拼多多购买，服务端回 [plan]，下单须知按已读答；返回 open 请求体里的 installed。 */
    private fun TestScope.buy(
        controller: OpenPurchaseController,
        plan: String,
    ): String {
        val card = TradeFixtures.card(platform = PDD)
        base.card = card
        controller.buy(card, null)
        runCurrent()
        val open = api.last(TradeOperations.OPEN_LINK)
        api.succeed(open, TradeFixtures.openResult(plan = plan))
        runCurrent()
        api.calls.lastOrNull { it.call.operationId == TradeOperations.GET_TIPS && !it.result.isCompleted }?.let {
            api.succeed(it, """{"jump_tip":{"pdd":"2026-10-01T00:00:00+08:00"},"inviter_before_buy":null}""")
        }
        runCurrent()
        return Json
            .parseToJsonElement(checkNotNull(open.call.body))
            .jsonObject
            .getValue("installed")
            .jsonPrimitive
            .content
    }

    @Test
    fun installedLaunchesPinduoduoWithoutTheBrowser() =
        runTest {
            ports.installed = "true"
            ports.appLaunches = true
            val c = controller()
            assertEquals("true", buy(c, TradeFixtures.plan("scheme" to SCHEME, "h5" to WEB_PAGE)))
            assertEquals("只拉起拼多多，没有浏览器那一步", listOf("scheme:$SCHEME"), ports.launched)
            assertFalse(c.state.value.notInstalled)
            assertEquals(listOf(PDD), jumps)
        }

    @Test
    fun notInstalledOpensTheWebPageAndDoesNotAskToInstall() =
        runTest {
            ports.installed = "false"
            val c = controller()
            assertEquals("false", buy(c, TradeFixtures.plan("h5" to WEB_PAGE)))
            assertEquals(listOf("browser:$WEB_PAGE"), ports.launched)
            assertFalse("网页打开了就不提示安装", c.state.value.notInstalled)
            assertEquals("算成功外跳", listOf(PDD), jumps)
        }

    @Test
    fun notInstalledAsksToInstallOnlyWhenTheBrowserFailsToo() =
        runTest {
            ports.installed = "false"
            ports.browserOpens = false
            val c = controller()
            buy(c, TradeFixtures.plan("h5" to WEB_PAGE))
            assertTrue(c.state.value.notInstalled)
            assertTrue("没打开任何页面：不算外跳", jumps.isEmpty())
        }

    private companion object {
        const val PDD = "pdd"
        const val SCHEME = "pdd-app://goods"
        const val WEB_PAGE = "https://goods.example.test/item"
    }
}
