package com.couli.feature.trade

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 点【去授权】打开淘宝网页授权时，把发起它的那一次购买的标识一起交给授权器（BR-ID-10、BR-ID-17）：30104 之后重新打开还是同一次，再点一次购买是另一次，
 * 别的页面登记的不算；标识只在本机，不进任何请求。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseAuthStarterTest {
    /** 记下每次打开授权页时交来的标识。 */
    private class RecordingWebCode(
        var result: AuthStepResult,
    ) : WebCodeAuthorizer {
        val purchases = mutableListOf<String?>()
        override val available: Boolean = true

        override suspend fun authorize(
            authUrl: String,
            state: String,
        ): AuthStepResult = authorize(authUrl, state, null)

        override suspend fun authorize(
            authUrl: String,
            state: String,
            purchase: String?,
        ): AuthStepResult {
            purchases += purchase
            return result
        }
    }

    private val api = FakeTradeApi()
    private val web = RecordingWebCode(AuthStepResult.Cancelled)
    private val env = FakeEnv().also { it.member = "fixture-member-a" }
    private val pending = MemoryPurchasePending { 0L }

    private fun TestScope.newPage(): OpenPurchaseController {
        val ports = FakePorts()
        val baichuan = FakeBaichuan()
        return OpenPurchaseController(
            api = api,
            executor = TradeJumpExecutor(ports, baichuan, {}, { 0L }, { TradeFixtures.NOW }),
            ports = ports,
            env = env,
            pending = pending,
            counter = AuthSheetCounter(),
            tips = JumpTipService(api) { "session" },
            webCode = web,
            baichuan = baichuan,
            scope = backgroundScope,
            clock = { 0L },
        )
    }

    /** 在途的那次 open 得到「先授权淘宝」；交回登记下来的购买的标识。 */
    private fun TestScope.needsAuthorisation(): String {
        api.fail(api.last(TradeOperations.OPEN_LINK), 30101, AUTH_CONTEXT)
        runCurrent()
        val mark = pending.peek()?.let(PurchasePendingOwner::purchaseOf)
        assertNotNull("登记的购买待办有自己的标识：${pending.peek()}", mark)
        return checkNotNull(mark)
    }

    private fun TestScope.buy(
        page: OpenPurchaseController,
        card: JsonObject = TradeFixtures.card(),
    ): String {
        env.card = card
        page.buy(card, null)
        runCurrent()
        return needsAuthorisation()
    }

    private fun TestScope.authorise(page: OpenPurchaseController) {
        page.authorize()
        runCurrent()
    }

    /** 30104 之后重新打开授权页，还是这一次购买。 */
    @Test
    fun theAuthorisationCarriesThePurchaseThatStartedIt() =
        runTest {
            web.result = CREDENTIAL
            val page = newPage()
            val mark = buy(page)
            authorise(page)
            assertEquals("交给授权器", listOf<String?>(mark), web.purchases)
            api.fail(api.last(TradeOperations.BIND_UNION), 30104, """{"reason":"method_not_allowed"}""")
            runCurrent()
            api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), AUTH_CONTEXT)
            runCurrent()
            assertEquals("重新打开还是它", listOf<String?>(mark, mark), web.purchases)
        }

    /** 没授权完回来，点【重试】：新的一次购买，新的标识。 */
    @Test
    fun tryingAgainIsAnotherPurchase() =
        runTest {
            val page = newPage()
            val first = buy(page)
            authorise(page)
            assertEquals("前提：没完成", PurchaseDialog.AuthDeclined("taobao", failed = false), page.state.value.dialog)
            page.retryPurchase()
            runCurrent()
            val second = needsAuthorisation()
            assertNotEquals("同一件商品也是另一次", first, second)
            authorise(page)
            assertEquals(listOf<String?>(first, second), web.purchases)
        }

    /** 授权说明开着的时候，另一页又登记了别的购买：这一页发起的授权不算在那次头上。 */
    @Test
    fun aPurchaseRegisteredByAnotherPageIsNotCarried() =
        runTest {
            val page = newPage()
            buy(page)
            val other = buy(newPage(), TradeFixtures.card(linkId = "link-2", id = "c2"))
            authorise(page)
            assertEquals("前提：打开了授权页", 1, web.purchases.size)
            assertFalse("不是另一页那次：${web.purchases}", other in web.purchases)
            assertEquals("另一页的待办不动", other, pending.peek()?.let(PurchasePendingOwner::purchaseOf))
        }

    @Test
    fun theMarkNeverLeavesTheDevice() =
        runTest {
            web.result = CREDENTIAL
            val page = newPage()
            val mark = buy(page)
            authorise(page)
            api.succeed(api.last(TradeOperations.BIND_UNION), """{"platform":"taobao","status":"active"}""")
            runCurrent()
            val expected = listOf(TradeOperations.OPEN_LINK, TradeOperations.BIND_UNION, TradeOperations.OPEN_LINK)
            assertEquals("前提：授权后接着买", expected, api.ops())
            assertTrue("请求里没有标识", api.calls.none { mark in it.call.toString() })
        }

    private companion object {
        const val AUTH_CONTEXT = """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["web_code"]}"""
        val CREDENTIAL = AuthStepResult.Credential(AuthCredential.WebCode("fixture-web-code"))
    }
}
