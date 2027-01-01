package com.couli.app.trade.baichuan

// lint 放行样例（sdk-init-only-in-privacy-gate，D10-3717 Q2 甲）：百川 SDK 绑定的完整路径
// app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan/AlibcSdkPort.kt 里的百川初始化不报。
// 只是文本样例，不参与编译；tools/ci/verify.sh 证明这个扫描根整体通过。
internal class AlibcSdkPort(private val application: Any) {
    fun init(callback: Any) {
        AlibcTradeSDK.init(application, hashMapOf<String, Any>(), callback, null)
    }
}
