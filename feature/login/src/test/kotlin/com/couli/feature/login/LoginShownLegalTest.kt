package com.couli.feature.login

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** 登录上报的协议版本就是这一页展示、协议链接打开的那一版（BR-ID-04、BR-ID-12）：短信与第三方登录同一口径。 */
class LoginShownLegalTest {
    private val opened = mutableListOf<Pair<String, Int>>()

    private fun page(
        f: Login17aFixture,
        legal: LegalVersions,
    ) = LoginPageConfig(
        f.service,
        Login17aFixture.Keys,
        restricted = false,
        oauth = f.oauth,
        thirdParty = listOf("wechat"),
        clock = { f.now },
        actions = LoginPageActions(onAgreement = { type, version -> opened += type to version }),
        legal = legal,
    )

    private fun versions(body: JsonObject) = body.getValue("legal_versions").jsonObject.mapValues { it.value.jsonPrimitive.int }

    @Test
    fun bothLoginsReportTheVersionsShownWhenThePageOpened() {
        Login17aFixture().use { f ->
            val model = LoginViewModel(page(f, LegalVersions(privacy = 4, agreement = 6)))
            try {
                model.openAgreement(LoginAgreementType.PRIVACY)
                // 看协议期间线上升级，返回登录页时重新绑定
                model.bind(page(f, LegalVersions(privacy = 5, agreement = 7)))
                model.openAgreement(LoginAgreementType.AGREEMENT)
                assertEquals(listOf("privacy" to 4, "agreement" to 6), opened)
                val shown = mapOf("privacy" to 4, "agreement" to 6)

                f.oauthAnswer = { Login17aFixture.envelope(20001) }
                f.adapter.succeed()
                model.onThirdParty("wechat")
                model.onConfirmAgree()
                f.until("第三方登录结算") { f.requests.any { it.path == Login17aFixture.WECHAT } && model.state.value.oauthBusy == null }
                val oauth = f.requests.single { it.path == Login17aFixture.WECHAT }
                val oauthBody = Json.parseToJsonElement(oauth.body.clone().readUtf8())
                assertEquals("第三方", shown, versions(oauthBody.jsonObject))

                model.onPhoneChange(Login17aFixture.PHONE)
                model.onGetCode()
                f.until("进入验证码步") { model.state.value.step == LoginStep.CODE && !model.state.value.sending }
                model.onCodeChange("123456")
                f.until("短信登录已提交") { f.logins.size == 1 }
                assertEquals("短信", shown, versions(f.logins.single().body))
            } finally {
                model.viewModelScope.cancel()
            }
        }
    }
}
