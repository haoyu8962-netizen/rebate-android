package com.couli.core.network

import com.couli.core.network.PendingStorageFaultFixture.Companion.ACCOUNT
import com.couli.core.network.PendingStorageFaultFixture.Companion.KEY
import com.couli.core.network.PendingStorageFaultFixture.Companion.OTHER_ACCOUNT
import com.couli.core.network.PendingStorageFaultFixture.Companion.assertHandedBackAsUnknown
import com.couli.core.network.PendingStorageFaultFixture.Companion.completed
import com.couli.core.network.PendingStorageFaultFixture.Companion.envelope
import com.couli.core.network.PendingStorageFaultFixture.Companion.noResponse
import com.couli.core.network.PendingStorageFaultFixture.Operation
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BR-ID-10 细则「敏感操作的幂等键」：存储在请求在途时出错的边界——只坏一下、各种非终结答复、换了账号、重复点击、没有发出就结束、
 * 放弃时原操作其实已成功。四类结果 × 三种故障的全表见 [PendingStorageFailureMatrixTest]。
 */
internal class PendingStorageFailureTest {
    private val fixture = PendingStorageFaultFixture()

    @After
    fun close() = fixture.close()

    private fun breakOnArrival(
        fault: StorageFault,
        times: Int = Int.MAX_VALUE,
    ) {
        fixture.onArrival = { fixture.storage.breakNow(fault, times) }
    }

    @Test
    fun aSingleStorageErrorWithNoResponseIsStillHandedBackAsUnknown() {
        listOf(StorageFault.READ, StorageFault.WRITE).forEach { fault ->
            val one = PendingStorageFaultFixture()
            try {
                one.answer = { noResponse() }
                one.onArrival = { one.storage.breakNow(fault, times = 1) }
                assertHandedBackAsUnknown("$fault 只坏一次", one.submit(Operation.WITHDRAW))
                one.assertPendingAtNextEntry(Operation.WITHDRAW)
                one.assertConfirmResendsTheOriginal(Operation.WITHDRAW)
            } finally {
                one.close()
            }
        }
    }

    @Test
    fun aSingleStorageErrorWhileConfirmingKeepsTheKeyPending() {
        fixture.seedUnknown(Operation.PAYOUT)
        fixture.answer = { envelope(50001) }
        breakOnArrival(StorageFault.WRITE, times = 1)

        assertHandedBackAsUnknown("确认得 50001、写不进一次", fixture.confirm(Operation.PAYOUT))
        fixture.assertPendingAtNextEntry(Operation.PAYOUT)
        fixture.assertAbandonVoidsTheOriginal(Operation.PAYOUT)
    }

    /** 提现首次提交收到 40901：原键仍在处理（BR-ID-10「其余响应一律不结束」、BR-ID-01 ④）。 */
    @Test
    fun aBusyWithdrawalIsUnknownEvenWhenTheRecordCannotBeWritten() {
        fixture.answer = { envelope(40901) }
        breakOnArrival(StorageFault.WRITE)

        assertHandedBackAsUnknown("提现 40901", fixture.submit(Operation.WITHDRAW))
        assertEquals(1, fixture.sent(Operation.WITHDRAW.path).size)
        fixture.assertPendingAtNextEntry(Operation.WITHDRAW)
        fixture.assertConfirmResendsTheOriginal(Operation.WITHDRAW)
    }

    @Test
    fun everyNonFinalCodeOnTheFirstSubmitIsUnknownWhenTheRecordCannotBeRemoved() {
        listOf(10005, 20001, 42901, 44001, 50001).forEach { code ->
            val one = PendingStorageFaultFixture()
            try {
                one.answer = { envelope(code, "{}") }
                one.onArrival = { one.storage.breakNow(StorageFault.DELETE) }
                assertHandedBackAsUnknown("$code", one.submit(Operation.PAYOUT))
                one.assertPendingAtNextEntry(Operation.PAYOUT)
                one.assertConfirmResendsTheOriginal(Operation.PAYOUT)
            } finally {
                one.close()
            }
        }
    }

    /** 20903 是终结结果：键已作废，照常说明，不按结果未知。 */
    @Test
    fun anAbandonedKeyIsReportedAsAbandonedWhenTheRecordCannotBeRemoved() {
        fixture.seedUnknown(Operation.WITHDRAW)
        fixture.answer = { envelope(20903) }
        breakOnArrival(StorageFault.DELETE)

        val result = PendingStorageFaultFixture.returned { fixture.confirm(Operation.WITHDRAW) }
        assertEquals(20903, (result as ApiResult.Failure).code)
        assertEquals("键已结束，不再是结果未知", false, result.effect.pendingKeyUnknown)
        assertEquals(1, fixture.sent(Operation.WITHDRAW.path).size)
    }

