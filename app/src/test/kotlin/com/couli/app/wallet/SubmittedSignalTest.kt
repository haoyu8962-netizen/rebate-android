package com.couli.app.wallet

import com.couli.feature.wallet.FormOwner
import com.couli.feature.wallet.SubmittedSignal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「刚提交成功」的一次性信号（WAL-44）：只能取一次，账号、登录世代、单号都要对得上，对不上也到此为止。 */
class SubmittedSignalTest {
    private val owner = FormOwner("user-a", 3)
    private val signal = SubmittedSignal()

    @Test fun itIsTakenOnce() {
        signal.arm(owner, "W1")
        assertTrue(signal.take(owner, "W1"))
        assertFalse(signal.take(owner, "W1"))
    }

    @Test fun aMismatchedPageGetsNothingAndEndsIt() {
        val others =
            listOf(
                FormOwner("user-b", 3) to "W1",
                FormOwner("user-a", 4) to "W1",
                owner to "W2",
                owner to null,
                FormOwner(null, 3) to "W1",
            )
        others.forEach { (page, id) ->
            signal.arm(owner, "W1")
            assertFalse("$page $id", signal.take(page, id))
            assertFalse("$page $id 之后也取不到", signal.take(owner, "W1"))
        }
    }

    @Test fun withoutASubmitThereIsNothingToSay() {
        assertFalse(signal.take(owner, "W1"))
        assertFalse(signal.take(FormOwner(null, 3), null))
        signal.arm(owner, "W1")
        signal.clear()
        assertFalse(signal.take(owner, "W1"))
    }
}
