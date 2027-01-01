package com.couli.app.wallet

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.AppRouting
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.PendingKeyRecord
import com.couli.core.network.PendingTarget
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateCheck
import com.couli.core.wallet.AccountRisk
import com.couli.core.wallet.WalletRateGate
import com.couli.feature.wallet.FormOwner
import com.couli.feature.wallet.WalletApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * App 给钱包页的账号风控状态（WalletEnv.accountRisk）：取 GET /v1/me 的 risk（契约 RiskInfo），原样交出 state、reason_category、frozen_until；
 * 读不到、字段缺失、会话已换都交 null；与其他 getMe 共用同一份禁用期。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class AppWalletAccountRiskTest {
    private var epoch = 1L
    private var user = "user-a"
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val meGate = WalletRateGate(scope) { NOW }
    private val api = MeApi()
    private val wallet by lazy {
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val routing =
            AppRouting(ApplicationProvider.getApplicationContext(), environment, initialUpdate = UpdateCheck.OK).also {
                it.updateSession(SessionState.PHONE_BOUND, resumePending = false)
            }
        AppWallet(
            api = api,
            store = null,
            routing = routing,
            sessionEpoch = { epoch },
            account = { user },
            writer = { true },
            forceUpdate = {},
            cache = null,
            mask = null,
            realname = null,
            labor = null,
            stepUpPhone = { null },
            clock = { NOW },
            meRead = { meGate },
        )
    }

    @After fun close() = scope.cancel()

    private class MeApi : WalletApi {
        var answer: ApiResult = me("null")
        var held: CompletableDeferred<ApiResult>? = null
        val sent = mutableListOf<String>()
        val accounts = mutableListOf<String?>()

        override suspend fun send(call: ApiCall): ApiResult {
            if (call.ownership?.sendAllowed?.invoke() == false) return ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED)
            sent += call.operationId
            accounts += call.expectedAccount
            return held?.await() ?: answer
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)

        override fun pendingFor(operationId: String): PendingKeyRecord? = null

        override fun restorePending() = true

        override suspend fun confirmPending(
            operationId: String,
            stepUpToken: String?,
            target: PendingTarget,
        ): ApiResult = error("只读")

        override suspend fun abandonPending(
            operationId: String,
            target: PendingTarget,
        ): ApiResult = error("只读")
    }

    private fun read(owner: FormOwner = FormOwner(user, epoch)): AccountRisk? = runBlocking { wallet.env.accountRisk(owner) }

    @Test fun frozenRiskIsHandedOverAsTheServerSentIt() {
        api.answer = me(FROZEN)
        assertEquals(AccountRisk("frozen", "abnormal_trade", "2026-11-15T00:00:00+08:00"), read())
        assertEquals(listOf("getMe"), api.sent)
    }

    /** 读取固定归属的账号：网络层在取凭据前按它核对。 */
    @Test fun readIsPinnedToTheOwnerAccount() {
        read()
        epoch = 2L
        user = "user-b"
        read()
        assertEquals(listOf<String?>("user-a", "user-b"), api.accounts)
    }

    @Test fun nullReasonAndExpiryStayNull() {
        api.answer = me("""{"state":"normal","reason_category":null,"frozen_until":null,"prev_risk_state":null}""")
        assertEquals(AccountRisk("normal", null, null), read())
    }

    @Test fun failedOrIncompleteReadsGiveNothing() {
        api.answer = me(FROZEN)
        assertEquals("对照：完整的答复读得到", "frozen", read()?.state)
        val bad =
            listOf(
                "断网" to WalletVisualFixtures.offline(),
                "服务端错误" to WalletVisualFixtures.failure(),
                "没有 risk" to ApiResult.Success(Json.parseToJsonElement("""{"user_id":"user-a"}"""), "trace-000123", null),
                "risk 是空" to me("null"),
                "没有 state" to me("""{"reason_category":"abnormal_trade","frozen_until":null}"""),
                "state 不是文字" to me("""{"state":1,"reason_category":null,"frozen_until":null}"""),
            )
        bad.forEach { (name, result) ->
            api.answer = result
            assertNull(name, read())
        }
        assertTrue("读不到不另出错误提示", wallet.openErrors.value.isEmpty())
    }

    @Test fun resultOfThePreviousAccountIsNotHandedOver() {
        api.answer = me(FROZEN)
        assertEquals("对照：同一个账号读得到", "frozen", read()?.state)
        val held = CompletableDeferred<ApiResult>().also { api.held = it }
        val owner = FormOwner(user, epoch)
        val reading = scope.async { wallet.env.accountRisk(owner) }
        epoch = 2L
        user = "user-b"
        held.complete(me(FROZEN))
        assertNull(runBlocking { reading.await() })
    }

    @Test fun rateLimitIsSharedWithOtherAccountReads() {
        api.answer = WalletVisualFixtures.failure(42901)
        assertNull(read())
        assertTrue("42901 进入共用的禁用期", meGate.active)
        api.answer = me(FROZEN)
        assertNull("禁用期内不发", read())
        assertEquals(listOf("getMe"), api.sent)
    }

    private companion object {
        const val NOW = 1_791_000_000_000L
        const val FROZEN =
            """{"state":"frozen","reason_category":"abnormal_trade","frozen_until":"2026-11-15T00:00:00+08:00","prev_risk_state":null}"""

        fun me(risk: String): ApiResult =
            ApiResult.Success(
                Json.parseToJsonElement("""{"user_id":"user-a","realname_status":"verified","risk":$risk}"""),
                "trace-000123",
                null,
            )
    }
}