    @Test
    fun bindPhoneWithoutAResponseStaysConfirmable() {
        fixture.answer = { noResponse() }
        breakOnArrival(StorageFault.READ)

        assertHandedBackAsUnknown("绑定手机号", fixture.submit(Operation.PHONE))
        fixture.assertNewSubmissionIsNotSent(Operation.PHONE)
        fixture.assertPendingAtNextEntry(Operation.PHONE)
        fixture.assertConfirmResendsTheOriginal(Operation.PHONE)
    }

    /** 放弃时得到「原操作已成功」：按原操作的成功交回。 */
    @Test
    fun abandonFindingTheOriginalSuccessHandsBackThatSuccess() {
        StorageFault.entries.forEach { fault ->
            val one = PendingStorageFaultFixture()
            try {
                one.seedUnknown(Operation.WITHDRAW)
                one.answer = { completed(0, """{"withdrawal_id":"fixture-w1"}""") }
                one.onArrival = { one.storage.breakNow(fault) }
                val result = one.abandon(Operation.WITHDRAW)
                assertTrue("$fault：$result", result is ApiResult.Success)
                assertEquals(Json.parseToJsonElement("""{"withdrawal_id":"fixture-w1"}"""), (result as ApiResult.Success).data)
                assertTrue("不重发原操作", one.sent(Operation.WITHDRAW.path).isEmpty())
            } finally {
                one.close()
            }
        }
    }

    // ---------------------------------------------------------------- 换账号、重复点击

    @Test
    fun aLateResultAfterSwitchingAccountsStaysWithTheOriginalAccount() {
        fixture.answer = { noResponse() }
        fixture.onArrival = {
            fixture.tokens.save("access-B", "refresh-B", SessionScopeRaw.FULL, OTHER_ACCOUNT)
            fixture.storage.breakNow(StorageFault.READ)
        }

        assertHandedBackAsUnknown("换了账号之后", fixture.submit(Operation.WITHDRAW))
        assertNull("别的账号看不到", fixture.nextEntry(Operation.WITHDRAW))
        assertTrue("别的账号不能确认", fixture.confirm(Operation.WITHDRAW) is ApiResult.LocalReject)
        assertEquals("没有替别的账号发出", 1, fixture.sent(Operation.WITHDRAW.path).size)

        fixture.tokens.save("access-A", "refresh-A", SessionScopeRaw.FULL, ACCOUNT)
        fixture.assertPendingAtNextEntry(Operation.WITHDRAW)
        fixture.assertConfirmResendsTheOriginal(Operation.WITHDRAW)
    }

    @Test
    fun tappingAgainWhileTheFirstIsInFlightSendsNothingNew() {
        var second: ApiResult? = null
        fixture.answer = { noResponse() }
        fixture.onArrival = {
            fixture.storage.breakNow(StorageFault.READ)
            second = fixture.submit(Operation.WITHDRAW, key = "key-second-tap")
        }

        assertHandedBackAsUnknown("第一次点击", fixture.submit(Operation.WITHDRAW))
        assertTrue("第二次点击在本地拒绝：$second", second is ApiResult.LocalReject)
        assertEquals("只发出一次", listOf(KEY), fixture.sent(Operation.WITHDRAW.path).map { it.key })
        fixture.assertPendingAtNextEntry(Operation.WITHDRAW)
    }

    @Test
    fun confirmingTwiceWhileStorageIsBrokenSendsOnce() {
        var second: ApiResult? = null
        fixture.seedUnknown(Operation.WITHDRAW)
        fixture.answer = { noResponse() }
        fixture.onArrival = {
            fixture.storage.breakNow(StorageFault.WRITE)
            second = fixture.confirm(Operation.WITHDRAW)
        }

        assertHandedBackAsUnknown("第一次确认", fixture.confirm(Operation.WITHDRAW))
        assertTrue("第二次确认在本地拒绝：$second", second is ApiResult.LocalReject)
        assertEquals(1, fixture.sent(Operation.WITHDRAW.path).size)
        fixture.assertPendingAtNextEntry(Operation.WITHDRAW)
    }

