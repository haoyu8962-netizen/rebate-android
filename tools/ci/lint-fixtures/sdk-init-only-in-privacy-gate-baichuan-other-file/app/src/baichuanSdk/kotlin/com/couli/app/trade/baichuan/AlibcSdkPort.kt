package com.couli.app.trade.baichuan

// 放行文件本身（同 sdk-init-only-in-privacy-gate-baichuan-port-allowed）：这里不报，用来证明放行不会带上同目录的别的文件。
internal class AlibcSdkPort(private val application: Any) {
    fun init(callback: Any) {
        AlibcTradeSDK.init(application, hashMapOf<String, Any>(), callback, null)
    }
}
