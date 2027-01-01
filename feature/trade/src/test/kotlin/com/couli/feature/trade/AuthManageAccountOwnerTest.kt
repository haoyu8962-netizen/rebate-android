package com.couli.feature.trade

import com.couli.core.network.SessionIdentity
import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// 授权管理页上一次授权的每一步都只算点【去授权】的那个账号（03 §4.2「固定账号的核对」「身份未知」）。
// - p：途中换了账号（另一个会员，或退成游客），不再往下走：不拉起授权、不提交 bindings、不重新取授权地址，也不提示；
// - n：会话身份暂时不知道时不开始授权、不提交 bindings，给出提示、按钮复原；读得到之后同一个人照常走完。
@OptIn(ExperimentalCoroutinesApi::class)
class AuthManageAccountOwnerTest {
    /** 授权管理页：账号 A 已登录，淘宝、拼多多都未授权。 */
    private class Page(
        private val test: TestScope,
    ) {
        val api = FakeTradeApi()
        val ports = FakePorts()
        val baichuan = FakeBaichuan(available = true, sdkToken = true, auth = BaichuanAuthResult.Token(TOKEN, TOKEN_TTL))
        var member: String? = MEMBER_A
        var known = true

        /** 不为空时 SDK 授权停在途中，等它给结果。 */
        var sdkResult: CompletableDeferred<BaichuanAuthResult>? = null
        private val sdk =
            object : BaichuanAdapter by baichuan {
                override suspend fun authorize(appKey: String): BaichuanAuthResult {
                    val instant = baichuan.authorize(appKey)
                    return sdkResult?.await() ?: instant
                }
            }
        private var keySeq = 0
        val c =
            AuthManageController(
                api,
                TradeJumpExecutor(ports, sdk, { }, { 0L }, { TradeFixtures.NOW }),
                ports,
                FakeWebCode(),
                sdk,
                test.backgroundScope,
                {
                    keySeq += 1
                    "bind-key-$keySeq"
                },
                { test.testScheduler.currentTime },
                account = { member.takeIf { known } },
                identity = { SessionIdentity(known, member.takeIf { known }, loginEpoch = 0, partition = null) },
            )

        init {
            c.load()
            settle()
            succeed(
                api.calls.single(),
                """{"items":[{"platform":"taobao","status":"unbound"},{"platform":"pdd","status":"unbound"}]}""",
            )
        }

        fun settle() = test.runCurrent()

        fun calls(op: String) = api.calls.filter { it.call.operationId == op }

        fun urls() = calls(TradeOperations.GET_UNION_AUTH_URL)

        fun binds() = calls(TradeOperations.BIND_UNION)

        fun succeed(
            call: FakeTradeApi.Pending,
            data: String,
        ) {
            api.succeed(call, data)
            settle()
        }

        fun tap(platform: String = "taobao") {
            c.authorize(platform)
            settle()
        }

        fun assertStoppedSilently() {
            assertNull("【去授权】复原", c.state.value.busyPlatform)
            assertNull("不提示", c.state.value.toast)
        }

        fun assertStoppedWithHint() {
            assertNull("【去授权】复原", c.state.value.busyPlatform)
            assertNotNull("给出可以再试的提示", c.state.value.toast)
        }

        /** 读得到之后：同一个人再点一次，取授权地址与绑定都固定账号 A。 */
        fun assertWorksOnceKnown() {
            known = true
            sdkResult = null
            val before = urls().size
            tap()
            assertEquals("再点一次重新取授权地址", before + 1, urls().size)
            assertEquals(MEMBER_A, urls().last().call.expectedAccount)
            succeed(urls().last(), AUTH_CONTEXT)
            assertEquals("绑定固定账号 A", MEMBER_A, binds().single().call.expectedAccount)
        }
    }

    // ---------------------------------------------------------------- p：换了账号

    @Test
    fun p01_everyRequestIsPinnedToTheAccountThatTappedAuthorize() =
        runTest {
            val page = Page(this)
            page.tap()
            assertEquals(
                MEMBER_A,
                page
                    .urls()
                    .single()
                    .call.expectedAccount,
            )
            page.succeed(page.urls().single(), AUTH_CONTEXT)
            assertEquals(
                MEMBER_A,
                page
                    .binds()
                    .single()
                    .call.expectedAccount,
            )
        }