    // ---------------------------------------------------------------- 没有发出就结束：收尾出错不改变已有的结果

    @Test
    fun aSubmitStoppedBeforeSendingKeepsItsOwnReason() {
        val result = fixture.submit(Operation.WITHDRAW, ownership = fixture.blockedBeforeSending(StorageFault.DELETE))

        assertEquals(ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED), result)
        assertTrue("没有发出", fixture.sent(Operation.WITHDRAW.path).isEmpty())
        // 记录没删掉的按未知处理：仍可确认或放弃，不会停在在途
        val record = fixture.nextEntry(Operation.WITHDRAW)
        if (record != null) fixture.assertAbandonVoidsTheOriginal(Operation.WITHDRAW)
    }

    @Test
    fun aConfirmStoppedBeforeSendingKeepsItsOwnReasonAndTheKey() {
        fixture.seedUnknown(Operation.WITHDRAW)
        val result = fixture.confirm(Operation.WITHDRAW, ownership = fixture.blockedBeforeSending(StorageFault.WRITE))

        assertEquals(ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED), result)
        assertTrue("没有发出", fixture.sent(Operation.WITHDRAW.path).isEmpty())
        fixture.assertPendingAtNextEntry(Operation.WITHDRAW)
        fixture.assertConfirmResendsTheOriginal(Operation.WITHDRAW)
    }

    @Test
    fun anAbandonStoppedBeforeSendingKeepsItsOwnReasonAndTheKey() {
        fixture.seedUnknown(Operation.WITHDRAW)
        val result = fixture.abandon(Operation.WITHDRAW, ownership = fixture.blockedBeforeSending(StorageFault.READ))

        assertEquals(ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED), result)
        assertTrue("没有调作废接口", fixture.sent(PendingStorageFaultFixture.ABANDON_PATH).isEmpty())
        fixture.assertPendingAtNextEntry(Operation.WITHDRAW)
        fixture.assertAbandonVoidsTheOriginal(Operation.WITHDRAW)
    }

    /** 收尾时存储出错的键，留在原页面就已经是待确认，能确认也能放弃，不用等切回前台或冷启动。 */
    @Test
    fun aKeyWhoseReleaseFailedIsPendingWithoutARestore() {
        listOf<(PendingStorageFaultFixture) -> Unit>(
            { it.assertConfirmResendsTheOriginal(Operation.WITHDRAW) },
            { it.assertAbandonVoidsTheOriginal(Operation.WITHDRAW) },
        ).forEach { resolve ->
            val confirmed = PendingStorageFaultFixture()
            val submitted = PendingStorageFaultFixture()
            try {
                confirmed.seedUnknown(Operation.WITHDRAW)
                confirmed.confirm(Operation.WITHDRAW, ownership = confirmed.blockedBeforeSending(StorageFault.WRITE))
                confirmed.assertPendingWithoutRestore(Operation.WITHDRAW)
                resolve(confirmed)

                submitted.submit(Operation.WITHDRAW, ownership = submitted.blockedBeforeSending(StorageFault.DELETE))
                submitted.assertPendingWithoutRestore(Operation.WITHDRAW)
                resolve(submitted)
            } finally {
                confirmed.close()
                submitted.close()
            }
        }
    }

    /** 服务端可能已经受理、传输层却抛出意外异常：没有拿到统一外壳就是结果未知，记录留着；异常原样交给调用方。 */
    @Test
    fun anUnexpectedTransportExceptionLeavesTheKeyPendingAndIsRethrown() {
        val crash = IllegalStateException("测试：传输层意外异常")
        val http =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    chain.proceed(chain.request()).close()
                    throw crash
                }.build()
        val api = fixture.newProcess(http)

        val thrown =
            runCatching {
                api.execute(ApiCall(Operation.WITHDRAW.id, body = Operation.WITHDRAW.body, idempotencyKey = KEY))
            }.exceptionOrNull()

        assertSame("原来的异常", crash, thrown)
        assertEquals("只发出一次", 1, fixture.sent(Operation.WITHDRAW.path).size)
        assertEquals(
            "抛出时已按结果未知记下",
            PendingKeyStore.UNKNOWN,
            fixture.storage.inner
                .read(ACCOUNT, KEY)
                ?.stateRaw,
        )
        assertEquals("同一进程里已是待确认", KEY, api.pendingFor(Operation.WITHDRAW.id)?.key)
        fixture.assertConfirmResendsTheOriginal(Operation.WITHDRAW)
    }
}
