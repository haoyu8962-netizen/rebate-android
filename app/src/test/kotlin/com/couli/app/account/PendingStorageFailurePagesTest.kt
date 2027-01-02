@file:Suppress("MagicNumber")

package com.couli.app.account

import android.app.Application
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.PendingKeyBackend
import com.couli.core.network.PendingKeyRecord
import com.couli.core.network.PendingKeyStore
import com.couli.feature.login.BindPhonePendingTags
import com.couli.feature.login.BindPhoneTags
import com.couli.feature.me.AccountTags
import com.couli.feature.wallet.WalletTags
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 提交在途时本机未决记录的存储出错（BR-ID-10 细则「敏感操作的幂等键」），五个页面各走一遍：注销、换手机号、绑定手机号、收款账号、提现。
 * App 不退出；没有结果的不能再用新键提交；存储恢复后重新进页是待确认，【确认】用原键、原请求体；服务端已成功的照常显示成功，明确拒绝的照常说明原因。
 * 真实外壳、导航、页面与网络层，只有传输层是假服务、记录后端可以随时坏掉。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions")
class PendingStorageFailurePagesTest : AccountHarness() {
    private enum class Fault { READ, WRITE, DELETE }

    private class StorageBroken(
        operation: Fault,
    ) : IllegalStateException("测试：本机记录 $operation 出错")

    private class FaultyBackend(
        private val inner: MemoryPendingKeyBackend,
    ) : PendingKeyBackend {
        @Volatile var fault: Fault? = null

        /** 抛过几次错（等结算走到存储）。 */
        val failures = AtomicInteger()

        private fun guard(operation: Fault) {
            if (fault != operation) return
            failures.incrementAndGet()
            throw StorageBroken(operation)
        }

        override fun read(
            account: String,
            key: String,
        ): PendingKeyRecord? {
            guard(Fault.READ)
            return inner.read(account, key)
        }

        override fun list(account: String): List<PendingKeyRecord> {
            guard(Fault.READ)
            return inner.list(account)
        }

        override fun write(record: PendingKeyRecord) {
            guard(Fault.WRITE)
            inner.write(record)
        }

        override fun delete(
            account: String,
            key: String,
        ) {
            guard(Fault.DELETE)
            inner.delete(account, key)
        }
    }

    private val storage by lazy { FaultyBackend(pendingBackend) }

    /**
     * 没有人接住的协程异常在设备上就是 App 退出；测试里由 Compose 测试环境在用例结束时报告，这里统一成断言失败。
     * 放在底座的规则外层，才看得到它的报告。
     */
    @get:Rule(order = -100)
    val appSurvives =
        TestRule { base, _ ->
            object : Statement() {
                override fun evaluate() {
                    val error = runCatching { base.evaluate() }.exceptionOrNull() ?: return
                    val uncaught = (listOf(error) + error.suppressedExceptions).firstOrNull { it is StorageBroken } ?: throw error
                    val stoppedAt = if (uncaught === error) "" else "；页面停在：${error.message}"
                    throw AssertionError("App 不退出，实际有没接住的异常：$uncaught$stoppedAt", error)
                }
            }
        }

    /** 把 [launch] 建好的未决键存储接到可以坏掉的后端（底座建的是内存后端，没有替换它的入口）。 */
    private fun useFaultyStorage() {
        val backend = PendingKeyStore::class.java.declaredFields.single { it.type == PendingKeyBackend::class.java }
        backend.isAccessible = true
        backend.set(pendingStore, storage)
    }

