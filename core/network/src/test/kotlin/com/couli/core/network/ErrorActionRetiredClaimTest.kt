package com.couli.core.network

import com.couli.core.generated.ApiOperations
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 负责人 2026-12-18 不做找回订单（规划变更记录 20261218 §1）：30205（已提交过这笔订单的找回）不再跳 FindOrder，只按字典文案提示一次。契约
 * error-codes 的动作列仍写「跳找回记录」，待契约仓库同步，这里按新决定断言（与 iOS test30205NoLongerNavigates 同口径）。
 */
class ErrorActionRetiredClaimTest {
    @Test
    fun code30205OnlyShowsItsText() {
        for (operation in listOf("createOrderClaim", "getMe")) {
            val effect =
                ErrorActionMapper.map(
                    ErrorActionInput(
                        code = 30205,
                        data = JsonObject(emptyMap()),
                        operation = checkNotNull(ApiOperations.byId(operation)) { operation },
                        headers = emptyMap(),
                        isReplay = false,
                        state = ErrorActionState("supported", "full", "1.0.0"),
                    ),
                )
            assertEquals(operation, ErrorEffectKind.TOAST, effect.kind)
            assertNull("$operation：不跳页", effect.route)
            assertEquals(operation, "error.30205", effect.textKey)
            assertEquals(operation, ReplayMode.NONE, effect.replay)
            assertFalse(operation, effect.registerPending)
        }
    }
}
