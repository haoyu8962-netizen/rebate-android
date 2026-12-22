package com.couli.app.privacy

import com.couli.feature.login.LegalVersions
import kotlinx.serialization.json.JsonObject

/**
 * 当前的协议版本（BR-ID-11 细则「包内协议副本」、BR-ID-12）：包内与生效的 /v1/config 逐项取高。每次现算；展示处取一次就固定下来——首启弹窗在
 * 第一次点开协议或点【同意】时（PrivacyGate.fixShownVersions）、登录页在打开页面时（LoginPageConfig.legal），记录与上报的都是用户看到的那一版。
 */
class CurrentLegalVersions(
    private val bundled: LegalVersions,
    private val config: () -> JsonObject? = { null },
) {
    fun read(): LegalVersions = config()?.let(bundled::raisedBy) ?: bundled
}
