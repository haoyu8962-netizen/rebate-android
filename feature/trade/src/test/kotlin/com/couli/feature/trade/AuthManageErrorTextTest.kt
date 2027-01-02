package com.couli.feature.trade

import com.couli.generated.DefaultTexts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权管理页的错误句（08 BR-TEXT-14 表 B 场景子键）：先取本页登记的场景子键，没有再取 data.reason 子键，都没有回落 error.<code>。
 * 期望的句子直接抄表 A、表 B。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthManageErrorTextTest {
    private val api = FakeTradeApi()
    private val ports = FakePorts()
    private val web = FakeWebCode()

    private fun TestScope.page(): AuthManageController {
        val c =
            AuthManageController(
                api,
                TradeJumpExecutor(ports, FakeBaichuan(), { }, { 0L }, { TradeFixtures.NOW }),
                ports,
                web,
                FakeBaichuan(),
                backgroundScope,
                { "bind-key-${api.calls.size}" },
                { testScheduler.currentTime },
            )
        c.load()
        runCurrent()
        api.succeed(api.calls.last(), """{"items":[{"platform":"taobao","status":"unbound"}]}""")
        runCurrent()
        c.authorize("taobao")
        runCurrent()
        return c
    }

    /** 点【去授权】，取授权地址就失败。 */
    private fun TestScope.authUrlFails(
        code: Int,
        reason: String? = null,
    ): AuthManageController {
        val c = page()
        api.fail(api.last(TradeOperations.GET_UNION_AUTH_URL), code, data(reason))
        runCurrent()
        return c
    }

    /** 点【去授权】，授权回来提交绑定失败。 */
    private fun TestScope.bindFails(
        code: Int,
        reason: String? = null,
    ): AuthManageController {
        val c = page()
        api.succeed(
            api.last(TradeOperations.GET_UNION_AUTH_URL),
            """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["web_code"]}""",
        )
        runCurrent()
        api.fail(api.last(TradeOperations.BIND_UNION), code, data(reason))
        runCurrent()
        return c
    }

    private fun data(reason: String?): String = reason?.let { """{"reason":"$it"}""" } ?: "{}"

    private fun AuthManageController.sentence(): String? =
        state.value.toast
            ?.key
            ?.let(DefaultTexts::text)

    private fun AuthManageController.assertStillUnauthorized(what: String) {
        val row = state.value.rows.first { it.platform == "taobao" }
        assertFalse("$what：保持未授权", row.authorized)
        assertTrue("$what：【去授权】还在", row.canAuthorize)
    }

    @Test
    fun e01_anUnavailablePlatformAuthorizationUsesThePagesOwnSentence() =
        runTest {
            for (code in listOf(30101, 30102)) {
                val c = authUrlFails(code, "auth_unavailable")
                assertEquals("$code", "淘宝授权暂时不可用，请稍后再试", c.sentence())
                c.assertStillUnauthorized("$code")
                assertTrue("$code：不拉起授权", web.urls.isEmpty())
            }
        }

    @Test
    fun e02_aTaobaoAccountThatCannotBeBoundUsesThePagesOwnSentence() =
        runTest {
            val c = bindFails(30151)
            assertEquals("这个淘宝账号暂时无法绑定到当前账号", c.sentence())
            c.assertStillUnauthorized("30151")
        }

    @Test
    fun e03_anUnavailableAuthorizationOnBindingUsesThePagesOwnSentence() =
        runTest {
            val c = bindFails(30102, "auth_unavailable")
            assertEquals("淘宝授权暂时不可用，请稍后再试", c.sentence())
            c.assertStillUnauthorized("30102")
        }

    @Test
    fun e04_codesWithoutAPageSentenceKeepTheGeneralOne() =
        runTest {
            val expected =
                listOf(
                    Triple(30101, null, "error.30101"),
                    Triple(30101, "some_new_reason", "error.30101"),
                    Triple(30102, null, "error.30102"),
                    Triple(42901, null, "error.42901"),
                    Triple(20001, null, "error.20001"),
                )
            for ((code, reason, key) in expected) {
                val c = authUrlFails(code, reason)
                assertEquals("$code / $reason", DefaultTexts.text(key), c.sentence())
            }
            assertEquals("不认识的码用通用句", DefaultTexts.text("error.50001"), authUrlFails(39999).sentence())
        }

    @Test
    fun e05_theDictionaryWithoutThePageKeyFallsBackStepByStep() {
        val unavailable = JsonObject(mapOf("reason" to JsonPrimitive("auth_unavailable")))
        val none = JsonObject(emptyMap())

        fun key(
            code: Int,
            data: JsonObject,
            vararg keys: String,
        ) = AuthManageController.failureKey(code, data) { it in keys }
        for (code in listOf(30101, 30102)) {
            val base = "error.$code"
            val reason = "$base.auth_unavailable"
            assertEquals("$reason.auth_manage", key(code, unavailable, base, reason, "$reason.auth_manage"))
            assertEquals("没有本页键：取 reason 子键", reason, key(code, unavailable, base, reason))
            assertEquals("再没有：回落 error.<code>", base, key(code, unavailable, base))
        }
        assertEquals("error.30151.auth_manage", key(30151, none, "error.30151", "error.30151.auth_manage"))
        assertEquals("error.30151", key(30151, none, "error.30151"))
    }
}
