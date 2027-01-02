package com.couli.core.network

import com.couli.core.network.PendingStorageFaultFixture.Companion.ABANDONED
import com.couli.core.network.PendingStorageFaultFixture.Companion.ABANDON_PATH
import com.couli.core.network.PendingStorageFaultFixture.Companion.KEY
import com.couli.core.network.PendingStorageFaultFixture.Companion.assertHandedBackAsUnknown
import com.couli.core.network.PendingStorageFaultFixture.Companion.completed
import com.couli.core.network.PendingStorageFaultFixture.Companion.envelope
import com.couli.core.network.PendingStorageFaultFixture.Companion.noResponse
import com.couli.core.network.PendingStorageFaultFixture.Operation
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * BR-ID-10 细则「敏感操作的幂等键」：提交、确认、放弃在途时本机未决记录的存储出错（读不出 / 写不进 / 删不掉），对四类结果分别核对——
 * - 这次调用仍有一个确定的结果交回页面：服务端已成功的按成功，服务端明确拒绝的照常给出拒绝原因，没有结论或非终结的按结果未知；
 * - 没有拿到终结结果的记录不删：下一次进页是待确认，还是原键、原请求体，能确认也能放弃；
 * - 不换新键、不自动重发。
 */
@RunWith(Parameterized::class)
internal class PendingStorageFailureMatrixTest(
    private val operation: Operation,
    private val fault: StorageFault,
    private val outcome: Outcome,
) {
    internal enum class Outcome { SUCCESS, REJECTED, NOT_FINAL, NO_RESPONSE }

    private val fixture = PendingStorageFaultFixture()

    /** 存储正常时的同一次调用：拒绝原因的对照。 */
    private val healthy = PendingStorageFaultFixture()

    @After
    fun close() {
        fixture.close()
        healthy.close()
    }

    private val final = outcome == Outcome.SUCCESS || outcome == Outcome.REJECTED

    private fun response(): MockResponse =
        when (outcome) {
            Outcome.SUCCESS -> envelope(0, DATA)
            Outcome.REJECTED -> envelope(operation.rejectedCode, "{}")
            Outcome.NOT_FINAL -> envelope(NOT_FINAL_CODE)
            Outcome.NO_RESPONSE -> noResponse()
        }

    /** 作废接口的四类结果：已作废、原操作其实被拒绝、作废请求自己出错、没有响应。 */
    private fun abandonResponse(): MockResponse =
        when (outcome) {
            Outcome.SUCCESS -> envelope(0, ABANDONED)
            Outcome.REJECTED -> completed(operation.rejectedCode, "{}")
            Outcome.NOT_FINAL -> envelope(NOT_FINAL_CODE)
            Outcome.NO_RESPONSE -> noResponse()
        }

    private fun arm(answer: MockResponse) {
        fixture.answer = { answer }
        fixture.onArrival = { fixture.storage.breakNow(fault) }
    }

    /** 成功与拒绝：同存储正常时交回的一样。 */
    private fun assertFinalResult(
        result: ApiResult,
        expected: ApiResult,
    ) {
        assertEquals("交回的结果与存储正常时相同", expected, result)
    }

    /** 已有终结结果而记录没删掉的，下一次进页可以还是待确认（原键）；不会停在既不能确认也不能放弃的状态。 */
    private fun assertEndedOrPending() {
        val record = fixture.nextEntry(operation) ?: return
        assertEquals(PendingKeyStore.UNKNOWN, record.stateRaw)
        assertEquals(KEY, record.key)
        fixture.assertConfirmResendsTheOriginal(operation)
    }

    /** 首次提交收到非终结答复、而这类故障没有妨碍记录落地：键的去留同存储正常时（BR-ID-10「从未出现过结果未知的键」）。 */
    private fun storageStillSettlesFirstSubmit(): Boolean =
        outcome == Outcome.NOT_FINAL &&
            when (fault) {
                StorageFault.READ -> false
                StorageFault.WRITE -> !PendingKeyStore.strictOperation(operation.id)
                StorageFault.DELETE -> PendingKeyStore.strictOperation(operation.id)
            }

    @Test
    fun firstSubmit() {
        arm(response())
        val result = fixture.submit(operation)
        if (final) {
            healthy.answer = { response() }
            assertFinalResult(result, healthy.submit(operation))
            assertEquals("不自动重发", 1, fixture.sent(operation.path).size)
            assertEndedOrPending()
            return
        }
        assertEquals("不自动重发", 1, fixture.sent(operation.path).size)
        if (storageStillSettlesFirstSubmit()) {
            assertEquals(NOT_FINAL_CODE, (result as ApiResult.Failure).code)
            val record = fixture.nextEntry(operation)
            assertTrue("没有停在在途：$record", record == null || record.stateRaw == PendingKeyStore.HELD)
            return
        }
        assertHandedBackAsUnknown("$operation", result)
        fixture.assertNewSubmissionIsNotSent(operation)
        fixture.assertPendingAtNextEntry(operation)
        fixture.assertConfirmResendsTheOriginal(operation)
    }

    @Test
    fun confirm() {
        fixture.seedUnknown(operation)
        arm(response())
        val result = fixture.confirm(operation)
        assertEquals("确认用原键", listOf(KEY), fixture.sent(operation.path).map { it.key })
        if (final) {
            healthy.seedUnknown(operation)
            healthy.answer = { response() }
            assertFinalResult(result, healthy.confirm(operation))
            assertEndedOrPending()
            return
        }
        assertHandedBackAsUnknown("$operation", result)
        fixture.assertNewSubmissionIsNotSent(operation)
        fixture.assertPendingAtNextEntry(operation)
        fixture.assertAbandonVoidsTheOriginal(operation)
    }

    @Test
    fun abandon() {
        fixture.seedUnknown(operation)
        arm(abandonResponse())
        val result = fixture.abandon(operation)
        assertEquals("作废接口只调一次", 1, fixture.sent(ABANDON_PATH).size)
        assertTrue("不重发原操作", fixture.sent(operation.path).isEmpty())
        if (final) {
            healthy.seedUnknown(operation)
            healthy.answer = { abandonResponse() }
            assertFinalResult(result, healthy.abandon(operation))
            assertEndedOrPending()
            return
        }
        if (outcome == Outcome.NOT_FINAL) {
            assertHandedBackAsUnknown("$operation", result)
        } else {
            assertTrue("没有响应：$result", result is ApiResult.TransportFailure)
        }
        fixture.assertNewSubmissionIsNotSent(operation)
        fixture.assertPendingAtNextEntry(operation)
        fixture.assertConfirmResendsTheOriginal(operation)
    }

    /** 冷启动：新进程只看本机记录，没有终结结果的恢复为待确认，已结束的不再出现或仍可用原键确认。 */
    @Test
    fun coldStartAfterTheSubmit() {
        arm(response())
        runCatching { fixture.submit(operation) }
        val restarted = fixture.newProcess()
        val record = fixture.nextEntry(operation, restarted)
        if (outcome == Outcome.NO_RESPONSE) {
            assertEquals("没有响应的一定还在", KEY, record?.key)
        }
        if (record == null || record.stateRaw == PendingKeyStore.HELD) {
            assertEquals("不自动重发", 1, fixture.sent(operation.path).size)
            return
        }
        assertEquals(PendingKeyStore.UNKNOWN, record.stateRaw)
        assertEquals("冷启动不自动重发", 1, fixture.sent(operation.path).size)
        fixture.assertConfirmResendsTheOriginal(operation, restarted)
        assertNull(restarted.pendingFor(operation.id))
    }

    internal companion object {
        const val NOT_FINAL_CODE = 50001
        const val DATA = """{"fixture_id":"fixture-1"}"""

        /** 提现与申请注销各代表一类：后者从未结果未知时的非终结答复保留原键（PendingKeyStore.strictOperation）。 */
        @JvmStatic
        @Parameterized.Parameters(name = "{0} {1} {2}")
        fun cases(): List<Array<Any>> =
            listOf(Operation.WITHDRAW, Operation.DELETION).flatMap { operation ->
                StorageFault.entries.flatMap { fault -> Outcome.entries.map { arrayOf<Any>(operation, fault, it) } }
            }
    }
}
