package com.couli.feature.trade

import com.couli.core.tradejump.BaichuanAdapter
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.core.tradejump.BaichuanOpenResult
import com.couli.core.tradejump.BaichuanOpenTarget
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * CT-LOCK-01：JumpStep 新增可选 sdk（BaichuanOpen）、OpenLinkResult 的 jump 步骤可带它。手写解析一律忽略新字段、不当坏数据：
 * 方案步骤与模拟执行不受它影响；执行器按 sdk 对象交给百川（G05 当时留给百川接入任务，见 [SdkStepExecutionTest]），步骤的 value 只为
 * 日志与兼容；link_jump 只多一个 sdk_open_by（原值，只在 sdk 步骤）。契约可选的 sku_id 不交给 SDK：5.0.2.6 的详情套件没有这个参数
 * （AlibcBizParams 只有 id / shopId / sellerId / extParams），服务端也不下发。
 * 30102 / 30111 的新 reason sharer_auth_invalid：open 错误动作按生成表 retry_kind_by_reason=never 只提示（notice，不弹授权、
 * 不给无返利购买）；不带 reason 时仍是授权动作（R1-01；购买链路见 CtLock01SharerAuthInvalidPurchaseTest）。
 */
class CtLock01JumpStepSdkTest {
    private val sdkObject =
        """{"provider":"baichuan","open_by":"code","page":"detail","item_id":"6543210987","sku_id":"1",""" +
            """"taoke":{"pid":"mm_1_2_3","relation_id":"r1"}}"""

    private fun plan(withSdk: Boolean): JsonObject {
        val sdk = if (withSdk) ""","sdk":$sdkObject""" else ""
        return Json
            .parseToJsonElement(
                """{"primary":{"type":"sdk","value":"6543210987"$sdk},""" +
                    """"fallbacks":[{"type":"scheme","value":"demo-app://item"},{"type":"h5","value":"https://h5.example.test/i"}],""" +
                    """"expire_at":"2026-10-02T09:45:00+08:00"}""",
            ).jsonObject
    }

    /** 记下交给 SDK 的值。 */
    private class RecordingBaichuan(
        private val result: BaichuanOpenResult,
    ) : BaichuanAdapter {
        val opened = mutableListOf<BaichuanOpenTarget>()
        override val ready: Boolean get() = true

        override fun initialize(): Boolean = true

        override fun retryInitIfFailed(): Boolean = true

        override suspend fun open(target: BaichuanOpenTarget): BaichuanOpenResult {
            opened += target
            return result
        }

        override val supportsSdkToken: Boolean get() = false

        override suspend fun authorize(appKey: String): BaichuanAuthResult = BaichuanAuthResult.Failed
    }

    @Test
    fun runnerStepsAndSimulationIgnoreTheSdkObject() {
        val installed = JsonObject(mapOf("app" to JsonPrimitive(true)))
        for (results in listOf(listOf("launched"), listOf("failed", "launched"), listOf("sdk_init_failed", "failed", "launched"))) {
            assertEquals(
                "results=$results",
                JumpPlanRunner.simulate(plan(false), installed, results),
                JumpPlanRunner.simulate(plan(true), installed, results),
            )
        }
        assertEquals(
            listOf("sdk", "scheme", "h5"),
            JumpPlanRunner.steps(plan(true)).map { (it["type"] as JsonPrimitive).content },
        )
    }

    @Test
    fun executorHandsTheSdkObjectToTheSdkAndReportsOnlyOpenByInAddition() =
        runTest {
            val target = BaichuanOpenTarget.Detail(itemId = "6543210987", pid = "mm_1_2_3", relationId = "r1")
            val fields = setOf("phase", "attempt_id", "link_id", "union_platform", "step", "result", "duration_ms", "installed")
            for (sdkResult in listOf(BaichuanOpenResult.LAUNCHED, BaichuanOpenResult.FAILED, BaichuanOpenResult.INIT_FAILED)) {
                val baichuan = RecordingBaichuan(sdkResult)
                val ports = FakePorts(installed = "true", appLaunches = false)
                val events = mutableListOf<JsonObject>()
                val executor = TradeJumpExecutor(ports, baichuan, { events += it }, { 0L }, { TradeFixtures.NOW })
                executor.execute(plan(withSdk = true), "taobao", "true", PurchaseIdentity("attempt-1", "link-1"))
                assertEquals("sdk=$sdkResult：交给 SDK 的是 sdk 对象里的目标", listOf<BaichuanOpenTarget>(target), baichuan.opened)
                events.forEach {
                    assertEquals("其余字段不变", fields, it.keys - "sdk_open_by")
                    val expected = if (it["step"] == JsonPrimitive("sdk")) JsonPrimitive("code") else null
                    assertEquals("只有 sdk 步骤带原值", expected, it["sdk_open_by"])
                }
                assertFalse("no sdk_error_code reported yet", events.any { "sdk_error_code" in it })
            }
        }

    @Test
    fun openResultWithSdkInTheJumpMapsToTheSameAction() {
        val context = JsonObject(mapOf("currentRebateMaxFen" to JsonPrimitive(234L)))

        fun envelope(withSdk: Boolean) =
            JsonObject(
                mapOf(
                    "code" to JsonPrimitive(0),
                    "data" to Json.parseToJsonElement(TradeFixtures.openResult(plan = plan(withSdk).toString())).jsonObject,
                ),
            )
        assertEquals(OpenResponseAction.map(envelope(false), context), OpenResponseAction.map(envelope(true), context))
    }

    @Test
    fun sharerAuthInvalidReasonMakesTheOpenErrorActionPromptOnly() {
        val reason = JsonObject(mapOf("reason" to JsonPrimitive("sharer_auth_invalid")))
        for (code in listOf(30102, 30111)) {
            val shared = OpenErrorAction.map(code, reason)
            assertEquals("$code action", OpenErrorActions.NOTICE, shared.actionRaw)
            assertEquals("$code textKey", "error.$code", shared.textKey)
            assertFalse("$code no rebate offered", shared.offerNoRebate)
            assertFalse("$code no contact offered", shared.offerContact)
            assertFalse("$code no retry offered", shared.offerRetry)
        }
        // 不带 reason：原授权动作不变
        assertEquals(OpenErrorActions.AUTH_SHEET, OpenErrorAction.map(30102, JsonObject(emptyMap())).actionRaw)
        assertEquals(OpenErrorActions.AUTH_JUMP, OpenErrorAction.map(30111, JsonObject(emptyMap())).actionRaw)
        // 表里没有的 reason（30111 的 auth_unavailable 不在表里）照旧授权
        val unavailable = JsonObject(mapOf("reason" to JsonPrimitive("auth_unavailable")))
        assertEquals(OpenErrorActions.AUTH_JUMP, OpenErrorAction.map(30111, unavailable).actionRaw)
        assertEquals(OpenErrorActions.NOTICE, OpenErrorAction.map(30102, unavailable).actionRaw)
    }
}
