package com.couli.feature.trade

import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [TaobaoAuthFlow] 等到请求结果时这次授权已经不能继续（08 BR-ID-17 细则）：缺省什么都不带回；调用方要时只把失败带回，成功不带。两种都停在
 * 这里，不恢复、不再发请求、不再拉起授权。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TaobaoAuthFlowLateFailureTest {
    private val web = FakeWebCode()

    /** 提交绑定（[renewing]：30104 之后重新取授权地址）发出后作废，再给 [answer]。 */
    private fun TestScope.outcome(
        reports: Boolean,
        renewing: Boolean,
        answer: FakeTradeApi.(FakeTradeApi.Pending) -> Unit,
    ): TaobaoAuthOutcome {
        val api = FakeTradeApi()
        var alive = true
        web.urls.clear()
        val flow =
            TaobaoAuthFlow(
                api = api,
                webCode = web,
                baichuan = FakeBaichuan(),
                keyGenerator = { "bind-key" },
                owner = { CallOwnership(api.epochs()) { true } },
                alive = { alive },
                installed = { "unknown" },
                reportsLateFailure = reports,
            )
        val running = backgroundScope.async { flow.run("taobao", Json.parseToJsonElement(INITIAL).jsonObject) }
        runCurrent()
        if (renewing) api.fail(api.calls.last(), 30104)
        runCurrent()
        alive = false
        val sent = api.calls.size
        api.answer(api.calls.last())
        runCurrent()
        assertEquals("不再发请求", sent, api.calls.size)
        assertEquals("不再拉起授权", 1, web.urls.size)
        return running.getCompleted()
    }

    @Test
    fun t01_aLateFailureIsReportedOnlyWhenAskedFor() =
        runTest {
            for (renewing in listOf(false, true)) {
                for (code in listOf(42901, 30153, 30104)) {
                    val what = "${if (renewing) "重新取地址" else "提交绑定"} $code"
                    assertEquals("$what：缺省不带回", TaobaoAuthOutcome.Abandoned, outcome(reports = false, renewing) { fail(it, code) })
                    val reported = outcome(reports = true, renewing) { fail(it, code) } as? TaobaoAuthOutcome.RequestFailed
                    assertEquals("$what：带回原来的失败", code, (reported?.result as? ApiResult.Failure)?.code)
                }
            }
        }

    @Test
    fun t02_aLateSuccessIsNeverReported() =
        runTest {
            for (renewing in listOf(false, true)) {
                val outcome = outcome(reports = true, renewing) { succeed(it, if (renewing) INITIAL else BOUND) }
                assertTrue("成功不带回", outcome is TaobaoAuthOutcome.Abandoned)
            }
        }

    private companion object {
        const val INITIAL = """{"state":"st_01","auth_url":"https://oauth.example.test/a","auth_methods":["web_code"]}"""
        const val BOUND = """{"platform":"taobao","status":"active"}"""
    }
}
