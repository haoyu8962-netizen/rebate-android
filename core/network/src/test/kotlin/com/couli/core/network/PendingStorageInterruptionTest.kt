package com.couli.core.network

import com.couli.core.network.PendingStorageFaultFixture.Companion.ACCOUNT
import com.couli.core.network.PendingStorageFaultFixture.Companion.KEY
import com.couli.core.network.PendingStorageFaultFixture.Companion.envelope
import com.couli.core.network.PendingStorageFaultFixture.Companion.noResponse
import com.couli.core.network.PendingStorageFaultFixture.Operation
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BR-ID-10 细则「敏感操作的幂等键」：结算时存储抛出的是取消或 Error，不算存储故障——照常抛给调用方，占用放开，键按结果未知留着
 * （结果没有交到页面，用原键确认得到同一个结果）。
 */
internal class PendingStorageInterruptionTest {
    private class StorageCrash : Error("测试：存储崩溃")

    private val cancelled: (StorageFault) -> Throwable = { CancellationException("测试：取消") }

    private fun withFixture(block: (PendingStorageFaultFixture) -> Unit) {
        val fixture = PendingStorageFaultFixture()
        try {
            block(fixture)
        } finally {
            fixture.close()
        }
    }

    /** 在协程里执行 [call]；这个协程是否因此被取消。 */
    private fun isCancelledBy(call: suspend () -> Unit): Boolean =
        runBlocking {
            val job = launch(Dispatchers.Default) { call() }
            job.join()
            job.isCancelled
        }

    private fun withdraw() = ApiCall(Operation.WITHDRAW.id, body = Operation.WITHDRAW.body, idempotencyKey = KEY)

    private fun assertStillPendingAndFree(fixture: PendingStorageFaultFixture) {
        assertEquals("只发出一次", 1, fixture.sent(Operation.WITHDRAW.path).size)
        fixture.assertPendingWithoutRestore(Operation.WITHDRAW)
        fixture.assertConfirmResendsTheOriginal(Operation.WITHDRAW)
    }

    @Test
    fun cancellationWhileSettlingReachesTheCallerAndKeepsTheKeyPending() {
        listOf<Pair<StorageFault, () -> MockResponse>>(
            StorageFault.READ to { noResponse() },
            StorageFault.WRITE to { noResponse() },
            StorageFault.READ to { envelope(0, "{}") },
            StorageFault.DELETE to { envelope(0, "{}") },
            StorageFault.DELETE to { envelope(Operation.WITHDRAW.rejectedCode, "{}") },
        ).forEach { (fault, response) ->
            withFixture { fixture ->
                fixture.answer = { response() }
                fixture.onArrival = { fixture.storage.breakNow(fault, failure = cancelled) }

                assertTrue("$fault：调用方被取消", isCancelledBy { fixture.api.send(withdraw()) })
                assertStillPendingAndFree(fixture)
            }
        }
    }

    @Test
    fun cancellationWhileReleasingReachesTheCallerAndKeepsTheKeyPending() =
        withFixture { fixture ->
            fixture.seedUnknown(Operation.WITHDRAW)
            val target = PendingTarget(ACCOUNT, KEY, fixture.blockedBeforeSending(StorageFault.WRITE, cancelled))

            assertTrue("调用方被取消", isCancelledBy { fixture.api.confirmPending(Operation.WITHDRAW.id, target = target) })
            assertTrue("没有发出", fixture.sent(Operation.WITHDRAW.path).isEmpty())
            fixture.assertPendingWithoutRestore(Operation.WITHDRAW)
            fixture.assertConfirmResendsTheOriginal(Operation.WITHDRAW)
        }

    /** 已结束的键补删记录时被取消：取消照常抛出；键仍是已结束，下次恢复时再删。 */
    @Test
    fun cancellationWhileRemovingAnEndedRecordReachesTheCaller() =
        withFixture { fixture ->
            fixture.onArrival = { fixture.storage.breakNow(StorageFault.DELETE) }
            assertTrue(fixture.submit(Operation.WITHDRAW) is ApiResult.Success)
            fixture.storage.breakNow(StorageFault.DELETE, failure = cancelled)

            assertTrue("调用方被取消", isCancelledBy { fixture.api.restorePending() })
            fixture.storage.recover()
            assertTrue(fixture.api.restorePending())
            assertNull("已结束", fixture.api.pendingFor(Operation.WITHDRAW.id))
            assertNull("记录已补删", fixture.storage.inner.read(ACCOUNT, KEY))
        }

    @Test
    fun anErrorWhileSettlingIsNotSwallowedAndKeepsTheKeyPending() {
        // 结算时就抛出；先是普通异常、直接补删时才抛出
        listOf(0, 1).forEach { ordinaryFirst ->
            withFixture { fixture ->
                var failures = 0
                fixture.onArrival = {
                    fixture.storage.breakNow(StorageFault.DELETE) { fault ->
                        failures += 1
                        if (failures <= ordinaryFirst) FaultyPendingKeyBackend.ordinaryFailure(fault) else StorageCrash()
                    }
                }

                val thrown = runCatching { fixture.api.execute(withdraw()) }.exceptionOrNull()

                assertTrue("第 ${ordinaryFirst + 1} 次删除抛出的 Error：$thrown", thrown is StorageCrash)
                assertStillPendingAndFree(fixture)
            }
        }
    }
}