    @Test
    fun p02_aCredentialThatArrivesAfterTheAccountChangedIsNotBound() =
        runTest {
            for (next in listOf(MEMBER_B, null)) {
                val page = Page(this)
                val sdk = CompletableDeferred<BaichuanAuthResult>()
                page.sdkResult = sdk
                page.tap()
                page.succeed(page.urls().single(), AUTH_CONTEXT)
                assertEquals("前提：SDK 授权在途", 1, page.baichuan.authorizations)
                page.member = next
                sdk.complete(BaichuanAuthResult.Token(TOKEN, TOKEN_TTL))
                page.settle()
                assertEquals("不提交 bindings", 0, page.binds().size)
                page.assertStoppedSilently()
            }
        }

    @Test
    fun p03_anExpiredCredentialIsNotRenewedAfterTheAccountChanged() =
        runTest {
            val page = Page(this)
            page.tap()
            page.succeed(page.urls().single(), AUTH_CONTEXT)
            page.member = MEMBER_B
            page.api.fail(page.binds().single(), 30104)
            page.settle()
            assertEquals("不重新取授权地址", 1, page.urls().size)
            assertEquals("不再拉起授权", 1, page.baichuan.authorizations)
            page.assertStoppedSilently()
        }

    @Test
    fun p04_theAuthorizationPageIsNotOpenedAfterTheAccountChanged() =
        runTest {
            val page = Page(this)
            page.tap("pdd")
            page.member = MEMBER_B
            page.succeed(page.urls().single(), """{"auth_jump":${TradeFixtures.plan("h5" to "https://auth.example.test/p")}}""")
            assertTrue("不外跳", page.ports.launched.isEmpty())
            page.assertStoppedSilently()
        }

    @Test
    fun p05_theNewAccountCanAuthorizeAfterTheOldOneStopped() =
        runTest {
            val page = Page(this)
            page.tap()
            page.member = MEMBER_B
            page.succeed(page.urls().single(), AUTH_CONTEXT)
            page.tap()
            assertEquals("新账号自己点：重新取授权地址", 2, page.urls().size)
            assertEquals(
                MEMBER_B,
                page
                    .urls()
                    .last()
                    .call.expectedAccount,
            )
            page.succeed(page.urls().last(), AUTH_CONTEXT)
            assertEquals("只有新账号自己的绑定", listOf<String?>(MEMBER_B), page.binds().map { it.call.expectedAccount })
        }

    // ---------------------------------------------------------------- n：身份暂时不知道

    @Test
    fun n01_authorizingWhileTheIdentityIsUnknownWaitsAndThenWorksOnceItIsKnown() =
        runTest {
            val page = Page(this)
            page.known = false
            page.tap()
            assertEquals("不知道是谁：不取授权地址", 0, page.urls().size)
            assertEquals("不拉起授权", 0, page.baichuan.authorizations)
            page.assertStoppedWithHint()
            page.assertWorksOnceKnown()
        }

    @Test
    fun n02_anAuthorizationContextThatArrivesWhileTheIdentityIsUnknownStartsNothing() =
        runTest {
            val page = Page(this)
            page.tap()
            page.known = false
            page.succeed(page.urls().single(), AUTH_CONTEXT)
            assertEquals("不拉起授权", 0, page.baichuan.authorizations)
            assertEquals("不提交 bindings", 0, page.binds().size)
            page.assertStoppedWithHint()
            page.assertWorksOnceKnown()
        }

    @Test
    fun n03_aCredentialThatArrivesWhileTheIdentityIsUnknownIsNotBound() =
        runTest {
            val page = Page(this)
            val sdk = CompletableDeferred<BaichuanAuthResult>()
            page.sdkResult = sdk
            page.tap()
            page.succeed(page.urls().single(), AUTH_CONTEXT)
            page.known = false
            sdk.complete(BaichuanAuthResult.Token(TOKEN, TOKEN_TTL))
            page.settle()
            assertEquals("不提交 bindings", 0, page.binds().size)
            page.assertStoppedWithHint()
            page.assertWorksOnceKnown()
        }

    private companion object {
        const val MEMBER_A = "fixture-member-a"
        const val MEMBER_B = "fixture-member-b"
        const val TOKEN = "fixture-sdk-token"
        const val TOKEN_TTL = 7200L
        const val AUTH_CONTEXT =
            """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["sdk_token","web_code"],""" +
                """"sdk_app_key":"fixture-sdk-app-key"}"""
    }
}
