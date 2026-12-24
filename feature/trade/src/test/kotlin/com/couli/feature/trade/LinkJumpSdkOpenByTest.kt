package com.couli.feature.trade

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** specs/events.yaml link_jump.sdk_open_by：只在购买外跳的 sdk 步骤带，其他步骤与 startup 不带。 */
class LinkJumpSdkOpenByTest {
    private fun build(
        step: String,
        phase: String = LinkJumpEvents.PHASE_PURCHASE,
    ): JsonObject {
        val fields =
            mapOf(
                "phase" to JsonPrimitive(phase),
                "union_platform" to JsonPrimitive("taobao"),
                "step" to JsonPrimitive(step),
                "result" to JsonPrimitive("launched"),
                "sdk_open_by" to JsonPrimitive("code"),
                "duration_ms" to JsonPrimitive(1L),
                "installed" to JsonPrimitive("true"),
            )
        return LinkJumpEvents.build("attempt-1", "link-1", listOf(JsonObject(fields)), isAuthJump = false).single()
    }

    @Test
    fun theSdkStepKeepsItsOpenBy() {
        assertEquals(JsonPrimitive("code"), build(JumpTypes.SDK)["sdk_open_by"])
    }

    @Test
    fun otherStepsAndStartupNeverCarryIt() {
        for (step in listOf(JumpTypes.SCHEME, JumpTypes.UNIVERSAL_LINK, JumpTypes.H5, JumpTypes.COPY_TPWD)) {
            assertFalse(step, "sdk_open_by" in build(step))
        }
        assertFalse("startup", "sdk_open_by" in build(JumpTypes.SDK, LinkJumpEvents.PHASE_STARTUP))
    }
}
