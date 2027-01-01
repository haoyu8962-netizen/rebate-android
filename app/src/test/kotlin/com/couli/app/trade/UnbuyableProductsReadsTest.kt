package com.couli.app.trade

import com.couli.core.network.SessionIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnbuyableProductsReadsTest {
    /** 列表每张卡每次重画都会问：还没记过任何商品时不去读身份（读身份要解密会话）。 */
    @Test fun askingBeforeAnythingIsRecordedDoesNotReadTheIdentity() {
        var reads = 0
        val fresh =
            SessionUnbuyableProducts {
                reads += 1
                SessionIdentity(known = true, account = "user-1", loginEpoch = 1L, partition = null)
            }
        repeat(50) { assertNull(fresh.code("jd", "jd:$it")) }
        assertEquals(0, reads)
        fresh.record("jd", "jd:1", 30121)
        assertEquals(30121, fresh.code("jd", "jd:1"))
    }
}