    /** 下一次提交到达服务端时存储坏掉，服务端按 [answer] 回答。 */
    private fun breakWhileInFlight(
        method: String,
        path: String,
        fault: Fault = Fault.READ,
        answer: () -> MockResponse = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) },
    ) = enqueue(method, path) {
        storage.fault = fault
        answer()
    }

    private fun awaitStorageFailure(
        method: String,
        path: String,
    ) {
        idleUntil("提交到达、结算走到存储") { all(method, path).isNotEmpty() && storage.failures.get() > 0 }
        repeat(3) { settle() }
        assertEquals("没有自动重发", 1, all(method, path).size)
    }

    /** 存储恢复、离开再进页：待确认，【确认】可点；点了用原键、原请求体只发一次，记录结束。 */
    private fun assertReentryConfirmsTheOriginal(
        method: String,
        path: String,
        card: String,
        confirm: String,
        reopen: () -> Unit,
    ) {
        storage.fault = null
        composeRule.runOnUiThread { navController.popBackStack() }
        settle()
        reopen()
        idleUntil("重新进页是待确认") { has(card) }
        idleUntil("【确认】可点") { enabled(confirm) }
        assertEquals("进页不自动重发", 1, all(method, path).size)
        click(confirm)
        idleUntil("确认已发出") { all(method, path).size == 2 }
        idleUntil("键已结束") { records().isEmpty() }
        val (first, second) = all(method, path)
        assertEquals("原键", first.key, second.key)
        assertEquals("原请求体", first.body, second.body)
    }

    // ---------------------------------------------------------------- 注销

    private fun applyDeletion() {
        serverState.requireStepUp = false
        launch()
        useFaultyStorage()
        openDeleteFromSettings()
        checkWaiverAndSubmit()
    }

    @Test
    fun deletionWithoutAResultIsConfirmableAtTheNextEntry() {
        breakWhileInFlight("POST", DELETION)
        applyDeletion()
        awaitStorageFailure("POST", DELETION)
        assertFalse("不能再用新键申请", enabled(AccountTags.DELETE_SUBMIT))
        assertReentryConfirmsTheOriginal("POST", DELETION, AccountTags.PENDING_CARD, AccountTags.PENDING_CONFIRM) {
            openDeleteFromSettings()
        }
    }

    @Test
    fun deletionAcceptedByTheServerShowsCooling() {
        breakWhileInFlight("POST", DELETION, Fault.DELETE) {
            serverState.deletion = deletionJson("cooling", canCancel = true)
            envelope(serverState.deletion)
        }
        applyDeletion()
        awaitStorageFailure("POST", DELETION)
        idleUntil("申请成功，进入冷静期") { has(AccountTags.DELETE_COOLING) }
    }

    @Test
    fun deletionRejectedByTheServerShowsTheReason() {
        breakWhileInFlight("POST", DELETION, Fault.DELETE) { envelope("null", 30412) }
        applyDeletion()
        awaitStorageFailure("POST", DELETION)
        idleUntil("说明拒绝原因") { hasText(t("error.30412")) }
    }

    /** 放弃在途时存储出错：键保持未决，重新进页仍能确认。 */
    @Test
    fun abandoningADeletionWithoutAResultKeepsItConfirmable() {
        enqueueTimeout("POST", DELETION)
        applyDeletion()
        idleUntil("待确认") { has(AccountTags.PENDING_CARD) && enabled(AccountTags.PENDING_ABANDON) }
        breakWhileInFlight("POST", ABANDON, Fault.WRITE)
        tap(AccountTags.PENDING_ABANDON)
        idleUntil("放弃的二次确认") { has(AccountTags.ABANDON_OK) }
        tap(AccountTags.ABANDON_OK)
        awaitStorageFailure("POST", ABANDON)
        assertReentryConfirmsTheOriginal("POST", DELETION, AccountTags.PENDING_CARD, AccountTags.PENDING_CONFIRM) {
            openDeleteFromSettings()
        }
    }

    // ---------------------------------------------------------------- 换手机号

    @Test
    fun phoneChangeWithoutAResultIsConfirmableAtTheNextEntry() {
        launch()
        useFaultyStorage()
        openPhoneChange()
        passStep1()
        fillStep2()
        breakWhileInFlight("POST", BIND)
        tap(AccountTags.PHONE_SUBMIT)
        awaitStorageFailure("POST", BIND)
        assertFalse("不能再用新键提交", enabled(AccountTags.PHONE_SUBMIT))
        // 这里只核对原键重发，不再要求一次二次验证
        serverState.requireStepUp = false
        assertReentryConfirmsTheOriginal("POST", BIND, AccountTags.PENDING_CARD, AccountTags.PENDING_CONFIRM) {
            openPhoneChange()
        }
    }

    // ---------------------------------------------------------------- 绑定手机号

    private fun openBindPhone() {
        open(SETTINGS)
        idleUntil("设置页手机号行") { has(PHONE_ROW) && enabled(PHONE_ROW) }
        click(PHONE_ROW)
        idleUntil("绑手机页") { has(BindPhoneTags.PAGE) }
    }

    private fun fillBindPhone() {
        serverState.phoneBound = false
        launch()
        useFaultyStorage()
        openBindPhone()
        type(BindPhoneTags.PHONE, PHONE_NEW)
        sendBindCode()
    }

    @Test
    fun bindPhoneWithoutAResultIsConfirmableAtTheNextEntry() {
        fillBindPhone()
        breakWhileInFlight("POST", BIND)
        type(BindPhoneTags.CODE, CODE_OK)
        submitBindIfNotStarted(requireNoRequest = true)
        awaitStorageFailure("POST", BIND)
        assertFalse("不能再用新键提交", enabled(BindPhoneTags.SUBMIT))
        assertReentryConfirmsTheOriginal("POST", BIND, BindPhonePendingTags.CARD, BindPhonePendingTags.CONFIRM) {
            openBindPhone()
        }
    }

    /** 发出之前就读不出记录：不能确认有没有上一笔，不发出，App 不退出。 */
    @Test
    fun bindPhoneIsNotSentWhileTheRecordCannotBeRead() {
        fillBindPhone()
        storage.fault = Fault.READ
        type(BindPhoneTags.CODE, CODE_OK)
        submitBindIfNotStarted(requireNoRequest = true)
        idleUntil("提交读过记录") { storage.failures.get() > 0 }
        repeat(3) { settle() }
        assertTrue("没有发出", all("POST", BIND).isEmpty())
        assertFalse("不停在提交中", bindPhonePage().state.value.submitting)
    }

    // ---------------------------------------------------------------- 收款账号

    private fun openWallet(vararg routes: String) =
        routes.forEach { route ->
            composeRule.runOnUiThread { checkNotNull(wallet).open(route, JsonObject(emptyMap())) }
            idleUntil(route) { top() == route }
        }

    private fun launchWallet() {
        launch(withWallet = true)
        useFaultyStorage()
        idleUntil("会话就绪") { login.phoneChecksSettled() && wallet?.realnameVerified() == true }
    }

    private fun savePayout() {
        launchWallet()
        openWallet("Wallet", "PayoutAccount")
        idleUntil("收款账号表单") { has(WalletTags.PAYOUT_LOGON) }
        type(WalletTags.PAYOUT_LOGON, "fixture@example.com")
        type(WalletTags.PAYOUT_PAYEE, "测试三")
        click(WalletTags.PAYOUT_SAVE)
    }

    @Test
    fun payoutAccountWithoutAResultIsConfirmableAtTheNextEntry() {
        breakWhileInFlight("PUT", PAYOUT_ACCOUNT)
        savePayout()
        awaitStorageFailure("PUT", PAYOUT_ACCOUNT)
        assertFalse("不能再用新键保存", enabled(WalletTags.PAYOUT_SAVE))
        assertReentryConfirmsTheOriginal("PUT", PAYOUT_ACCOUNT, WalletTags.PENDING_CARD, WalletTags.PENDING_CONFIRM) {
            openWallet("PayoutAccount")
        }
    }

    @Test
    fun payoutAccountSavedByTheServerReturnsToTheWallet() {
        breakWhileInFlight("PUT", PAYOUT_ACCOUNT, Fault.DELETE) { envelope(SAVED_ACCOUNT) }
        savePayout()
        awaitStorageFailure("PUT", PAYOUT_ACCOUNT)
        idleUntil("保存成功回钱包") { top() == "Wallet" }
    }

    // ---------------------------------------------------------------- 提现

    /** 提现页要的规则与收款账号；其余仍由底座的假服务回答。 */
    private fun answerWithdrawReads() {
        val base = server.dispatcher
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty().substringBefore('?')
                    return when {
                        request.method == "GET" && path == "$WITHDRAWALS/rules" -> envelope(RULES)
                        request.method == "GET" && path == PAYOUT_ACCOUNT -> envelope(SAVED_ACCOUNT)
                        else -> base.dispatch(request)
                    }
                }
            }
    }

    private fun submitWithdrawal() {
        answerWithdrawReads()
        launchWallet()
        openWallet("Wallet", "Withdraw")
        idleUntil("提现表单") { has(WalletTags.WITHDRAW_INPUT) }
        type(WalletTags.WITHDRAW_INPUT, "10")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ESTIMATE_WAIT_MS))
        idleUntil("【提现】可点") { enabled(WalletTags.WITHDRAW_SUBMIT) }
        tap(WalletTags.WITHDRAW_SUBMIT)
    }

    @Test
    fun withdrawalWithoutAResultIsConfirmableAtTheNextEntry() {
        breakWhileInFlight("POST", WITHDRAWALS)
        submitWithdrawal()
        awaitStorageFailure("POST", WITHDRAWALS)
        assertFalse("不能再用新键提现", enabled(WalletTags.WITHDRAW_SUBMIT))
        assertReentryConfirmsTheOriginal("POST", WITHDRAWALS, WalletTags.PENDING_CARD, WalletTags.PENDING_CONFIRM) {
            openWallet("Withdraw")
        }
    }

    @Test
    fun withdrawalAcceptedByTheServerOpensTheRecords() {
        breakWhileInFlight("POST", WITHDRAWALS, Fault.DELETE) { envelope("""{"withdrawal_id":"fixture-w1"}""") }
        submitWithdrawal()
        awaitStorageFailure("POST", WITHDRAWALS)
        idleUntil("提现成功，打开提现记录") { top() == "WithdrawRecords" }
    }

    private companion object {
        const val PAYOUT_ACCOUNT = "/v1/me/payout-account"
        const val WITHDRAWALS = "/v1/withdrawals"
        const val ESTIMATE_WAIT_MS = 600L
        const val SAVED_ACCOUNT =
            """{"payout_method":"alipay","masked_account":"fi***@example.com","masked_payee_name":"**三",""" +
                """"change_remaining_this_month":1}"""
        const val RULES =
            """{"can_withdraw":true,"block_code":null,"block_reason":null,"max_withdrawable_fen":1200,"withdrawable_fen":1234,""" +
                """"daily_remaining":1,"monthly_remaining":10,"est_fee_fen":0,"est_tax_fen":0,""" +
                """"est_net_fen":1000,"quick_amounts_fen":[500,1000]}"""
    }
}
