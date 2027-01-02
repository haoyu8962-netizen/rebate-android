package com.couli.core.network

import com.couli.core.network.PendingStorageFaultFixture.Companion.ACCOUNT
import com.couli.core.network.PendingStorageFaultFixture.Companion.KEY
import com.couli.core.network.PendingStorageFaultFixture.Companion.envelope
import com.couli.core.network.PendingStorageFaultFixture.Operation
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * BR-ID-10 细则「敏感操作的幂等键」：请求已经发出、这次调用却以 Error 中断——服务端可能已经受理，结果没有交到页面，键按结果未知
 * 留着，只能用原键确认或放弃；Error 原样交给调用方。
 */
internal class PendingSentThenCrashedTest {
    private class Crash : Error("测试：中断")

    private val fixture = PendingStorageFaultFixture()

    @After
    fun close() = fixture.close()

    private fun withdrawBy(api: ApiClient): Throwable? =
        runCatching {
            api.execute(ApiCall(Operation.WITHDRAW.id, body = Operation.WITHDRAW.body, idempotencyKey = KEY))
        }.exceptionOrNull()

    private fun assertOriginalIsConfirmable(api: ApiClient) {
        assertEquals("只发出一次", 1, fixture.sent(Operation.WITHDRAW.path).size)
        val stored = fixture.storage.inner.read(ACCOUNT, KEY)
        assertEquals("已按结果未知记下", PendingKeyStore.UNKNOWN, stored?.stateRaw)
        assertEquals("同一进程里已是待确认", KEY, api.pendingFor(Operation.WITHDRAW.id)?.key)
        fixture.assertConfirmResendsTheOriginal(Operation.WITHDRAW, api)
    }

    @Test
    fun anErrorWhileWaitingForTheAnswerKeepsTheKeyPending() {
        val crash = Crash()
        var broken = true
        val http =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val response = chain.proceed(chain.request())
                    if (broken) {
                        broken = false
                        response.close()
                        throw crash
                    }
                    response
                }.build()
        val api = fixture.newProcess(http)

        assertSame("原来的 Error", crash, withdrawBy(api))
        assertOriginalIsConfirmable(api)
    }

    @Test
    fun anErrorBetweenTheAnswerAndItsSettlementKeepsTheKeyPending() {
        listOf(0, Operation.WITHDRAW.rejectedCode, 40901).forEach { code ->
            val one = PendingStorageFaultFixture()
            try {
                val crash = Crash()
                val arrived = AtomicBoolean()
                one.answer = { envelope(code, "{}").setHeader("Date", "Thu, 01 Jan 1970 00:00:00 GMT") }
                one.onArrival = { arrived.set(true) }
                val api =
                    one.newProcess(
                        clock = {
                            if (arrived.getAndSet(false)) throw crash
                            0L
                        },
                    )

                assertSame("$code：原来的 Error", crash, withdrawBy(api))
                assertEquals("$code：只发出一次", 1, one.sent(Operation.WITHDRAW.path).size)
                assertEquals("$code：同一进程里已是待确认", KEY, api.pendingFor(Operation.WITHDRAW.id)?.key)
                one.assertConfirmResendsTheOriginal(Operation.WITHDRAW, api)
            } finally {
                one.close()
            }
        }
    }
}
