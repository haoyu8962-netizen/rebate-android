package com.couli.app.privacy

import com.couli.feature.login.LegalVersions
import kotlinx.serialization.json.JsonObject

/**
 * 当前的协议版本（BR-ID-11 细则「包内协议副本」、BR-ID-12）：包内与生效的 /v1/config 逐项取高。每次现算；展示处取一次就固定下来——首启弹窗按
 * 冷启动（PrivacyGate.shownVersions）、登录页按打开页面（LoginPageConfig.legal），记录与上报的都是用户看到的那一版。
 */
class CurrentLegalVersions(
    private val bundled: LegalVersions,
    private val config: () -> JsonObject? = { null },
) {
    fun read(): LegalVersions = config()?.let(bundled::raisedBy) ?: bundled
}
