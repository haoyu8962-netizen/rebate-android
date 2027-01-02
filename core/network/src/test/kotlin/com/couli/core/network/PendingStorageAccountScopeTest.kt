package com.couli.core.network

import com.couli.core.network.PendingStorageFaultFixture.Companion.KEY
import com.couli.core.network.PendingStorageFaultFixture.Companion.OTHER_ACCOUNT
import com.couli.core.network.PendingStorageFaultFixture.Companion.assertHandedBackAsUnknown
import com.couli.core.network.PendingStorageFaultFixture.Companion.noResponse
import com.couli.core.network.PendingStorageFaultFixture.Operation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** BR-ID-10 细则「敏感操作的幂等键」：未决记录按账号隔离——一个账号的键怎样结束，不影响另一个账号名下同名的键。 */
internal class PendingStorageAccountScopeTest {
    private val fixture = PendingStorageFaultFixture()

    @After
    fun close() = fixture.close()

    private fun endKeyOnFirstAccount() = assertTrue(fixture.submit(Operation.WITHDRAW) is ApiResult.Success)

    private fun switchAccount() = fixture.tokens.save("access-B", "refresh-B", SessionScopeRaw.FULL, OTHER_ACCOUNT)

    private fun otherRecord() = fixture.storage.inner.read(OTHER_ACCOUNT, KEY)

    @Test
    fun aKeyEndedOnOneAccountStaysPendingOnTheOther() {
        endKeyOnFirstAccount()
        fixture.seed(Operation.WITHDRAW, OTHER_ACCOUNT, PendingKeyStore.UNKNOWN)
        switchAccount()

        fixture.assertPendingAtNextEntry(Operation.WITHDRAW)
        fixture.assertNewSubmissionIsNotSent(Operation.WITHDRAW)
        assertNotNull("没有被补删", otherRecord())

        val target = PendingTarget(OTHER_ACCOUNT, KEY)
        assertTrue("仍能确认", fixture.api.confirmPending(Operation.WITHDRAW.id, target = target) is ApiResult.Success)
        assertEquals(listOf(KEY, KEY), fixture.sent(Operation.WITHDRAW.path).map { it.key })
    }

    @Test
    fun anInterruptedKeyOnTheOtherAccountIsRestoredNotRemoved() {
        endKeyOnFirstAccount()
        fixture.seed(Operation.WITHDRAW, OTHER_ACCOUNT, PendingKeyStore.IN_FLIGHT)
        switchAccount()

        fixture.assertPendingAtNextEntry(Operation.WITHDRAW)
        assertEquals("没有被补删", PendingKeyStore.UNKNOWN, otherRecord()?.stateRaw)
    }

    /** 另一个账号保留着（held）的键照旧是 held：下一次提交沿用原键，不进待确认。 */
    @Test
    fun anUnsettledKeyOnOneAccountDoesNotTurnTheOtherIntoPending() {
        fixture.answer = { noResponse() }
        fixture.onArrival = { fixture.storage.breakNow(StorageFault.READ) }
        assertHandedBackAsUnknown("第一个账号", fixture.submit(Operation.DELETION))
        fixture.seed(Operation.DELETION, OTHER_ACCOUNT, PendingKeyStore.HELD)
        switchAccount()

        assertEquals(PendingKeyStore.HELD, fixture.nextEntry(Operation.DELETION)?.stateRaw)
    }
}
