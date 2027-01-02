package com.couli.core.network

import com.couli.core.network.PendingStorageFaultFixture.Companion.ACCOUNT
import com.couli.core.network.PendingStorageFaultFixture.Companion.KEY
import com.couli.core.network.PendingStorageFaultFixture.Companion.envelope
import com.couli.core.network.PendingStorageFaultFixture.Companion.noResponse
import com.couli.core.network.PendingStorageFaultFixture.Operation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BR-ID-10 细则「敏感操作的幂等键」：键已有终结结果、本机记录暂时删不掉时——本进程里不再当作待确认，下次提交前先补删，删不掉不发；
 * 二次验证沿用原键；冷启动按结果未知恢复。
 */
internal class PendingStorageLeftoverTest {
    private val fixture = PendingStorageFaultFixture()

    @After
    fun close() = fixture.close()

    private fun leftoverAfter(
        operation: Operation,
        code: Int,
    ) {
        fixture.answer = { envelope(code, "{}") }
        fixture.onArrival = { fixture.storage.breakNow(StorageFault.DELETE) }
        fixture.submit(operation)
        fixture.onArrival = {}
        assertNotNull("记录还留在存储里", fixture.storage.inner.read(ACCOUNT, KEY))
    }

    @Test
    fun anEndedKeyIsNotPendingWhileItsRecordRemains() {
        leftoverAfter(Operation.WITHDRAW, code = 0)

        assertNull(fixture.api.pendingFor(Operation.WITHDRAW.id))
        assertTrue("不能再确认", fixture.confirm(Operation.WITHDRAW) is ApiResult.LocalReject)
        assertTrue("不能再放弃", fixture.abandon(Operation.WITHDRAW) is ApiResult.LocalReject)
        // 切回前台的恢复同样不把它变成待确认
        assertTrue(fixture.api.restorePending())
        assertNull(fixture.api.pendingFor(Operation.WITHDRAW.id))
        assertEquals("没有重发", 1, fixture.sent(Operation.WITHDRAW.path).size)
    }

    @Test
    fun returningToTheForegroundRemovesTheEndedRecordOnceStorageRecovers() {
        leftoverAfter(Operation.WITHDRAW, code = 0)
        fixture.storage.recover()

        assertTrue(fixture.api.restorePending())
        assertNull(fixture.storage.inner.read(ACCOUNT, KEY))
    }

    /** 只有读出错、服务端已给出终结结果：删除不需要先读出，这次结算就把记录删掉，不留到下次。 */
    @Test
    fun anEndedRecordThatCannotBeReadIsStillRemovedAtOnce() {
        listOf<(PendingStorageFaultFixture) -> ApiResult>(
            { it.submit(Operation.WITHDRAW) },
            {
                it.seedUnknown(Operation.WITHDRAW)
                it.confirm(Operation.WITHDRAW)
            },
        ).forEach { send ->
            val one = PendingStorageFaultFixture()
            try {
                one.onArrival = { one.storage.breakNow(StorageFault.READ) }
                assertTrue("服务端成功", send(one) is ApiResult.Success)
                assertNull("记录已删除", one.storage.inner.read(ACCOUNT, KEY))
            } finally {
                one.close()
            }
        }
    }

    @Test
    fun aNewSubmissionAfterARejectionRemovesTheEndedRecordFirst() {
        leftoverAfter(Operation.PAYOUT, Operation.PAYOUT.rejectedCode)
        fixture.storage.recover()
        fixture.answer = { noResponse() }

        fixture.submit(Operation.PAYOUT, key = "key-new")

        assertEquals(listOf(KEY, "key-new"), fixture.sent(Operation.PAYOUT.path).map { it.key })
        assertEquals(
            "只剩新的一条",
            listOf("key-new"),
            fixture.storage.inner
                .list(ACCOUNT)
                .map { it.key },
        )
        assertEquals("key-new", fixture.api.pendingFor(Operation.PAYOUT.id)?.key)
    }

    @Test
    fun aNewSubmissionIsNotSentWhileTheEndedRecordCannotBeRemoved() {
        leftoverAfter(Operation.PAYOUT, Operation.PAYOUT.rejectedCode)

        assertEquals(
            ApiResult.LocalReject(LocalRejectReason.PENDING_STORE_FAILED),
            fixture.submit(Operation.PAYOUT, key = "key-new"),
        )
        assertEquals(1, fixture.sent(Operation.PAYOUT.path).size)
    }

    @Test
    fun anEndedRecordDoesNotBlockOtherOperations() {
        leftoverAfter(Operation.PAYOUT, Operation.PAYOUT.rejectedCode)
        fixture.answer = { noResponse() }

        fixture.submit(Operation.WITHDRAW, key = "key-withdraw")

        assertEquals(listOf("key-withdraw"), fixture.sent(Operation.WITHDRAW.path).map { it.key })
    }

    /** 10003 沿用原键继续（BR-ID-10「键怎样结束」之后的各码）：记录没落地也一样，还是原键、原请求体。 */
    @Test
    fun stepUpContinuesWithTheOriginalKey() {
        leftoverAfter(Operation.PAYOUT, code = 10003)
        fixture.answer = { envelope(0, "{}") }

        assertTrue(fixture.submit(Operation.PAYOUT) is ApiResult.Success)

        val sent = fixture.sent(Operation.PAYOUT.path)
        assertEquals(listOf(KEY, KEY), sent.map { it.key })
        assertEquals(1, sent.map { it.body }.distinct().size)
        assertNull("键已结束", fixture.api.pendingFor(Operation.PAYOUT.id))
    }

    /** 明确拒绝而记录没删掉：拒绝原因照常交回；进程重启后本机只剩记录，按结果未知恢复，用原键确认得到同一个结果。 */
    @Test
    fun aRejectedKeyWhoseRecordRemainsIsPendingAfterAColdStart() {
        leftoverAfter(Operation.WITHDRAW, Operation.WITHDRAW.rejectedCode)
        val restarted = fixture.newProcess()
        fixture.assertPendingAtNextEntry(Operation.WITHDRAW, restarted)

        val result = fixture.confirm(Operation.WITHDRAW, restarted)
        assertEquals(Operation.WITHDRAW.rejectedCode, (result as ApiResult.Failure).code)
        assertEquals(listOf(KEY, KEY), fixture.sent(Operation.WITHDRAW.path).map { it.key })
        assertNull(restarted.pendingFor(Operation.WITHDRAW.id))
    }
}
